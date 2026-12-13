package com.sparrowwallet.sparrow.paynym;

import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.crypto.ChildNumber;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;
import com.sparrowwallet.sparrow.net.dojo.SignedMessageVerifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Signs a message as a BIP47 payment code: with the private key of its notification address, which is the key the
 * Verifier (and {@link SignedMessageVerifier}) recovers and compares. Free of any screen, so that it can be
 * tested; Tools &rarr; Sign only shows what this returns.
 *
 * <p>The notification key is derived from the BIP47 key a wallet already holds in memory once it is open (that is
 * how Auth47 logins are signed), so signing asks for no password and writes nothing to disk.
 */
public final class Bip47Signing {
    private static final String BEGIN_MESSAGE = "-----BEGIN BITCOIN SIGNED MESSAGE-----";
    private static final String BEGIN_SIGNATURE = "-----BEGIN BITCOIN SIGNATURE-----";
    private static final String END_SIGNATURE = "-----END BITCOIN SIGNATURE-----";

    /**
     * The first line of a message signed here that has no space or line break in it. The notification key also signs the PayNym directory's
     * login token and Auth47 challenges, both single strings with no space or line break, so such a message must never be exactly one of
     * them: with this line it cannot be. Any other message is signed as written, as Ashigaru Mobile signs it (see {@link #addsPrefix}).
     */
    public static final String MESSAGE_PREFIX = "Ashigaru BIP47 signed message:\n";

    private static final java.util.regex.Pattern WHITESPACE = java.util.regex.Pattern.compile("\\s");

    /** The first line every Dojo directory listing must start with (DojoBayDirectory): Tools -> Sign never signs text that starts with it */
    public static final String DOJO_LISTING_TAG = "Dojo node listing v1";

    /** What an Auth47 login challenge starts with */
    static final String AUTH47_SCHEME = "auth47://";

    private Bip47Signing() {}

    /**
     * @param message     exactly what was signed, after the clean-up of {@link #prepare}
     * @param signature   the Base64 signature
     * @param address     the notification address that made it, which a verifier recovers from the signature
     * @param paymentCode the payment code the signature proves control of
     * @param block       the armoured block to send: message and signature together, as the Verifier reads it
     */
    public record Signed(String message, String signature, String address, String paymentCode, String block) {}

    /** True for a wallet that can sign as a payment code: a master wallet that holds its BIP47 key (a seed wallet, open) */
    public static boolean canSign(Wallet wallet) {
        return wallet != null && wallet.isMasterWallet() && wallet.hasPaymentCode();
    }

    /**
     * The private key of the wallet's notification address. Not to be cleared: it shares its key material with the BIP47
     * key the open wallet holds, and wiping it would break PayNym and Auth47 until the wallet is opened again.
     */
    public static ECKey notificationKey(Wallet wallet) {
        Wallet notificationWallet = wallet.getNotificationWallet();
        if(notificationWallet == null) {
            throw new IllegalArgumentException("This wallet has no payment code to sign with.");
        }
        WalletNode notificationNode = notificationWallet.getNode(KeyPurpose.NOTIFICATION);
        ExtendedKey extendedPrivateKey = notificationWallet.getKeystores().get(0).getBip47ExtendedPrivateKey();
        List<ChildNumber> derivation = new ArrayList<>();
        derivation.add(extendedPrivateKey.getKeyChildNumber());
        derivation.addAll(notificationNode.getDerivation());
        return extendedPrivateKey.getKey(derivation);
    }

    /** Signs a challenge as the wallet's payment code, for a login (Auth47) rather than a message block. Only an auth47:// challenge is signed. */
    public static String signChallenge(Wallet wallet, String challenge) {
        if(challenge == null || !challenge.toLowerCase(Locale.ROOT).startsWith(AUTH47_SCHEME)) {
            throw new IllegalArgumentException("Only an auth47:// challenge is signed as a login");
        }
        return notificationKey(wallet).signMessage(challenge, ScriptType.P2PKH);
    }

    /*
     * The notification key signs four kinds of text: Tools -> Sign messages, Auth47 challenges (auth47://...), the PayNym directory's login
     * token, and, by Dojo operators with their own keys, Dojo directory listings (a message naming a pairing url and a payment code). None may
     * pass as another: a token is only signed if it is a plain opaque string, which a Sign message cannot be (it has a space or line break, or
     * starts with MESSAGE_PREFIX); Sign refuses login challenges, tagged listings and Dojo pairings; and a Dojo listing is refused if it is a
     * login challenge or starts with MESSAGE_PREFIX.
     */

    /** What a PayNym directory login token may be: an opaque string (letters, digits and . _ ~ + / = -), never a message, a link or a challenge */
    private static final java.util.regex.Pattern PAYNYM_TOKEN = java.util.regex.Pattern.compile("[A-Za-z0-9._~+/=-]{1,1024}");

    /** Refuses a PayNym directory token that is not a plain opaque string: a hostile directory could otherwise have a login, a message or a listing signed */
    public static void checkPayNymToken(String token) {
        if(token == null || !PAYNYM_TOKEN.matcher(token).matches()) {
            throw new IllegalArgumentException("The PayNym directory sent a login token that is not a plain token, so it was not signed");
        }
    }

    /** True when a signed message is a Tools -> Sign message or an Auth47 challenge, and so must not be taken as anything else (a Dojo listing) */
    public static boolean isSignMessageOrLogin(String message) {
        if(message == null) {
            return false;
        }
        String start = message.stripLeading();
        return start.startsWith(MESSAGE_PREFIX.strip()) || start.toLowerCase(Locale.ROOT).startsWith(AUTH47_SCHEME.substring(0, AUTH47_SCHEME.length() - 2));
    }

    /**
     * Whether {@link #MESSAGE_PREFIX} goes in front of a message, which has been through {@link #prepare}. Only text with no space or line
     * break could be a PayNym login token or an Auth47 challenge, so only that text gets the line. Text with one is signed exactly as written,
     * byte for byte what Ashigaru Mobile signs for the same text, so a signature from either app verifies the same way. Every message that
     * names its payment code has a line break, so with "Add my payment code" on (the default) no message gets the line.
     */
    public static boolean addsPrefix(String message) {
        return message != null && !message.isBlank() && !message.startsWith(MESSAGE_PREFIX) && !WHITESPACE.matcher(message).find();
    }

    /**
     * Cleans a message the way the Verifier reads one back: line breaks become {@code \n}, and blank lines before and
     * after it go, because a signed block cannot carry them. Whatever is signed is exactly what comes out of here.
     *
     * @param addCode when true, a line naming the payment code is added unless the message already names one, so that
     *                whoever verifies it is told the message says whose code it is
     */
    public static String prepare(String text, String paymentCode, boolean addCode) {
        String message = text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n').replaceFirst("^\\n+", "").replaceFirst("\\n+$", "");
        if(addCode && !message.isBlank() && SignedMessageVerifier.extractPaymentCode(message) == null) {
            message = message + "\n\nBIP47: " + paymentCode;
        }
        return message;
    }

    /**
     * Signs and builds the block. Checks the result the way a verifier would before returning it, so a signature that
     * would not verify is never handed out.
     *
     * @throws IllegalArgumentException with words for the person, when the message cannot be signed
     */
    public static Signed sign(Wallet wallet, String text, boolean addCode) {
        if(!canSign(wallet)) {
            throw new IllegalArgumentException("This wallet cannot sign as a payment code. It needs to be a wallet with a seed that is open.");
        }
        PaymentCode paymentCode = wallet.getPaymentCode();
        String message = prepare(text, paymentCode.toString(), addCode);
        if(message.isBlank()) {
            throw new IllegalArgumentException("Enter the message to sign.");
        }
        String upper = message.toUpperCase(Locale.ROOT);
        if(upper.contains(BEGIN_MESSAGE) || upper.contains(BEGIN_SIGNATURE) || upper.contains(END_SIGNATURE)) {
            throw new IllegalArgumentException("The message contains a signed-message marker (-----BEGIN or -----END text). "
                    + "That would break the signed block, so take it out.");
        }

        //A Dojo directory listing is its own kind of signed text, made by the operator's listing tool, never here
        if(message.stripLeading().startsWith(DOJO_LISTING_TAG)) {
            throw new IllegalArgumentException("The message starts with \"" + DOJO_LISTING_TAG + "\", which marks a Dojo directory listing. "
                    + "Listings are signed with the Dojo's own listing tool, so this is not signed here.");
        }

        //Dojo Bay still reads a listing without its tag line until DojoBayDirectory.UNTAGGED_LISTINGS_UNTIL: a pairing signed here could pass as one
        if(com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.isPairingPayload(message)) {
            throw new IllegalArgumentException("The message is a Dojo pairing, which Dojo Bay would read as a Dojo listing. "
                    + "Listings are signed with the Dojo's own listing tool, so this is not signed here.");
        }

        //An Auth47 login is a signature of its challenge, "auth47://\u2026" and nothing else, made with this very key. Someone who asks you to "sign a message"
        //that is such a challenge would be asking you to log in as yourself on their behalf, so these are not signed here.
        if(message.toLowerCase(Locale.ROOT).contains(AUTH47_SCHEME)) {
            throw new IllegalArgumentException("The message contains an auth47:// login challenge. Signing it here would log you in to that service with this payment code, "
                    + "so it is not signed. If you mean to log in, use the login option of the service's own app or QR code.");
        }

        //Never the bare text when it is a single word, which could be a login token: see MESSAGE_PREFIX. A message that already starts with
        //the line (signed again) is not given a second one.
        if(addsPrefix(message)) {
            message = MESSAGE_PREFIX + message;
        }

        String signature = notificationKey(wallet).signMessage(message, ScriptType.P2PKH);
        Address address = paymentCode.getNotificationAddress();
        String block = armor(message, signature, address.toString());

        //What a verifier will do: read the block back, recover the signer and compare with the code's address
        try {
            SignedMessageVerifier.ParsedBlock parsed = SignedMessageVerifier.parse(block);
            if(!parsed.message().equals(message) || !parsed.signature().equals(signature)
                    || !address.equals(SignedMessageVerifier.recoverAddress(parsed.message(), parsed.signature()))) {
                throw new IllegalStateException("mismatch");
            }
        } catch(Exception e) {
            throw new IllegalStateException("The signature could not be checked against the payment code, so it was not used. Nothing was sent anywhere.", e);
        }
        return new Signed(message, signature, address.toString(), paymentCode.toString(), block);
    }

    /** The block layout every Bitcoin signed-message tool writes, and the Verifier reads */
    static String armor(String message, String signature, String address) {
        return BEGIN_MESSAGE + "\n" + message + "\n"
                + BEGIN_SIGNATURE + "\nVersion: Bitcoin-qt (1.0)\nAddress: " + address + "\n\n" + signature + "\n"
                + END_SIGNATURE + "\n";
    }
}
