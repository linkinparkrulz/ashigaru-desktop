package com.sparrowwallet.sparrow.net.update;

import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.net.update.ReleaseVerifier.Attestation;
import com.sparrowwallet.sparrow.net.update.ReleaseVerifier.Result;
import com.sparrowwallet.sparrow.net.update.ReleaseVerifier.Step;
import com.sparrowwallet.sparrow.paynym.Bip47Signing;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The whole release chain, run to success. The pinned release key's private half is not in the repository, so these sign with a
 * throwaway BIP47 identity and hand its payment code to the package-private overload of {@code verify}; the public overload always passes
 * the pinned code. Each later link (commitment, version, artifact) is then shown to refuse on its own, with a signature that is valid.
 */
class ReleaseVerifierChainTest {
    private static final String SIGNER_MNEMONIC = "legal winner thank year wave sausage worth useful legal winner thank yellow";
    private static final String OTHER_MNEMONIC = "letter advice cage absurd amount doctor acoustic avoid letter advice cage above";
    private static final String ASSET = "Ashigaru-1.5.2.AppImage";

    @TempDir
    Path dir;

    private Wallet signer;
    private String signingCode;
    private byte[] artifactBytes;
    private File artifact;
    private byte[] sumsBytes;

    @BeforeEach
    void setUp() throws Exception {
        signer = wallet(SIGNER_MNEMONIC);
        signingCode = signer.getPaymentCode().toString();
        artifactBytes = "the new release".getBytes(StandardCharsets.UTF_8);
        artifact = Files.write(dir.resolve(ASSET), artifactBytes).toFile();
        sumsBytes = (ReleaseVerifier.sha256(artifactBytes) + "  " + ASSET + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static Wallet wallet(String mnemonic) throws Exception {
        Wallet wallet = new Wallet("release-signer");
        wallet.setPolicyType(PolicyType.SINGLE);
        wallet.setScriptType(ScriptType.P2WPKH);
        wallet.getKeystores().add(Keystore.fromSeed(new DeterministicSeed(mnemonic, "", 0, DeterministicSeed.Type.BIP39),
                ScriptType.P2WPKH.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, wallet.getKeystores(), 1));
        return wallet;
    }

    private String message(String version, String tag, byte[] sums) {
        return "Ashigaru Terminal release\nVersion: " + version + "\nTag: " + tag + "\nCommit: 0123abc\nSHA256(SHA256SUMS): " + ReleaseVerifier.sha256(sums) + "\n";
    }

    private String sign(Wallet wallet, String message) {
        return Bip47Signing.notificationKey(wallet).signMessage(message, ScriptType.P2PKH);
    }

    private static String signatureFile(String signature) {
        return "Signature:\n" + signature + "\n";
    }

    private static String armoured(String message, String signature) {
        return "-----BEGIN BITCOIN SIGNED MESSAGE-----\n" + message + "-----BEGIN BITCOIN SIGNATURE-----\n" + signature + "\n-----END BITCOIN SIGNATURE-----\n";
    }

    private Result verify(String message, String signatureText, byte[] sums, File file, String name, String tag, String running) {
        return ReleaseVerifier.verify(message, signatureText, sums, file, name, tag, running, signingCode);
    }

    @Test
    void aGenuineNewerReleaseVerifiesThroughAllFourLinks() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        Result result = verify(message, signatureFile(sign(signer, message)), sumsBytes, artifact, ASSET, "v1.5.2", "1.5.1");

        assertTrue(result.verified(), result.detail());
        assertNull(result.failedAt());
        assertNull(result.detail());
        assertEquals(new Attestation("1.5.2", "v1.5.2", "0123abc", ReleaseVerifier.sha256(sumsBytes)), result.attestation());
    }

    @Test
    void theArmouredFormCarriesItsOwnMessageAndVerifiesToo() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        //No separately downloaded MESSAGE.txt at all: the block's own text is the one verified and acted on. Signed-message tools sign the
        //text without the line break that precedes the signature marker, and the parser reads it back the same way.
        Result result = verify(null, armoured(message, sign(signer, message.stripTrailing())), sumsBytes, artifact, ASSET, "v1.5.2", "1.5.1");
        assertTrue(result.verified(), result.detail());
        assertEquals("1.5.2", result.attestation().version());
    }

    @Test
    void aSigningToolThatDroppedTheTrailingNewlineStillVerifiesTheSameContent() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        assertTrue(message.endsWith("\n"));
        Result result = verify(message, signatureFile(sign(signer, message.stripTrailing())), sumsBytes, artifact, ASSET, "v1.5.2", "1.5.1");
        assertTrue(result.verified(), result.detail());
    }

    @Test
    void theTagAndVersionMatchIgnoringALeadingVAndCase() {
        String message = message("v1.5.2", "V1.5.2", sumsBytes);
        Result result = verify(message, signatureFile(sign(signer, message)), sumsBytes, artifact, ASSET, "v1.5.2", "v1.5.1");
        assertTrue(result.verified(), result.detail());
    }

    @Test
    void theSignatureIsCheckedAgainstTheCodeThatWasPassedNotAnyOtherKey() throws Exception {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        String signature = sign(signer, message);
        String otherCode = wallet(OTHER_MNEMONIC).getPaymentCode().toString();

        Result result = ReleaseVerifier.verify(message, signatureFile(signature), sumsBytes, artifact, ASSET, "v1.5.2", "1.5.1", otherCode);
        assertFalse(result.verified());
        assertEquals(Step.SIGNATURE, result.failedAt());
        assertTrue(result.detail().contains("does not match the release signing key"), result.detail());

        //And the public overload, which pins the real release key, refuses the same valid signature from the throwaway key
        Result pinned = ReleaseVerifier.verify(message, signatureFile(signature), sumsBytes, artifact, ASSET, "v1.5.2", "1.5.1");
        assertFalse(pinned.verified());
        assertEquals(Step.SIGNATURE, pinned.failedAt());
    }

    @Test
    void aMessageEditedAfterSigningIsRefusedAtTheSignature() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        String signature = sign(signer, message);
        String edited = message.replace("Version: 1.5.2", "Version: 9.9.9");
        Result result = verify(edited, signatureFile(signature), sumsBytes, artifact, ASSET, "v1.5.2", "1.5.1");
        assertEquals(Step.SIGNATURE, result.failedAt());
    }

    @Test
    void aSignedTextThatIsNotAnAttestationIsRefusedAtTheSignature() {
        String text = "hello, this is not a release\n";
        Result result = verify(text, signatureFile(sign(signer, text)), sumsBytes, artifact, ASSET, "v1.5.2", "1.5.1");
        assertEquals(Step.SIGNATURE, result.failedAt());
        assertEquals("The signed message is not a release attestation", result.detail());
    }

    @Test
    void aSumsFileThatIsNotTheOneSignedForIsRefusedAtTheCommitment() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        //A different SHA256SUMS (here one more entry) hashes differently from what the signed message commits to
        byte[] tampered = (new String(sumsBytes, StandardCharsets.UTF_8) + "f".repeat(64) + "  evil.bin\n").getBytes(StandardCharsets.UTF_8);
        Result result = verify(message, signatureFile(sign(signer, message)), tampered, artifact, ASSET, "v1.5.2", "1.5.1");
        assertFalse(result.verified());
        assertEquals(Step.COMMITMENT, result.failedAt());
        assertTrue(result.detail().contains(ReleaseVerifier.sha256(tampered)), result.detail());
    }

    @Test
    void aGenuineReleaseForAnotherTagIsRefusedAtTheVersion() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        Result result = verify(message, signatureFile(sign(signer, message)), sumsBytes, artifact, ASSET, "v1.5.3", "1.5.1");
        assertEquals(Step.VERSION, result.failedAt());
        assertTrue(result.detail().contains("not the offered v1.5.3"), result.detail());
    }

    @Test
    void aGenuineButNotNewerReleaseIsRefusedAsADowngrade() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        String signature = signatureFile(sign(signer, message));
        //Equal to the running version
        Result same = verify(message, signature, sumsBytes, artifact, ASSET, "v1.5.2", "1.5.2");
        assertEquals(Step.VERSION, same.failedAt());
        assertTrue(same.detail().contains("is not newer"), same.detail());
        //Older than the running version: validly signed, and still refused
        Result older = verify(message, signature, sumsBytes, artifact, ASSET, "v1.5.2", "1.6.0");
        assertEquals(Step.VERSION, older.failedAt());
        assertTrue(older.detail().contains("is not newer"), older.detail());
    }

    @Test
    void aVersionThatCannotBeComparedIsRefusedAtTheVersion() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        Result result = verify(message, signatureFile(sign(signer, message)), sumsBytes, artifact, ASSET, "v1.5.2", "not-a-version");
        assertFalse(result.verified());
        assertEquals(Step.VERSION, result.failedAt());
        assertTrue(result.detail().contains("Could not compare versions"), result.detail());
    }

    @Test
    void aDownloadThatIsNotListedInTheSumsIsRefusedAtTheArtifact() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        Result result = verify(message, signatureFile(sign(signer, message)), sumsBytes, artifact, "Ashigaru-1.5.2.dmg", "v1.5.2", "1.5.1");
        assertEquals(Step.ARTIFACT, result.failedAt());
        assertEquals("Ashigaru-1.5.2.dmg is not listed in SHA256SUMS", result.detail());
    }

    @Test
    void aDownloadThatDoesNotMatchItsPublishedChecksumIsRefusedAtTheArtifact() throws Exception {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        File swapped = Files.write(dir.resolve("swapped.bin"), "something else entirely".getBytes(StandardCharsets.UTF_8)).toFile();
        Result result = verify(message, signatureFile(sign(signer, message)), sumsBytes, swapped, ASSET, "v1.5.2", "1.5.1");
        assertFalse(result.verified());
        assertEquals(Step.ARTIFACT, result.failedAt());
        assertTrue(result.detail().contains(ReleaseVerifier.sha256(swapped)), result.detail());
        assertTrue(result.detail().contains(ReleaseVerifier.sha256(artifactBytes)), result.detail());
    }

    @Test
    void aDownloadThatCannotBeReadIsRefusedAtTheArtifact() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        Result result = verify(message, signatureFile(sign(signer, message)), sumsBytes, dir.resolve("gone.bin").toFile(), ASSET, "v1.5.2", "1.5.1");
        assertEquals(Step.ARTIFACT, result.failedAt());
        assertTrue(result.detail().startsWith("Could not read the download"), result.detail());
    }

    @Test
    void aSignatureFromTheSignerOnAnotherMessageDoesNotCarryOver() {
        String signed = message("1.5.2", "v1.5.2", sumsBytes);
        String signature = sign(signer, signed);
        //The same valid signature next to a different, equally well-formed attestation
        byte[] otherSums = (ReleaseVerifier.sha256("other".getBytes(StandardCharsets.UTF_8)) + "  " + ASSET + "\n").getBytes(StandardCharsets.UTF_8);
        String other = message("1.5.2", "v1.5.2", otherSums);
        Result result = verify(other, signatureFile(signature), otherSums, artifact, ASSET, "v1.5.2", "1.5.1");
        assertEquals(Step.SIGNATURE, result.failedAt());
    }

    @Test
    void anUnrelatedKeyCannotForgeThroughTheSameOverload() {
        String message = message("1.5.2", "v1.5.2", sumsBytes);
        String forged = new ECKey().signMessage(message, ScriptType.P2PKH);
        Result result = verify(message, signatureFile(forged), sumsBytes, artifact, ASSET, "v1.5.2", "1.5.1");
        assertEquals(Step.SIGNATURE, result.failedAt());
    }
}
