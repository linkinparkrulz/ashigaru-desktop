package com.sparrowwallet.sparrow.net.update;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The latest release from github.com's website, for when the API refuses (its hourly limit, shared by everyone on a Tor exit) */
class ReleaseFetcherWebsiteTest {
    private static final String RELEASES = "https://github.com/linkinparkrulz/ashigaru-desktop/releases";

    @Test
    void theTagComesFromWhereLatestRedirects() throws IOException {
        assertEquals("v2.1.0", ReleaseFetcher.tagFromLatestLocation(RELEASES + "/tag/v2.1.0"));
    }

    @Test
    void aRedirectAnywhereElseIsRefused() {
        assertThrows(IOException.class, () -> ReleaseFetcher.tagFromLatestLocation(null));
        assertThrows(IOException.class, () -> ReleaseFetcher.tagFromLatestLocation(RELEASES));
        assertThrows(IOException.class, () -> ReleaseFetcher.tagFromLatestLocation("https://github.com/someone/fork/releases/tag/v9.9.9"));
        assertThrows(IOException.class, () -> ReleaseFetcher.tagFromLatestLocation("https://example.com/linkinparkrulz/ashigaru-desktop/releases/tag/v2.1.0"));
        assertThrows(IOException.class, () -> ReleaseFetcher.tagFromLatestLocation(RELEASES + "/tag/../../../other/repo"));
        assertThrows(IOException.class, () -> ReleaseFetcher.tagFromLatestLocation(RELEASES + "/tag/v2.1.0?x=1"));
        assertThrows(IOException.class, () -> ReleaseFetcher.tagFromLatestLocation(RELEASES + "/tag/"));
    }

    @Test
    void theFilesAreTheOnesSha256SumsListsAndTheAttestation() throws IOException {
        String sums = """
                aaaa  Ashigaru-2.1.0-aarch64.AppImage
                bbbb  Ashigaru-2.1.0-x86_64.dmg\r
                cccc *Ashigaru-2.1.0.exe

                dddd  ../../evil
                eeee  sub/dir.so
                """;
        ReleaseFetcher.Release release = ReleaseFetcher.releaseFromSums("v2.1.0", sums);

        assertEquals("v2.1.0", release.tag());
        List<String> names = release.assets().stream().map(ReleaseAsset::name).toList();
        assertEquals(List.of("Ashigaru-2.1.0-aarch64.AppImage", "Ashigaru-2.1.0-x86_64.dmg", "Ashigaru-2.1.0.exe",
                "SHA256SUMS", "MESSAGE.txt", "RELEASE-BIP47-SIGNATURE.txt"), names);
        assertEquals(RELEASES + "/download/v2.1.0/Ashigaru-2.1.0.exe", release.asset("Ashigaru-2.1.0.exe").url());
        assertEquals(RELEASES + "/download/v2.1.0/RELEASE-BIP47-SIGNATURE.txt", release.asset("RELEASE-BIP47-SIGNATURE.txt").url());
        assertEquals(0L, release.asset("Ashigaru-2.1.0.exe").size(), "the size is not known until the download starts");
    }

    @Test
    void aSumsFileWithNoFilesIsRefused() {
        assertThrows(IOException.class, () -> ReleaseFetcher.releaseFromSums("v2.1.0", "<html>Not Found</html>"));
        assertThrows(IOException.class, () -> ReleaseFetcher.releaseFromSums("v2.1.0", ""));
    }

    @Test
    void theWebsiteIsAskedOnlyWhenTheApiRefuses() throws IOException {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/sparrowwallet/sparrow/net/update/ReleaseFetcher.java"));
        assertTrue(source.contains("e.status() != 403 && e.status() != 429"), "only a 403 or 429 from the API");
        assertTrue(source.contains("throw new HttpStatusException(response.status(), url)"), "through Tor");
        assertTrue(source.contains("throw new HttpStatusException(code, url)"), "without a proxy");
        assertTrue(source.contains("connection.setInstanceFollowRedirects(false)"), "the redirect is read, not followed");
    }
}
