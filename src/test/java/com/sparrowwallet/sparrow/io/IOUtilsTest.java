package com.sparrowwallet.sparrow.io;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class IOUtilsTest {
    @TempDir
    Path dir;

    @Test
    void secureDeleteOverwritesTheContentBeforeRemovingTheFile() throws Exception {
        Path file = dir.resolve("wallet.mv.db");
        byte[] secret = ("secret wallet content ".repeat(200)).getBytes(StandardCharsets.UTF_8);
        Files.write(file, secret);
        //A second name for the same bytes survives the delete, so what the delete left on disk can be read
        Path link = dir.resolve("link");
        try {
            Files.createLink(link, file);
        } catch(UnsupportedOperationException | java.io.IOException e) {
            assumeTrue(false, "hard links are not available here: " + e);
        }

        assertTrue(IOUtils.secureDelete(file.toFile()));
        assertFalse(Files.exists(file));
        byte[] left = Files.readAllBytes(link);
        assertTrue(left.length >= secret.length);
        assertFalse(contains(left, "secret wallet content".getBytes(StandardCharsets.UTF_8)), "the old bytes are gone from the file");
        assertFalse(Arrays.equals(Arrays.copyOf(left, secret.length), secret));
    }

    @Test
    void secureDeleteOfAFileThatIsNotThereIsFalseAndTouchesNothing() throws Exception {
        Path other = Files.writeString(dir.resolve("other"), "keep me");
        assertFalse(IOUtils.secureDelete(dir.resolve("missing").toFile()));
        assertEquals("keep me", Files.readString(other));
    }

    @Test
    void secureDeleteHandlesAnEmptyFileAndOneLargerThanTheOverwriteBlock() throws Exception {
        Path empty = Files.createFile(dir.resolve("empty"));
        assertTrue(IOUtils.secureDelete(empty.toFile()));
        assertFalse(Files.exists(empty));

        Path big = dir.resolve("big");
        byte[] data = new byte[1024 * 1024 * 2 + 17];
        Arrays.fill(data, (byte)0x41);
        Files.write(big, data);
        Path link = dir.resolve("biglink");
        try {
            Files.createLink(link, big);
        } catch(UnsupportedOperationException | java.io.IOException e) {
            assumeTrue(false, "hard links are not available here: " + e);
        }
        assertTrue(IOUtils.secureDelete(big.toFile()));
        byte[] left = Files.readAllBytes(link);
        assertTrue(left.length >= data.length);
        int unchanged = 0;
        for(int i = 0; i < data.length; i++) {
            if(left[i] == 0x41) {
                unchanged++;
            }
        }
        //Random bytes leave about 1/256 of positions equal by chance; the 17 bytes past the last full block must be covered too
        assertTrue(unchanged < data.length / 50, "unchanged bytes: " + unchanged);
    }

    @Test
    void deleteDirectoryRemovesTheWholeTreeAndOnlyThat() throws Exception {
        Path tree = Files.createDirectories(dir.resolve("tree/a/b"));
        Files.writeString(tree.resolve("f1"), "1");
        Files.writeString(dir.resolve("tree/a/f2"), "2");
        Files.writeString(dir.resolve("tree/f3"), "3");
        Path sibling = Files.writeString(dir.resolve("sibling"), "keep");

        assertTrue(IOUtils.deleteDirectory(dir.resolve("tree").toFile()));
        assertFalse(Files.exists(dir.resolve("tree")));
        assertEquals("keep", Files.readString(sibling));
    }

    @Test
    void deleteDirectoryOfSomethingThatIsNotThereIsFalse() {
        assertFalse(IOUtils.deleteDirectory(dir.resolve("nope").toFile()));
    }

    @Test
    void fileTypesAreToldFromTheNameAndThenTheFirstLine() throws Exception {
        assertEquals(FileType.TEXT, IOUtils.getFileType(dir.resolve("tx.psbt").toFile()), "by name, even before it exists");
        assertEquals(FileType.TEXT, IOUtils.getFileType(dir.resolve("tx.TXN").toFile()));
        assertEquals(FileType.JSON, IOUtils.getFileType(write("export.dat", "{\"a\":1}")));
        assertEquals(FileType.TEXT, IOUtils.getFileType(write("raw.dat", "01000000010203")));
        assertEquals(FileType.TEXT, IOUtils.getFileType(write("b64.dat", "cHNidP8BAH")));
        assertEquals(FileType.BINARY, IOUtils.getFileType(write("other.dat", "\u0001\u0002 binary")));
        assertEquals(FileType.BINARY, IOUtils.getFileType(dir.resolve("absent.dat").toFile()));
        assertEquals(FileType.JSON, IOUtils.getFileType(write("labels.json", "[]")));
        assertEquals(FileType.TEXT, IOUtils.getFileType(write("notes.txt", "hello")));
    }

    private File write(String name, String content) throws Exception {
        return Files.writeString(dir.resolve(name), content).toFile();
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer:
        for(int i = 0; i <= haystack.length - needle.length; i++) {
            for(int j = 0; j < needle.length; j++) {
                if(haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
