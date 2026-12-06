package com.sparrowwallet.sparrow.net.update;

import com.sparrowwallet.sparrow.net.update.ReleaseArtifactSelector.Candidate;
import com.sparrowwallet.sparrow.net.update.ReleaseArtifactSelector.Family;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** The package the updater preselects is the one built for this machine's operating system and architecture */
class ReleaseArtifactSelectorTest {
    /** A release as it is published, the Arm builds first as GitHub may list them */
    private static List<ReleaseAsset> release(String... names) {
        return Stream.of(names).map(name -> new ReleaseAsset(name, "https://example.invalid/" + name, 1)).toList();
    }

    private static final List<ReleaseAsset> RELEASE = release(
            "Ashigaru-1.5.2-aarch64.AppImage", "Ashigaru-1.5.2-aarch64.dmg", "Ashigaru-1.5.2-x86_64.AppImage", "Ashigaru-1.5.2-x86_64.dmg",
            "Ashigaru-1.5.2.exe", "swap-engine-aarch64-unknown-linux-gnu-libashigaru_swap.so", "MESSAGE.txt", "SHA256SUMS",
            "RELEASE-BIP47-SIGNATURE.txt", "RELEASE-SIGNING-INSTRUCTIONS.txt");

    private static String suggested(List<ReleaseAsset> assets, Family family, String osArch) {
        List<String> names = ReleaseArtifactSelector.select(assets, family, osArch).stream().filter(Candidate::suggested).map(Candidate::name).toList();
        assertTrue(names.size() <= 1, "at most one match: " + names);
        return names.isEmpty() ? null : names.get(0);
    }

    @Test
    void eachLinuxArchitectureIsOfferedItsOwnAppImage() {
        assertEquals("Ashigaru-1.5.2-x86_64.AppImage", suggested(RELEASE, Family.LINUX, "amd64"));
        assertEquals("Ashigaru-1.5.2-x86_64.AppImage", suggested(RELEASE, Family.LINUX, "x86_64"));
        assertEquals("Ashigaru-1.5.2-aarch64.AppImage", suggested(RELEASE, Family.LINUX, "aarch64"));
        //Both stay visible choices; nothing but AppImages is offered on Linux
        assertEquals(List.of("Ashigaru-1.5.2-aarch64.AppImage", "Ashigaru-1.5.2-x86_64.AppImage"),
                ReleaseArtifactSelector.select(RELEASE, Family.LINUX, "amd64").stream().map(Candidate::name).toList());
    }

    @Test
    void anArmLinuxMachineIsNotOfferedTheX8664AppImageAsItsMatch() {
        List<ReleaseAsset> x86Only = release("Ashigaru-1.5.1-x86_64.AppImage", "Ashigaru-1.5.1.exe", "SHA256SUMS");
        assertNull(suggested(x86Only, Family.LINUX, "aarch64"));
        assertEquals("Ashigaru-1.5.1-x86_64.AppImage", suggested(x86Only, Family.LINUX, "amd64"));
    }

    @Test
    void anAppImageNamedForNoArchitectureIsTheX8664One() {
        List<ReleaseAsset> unnamed = release("Ashigaru-1.5.2-aarch64.AppImage", "Ashigaru-1.5.2.AppImage");
        assertEquals("Ashigaru-1.5.2.AppImage", suggested(unnamed, Family.LINUX, "amd64"));
        assertEquals("Ashigaru-1.5.2-aarch64.AppImage", suggested(unnamed, Family.LINUX, "aarch64"));
    }

    @Test
    void macAndWindowsAreUnchanged() {
        assertEquals("Ashigaru-1.5.2-aarch64.dmg", suggested(RELEASE, Family.MACOS, "aarch64"));
        assertEquals("Ashigaru-1.5.2-x86_64.dmg", suggested(RELEASE, Family.MACOS, "x86_64"));
        assertEquals("Ashigaru-1.5.2.exe", suggested(RELEASE, Family.WINDOWS, "amd64"));
        assertNull(suggested(RELEASE, Family.UNKNOWN, "amd64"));
    }
}
