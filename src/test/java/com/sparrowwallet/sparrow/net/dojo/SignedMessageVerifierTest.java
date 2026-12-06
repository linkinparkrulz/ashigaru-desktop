package com.sparrowwallet.sparrow.net.dojo;

import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.net.dojo.SignedMessageVerifier.ParsedBlock;
import com.sparrowwallet.sparrow.paynym.Bip47Signing;
import com.sparrowwallet.sparrow.paynym.Bip47Signing.Signed;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The parser and checks behind Tools &gt; Verifier, the Dojo directory and the release check. {@code Bip47SigningTest} covers a block this app
 * signed being read back; these cover blocks that were altered or built by someone else.
 */
class SignedMessageVerifierTest {
    private static final String MNEMONIC = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";
    private static final String OTHER_CODE = "PM8TJS2JxQ5ztXUpBBRnpTbcUXbUHy2T1abfrb3KkAAtMEGNbey4oumH7Hc578WgQJhPjBxteQ5GHHToTYHE3A1w6p7tU6KSoFmWBVbFGjKPisZDbP97";

    private static Wallet wallet;
    private static Signed signed;

    @BeforeAll
    static void sign() throws Exception {
        wallet = new Wallet("signer");
        wallet.setPolicyType(PolicyType.SINGLE);
        wallet.setScriptType(ScriptType.P2WPKH);
        wallet.getKeystores().add(Keystore.fromSeed(new DeterministicSeed(MNEMONIC, "", 0, DeterministicSeed.Type.BIP39),
                ScriptType.P2WPKH.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, wallet.getKeystores(), 1));
        signed = Bip47Signing.sign(wallet, "pairing url: http://abcdef.onion/key", true);
    }

    private static String block(String message, String signature) {
        return "-----BEGIN BITCOIN SIGNED MESSAGE-----\n" + message + "\n-----BEGIN BITCOIN SIGNATURE-----\n" + signature + "\n-----END BITCOIN SIGNATURE-----\n";
    }

    @Test
    void aBlockSignedByTheCodeInsideItVerifies() {
        assertTrue(SignedMessageVerifier.verify(signed.block(), null));
        assertTrue(SignedMessageVerifier.verify(signed.block(), "http://abcdef.onion/key"));
        assertTrue(SignedMessageVerifier.verify(signed.block(), null, signed.paymentCode()));
        assertTrue(SignedMessageVerifier.verify(signed.block(), "abcdef.onion", signed.paymentCode()));
    }

    @Test
    void theRequiredTextMustBeInsideTheSignedMessageNotJustSomewhereInTheBlock() {
        assertFalse(SignedMessageVerifier.verify(signed.block(), "http://evil.onion/key"));
        //Text appended after the signature block is not covered by the signature and does not count
        assertFalse(SignedMessageVerifier.verify(signed.block() + "\nhttp://evil.onion/key\n", "http://evil.onion/key"));
        //Nor does the signature itself
        assertFalse(SignedMessageVerifier.verify(signed.block(), signed.signature()));
    }

    @Test
    void anAlteredMessageDoesNotVerify() {
        String altered = signed.block().replace("abcdef.onion", "ghijkl.onion");
        assertNotEquals(signed.block(), altered);
        assertFalse(SignedMessageVerifier.verify(altered, null));
        //A single character
        String one = signed.block().replace("pairing url", "pairing urI");
        assertFalse(SignedMessageVerifier.verify(one, null));
    }

    @Test
    void aSignatureFromAnotherKeyDoesNotVerifyEvenWhenTheMessageNamesTheOriginalCode() throws Exception {
        //The attacker signs the same message with their own key, and keeps the honest operator's code in it
        com.sparrowwallet.drongo.crypto.ECKey attacker = new com.sparrowwallet.drongo.crypto.ECKey();
        String forged = attacker.signMessage(signed.message(), ScriptType.P2PKH);
        assertFalse(SignedMessageVerifier.verify(block(signed.message(), forged), null));
        assertThrows(Exception.class, () -> SignedMessageVerifier.recoverAddress(signed.message(), "not base64 !"));
        assertNotEquals(wallet.getPaymentCode().getNotificationAddress(), SignedMessageVerifier.recoverAddress(signed.message(), forged));
    }

    @Test
    void aSelfConsistentBlockFromAnotherCodeIsRefusedWhenTheAdvertisedCodeIsDifferent() throws Exception {
        //This block is honest about who signed it: it only shows the code advertised for the node is not the one in the block
        assertFalse(SignedMessageVerifier.verify(signed.block(), null, OTHER_CODE));
        //A blank or missing expected code means no binding is asked for
        assertTrue(SignedMessageVerifier.verify(signed.block(), null, ""));
        assertTrue(SignedMessageVerifier.verify(signed.block(), null, "   "));
        //An expected code that is not a payment code is a failure, not a pass
        assertFalse(SignedMessageVerifier.verify(signed.block(), null, "PM8Tnotacode"));
        assertFalse(SignedMessageVerifier.verify(signed.block(), null, "hello"));
    }

    @Test
    void aMessageWithoutAPaymentCodeCannotBeVerified() throws Exception {
        com.sparrowwallet.drongo.crypto.ECKey key = new com.sparrowwallet.drongo.crypto.ECKey();
        String message = "no code in here, but signed";
        assertFalse(SignedMessageVerifier.verify(block(message, key.signMessage(message, ScriptType.P2PKH)), null));
    }

    @Test
    void nothingThatIsNotABlockVerifiesAndNothingThrows() {
        for(String junk : new String[] {null, "", "  \n", "hello", "-----BEGIN BITCOIN SIGNED MESSAGE-----", "-----BEGIN BITCOIN SIGNATURE-----\nabc\n-----END BITCOIN SIGNATURE-----",
                "-----BEGIN BITCOIN SIGNATURE-----\nabc\n-----END BITCOIN SIGNATURE-----\n-----BEGIN BITCOIN SIGNED MESSAGE-----\nmsg\n"}) {
            assertFalse(SignedMessageVerifier.verify(junk, null), String.valueOf(junk));
        }
    }

    @Test
    void parseReadsTheMessageAndSignatureAndIgnoresVersionAndAddressLines() {
        ParsedBlock parsed = SignedMessageVerifier.parse("-----begin bitcoin signed message-----\r\n\r\nline one\r\n\r\nline three\r\n\r\n-----BEGIN BITCOIN SIGNATURE-----\r\n"
                + "Version: Bitcoin-qt (1.0)\r\nAddress: 1ABC\r\n\r\nSIGNATUREBASE64==\r\n-----END BITCOIN SIGNATURE-----\r\n");
        assertEquals("line one\r\n\r\nline three", parsed.message(), "only the outer line breaks are dropped");
        assertEquals("SIGNATUREBASE64==", parsed.signature());
    }

    @Test
    void parseRefusesBlocksThatAreMissingAPart() {
        String begin = "-----BEGIN BITCOIN SIGNED MESSAGE-----\n";
        String sigBegin = "-----BEGIN BITCOIN SIGNATURE-----\n";
        String sigEnd = "-----END BITCOIN SIGNATURE-----";
        assertThrows(IllegalArgumentException.class, () -> SignedMessageVerifier.parse(null));
        assertThrows(IllegalArgumentException.class, () -> SignedMessageVerifier.parse(" "));
        assertThrows(IllegalArgumentException.class, () -> SignedMessageVerifier.parse("message only"));
        assertThrows(IllegalArgumentException.class, () -> SignedMessageVerifier.parse(begin + "m\n" + sigBegin + "sig\n"), "no end marker");
        assertThrows(IllegalArgumentException.class, () -> SignedMessageVerifier.parse(sigBegin + "sig\n" + sigEnd + "\n" + begin + "m\n"), "signature before message");
        assertThrows(IllegalArgumentException.class, () -> SignedMessageVerifier.parse(begin + "\n\n" + sigBegin + "sig\n" + sigEnd), "empty message");
        assertThrows(IllegalArgumentException.class, () -> SignedMessageVerifier.parse(begin + "m\n" + sigBegin + "Version: x\n" + sigEnd), "empty signature");
    }

    @Test
    void theLastSignatureLineIsTheSignature() {
        ParsedBlock parsed = SignedMessageVerifier.parse(block("m", "first\nsecond"));
        assertEquals("second", parsed.signature());
    }

    @Test
    void thePaymentCodeIsFoundAnywhereInTheMessageAndInvalidLookalikesAreSkipped() throws Exception {
        String code = wallet.getPaymentCode().toString();
        assertEquals(code, SignedMessageVerifier.extractPaymentCode("BIP47: " + code).toString());
        assertEquals(code, SignedMessageVerifier.extractPaymentCode("BIP47:\n" + code + "\nmore").toString());
        assertEquals(code, SignedMessageVerifier.extractPaymentCode("PM8Tbogus then " + code).toString(), "a token that is not a code is skipped");
        assertNull(SignedMessageVerifier.extractPaymentCode("PM8Tbogus only"));
        assertNull(SignedMessageVerifier.extractPaymentCode("nothing"));
        assertNull(SignedMessageVerifier.extractPaymentCode(null));
        //The first valid one is used when there are two
        assertEquals(new PaymentCode(OTHER_CODE).toString(), SignedMessageVerifier.extractPaymentCode(OTHER_CODE + " " + code).toString());
    }
}
