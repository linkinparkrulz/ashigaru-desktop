package com.sparrowwallet.sparrow.swap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SwapEngineRuntimeTest {
    private static Map<String, byte[]> dlls(String version) {
        Map<String, byte[]> dlls = new LinkedHashMap<>();
        dlls.put("libwinpthread-1.dll", ("pthread " + version).getBytes(StandardCharsets.UTF_8));
        dlls.put("libgcc_s_seh-1.dll", ("gcc " + version).getBytes(StandardCharsets.UTF_8));
        return dlls;
    }

    @Test
    void sameBuildUsesTheSameFolder(@TempDir Path base) throws Exception {
        List<Path> first = SwapEngine.installRuntime(base, dlls("1"));
        List<Path> second = SwapEngine.installRuntime(base, dlls("1"));
        assertEquals(first, second);
        assertEquals("libwinpthread-1.dll", first.get(0).getFileName().toString());
        assertArrayEquals("gcc 1".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(first.get(1)));
        try(var entries = Files.list(base)) {
            assertEquals(1, entries.count());
        }
    }

    @Test
    void aChangedFileIsReplacedBeforeUse(@TempDir Path base) throws Exception {
        Path pthread = SwapEngine.installRuntime(base, dlls("1")).get(0);
        Files.write(pthread, "tampered".getBytes(StandardCharsets.UTF_8));
        SwapEngine.installRuntime(base, dlls("1"));
        assertArrayEquals("pthread 1".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(pthread));
    }

    @Test
    void anotherBuildGetsItsOwnFolderAndTheOldOneGoes(@TempDir Path base) throws Exception {
        Path old = SwapEngine.installRuntime(base, dlls("1")).get(0).getParent();
        Path current = SwapEngine.installRuntime(base, dlls("2")).get(0).getParent();
        assertNotEquals(old, current);
        assertFalse(Files.exists(old));
        assertTrue(Files.isDirectory(current));
    }
}
