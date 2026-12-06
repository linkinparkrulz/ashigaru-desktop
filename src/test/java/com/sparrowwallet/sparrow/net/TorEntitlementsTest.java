package com.sparrowwallet.sparrow.net;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the entitlements signTorDaemon gives the Tor daemon on macOS. kmp-tor's "tor" is only a launcher that loads
 * @executable_path/libtor.dylib, which kmp-tor signed with its own Developer ID team. Signed ad hoc with the hardened runtime
 * and no disable-library-validation, the launcher has no team, macOS refuses that library, and Tor exits within
 * milliseconds ("Tor exited early..."). This cannot be run on macOS in CI, so the list is checked where it is written.
 */
public class TorEntitlementsTest {
    private static final Path ENTITLEMENTS = Path.of("src/main/deploy/package/osx/Tor.entitlements");

    private static Set<String> grantedKeys() throws IOException {
        String xml = Files.readString(ENTITLEMENTS, StandardCharsets.UTF_8).replaceAll("(?s)<!--.*?-->", "");
        Set<String> granted = new LinkedHashSet<>();
        Matcher matcher = Pattern.compile("<key>([^<]+)</key>\\s*<true\\s*/>").matcher(xml);
        while(matcher.find()) {
            granted.add(matcher.group(1));
        }
        return granted;
    }

    @Test
    void theDaemonMayLoadItsOwnLibtorDylib() throws IOException {
        assertTrue(grantedKeys().contains("com.apple.security.cs.disable-library-validation"),
                "the ad-hoc signed launcher cannot load kmp-tor's Developer ID signed libtor.dylib without this");
    }

    @Test
    void theDaemonMayCompileItsProofOfWork() throws IOException {
        Set<String> granted = grantedKeys();
        assertTrue(granted.contains("com.apple.security.cs.allow-jit"));
        assertTrue(granted.contains("com.apple.security.cs.allow-unsigned-executable-memory"));
    }

    @Test
    void theDaemonGetsNothingElse() throws IOException {
        assertEquals(Set.of("com.apple.security.cs.allow-jit",
                        "com.apple.security.cs.allow-unsigned-executable-memory",
                        "com.apple.security.cs.disable-library-validation"),
                grantedKeys());
    }

    @Test
    void theBuildChecksEveryEntitlementTheTestExpects() throws IOException {
        String build = Files.readString(Path.of("build.gradle"), StandardCharsets.UTF_8);
        for(String key : grantedKeys()) {
            assertTrue(build.contains("'" + key + "'"), "signTorDaemon's requiredEntitlements does not list " + key);
        }
    }
}
