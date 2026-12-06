package com.sparrowwallet.sparrow.net.update;

import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.sparrow.net.update.ReleaseVerifier.Attestation;
import com.sparrowwallet.sparrow.net.update.ReleaseVerifier.Result;
import com.sparrowwallet.sparrow.net.update.ReleaseVerifier.Step;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The release check: signature, commitment, version, artifact. The signing key is pinned in {@link ReleaseTrust}, and its private key is
 * not in the repository, so these cover every piece that does not need that key, and show that a validly signed message from any other
 * key is refused at the first link. The whole chain, success included, is run with a throwaway signer in {@link ReleaseVerifierChainTest}.
 */
class ReleaseVerifierTest {
    private static final String SUMS_HASH = "a".repeat(64);
    private static final String MESSAGE = "Ashigaru Terminal release\nVersion: 1.5.2\nTag: v1.5.2\nCommit: 0123abc\nSHA256(SHA256SUMS): " + SUMS_HASH + "\n";

    @Test
    void sha256IsTheStandardDigestOfBytesAndOfAFile(@TempDir Path dir) throws Exception {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", ReleaseVerifier.sha256(new byte[0]));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", ReleaseVerifier.sha256("abc".getBytes(StandardCharsets.UTF_8)));
        //A file bigger than the 64 KiB read buffer hashes the same as the same bytes in memory
        byte[] big = new byte[200_000];
        new java.util.Random(7).nextBytes(big);
        Path file = dir.resolve("big.bin");
        Files.write(file, big);
        assertEquals(ReleaseVerifier.sha256(big), ReleaseVerifier.sha256(file.toFile()));
        Path empty = Files.createFile(dir.resolve("empty.bin"));
        assertEquals(ReleaseVerifier.sha256(new byte[0]), ReleaseVerifier.sha256(empty.toFile()));
        assertThrows(java.io.IOException.class, () -> ReleaseVerifier.sha256(dir.resolve("missing").toFile()));
    }

    @Test
    void aLeadingVIsStrippedFromVersionsAndTags() {
        assertEquals("1.5.2", ReleaseVerifier.stripLeadingV("v1.5.2"));
        assertEquals("1.5.2", ReleaseVerifier.stripLeadingV("V1.5.2"));
        assertEquals("1.5.2", ReleaseVerifier.stripLeadingV("  v1.5.2 "));
        assertEquals("1.5.2", ReleaseVerifier.stripLeadingV("1.5.2"));
        assertEquals("", ReleaseVerifier.stripLeadingV(null));
        assertEquals("", ReleaseVerifier.stripLeadingV("v"));
    }

    @Test
    void anAttestationIsReadOutOfTheSignedMessage() {
        Attestation attestation = ReleaseVerifier.parseMessage(MESSAGE);
        assertEquals(new Attestation("1.5.2", "v1.5.2", "0123abc", SUMS_HASH), attestation);
        //The commit is optional, and indentation and CRLF line ends are tolerated
        Attestation noCommit = ReleaseVerifier.parseMessage("  Version: 1.5.2  \r\n  Tag: v1.5.2\r\n  SHA256(SHA256SUMS): " + SUMS_HASH.toUpperCase() + "  \r\n");
        assertNotNull(noCommit);
        assertNull(noCommit.commit());
        assertEquals(SUMS_HASH.toUpperCase(), noCommit.sumsHash());
    }

    @Test
    void aMessageThatIsNotAnAttestationIsNotParsed() {
        assertNull(ReleaseVerifier.parseMessage(null));
        assertNull(ReleaseVerifier.parseMessage(""));
        assertNull(ReleaseVerifier.parseMessage("hello"));
        //Each of the three required lines
        assertNull(ReleaseVerifier.parseMessage("Tag: v1.5.2\nSHA256(SHA256SUMS): " + SUMS_HASH));
        assertNull(ReleaseVerifier.parseMessage("Version: 1.5.2\nSHA256(SHA256SUMS): " + SUMS_HASH));
        assertNull(ReleaseVerifier.parseMessage("Version: 1.5.2\nTag: v1.5.2"));
        //A hash of the wrong length, and a field that is only part of another line, do not count
        assertNull(ReleaseVerifier.parseMessage("Version: 1.5.2\nTag: v1.5.2\nSHA256(SHA256SUMS): " + "a".repeat(63)));
        assertNull(ReleaseVerifier.parseMessage("Version: 1.5.2\nTag: v1.5.2\nSHA256(SHA256SUMS): " + "a".repeat(65)));
        assertNull(ReleaseVerifier.parseMessage("see Version: 1.5.2 and Tag: v1.5.2 and SHA256(SHA256SUMS): " + SUMS_HASH));
        assertNull(ReleaseVerifier.parseMessage("Version: 1.5.2\nTag: v1.5.2\nSHA256(SHA256SUMS): " + "g".repeat(64)));
    }

    @Test
    void theFirstOfTwoVersionLinesIsTheOneUsed() {
        //The text is signed as a whole, but only one reading may be acted on: the first
        Attestation attestation = ReleaseVerifier.parseMessage("Version: 1.5.2\nVersion: 9.9.9\nTag: v1.5.2\nSHA256(SHA256SUMS): " + SUMS_HASH);
        assertEquals("1.5.2", attestation.version());
    }

    @Test
    void aSumsEntryIsFoundByItsExactName() {
        String h1 = "1".repeat(64);
        String h2 = "2".repeat(64);
        String h3 = "3".repeat(64);
        String sums = h1 + "  Ashigaru-1.5.2.AppImage\n"
                + h2 + " *Ashigaru-1.5.2.dmg\r\n"
                + "\n"
                + "   " + h3.toUpperCase() + "  Ashigaru-1.5.2.zip   \n";
        assertEquals(h1, ReleaseVerifier.findSumsEntry(sums, "Ashigaru-1.5.2.AppImage"));
        assertEquals(h2, ReleaseVerifier.findSumsEntry(sums, "Ashigaru-1.5.2.dmg"), "binary mode marker is dropped");
        assertEquals(h3.toUpperCase(), ReleaseVerifier.findSumsEntry(sums, "Ashigaru-1.5.2.zip"));
        assertNull(ReleaseVerifier.findSumsEntry(sums, "Ashigaru-1.5.2"), "a prefix of a name is not the name");
        assertNull(ReleaseVerifier.findSumsEntry(sums, "ashigaru-1.5.2.dmg"), "names are case-sensitive");
        assertNull(ReleaseVerifier.findSumsEntry(sums, "other.bin"));
        assertNull(ReleaseVerifier.findSumsEntry(null, "x"));
        assertNull(ReleaseVerifier.findSumsEntry(sums, null));
    }

    @Test
    void aSumsLineWithoutAProperHashIsNeverTrusted() {
        assertNull(ReleaseVerifier.findSumsEntry("abc  file.bin\n", "file.bin"));
        assertNull(ReleaseVerifier.findSumsEntry("z".repeat(64) + "  file.bin\n", "file.bin"));
        assertNull(ReleaseVerifier.findSumsEntry("1".repeat(64) + "file.bin\n", "file.bin"), "no separator");
        assertNull(ReleaseVerifier.findSumsEntry("1".repeat(65) + "  file.bin\n", "file.bin"));
        assertNull(ReleaseVerifier.findSumsEntry("file.bin\n", "file.bin"));
        //A path in the entry is not the flat asset name
        assertNull(ReleaseVerifier.findSumsEntry("1".repeat(64) + "  dist/file.bin\n", "file.bin"));
    }

    @Test
    void theFirstMatchingEntryWins() {
        String first = "1".repeat(64);
        String second = "2".repeat(64);
        assertEquals(first, ReleaseVerifier.findSumsEntry(first + "  f\n" + second + "  f\n", "f"));
    }

    @Test
    void noSignatureMeansNoRelease(@TempDir Path dir) throws Exception {
        File artifact = Files.write(dir.resolve("a.bin"), new byte[] {1}).toFile();
        for(String missing : new String[] {null, "", "   \n"}) {
            Result result = ReleaseVerifier.verify(MESSAGE, missing, new byte[0], artifact, "a.bin", "v1.5.2", "1.5.1");
            assertFalse(result.verified());
            assertEquals(Step.SIGNATURE, result.failedAt());
            assertNull(result.attestation());
            assertTrue(result.detail().contains("No release signature"), result.detail());
        }
    }

    @Test
    void aSignatureFileWithoutASignatureEntryOrMessageIsRefused(@TempDir Path dir) throws Exception {
        File artifact = Files.write(dir.resolve("a.bin"), new byte[] {1}).toFile();
        Result noEntry = ReleaseVerifier.verify(MESSAGE, "just some text", new byte[0], artifact, "a.bin", "v1.5.2", "1.5.1");
        assertEquals(Step.SIGNATURE, noEntry.failedAt());
        assertTrue(noEntry.detail().contains("Signature:"), noEntry.detail());

        Result noMessage = ReleaseVerifier.verify("  ", "Signature:\nabcd", new byte[0], artifact, "a.bin", "v1.5.2", "1.5.1");
        assertEquals(Step.SIGNATURE, noMessage.failedAt());
        assertTrue(noMessage.detail().contains("No signed message"), noMessage.detail());

        Result brokenArmour = ReleaseVerifier.verify(null, "-----BEGIN BITCOIN SIGNED MESSAGE-----\nhello\n", new byte[0], artifact, "a.bin", "v1.5.2", "1.5.1");
        assertEquals(Step.SIGNATURE, brokenArmour.failedAt());
        assertTrue(brokenArmour.detail().contains("could not be parsed"), brokenArmour.detail());
    }

    @Test
    void aGarbledSignatureIsRefusedAtTheSignatureStep(@TempDir Path dir) throws Exception {
        File artifact = Files.write(dir.resolve("a.bin"), new byte[] {1}).toFile();
        Result result = ReleaseVerifier.verify(MESSAGE, "Signature:\nnot-a-signature", new byte[0], artifact, "a.bin", "v1.5.2", "1.5.1");
        assertFalse(result.verified());
        assertEquals(Step.SIGNATURE, result.failedAt());
        assertTrue(result.detail().contains("does not match the release signing key"), result.detail());
        assertTrue(result.detail().contains(ReleaseTrust.RELEASES_PAGE_URL), "tells the user where to download by hand: " + result.detail());
    }

    @Test
    void aMessageSignedByAnyOtherKeyIsRefusedEvenWhenEverythingElseIsRight(@TempDir Path dir) throws Exception {
        byte[] artifactBytes = "the new release".getBytes(StandardCharsets.UTF_8);
        File artifact = Files.write(dir.resolve("Ashigaru-1.5.2.AppImage"), artifactBytes).toFile();
        String sums = ReleaseVerifier.sha256(artifactBytes) + "  Ashigaru-1.5.2.AppImage\n";
        byte[] sumsBytes = sums.getBytes(StandardCharsets.UTF_8);
        String message = "Version: 1.5.2\nTag: v1.5.2\nCommit: 0123abc\nSHA256(SHA256SUMS): " + ReleaseVerifier.sha256(sumsBytes) + "\n";

        ECKey attacker = new ECKey();
        String signature = attacker.signMessage(message, com.sparrowwallet.drongo.protocol.ScriptType.P2PKH);

        //The separate Signature: form, and the armoured form that carries its own message
        Result plain = ReleaseVerifier.verify(message, "Signature:\n" + signature + "\n", sumsBytes, artifact, "Ashigaru-1.5.2.AppImage", "v1.5.2", "1.5.1");
        assertFalse(plain.verified(), "a valid signature from a key that is not the pinned one");
        assertEquals(Step.SIGNATURE, plain.failedAt());

        String armoured = "-----BEGIN BITCOIN SIGNED MESSAGE-----\n" + message + "-----BEGIN BITCOIN SIGNATURE-----\n" + signature + "\n-----END BITCOIN SIGNATURE-----\n";
        Result block = ReleaseVerifier.verify(null, armoured, sumsBytes, artifact, "Ashigaru-1.5.2.AppImage", "v1.5.2", "1.5.1");
        assertFalse(block.verified());
        assertEquals(Step.SIGNATURE, block.failedAt());
    }

    @Test
    void theStepsDescribeThemselvesForTheChecklist() {
        for(Step step : Step.values()) {
            assertFalse(step.getDescription().isBlank(), step.name());
        }
        assertEquals(4, Step.values().length);
        Result ok = Result.ok(new Attestation("1", "v1", null, SUMS_HASH));
        assertTrue(ok.verified());
        assertNull(ok.failedAt());
        Result failed = Result.failed(Step.ARTIFACT, "x");
        assertFalse(failed.verified());
        assertEquals("x", failed.detail());
    }

    @Test
    void theTrustAnchorsArePinnedAndPointAtTheAshigaruRepository() throws Exception {
        assertTrue(ReleaseTrust.RELEASE_SIGNING_PAYMENT_CODE.startsWith("PM8T"));
        assertDoesNotThrow(() -> new com.sparrowwallet.drongo.bip47.PaymentCode(ReleaseTrust.RELEASE_SIGNING_PAYMENT_CODE).getNotificationAddress());
        assertEquals("1K8CDoBYWBuaeAhejLAk5hiACAgbbPnDCJ",
                new com.sparrowwallet.drongo.bip47.PaymentCode(ReleaseTrust.RELEASE_SIGNING_PAYMENT_CODE).getNotificationAddress().toString(),
                "the address the class comment says the pinned code derives to");
        assertTrue(ReleaseTrust.LATEST_RELEASE_URL.startsWith("https://"));
        assertTrue(ReleaseTrust.LATEST_RELEASE_URL.contains(ReleaseTrust.GITHUB_OWNER + "/" + ReleaseTrust.GITHUB_REPO));
        assertTrue(ReleaseTrust.RELEASES_PAGE_URL.startsWith("https://github.com/"));
    }
}
