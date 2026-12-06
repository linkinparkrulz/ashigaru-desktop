package com.samourai.whirlpool.client.utils;

import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.engines.RSAEngine;
import org.bouncycastle.crypto.generators.RSAKeyPairGenerator;
import org.bouncycastle.crypto.params.RSABlindingParameters;
import org.bouncycastle.crypto.params.RSAKeyGenerationParameters;
import org.bouncycastle.crypto.params.RSAKeyParameters;
import org.bouncycastle.crypto.signers.PSSSigner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The blind signature a mix uses to register an output without the coordinator learning which input it belongs to: blind, sign as the
 * coordinator does (raw RSA with its private key), unblind, and the result verifies as an ordinary PSS signature over the output.
 */
class ClientCryptoServiceTest {
    private static RSAKeyParameters coordinatorPublic;
    private static RSAKeyParameters coordinatorPrivate;
    private static RSAKeyParameters otherPrivate;

    @BeforeAll
    static void keys() {
        AsymmetricCipherKeyPair pair = generate();
        coordinatorPublic = (RSAKeyParameters)pair.getPublic();
        coordinatorPrivate = (RSAKeyParameters)pair.getPrivate();
        //The blinded value is reduced only modulo the coordinator's N, so a different 2048-bit
        //key with a smaller modulus makes RSAEngine throw DataLengthException instead of producing
        //a signature that can be unblinded and shown not to verify (this failed about one run in eight).
        do {
            otherPrivate = (RSAKeyParameters)generate().getPrivate();
        } while(otherPrivate.getModulus().compareTo(coordinatorPublic.getModulus()) < 0);
    }

    private static AsymmetricCipherKeyPair generate() {
        RSAKeyPairGenerator generator = new RSAKeyPairGenerator();
        generator.init(new RSAKeyGenerationParameters(BigInteger.valueOf(65537), new SecureRandom(), 2048, 80));
        return generator.generateKeyPair();
    }

    private static byte[] coordinatorSigns(RSAKeyParameters privateKey, byte[] blinded) {
        RSAEngine engine = new RSAEngine();
        engine.init(true, privateKey);
        return engine.processBlock(blinded, 0, blinded.length);
    }

    private static boolean verifies(String output, byte[] signature) {
        PSSSigner verifier = new PSSSigner(new RSAEngine(), new SHA256Digest(), 32);
        verifier.init(false, coordinatorPublic);
        byte[] bytes = output.getBytes(StandardCharsets.UTF_8);
        verifier.update(bytes, 0, bytes.length);
        return verifier.verifySignature(signature);
    }

    @Test
    void aBlindedOutputSignedByTheCoordinatorUnblindsToAValidSignature() throws Exception {
        ClientCryptoService crypto = new ClientCryptoService();
        String output = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu";
        RSABlindingParameters blinding = crypto.computeBlindingParams(coordinatorPublic);
        byte[] blinded = crypto.blind(output, blinding);
        byte[] signedBlinded = coordinatorSigns(coordinatorPrivate, blinded);
        byte[] signature = crypto.unblind(signedBlinded, blinding);

        assertTrue(verifies(output, signature));
        assertFalse(java.util.Arrays.equals(blinded, signature));
        assertFalse(verifies("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyv", signature), "the signature is for this output only");
    }

    @Test
    void theStringAndByteFormsBlindTheSameBytes() throws Exception {
        ClientCryptoService crypto = new ClientCryptoService();
        String output = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx";
        RSABlindingParameters blinding = crypto.computeBlindingParams(coordinatorPublic);
        byte[] signature = crypto.unblind(coordinatorSigns(coordinatorPrivate, crypto.blind(output.getBytes(StandardCharsets.US_ASCII), blinding)), blinding);
        assertTrue(verifies(output, signature));
    }

    @Test
    void eachBlindingIsFreshSoTheCoordinatorCannotLinkTwoRegistrations() throws Exception {
        ClientCryptoService crypto = new ClientCryptoService();
        String output = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu";
        RSABlindingParameters first = crypto.computeBlindingParams(coordinatorPublic);
        RSABlindingParameters second = crypto.computeBlindingParams(coordinatorPublic);
        assertNotEquals(first.getBlindingFactor(), second.getBlindingFactor());
        assertFalse(java.util.Arrays.equals(crypto.blind(output, first), crypto.blind(output, second)));
        assertSame(coordinatorPublic, first.getPublicKey());
    }

    @Test
    void unblindingWithTheWrongFactorOrASignatureFromAnotherKeyDoesNotVerify() throws Exception {
        ClientCryptoService crypto = new ClientCryptoService();
        String output = "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu";
        RSABlindingParameters blinding = crypto.computeBlindingParams(coordinatorPublic);
        byte[] blinded = crypto.blind(output, blinding);

        byte[] wrongFactor = crypto.unblind(coordinatorSigns(coordinatorPrivate, blinded), crypto.computeBlindingParams(coordinatorPublic));
        assertFalse(verifies(output, wrongFactor));

        //The blinded integer is < the coordinator's N; a same-size key can still have a slightly
        //smaller N, which RSAEngine rejects (DataLengthException) before we can unblind. Pick a
        //key that can apply RSA, and treat a leftover size mismatch as "does not verify".
        RSAKeyParameters other = otherPrivate;
        BigInteger blindedInt = new BigInteger(1, blinded);
        int attempts = 0;
        while(other.getModulus().compareTo(blindedInt) <= 0 && attempts++ < 16) {
            other = (RSAKeyParameters)generate().getPrivate();
        }
        try {
            byte[] otherKey = crypto.unblind(coordinatorSigns(other, blinded), blinding);
            assertFalse(verifies(output, otherKey));
        } catch(org.bouncycastle.crypto.DataLengthException e) {
            //Signing with a different modulus can still refuse the input; that is also not a valid signature
        }
    }
}
