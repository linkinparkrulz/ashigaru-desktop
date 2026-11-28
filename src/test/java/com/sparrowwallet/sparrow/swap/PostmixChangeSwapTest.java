package com.sparrowwallet.sparrow.swap;

import com.google.gson.JsonObject;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.address.P2WSHAddress;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.psbt.PSBT;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import com.sparrowwallet.sparrow.whirlpool.dataSource.SparrowDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Swaps from Postmix change: which coins may go, the lock they make, where a refund goes, the freeze while a swap is open,
 * and that a refund never reaches Whirlpool. Wallets are made up from the well-known test seed; nothing touches a chain.
 */
class PostmixChangeSwapTest {
    private static final long MIXED_SATS = 1_000_000;
    private static final int HEIGHT = 900_000;

    private Wallet master;
    private Wallet postmix;
    private Wallet badbank;
    //A mixed coin on Postmix /0, and the change left when it was spent, on Postmix /1
    private BlockTransactionHashIndex mixed;
    private BlockTransactionHashIndex change;

    @BeforeEach
    void setUp() throws Exception {
        SwapRefunds.clear();
        master = SampleWallets.whirlpoolWallet("Swapper");
        postmix = account(StandardAccount.WHIRLPOOL_POSTMIX);
        badbank = account(StandardAccount.WHIRLPOOL_BADBANK);
        //As a synced wallet has it
        postmix.setStoredBlockHeight(HEIGHT + 10);
        badbank.setStoredBlockHeight(HEIGHT + 10);
        mixed = mix(postmix, 0);
        change = spendWithChange(mixed, 390_000, 600_000, 0);
    }

    private Wallet account(StandardAccount type) {
        return master.getChildWallets().stream().filter(child -> child.getStandardAccountType() == type).findFirst().orElseThrow();
    }

    private static WalletNode node(Wallet wallet, KeyPurpose purpose, int index) {
        WalletNode chain = wallet.getNode(purpose);
        chain.fillToIndex(wallet, index + 5);
        return chain.getChildren().stream().filter(child -> child.getIndex() == index).findFirst().orElseThrow();
    }

    /** A mix: five equal outputs, one of them ours on Postmix /0 */
    private static BlockTransactionHashIndex mix(Wallet postmix, int index) {
        WalletNode node = node(postmix, KeyPurpose.RECEIVE, index);
        Transaction tx = new Transaction();
        tx.addInput(Sha256Hash.of(("mix input " + index).getBytes(StandardCharsets.UTF_8)), 0, new com.sparrowwallet.drongo.protocol.Script(new byte[0]));
        tx.addOutput(MIXED_SATS, node.getAddress());
        for(int i = 0; i < 4; i++) {
            tx.addOutput(MIXED_SATS, new ECKey());
        }
        return record(postmix, node, tx, 0, MIXED_SATS);
    }

    /** The user spends a coin of Postmix: a payment out, and the rest back to Postmix /1 */
    private BlockTransactionHashIndex spendWithChange(BlockTransactionHashIndex spent, long changeSats, long paymentSats, int changeIndex) {
        WalletNode changeNode = node(postmix, KeyPurpose.CHANGE, changeIndex);
        Transaction tx = new Transaction();
        tx.addInput(spent.getHash(), spent.getIndex(), new com.sparrowwallet.drongo.protocol.Script(new byte[0]));
        tx.addOutput(paymentSats, new ECKey());
        tx.addOutput(changeSats, changeNode.getAddress());
        BlockTransactionHashIndex coin = record(postmix, changeNode, tx, 1, changeSats);
        spent.setSpentBy(new BlockTransactionHashIndex(coin.getHash(), HEIGHT + 1, new Date(), 1_240L, 0, spent.getValue()));
        return coin;
    }

    private static BlockTransactionHashIndex record(Wallet wallet, WalletNode node, Transaction tx, int vout, long sats) {
        Sha256Hash txid = tx.getTxId();
        wallet.updateTransactions(Map.of(txid, new BlockTransaction(txid, HEIGHT, new Date(), 1_240L, tx)));
        BlockTransactionHashIndex coin = new BlockTransactionHashIndex(txid, HEIGHT, new Date(), 1_240L, vout, sats);
        node.updateTransactionOutputs(wallet, Set.of(coin));
        return coin;
    }

    private static SwapService newService() throws Exception {
        Constructor<SwapService> constructor = SwapService.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    // ---- Which coins ----

    @Test
    void postmixChangeFromAnOwnSpendIsAccepted() {
        assertNull(PostmixChangeRule.check(postmix, change));
        assertEquals(SwapSource.POSTMIX_CHANGE, new WalletSwapHost(postmix, change, SwapSource.POSTMIX_CHANGE, null).getSource());
    }

    @Test
    void aFreshMixedCoinIsRefusedEvenWhenCalledDirectly() throws Exception {
        BlockTransactionHashIndex unspentMix = mix(postmix, 3);
        assertEquals(PostmixChangeRule.Refusal.MIXED, PostmixChangeRule.check(postmix, unspentMix));
        //The host and the service refuse it themselves, whatever the screen offered
        assertThrows(IllegalArgumentException.class, () -> new WalletSwapHost(postmix, unspentMix, SwapSource.POSTMIX_CHANGE, null));
        SwapService service = newService();
        assertThrows(IllegalArgumentException.class, () -> service.chooseCoin("Swapper", postmix, unspentMix));
        assertNull(service.coinProperty().get());
        //Postmix chosen as a source is never swapped as Badbank either
        assertThrows(IllegalArgumentException.class, () -> new WalletSwapHost(postmix, unspentMix, SwapSource.BADBANK, null));
    }

    @Test
    void choosingPostmixChangeMakesAPostmixSwap() throws Exception {
        SwapService service = newService();
        service.chooseCoin("Swapper", postmix, change);
        assertEquals(SwapSource.POSTMIX_CHANGE, service.coinProperty().get().source());
    }

    @Test
    void changeThatLooksLikeAMixOutputIsRefused() {
        //An own spend whose change has a twin output of the same value: the shape of a mix
        WalletNode changeNode = node(postmix, KeyPurpose.CHANGE, 4);
        Transaction tx = new Transaction();
        tx.addInput(change.getHash(), change.getIndex(), new com.sparrowwallet.drongo.protocol.Script(new byte[0]));
        tx.addOutput(150_000, new ECKey());
        tx.addOutput(150_000, changeNode.getAddress());
        BlockTransactionHashIndex twin = record(postmix, changeNode, tx, 1, 150_000);
        assertEquals(PostmixChangeRule.Refusal.POOL_SIZED, PostmixChangeRule.check(postmix, twin));
    }

    @Test
    void changeNotFromAnOwnSpendIsRefused() {
        //Paid in to a change address from outside: no input of Postmix
        WalletNode changeNode = node(postmix, KeyPurpose.CHANGE, 6);
        Transaction tx = new Transaction();
        tx.addInput(Sha256Hash.of("someone else".getBytes(StandardCharsets.UTF_8)), 0, new com.sparrowwallet.drongo.protocol.Script(new byte[0]));
        tx.addOutput(250_000, changeNode.getAddress());
        BlockTransactionHashIndex paidIn = record(postmix, changeNode, tx, 0, 250_000);
        assertEquals(PostmixChangeRule.Refusal.NOT_OWN_SPEND, PostmixChangeRule.check(postmix, paidIn));
    }

    // ---- The lock ----

    @Test
    void theLockSpendsTheOneWholeCoinWithNoChange() throws Exception {
        WalletSwapHost host = new WalletSwapHost(postmix, change, SwapSource.POSTMIX_CHANGE, null);
        long fee = 1_240;
        long amount = change.getValue() - fee;
        host.setAgreedAmounts(amount, fee);
        JsonObject payload = new JsonObject();
        Address lock = new P2WSHAddress(Sha256Hash.of("lock".getBytes(StandardCharsets.UTF_8)).getBytes());
        payload.addProperty("address", lock.toString());
        payload.addProperty("amountSats", amount);
        payload.addProperty("feeSats", fee);
        Method fundLock = WalletSwapHost.class.getDeclaredMethod("fundLock", JsonObject.class);
        fundLock.setAccessible(true);
        JsonObject answer = (JsonObject)fundLock.invoke(host, payload);
        Transaction built = new PSBT(Utils.hexToBytes(answer.get("psbtHex").getAsString())).getTransaction();
        assertEquals(1, built.getInputs().size(), "exactly one input");
        assertEquals(change.getHash(), built.getInputs().get(0).getOutpoint().getHash());
        assertEquals(change.getIndex(), built.getInputs().get(0).getOutpoint().getIndex());
        assertEquals(1, built.getOutputs().size(), "no change output");
        assertEquals(amount, built.getOutputs().get(0).getValue());
    }

    // ---- The refund address ----

    @Test
    void everyAttemptKeepsItsOwnLabelledPostmixChangeAddress() throws Exception {
        WalletNode first = SwapRefunds.reserve(postmix);
        WalletNode second = SwapRefunds.reserve(postmix);
        assertNotEquals(first.getAddress(), second.getAddress(), "never reused");
        for(WalletNode node : new WalletNode[] {first, second}) {
            assertEquals(KeyPurpose.CHANGE, node.getKeyPurpose());
            //m/84'/0'/2147483646'/1/i: the Postmix account, then its change chain
            assertEquals("m/84'/0'/2147483646'", postmix.getKeystores().get(0).getKeyDerivation().getDerivationPath());
            assertEquals("m/1/" + node.getIndex(), node.getDerivationPath());
            assertEquals(SwapRefunds.LABEL, node.getLabel());
            assertFalse(node.isUsed());
        }

        //The host hands the engine that address, for the refund and as the wallet's address: never a Badbank one
        WalletSwapHost host = new WalletSwapHost(postmix, change, SwapSource.POSTMIX_CHANGE, null);
        host.useRefundAddress(first.getAddress().toString());
        assertEquals(first.getAddress().toString(), host.getRefundAddress());
        Method walletInfo = WalletSwapHost.class.getDeclaredMethod("walletInfo");
        walletInfo.setAccessible(true);
        assertEquals(first.getAddress().toString(), ((JsonObject)walletInfo.invoke(host)).get("freshAddress").getAsString());
        assertNotEquals(badbank.getFreshNode(KeyPurpose.RECEIVE).getAddress().toString(), host.getRefundAddress());
    }

    @Test
    void aPostmixSwapWithoutAKeptAddressHasNoRefundAddress() {
        WalletSwapHost host = new WalletSwapHost(postmix, change, SwapSource.POSTMIX_CHANGE, null);
        assertThrows(IllegalStateException.class, host::getRefundAddress, "it never falls back to a fresh or Badbank address");
    }

    @Test
    void aRefundAddressRecordedWithASwapIsNotKeptAgain() {
        WalletNode first = SwapRefunds.reserve(postmix);
        //A later run reads it back from the swap record, with the label lost
        first.setLabel(null);
        SwapRefunds.record(first.getAddress().toString());
        assertNotEquals(first.getAddress(), SwapRefunds.reserve(postmix).getAddress());
    }

    // ---- The freeze ----

    @Test
    void theCoinIsFrozenWhileTheSwapIsOpenAndReleasedAfter() {
        SwapService.setFrozen(postmix, change, true);
        assertEquals(Status.FROZEN, change.getStatus());
        assertFalse(postmix.getSpendableUtxos().containsKey(change), "Whirlpool, sends and coin control all read spendable coins");
        //The swap's own host still reaches it, and only it
        assertDoesNotThrow(() -> new WalletSwapHost(postmix, change, SwapSource.POSTMIX_CHANGE, null).estimateLockFee());

        SwapService.setFrozen(postmix, change, false);
        assertNull(change.getStatus());
        assertTrue(postmix.getSpendableUtxos().containsKey(change));
    }

    @Test
    void theCoinIsReleasedOnlyWhenTheSwapNoLongerHoldsIt() {
        java.time.Instant now = java.time.Instant.now();
        assertTrue(SwapService.releasesCoin(new SwapProgress.Status(SwapProgress.Step.DONE, null, now, true)));
        assertTrue(SwapService.releasesCoin(new SwapProgress.Status(SwapProgress.Step.REFUNDED, null, now, true)));
        assertTrue(SwapService.releasesCoin(new SwapProgress.Status(SwapProgress.Step.STOPPED, null, now, true, SwapProgress.Step.APPROVAL)),
                "stopped before anything was locked");
        assertFalse(SwapService.releasesCoin(new SwapProgress.Status(SwapProgress.Step.STOPPED, null, now, true, SwapProgress.Step.LOCK_CONFIRM)),
                "stopped with the lock out: held until refunded");
        assertFalse(SwapService.releasesCoin(new SwapProgress.Status(SwapProgress.Step.TERMS, null, now, false)));
        assertFalse(SwapService.releasesCoin(null));

        //After a restart, with no progress yet, the engine's list decides; with no list, nothing is released on a guess
        assertNull(SwapService.stillOpen(null, null, "a"));
        assertTrue(SwapService.stillOpen(null, Set.of("a"), "a"));
        assertFalse(SwapService.stillOpen(null, Set.of("b"), "a"));
    }

    // ---- Remixing ----

    @Test
    void aRefundedCoinIsNeverEligibleForWhirlpool() {
        WalletNode refundNode = SwapRefunds.reserve(postmix);
        //The refund arrives: it spends the 2-of-2 lock, not a coin of the wallet
        Transaction refund = new Transaction();
        refund.addInput(Sha256Hash.of("the lock".getBytes(StandardCharsets.UTF_8)), 0, new com.sparrowwallet.drongo.protocol.Script(new byte[0]));
        refund.addOutput(380_000, refundNode.getAddress());
        BlockTransactionHashIndex refunded = record(postmix, refundNode, refund, 0, 380_000);

        assertFalse(SparrowDataSource.eligibleForWhirlpool(refundNode));
        assertTrue(SparrowDataSource.eligibleForWhirlpool(node(postmix, KeyPurpose.RECEIVE, 0)));
        assertEquals(PostmixChangeRule.Refusal.SWAP_REFUND, PostmixChangeRule.check(postmix, refunded), "and it is not swapped again");
    }

    // ---- Restore ----

    @Test
    void restoreFindsRefundCoinsOnPostmixChange() {
        WalletNode refundNode = SwapRefunds.reserve(postmix);
        //History, and so a restore, covers both of Postmix's chains; the refund address is a plain change address within the look-ahead
        assertTrue(postmix.getWalletKeyPurposes().contains(KeyPurpose.CHANGE));
        Integer highestUsed = postmix.getNode(KeyPurpose.CHANGE).getHighestUsedIndex();
        assertTrue(refundNode.getIndex() <= (highestUsed == null ? -1 : highestUsed) + postmix.getGapLimit(),
                "within the gap limit of the change chain, so a restore's scan reaches it");
        //A restored wallet derives the same address on the same path
        Wallet restored;
        try {
            restored = SampleWallets.whirlpoolWallet("Restored").getChildWallets().stream()
                    .filter(child -> child.getStandardAccountType() == StandardAccount.WHIRLPOOL_POSTMIX).findFirst().orElseThrow();
        } catch(Exception e) {
            throw new AssertionError(e);
        }
        assertEquals(refundNode.getAddress(), node(restored, KeyPurpose.CHANGE, refundNode.getIndex()).getAddress());
    }

    // ---- Badbank is unchanged ----

    @Test
    void aBadbankSwapStillRefundsToBadbank() {
        BlockTransactionHashIndex badbankCoin = SampleWallets.fund(badbank, 0, 500_000, HEIGHT, new Date(), null);
        WalletSwapHost host = new WalletSwapHost(badbank, badbankCoin, null);
        assertEquals(SwapSource.BADBANK, host.getSource());
        assertEquals(badbank.getFreshNode(KeyPurpose.RECEIVE).getAddress().toString(), host.getRefundAddress());
        assertThrows(IllegalStateException.class, () -> host.useRefundAddress("bc1qanything"));
        assertThrows(IllegalArgumentException.class, () -> new WalletSwapHost(badbank, badbankCoin, SwapSource.POSTMIX_CHANGE, null));
    }

    @Test
    void theSwapRecordKeepsTheSourceCoinAndRefundAddressAndReadsOldRecords(@org.junit.jupiter.api.io.TempDir java.io.File dir) throws Exception {
        SwapDetails.Store store = new SwapDetails.Store(dir);
        store.put("p", SwapDetails.started(388_760, 1_240, "4abc", "maker", SwapSource.POSTMIX_CHANGE, "aa:1", "bc1qrefund"));
        SwapDetails read = new SwapDetails.Store(dir).get("p");
        assertEquals(SwapSource.POSTMIX_CHANGE, read.source());
        assertEquals("aa:1", read.fundingOutpoint());
        assertEquals("bc1qrefund", read.refundAddress());
        assertEquals(Set.of("bc1qrefund"), new SwapDetails.Store(dir).refundAddresses());

        java.nio.file.Files.writeString(new java.io.File(dir, "ashigaru-swaps.json").toPath(),
                "{\"old\":{\"lockSats\":1,\"feeSats\":2,\"piconero\":0,\"amnestySats\":0,\"fullRefund\":false,\"xmrAddress\":\"4x\",\"maker\":\"m\"}}");
        SwapDetails old = new SwapDetails.Store(dir).get("old");
        assertEquals(SwapSource.BADBANK, old.source(), "a record from before Postmix swaps is a Badbank swap");
        assertNull(old.refundAddress());
    }

    @Test
    void theScreensSayPostmixChangeForAPostmixSwap() {
        assertTrue(SwapCopy.refundTerms("0.0039", SwapSource.POSTMIX_CHANGE).contains("to a new Postmix change address"));
        assertTrue(SwapCopy.refundTerms("0.0039").contains("to Badbank"));
        assertEquals("Refunded to Postmix change", SwapCopy.forSource(SwapProgress.Step.REFUNDED.getTitle(), SwapSource.POSTMIX_CHANGE));
        assertEquals("Refunded to Badbank", SwapCopy.forSource(SwapProgress.Step.REFUNDED.getTitle(), SwapSource.BADBANK));
        assertTrue(SwapService.amountProblem(new SwapEngine.Quote("12D3KooWMaker", "/ip4/10.0.0.1/tcp/9939", "5.0.4", 33_000_000, 100_000, 5_000_000,
                "{\"type\":\"FullRefund\"}"), 90_000, 10_000_000, SwapSource.POSTMIX_CHANGE).startsWith("This change coin is too small to swap"));
    }
}
