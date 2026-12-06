package com.sparrowwallet.sparrow.swap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.address.P2WSHAddress;
import com.sparrowwallet.drongo.crypto.ECDSASignature;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.protocol.TransactionInput;
import com.sparrowwallet.drongo.protocol.TransactionOutput;
import com.sparrowwallet.drongo.psbt.PSBT;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.gui.WalletPasswordPrompt;
import com.sparrowwallet.sparrow.gui.PriceWarningDialog;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Storage;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.stage.Window;
import javafx.util.Duration;

import java.math.BigInteger;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Answers the swap engine for one swap of one coin, from Badbank or from Postmix change ({@link SwapSource}). The
 * lock transaction spends exactly that coin and pays it all into the lock, less the network fee: no change, so
 * nothing of the coin stays behind. The two sources are swapped the same way; they differ only in where a refund
 * goes: a fresh Badbank address for a Badbank coin, a fresh Postmix change address kept for this swap alone for
 * Postmix change.
 *
 * <p>The wallet password is asked once, when the swap is started ({@link #unlock}). From eigenwallet 5
 * the maker wants proof, during the setup, that the taker controls the coin, so the keys are needed
 * before the final terms exist. They are held only until the lock is signed (or the swap fails), and
 * are used for two things: an ownership proof for the one coin (a signature over a challenge that can
 * never be a transaction), and the signature of the one lock transaction this host built. Nothing is
 * published until the user approves the final terms, which is asked separately. Anything the host does
 * not recognise is refused.
 *
 * <p>All wallet work happens on the JavaFX thread, where the rest of Ashigaru touches the wallet.
 */
public class WalletSwapHost {
    /**
     * Seconds the engine waits for the lock approval (PRE_BTC_LOCK_APPROVAL_TIMEOUT_SECS, 90 in eigenwallet 5);
     * the review closes, as a rejection, a little before so the answer is never late
     */
    static final int APPROVAL_SECS = 85;
    /** The keys are never held longer than this, whatever happens to the swap */
    private static final int KEYS_HELD_MAX_MINUTES = 15;
    /** eigenwallet's absolute minimum transaction fee, the lowest a maker accepts for the lock */
    static final long MIN_LOCK_FEE_SATS = SwapReview.MIN_LOCK_FEE_SATS;
    /** eigenwallet's dust limit: the lock must be worth more than this */
    private static final long DUST_SATS = 546;

    private final Wallet account;
    private final BlockTransactionHashIndex coin;
    private final SwapSource source;
    private final Window owner;
    //Where a refund of this swap goes: for Postmix change, the address kept for it; null until asked for Badbank
    private String refundAddress;
    //The wallet with its keys decrypted, from the password at the start until the lock is signed
    private Wallet signer;
    //Whether signer is a copy this host made, and so must be wiped
    private boolean signerIsCopy;
    private PauseTransition keysExpiry;
    //Lock transactions this host built, by txid: the only ones it will sign
    private final Map<Sha256Hash, FundedLock> funded = new ConcurrentHashMap<>();
    //Where reviews are shown, asked each time because the Swaps screen comes and goes: null means ask in a dialog
    private Supplier<ReviewPresenter> presenters = () -> null;
    //The dialog form of the review now in the Swaps screen, used if that screen goes away before it is answered
    private volatile Runnable dialogFallback;
    //Told the maker's terms when they reach the approval, so they are kept with the swap
    private TermsListener termsListener = (piconero, amnestySats, fullRefund) -> {};
    //What the final review shows about this swap
    private String xmrAddress = "";
    private String maker = "";
    //The offer the user chose: the maker's final terms are checked against it before anything is approved
    private SwapEngine.Quote quote;
    //Told why when a swap is refused here, so the stopped swap can say so
    private RefusalListener refusalListener = reason -> {};
    //Set once keys that were held are wiped: the lock was signed, the setup failed or the keys expired. The setup's exchange with the maker
    //is then over (a signed lock is published and watched by the engine from its database), so the engine may be restarted.
    private volatile boolean setupOver;
    private Runnable setupOverListener = () -> {};

    public WalletSwapHost(Wallet badbank, BlockTransactionHashIndex coin, Window owner) {
        this(badbank, coin, SwapSource.BADBANK, owner);
    }

    /**
     * A swap of one coin of this account. A Postmix coin must be change from the user's own spend
     * ({@link PostmixChangeRule}), and its wallet must hold its keys: swaps are signed by software wallets only.
     */
    public WalletSwapHost(Wallet account, BlockTransactionHashIndex coin, SwapSource source, Window owner) {
        if(source == null || account.getStandardAccountType() != source.getAccount()) {
            throw new IllegalArgumentException(source == SwapSource.POSTMIX_CHANGE ? "This swap must be funded from Postmix"
                    : "Swaps are funded from Badbank or Postmix change only");
        }
        if(source == SwapSource.POSTMIX_CHANGE) {
            PostmixChangeRule.Refusal refusal = PostmixChangeRule.check(account, coin);
            if(refusal != null) {
                throw new IllegalArgumentException(refusal.getMessage());
            }
            if(!isSoftwareWallet(account)) {
                throw new IllegalArgumentException("Swaps are signed by software wallets only.");
            }
        }
        this.account = account;
        this.coin = coin;
        this.source = source;
        this.owner = owner;
    }

    /** Whether the wallet holds its own keys (a seed or an extended private key), as signing a swap needs */
    static boolean isSoftwareWallet(Wallet wallet) {
        return !wallet.getKeystores().isEmpty() && wallet.getKeystores().stream().allMatch(keystore -> keystore.hasSeed() || keystore.hasMasterPrivateExtendedKey());
    }

    public SwapSource getSource() {
        return source;
    }

    /** Reviews go to the presenter this supplies while it is showing, and to dialogs otherwise */
    public void setPresenterSource(Supplier<ReviewPresenter> presenters) {
        this.presenters = presenters;
    }

    /** Hears the terms the maker offers, before the user decides */
    public interface TermsListener {
        void terms(long piconero, long amnestySats, boolean fullRefund);
    }

    public void setTermsListener(TermsListener listener) {
        this.termsListener = listener;
    }

    /** Hears why a swap was refused at the approval, whether Ashigaru refused it or the user did */
    public interface RefusalListener {
        void refused(String reason);
    }

    /** Told, on the JavaFX thread, when the setup is over: see {@link #isSetupOver()} */
    public void setSetupOverListener(Runnable listener) {
        setupOverListener = listener == null ? () -> {} : listener;
    }

    /**
     * True once the keys held for the setup have been wiped after being held: the lock is signed (and handed to the engine to publish),
     * or the setup can no longer sign it. A restart of the engine from then on only resumes the swap from its database.
     */
    public boolean isSetupOver() {
        return setupOver;
    }

    public void setRefusalListener(RefusalListener listener) {
        this.refusalListener = listener;
    }

    /** The offer the user chose. Without it the final terms cannot be checked, and no swap is approved. */
    public void setQuote(SwapEngine.Quote quote) {
        this.quote = quote;
    }

    /** Where the XMR goes and who the maker is, for the final review */
    public void setSwapContext(String xmrAddress, String maker) {
        this.xmrAddress = xmrAddress == null ? "" : xmrAddress;
        this.maker = maker == null ? "" : maker;
    }

    /**
     * The Swaps screen went away with a review on it. Ask in a dialog instead, so the request is not
     * left waiting for a screen nobody is looking at.
     */
    public void reviewPresenterGone() {
        Runnable fallback = dialogFallback;
        dialogFallback = null;
        if(fallback != null) {
            Platform.runLater(fallback);
        }
    }

    /** The account the coin is spent from */
    public Wallet getAccount() {
        return account;
    }

    public BlockTransactionHashIndex getCoin() {
        return coin;
    }

    public long getCoinValue() {
        return coin.getValue();
    }

    public CompletableFuture<JsonElement> handle(String kind, JsonObject payload) {
        CompletableFuture<JsonElement> answer = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                switch(kind) {
                    case "wallet_info" -> answer.complete(walletInfo());
                    case "fund_lock" -> answer.complete(fundLock(payload));
                    case "max_giveable" -> answer.complete(maxGiveable());
                    case "fee_rate" -> answer.complete(feeRate());
                    case "prove" -> answer.complete(prove(payload));
                    case "sign" -> sign(payload, answer);
                    case "approve" -> approve(payload, answer);
                    default -> answer.completeExceptionally(new IllegalArgumentException("Unknown request " + kind));
                }
            } catch(Exception e) {
                answer.completeExceptionally(e);
            }
        });
        return answer;
    }

    /**
     * Where a refund of this swap goes, the same answer every time it is asked. For a Badbank coin, a fresh Badbank address, as before.
     * For Postmix change, an address on Postmix's change chain kept for this swap by {@link #useRefundAddress}: never a Badbank one.
     */
    public String getRefundAddress() {
        if(refundAddress == null) {
            if(source == SwapSource.POSTMIX_CHANGE) {
                throw new IllegalStateException("No refund address has been kept for this swap");
            }
            refundAddress = account.getFreshNode(KeyPurpose.RECEIVE).getAddress().toString();
        }
        return refundAddress;
    }

    /** The Postmix change address kept for this swap's refund ({@link SwapRefunds#reserve}) */
    public void useRefundAddress(String address) {
        if(source != SwapSource.POSTMIX_CHANGE) {
            throw new IllegalStateException("A Badbank swap is refunded to Badbank");
        }
        this.refundAddress = address;
    }

    /**
     * The network fee for locking the whole coin at Ashigaru's current fee rate. The swap amount is
     * the coin's value less this, and it is agreed with the maker up front.
     */
    public long estimateLockFee() {
        long max = account.getMaxSpendable(List.of(placeholderLockAddress()), currentSwapFeeRate(), coinTxo());
        long fee = lockFee(coin.getValue() - max);
        if(max <= 0 || coin.getValue() - fee <= DUST_SATS) {
            throw new IllegalStateException("This coin is too small to pay the network fee");
        }
        return fee;
    }

    private static double currentSwapFeeRate() {
        return swapFeeRate(AppServices.getTargetBlockFeeRates(), AppServices.getDefaultFeeRate(), AppServices.getMinimumRelayFeeRate());
    }

    /**
     * The fee rate a swap is set up at, as eigenwallet's own taker works it out: the rate for the next block (not the slower default
     * Ashigaru sends at), never below the default or the minimum relay fee. The engine accepts a maker's proposed rate for the
     * cancel, refund and redeem transactions only within half to three times this, so an estimate below the market (a slow target,
     * or a fee source that failed) had swaps refused outright: "Proposed swap fee rate 6224 sat/kvb is outside local limits
     * 1000..=3000 sat/kvb". The lock pays it too, as makers also refuse a lock below half their own estimate.
     */
    static double swapFeeRate(Map<Integer, Double> targetBlockFeeRates, Double defaultRate, double minRelay) {
        double rate = minRelay;
        if(defaultRate != null) {
            rate = Math.max(rate, defaultRate);
        }
        if(targetBlockFeeRates != null && targetBlockFeeRates.get(1) != null) {
            rate = Math.max(rate, targetBlockFeeRates.get(1));
        }
        return rate;
    }

    /**
     * Makers refuse a lock paying less than half their own fee estimate, and eigenwallet never
     * estimates below 1000 sats (bitcoin_wallet::MIN_ABSOLUTE_TX_FEE_SATS), so a lock at a low fee
     * rate is rejected. Pay at least that, as eigenwallet's own taker does.
     */
    static long lockFee(long rateFee) {
        return Math.max(rateFee, MIN_LOCK_FEE_SATS);
    }

    private Map<BlockTransactionHashIndex, WalletNode> coinTxo() {
        Map<BlockTransactionHashIndex, WalletNode> txos = spendableTxos();
        return txos.entrySet().stream()
                .filter(entry -> sameOutpoint(entry.getKey(), coin))
                .findFirst()
                .map(entry -> Map.of(entry.getKey(), entry.getValue()))
                .orElseThrow(() -> new IllegalStateException("The coin is no longer spendable in " + source.getRefundDestination()));
    }

    private static boolean sameOutpoint(BlockTransactionHashIndex a, BlockTransactionHashIndex b) {
        //Not equals(): that also compares the height, which changes as the coin confirms
        return a.getHash().equals(b.getHash()) && a.getIndex() == b.getIndex();
    }

    private JsonObject walletInfo() {
        JsonObject info = new JsonObject();
        info.addProperty("balanceSats", coin.getValue());
        //The engine asks for an address of the wallet only for its own records of the refund: give it the same one
        info.addProperty("freshAddress", getRefundAddress());
        return info;
    }

    //The swap amount and lock fee this swap was started with; a lock asking for others is refused
    private volatile Long agreedAmountSats;
    private volatile Long agreedFeeSats;

    /** The swap amount and network fee Ashigaru agreed with the maker when it started the swap */
    public void setAgreedAmounts(long amountSats, long feeSats) {
        agreedAmountSats = amountSats;
        agreedFeeSats = feeSats;
    }

    /** Refuses a lock whose amount or fee is not the one agreed. Nothing is checked when none was agreed. */
    static void checkAgreed(long amountSats, long feeSats, Long agreedAmount, Long agreedFee) {
        if(agreedAmount != null && agreedFee != null && (amountSats != agreedAmount || feeSats != agreedFee)) {
            throw new IllegalStateException("The lock asks for " + amountSats + " sats with a " + feeSats + " sat fee, but this swap was agreed at "
                    + agreedAmount + " sats with a " + agreedFee + " sat fee");
        }
    }

    private JsonObject fundLock(JsonObject payload) throws Exception {
        Address lockAddress = Address.fromString(payload.get("address").getAsString());
        long amount = payload.get("amountSats").getAsLong();
        //The maker accepts a limited number of inputs; this lock has exactly one
        if(payload.has("maxInputs") && !payload.get("maxInputs").isJsonNull() && payload.get("maxInputs").getAsLong() < 1) {
            throw new IllegalStateException("The maker does not accept any inputs");
        }
        long fee = payload.has("feeSats") && !payload.get("feeSats").isJsonNull()
                ? payload.get("feeSats").getAsLong() : coin.getValue() - amount;
        //The whole coin goes in: lock plus fee must be exactly its value, so there is no change
        if(amount + fee != coin.getValue()) {
            throw new IllegalStateException("The lock (" + amount + " sats) and fee (" + fee + " sats) do not spend exactly the "
                    + coin.getValue() + " sats coin");
        }
        //And they must be the ones Ashigaru worked out and agreed up front, not whatever the engine or maker now asks for
        checkAgreed(amount, fee, agreedAmountSats, agreedFeeSats);

        WalletTransaction walletTransaction = buildLock(lockAddress, amount, fee);
        checkLockTransaction(walletTransaction.getTransaction(), lockAddress, amount);
        if(walletTransaction.getTransaction().getOutputs().size() != 1 || walletTransaction.getTransaction().getInputs().size() != 1) {
            throw new IllegalStateException("The lock must spend only the chosen coin and have no change");
        }
        PSBT psbt = walletTransaction.createPSBT();
        funded.put(psbt.getTransaction().getTxId(), new FundedLock(psbt, amount, walletTransaction.getFee()));

        JsonObject answer = new JsonObject();
        answer.addProperty("psbtHex", Utils.bytesToHex(psbt.serialize()));
        return answer;
    }

    private WalletTransaction buildLock(Address lockAddress, long amount, long fee) throws InsufficientFundsException {
        coinTxo();
        //drongo wants the minimum rate when the fee is fixed, so selection does not underestimate values
        List<Payment> payments = List.of(new Payment(lockAddress, "Swap lock", amount, false));
        return account.createWalletTransaction(List.of(new PresetUtxoSelector(List.of(coin), true, true)), txoFilters(), payments,
                Collections.emptyList(), Collections.emptySet(), Transaction.DEFAULT_MIN_RELAY_FEE,
                AppServices.getMinimumRelayFeeRate(), fee, AppServices.getCurrentBlockHeight(), false, true);
    }

    /**
     * The maker refuses a lock transaction with more than two outputs, or one that does not pay the
     * lock address exactly once with the agreed amount, so check before anything is signed.
     */
    static void checkLockTransaction(Transaction transaction, Address lockAddress, long amount) {
        List<TransactionOutput> outputs = transaction.getOutputs();
        if(outputs.size() > 2) {
            throw new IllegalStateException("Lock transaction has " + outputs.size() + " outputs; at most 2 are allowed");
        }
        byte[] lockScript = lockAddress.getOutputScript().getProgram();
        List<TransactionOutput> lockOutputs = outputs.stream()
                .filter(output -> Arrays.equals(output.getScript().getProgram(), lockScript)).toList();
        if(lockOutputs.size() != 1) {
            throw new IllegalStateException("Lock transaction must pay the lock address exactly once");
        }
        if(lockOutputs.get(0).getValue() != amount) {
            throw new IllegalStateException("Lock output pays " + lockOutputs.get(0).getValue() + " instead of " + amount);
        }
    }

    private JsonObject maxGiveable() {
        long fee = estimateLockFee();
        JsonObject answer = new JsonObject();
        answer.addProperty("amountSats", coin.getValue() - fee);
        answer.addProperty("feeSats", fee);
        return answer;
    }

    private JsonObject feeRate() {
        JsonObject answer = new JsonObject();
        answer.addProperty("satPerVb", (long)Math.ceil(currentSwapFeeRate()));
        answer.addProperty("minRelaySatPerVb", (long)Math.ceil(AppServices.getMinimumRelayFeeRate()));
        return answer;
    }

    /**
     * Asks for the wallet password, once, and holds the decrypted keys for this swap's setup. The
     * returned future completes when they are ready, and fails if the user cancels or the password is
     * wrong. A wallet without a password needs no asking.
     */
    public CompletableFuture<Void> unlock() {
        CompletableFuture<Void> unlocked = new CompletableFuture<>();
        Platform.runLater(() -> {
            if(signer != null) {
                unlocked.complete(null);
                return;
            }
            if(!account.isEncrypted()) {
                hold(account, false);
                unlocked.complete(null);
                return;
            }

            Optional<SecureString> password = WalletPasswordPrompt.ask(owner, account.getMasterName(), "SWAP");
            if(password.isEmpty()) {
                unlocked.completeExceptionally(new SwapSetupStopped(SwapSetupStopped.Reason.CANCELLED, null));
                return;
            }
            Storage.DecryptWalletService decrypt = new Storage.DecryptWalletService(account.copy(), password.get());
            decrypt.setOnSucceeded(event -> {
                hold(decrypt.getValue(), true);
                unlocked.complete(null);
            });
            decrypt.setOnFailed(event -> {
                //Not the cipher's own words: they say nothing a person can use. The swap screen adds no second message for this.
                WalletPasswordPrompt.showWrongPassword(account.getMasterName());
                unlocked.completeExceptionally(new SwapSetupStopped(SwapSetupStopped.Reason.WRONG_PASSWORD, decrypt.getException()));
            });
            decrypt.start();
        });
        return unlocked;
    }

    private void hold(Wallet unlocked, boolean copy) {
        signer = unlocked;
        signerIsCopy = copy;
        keysExpiry = new PauseTransition(Duration.minutes(KEYS_HELD_MAX_MINUTES));
        keysExpiry.setOnFinished(event -> release());
        keysExpiry.play();
    }

    /** Wipes the keys held for this swap. Safe to call more than once, from any thread. */
    public void release() {
        Runnable wipe = () -> {
            if(keysExpiry != null) {
                keysExpiry.stop();
                keysExpiry = null;
            }
            boolean wasHeld = signer != null;
            if(signer != null && signerIsCopy) {
                signer.clearPrivate();
            }
            signer = null;
            signerIsCopy = false;
            if(wasHeld && !setupOver) {
                setupOver = true;
                setupOverListener.run();
            }
        };
        if(Platform.isFxApplicationThread()) {
            wipe.run();
        } else {
            Platform.runLater(wipe);
        }
    }

    /** True while the keys are held */
    boolean isUnlocked() {
        return signer != null;
    }

    /**
     * Proves to the maker that this wallet controls the coin the lock spends, by signing the 32 byte
     * challenge the engine gives with the key behind each input. The challenge is a hash the engine
     * derived from the swap, both parties' keys and the lock transaction's id, so a proof is of no use
     * for anything else. Only inputs of the lock this host built are proved, and only native segwit.
     */
    private JsonObject prove(JsonObject payload) throws Exception {
        if(signer == null) {
            throw new IllegalStateException("The wallet is locked");
        }
        PSBT requested = new PSBT(Utils.hexToBytes(payload.get("psbtHex").getAsString()));
        if(!funded.containsKey(requested.getTransaction().getTxId())) {
            throw new IllegalStateException("Not a lock transaction Ashigaru built");
        }
        byte[] challenge = Utils.hexToBytes(payload.get("challengeHex").getAsString());

        Map<BlockTransactionHashIndex, WalletNode> txos = spendableTxos();
        JsonArray proofs = new JsonArray();
        for(TransactionInput input : requested.getTransaction().getInputs()) {
            WalletNode node = txos.entrySet().stream()
                    .filter(entry -> entry.getKey().getHash().equals(input.getOutpoint().getHash()) && entry.getKey().getIndex() == input.getOutpoint().getIndex())
                    .map(Map.Entry::getValue).findFirst()
                    .orElseThrow(() -> new IllegalStateException("A lock input is not a coin of " + source.getRefundDestination()));
            ECKey key = signer.getKeystores().get(0).getKey(node);
            try {
                proofs.add(ownershipProof(key, challenge, node.getOutputScript().getProgram()));
            } finally {
                //A freshly derived private key: drop it once it has signed
                key.clear();
            }
        }
        JsonObject answer = new JsonObject();
        answer.add("proofs", proofs);
        return answer;
    }

    /**
     * An ECDSA signature over the challenge with the key that controls a native segwit output, and that
     * key, as the maker expects them: a compressed public key and the 64 byte compact signature (low S,
     * which drongo produces). The key must hash to the output's script, or nothing is proved.
     */
    static JsonObject ownershipProof(ECKey key, byte[] challenge, byte[] outputScript) {
        if(challenge.length != 32) {
            throw new IllegalArgumentException("The challenge must be 32 bytes");
        }
        byte[] pubKey = key.getPubKey(true);
        byte[] expected = Arrays.copyOfRange(outputScript, 2, outputScript.length);
        if(outputScript.length != 22 || outputScript[0] != 0 || outputScript[1] != 20 || !Arrays.equals(expected, Utils.sha256hash160(pubKey))) {
            throw new IllegalStateException("The coin is not a native segwit output of this key");
        }
        ECDSASignature signature = key.signEcdsa(Sha256Hash.wrap(challenge));
        byte[] compact = new byte[64];
        System.arraycopy(toFixed(signature.r), 0, compact, 0, 32);
        System.arraycopy(toFixed(signature.s), 0, compact, 32, 32);
        JsonObject proof = new JsonObject();
        proof.addProperty("publicKey", Utils.bytesToHex(pubKey));
        proof.addProperty("signature", Utils.bytesToHex(compact));
        return proof;
    }

    private static byte[] toFixed(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] fixed = new byte[32];
        int length = Math.min(raw.length, 32);
        System.arraycopy(raw, raw.length - length, fixed, 32 - length, length);
        return fixed;
    }

    /**
     * Signs the lock this host built, with the keys unlocked when the swap was started. The signed
     * transaction goes back to the engine, which holds it until the user approves the final terms and
     * only then publishes it. The keys are wiped as soon as it is signed.
     */
    private void sign(JsonObject payload, CompletableFuture<JsonElement> answer) throws Exception {
        PSBT requested = new PSBT(Utils.hexToBytes(payload.get("psbtHex").getAsString()));
        FundedLock lock = funded.get(requested.getTransaction().getTxId());
        if(lock == null) {
            throw new IllegalStateException("Not a lock transaction Ashigaru built");
        }
        if(signer == null) {
            throw new IllegalStateException("The wallet is locked");
        }
        completeSigned(signer, lock.psbt(), answer);
    }

    private void completeSigned(Wallet signingWallet, PSBT unsigned, CompletableFuture<JsonElement> answer) {
        try {
            //Sign a copy so a failure leaves the funded PSBT as it was
            PSBT psbt = new PSBT(unsigned.serialize());
            signingWallet.sign(psbt);
            signingWallet.finalise(psbt);
            JsonObject signed = new JsonObject();
            signed.addProperty("txHex", Utils.bytesToHex(psbt.extractTransaction().bitcoinSerialize()));
            answer.complete(signed);
        } catch(Exception e) {
            answer.completeExceptionally(e);
        } finally {
            release();
        }
    }

    private void approve(JsonObject payload, CompletableFuture<JsonElement> answer) {
        JsonObject request = payload.getAsJsonObject("request");
        String type = request == null || !request.has("type") ? null : request.get("type").getAsString();
        if(!"LockBitcoin".equals(type)) {
            throw new IllegalArgumentException("Ashigaru only approves Bitcoin locks, not " + type);
        }

        JsonObject details = request.getAsJsonObject("content");
        long lockAmount = details.get("btc_lock_amount").getAsLong();
        long reportedFee = details.get("btc_network_fee").getAsLong();
        long piconero = details.get("xmr_receive_amount").getAsLong();
        long amnesty = details.has("btc_amnesty_amount") ? details.get("btc_amnesty_amount").getAsLong() : 0;
        boolean fullRefund = details.has("has_full_refund_signature") && details.get("has_full_refund_signature").getAsBoolean();
        //The approval carries the swap's id and amounts, not the transaction's id, so the lock is matched by amount AND fee against what Ashigaru built,
        //and the fee shown below is that of the transaction Ashigaru built, never a number the engine or maker supplied
        FundedLock built = funded.values().stream().filter(lock -> isBuiltLock(lock.amount(), lock.fee(), lockAmount, reportedFee)).findFirst()
                .orElseThrow(() -> new IllegalStateException("The lock amount and network fee do not match any lock transaction Ashigaru built"));
        final long networkFee = built.fee();

        termsListener.terms(piconero, amnesty, fullRefund);
        //The engine's clock for this approval started when it asked. Everything below, the price warning included, shares it.
        Instant deadline = Instant.now().plusSeconds(APPROVAL_SECS);

        //The maker's final terms against the offer the user chose (eigenwallet 5.0.4's price warning): refused outright when
        //they are far worse or the refund policy changed, a warning to confirm when they are somewhat worse
        SwapTermsCheck.Result check = SwapTermsCheck.check(quote, lockAmount, piconero, amnesty, fullRefund);
        if(check.verdict() == SwapTermsCheck.Verdict.STOP) {
            refuse(SwapCopy.priceRefusalRecord(check.reason(), check.percentLess()), SwapCopy.priceRefusal(check.reason(), check.percentLess(), source), answer);
            return;
        }
        double acceptedWorse = 0;
        if(check.verdict() == SwapTermsCheck.Verdict.WARN) {
            if(!PriceWarningDialog.show(owner, check, secondsLeft(deadline))) {
                refuse(SwapCopy.priceRejectedRecord(check.percentLess()), null, answer);
                return;
            }
            acceptedWorse = check.percentLess();
        }
        final double acceptedWorsePercent = acceptedWorse;

        ReviewPresenter presenter = presenters.get();
        if(presenter == null) {
            approveWithDialog(lockAmount, networkFee, piconero, amnesty, fullRefund, secondsLeft(deadline), acceptedWorsePercent, answer);
            return;
        }

        AtomicBoolean answered = new AtomicBoolean();
        Instant expiresAt = deadline;
        PauseTransition expiry = new PauseTransition(Duration.seconds(secondsLeft(deadline)));
        SwapReview.Decision decision = new SwapReview.Decision() {
            @Override
            public void confirm() {
                finish(true);
            }

            @Override
            public void decline() {
                finish(false);
            }

            private void finish(boolean approved) {
                if(answered.compareAndSet(false, true)) {
                    expiry.stop();
                    dialogFallback = null;
                    presenter.dismiss();
                    answer.complete(new JsonPrimitive(approved));
                }
            }
        };
        //An unanswered approval is a rejection, a little before the engine's own timeout
        expiry.setOnFinished(event -> decision.decline());
        dialogFallback = () -> {
            if(answered.compareAndSet(false, true)) {
                expiry.stop();
                //Only the time that is left: the engine's clock kept running while the review was on screen
                long left = Math.max(1, java.time.Duration.between(Instant.now(), expiresAt).getSeconds());
                approveWithDialog(lockAmount, networkFee, piconero, amnesty, fullRefund, (int)left, acceptedWorsePercent, answer);
            }
        };
        expiry.play();
        presenter.present(SwapReview.commit(coin.getValue(), lockAmount, networkFee, piconero, amnesty, fullRefund, xmrAddress, maker, expiresAt, decision,
                acceptedWorsePercent, source));
    }

    /** Whole seconds until the engine's approval deadline, never less than one */
    private static int secondsLeft(Instant deadline) {
        return (int)Math.max(1, java.time.Duration.between(Instant.now(), deadline).getSeconds());
    }

    /**
     * Answers the engine no, and says why: to the swap's own record ({@code record}), and, when Ashigaru refused and the user was not
     * asked, in a notice they cannot miss ({@code notice}; null when the user made the choice). Nothing has been locked at this point.
     */
    private void refuse(String record, String notice, CompletableFuture<JsonElement> answer) {
        refusalListener.refused(record);
        answer.complete(new JsonPrimitive(false));
        if(notice != null) {
            Platform.runLater(() -> alert(Alert.AlertType.WARNING, "Swap not started", notice, ButtonType.OK).show());
        }
    }

    /** The dialog form of the final approval, used when the Swaps screen is not showing */
    private void approveWithDialog(long lockAmount, long networkFee, long piconero, long amnesty, boolean fullRefund, int seconds,
                                   double acceptedWorsePercent, CompletableFuture<JsonElement> answer) {
        ButtonType approveButton = new ButtonType("Approve", ButtonBar.ButtonData.OK_DONE);
        ButtonType rejectButton = new ButtonType("Reject", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = alert(Alert.AlertType.CONFIRMATION, "Approve the swap?",
                "Lock: " + btc(lockAmount) + " BTC from " + source.getRefundDestination() + "\n"
                        + "Network fee: " + networkFee + " sats\n"
                        + "You receive: " + xmr(piconero) + " XMR\n\n"
                        + (acceptedWorsePercent > 0 ? SwapCopy.priceAccepted(acceptedWorsePercent) + "\n\n" : "")
                        + recoveryTerms(lockAmount, amnesty, fullRefund, source) + "\n\n"
                        + "This closes as a rejection in " + seconds + " seconds.",
                approveButton, rejectButton);
        PauseTransition expiry = new PauseTransition(Duration.seconds(seconds));
        expiry.setOnFinished(event -> {
            alert.setResult(rejectButton);
            alert.close();
        });
        expiry.play();
        Optional<ButtonType> choice = alert.showAndWait();
        expiry.stop();
        answer.complete(new JsonPrimitive(choice.isPresent() && choice.get() == approveButton));
    }

    private record FundedLock(PSBT psbt, long amount, long fee) {}

    /** Whether the lock the engine asks about is the one built: the same amount and the same network fee */
    static boolean isBuiltLock(long builtAmount, long builtFee, long amount, long fee) {
        return builtAmount == amount && builtFee == fee;
    }

    private Alert alert(Alert.AlertType type, String header, String content, ButtonType... buttons) {
        Alert alert = new Alert(type, content, buttons);
        alert.setTitle("Swap");
        alert.setHeaderText(header);
        alert.initOwner(owner);
        AppServices.addAshigaruStylesheets(alert.getDialogPane().getStylesheets());
        return alert;
    }

    private Map<BlockTransactionHashIndex, WalletNode> spendableTxos() {
        return account.getWalletTxos(txoFilters());
    }

    /**
     * The coins this host may see. A Postmix change coin is frozen for its swap, so that nothing else (Whirlpool, a send, coin
     * control) can spend it; the host itself still has to, so for it the frozen filter is left out. Every use here is narrowed
     * to the one chosen coin, by outpoint, so no other frozen coin can be reached.
     */
    private List<TxoFilter> txoFilters() {
        return source == SwapSource.POSTMIX_CHANGE
                ? List.of(new SpentTxoFilter(), new CoinbaseTxoFilter(account))
                : List.of(new SpentTxoFilter(), new FrozenTxoFilter(), new CoinbaseTxoFilter(account));
    }

    /** Same output size as the real lock, a P2WSH 2-of-2, for fee estimates before it exists */
    static Address placeholderLockAddress() {
        return new P2WSHAddress(new byte[32]);
    }

    static String btc(long sats) {
        return String.format(Locale.ROOT, "%.8f", sats / 100_000_000d);
    }

    static String xmr(long piconero) {
        return String.format(Locale.ROOT, "%.12f", piconero / 1_000_000_000_000d);
    }

    /**
     * What happens to the BTC if the swap fails, in the words every swap screen uses. The refund is an
     * estimate (the amount less any anti-spam deposit, then less network fees); a deposit the maker may
     * keep is stated first, in its own paragraph, because it is the consequence most easily missed.
     */
    static String recoveryTerms(long lockAmount, long amnesty, boolean fullRefund) {
        return recoveryTerms(lockAmount, amnesty, fullRefund, SwapSource.BADBANK);
    }

    static String recoveryTerms(long lockAmount, long amnesty, boolean fullRefund, SwapSource source) {
        boolean deposit = !fullRefund && amnesty > 0;
        String refund = SwapCopy.refundTerms(btc(deposit ? lockAmount - amnesty : lockAmount), source);
        String terms = deposit ? SwapCopy.depositTerms(btc(amnesty), percent(amnesty, lockAmount)) + "\n\n" + refund : refund;
        return terms + "\n\n" + SwapCopy.keepRunning();
    }

    static String percent(long part, long whole) {
        return String.format(Locale.ROOT, "%.1f%%", whole == 0 ? 0 : 100d * part / whole);
    }
}
