package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.AshigaruTerminal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigEncodingTest {
    private static final Charset CP1252 = Charset.forName("windows-1252");
    private static final String LEGACY_PATH = "/home/José/bitcoin";

    @TempDir
    Path home;

    private String previousHome;
    private Network previousNetwork;

    @BeforeEach
    void isolateHome() {
        previousHome = System.getProperty(AshigaruTerminal.APP_HOME_PROPERTY);
        previousNetwork = Network.get();
        Config.resetInstance();
        System.setProperty(AshigaruTerminal.APP_HOME_PROPERTY, home.toAbsolutePath().toString());
        Network.set(Network.MAINNET);
    }

    @AfterEach
    void restoreHome() {
        Config instance = Config.get();
        if(instance != null) {
            instance.writeRemainingConfig();
        }
        Config.resetInstance();
        if(previousHome == null) {
            System.clearProperty(AshigaruTerminal.APP_HOME_PROPERTY);
        } else {
            System.setProperty(AshigaruTerminal.APP_HOME_PROPERTY, previousHome);
        }
        Network.set(previousNetwork);
    }

    @Test
    void aCp1252ConfigWithANonAsciiPathLoadsAndIsRewrittenAsUtf8() throws Exception {
        File configFile = new File(home.toFile(), Config.CONFIG_FILENAME);
        byte[] legacy = ("{\n  \"coreDataDir\": \"" + LEGACY_PATH + "\"\n}\n").getBytes(CP1252);
        Files.write(configFile.toPath(), legacy);
        assertTrue(containsByte(legacy, (byte)0xE9));
        //InputStreamReader defaults to REPLACE, so the same bytes would load as U+FFFD and not throw
        String lenient;
        try(Reader reader = new InputStreamReader(new ByteArrayInputStream(legacy), StandardCharsets.UTF_8)) {
            StringBuilder text = new StringBuilder();
            char[] buf = new char[256];
            int n;
            while((n = reader.read(buf)) >= 0) {
                text.append(buf, 0, n);
            }
            lenient = text.toString();
        }
        assertTrue(lenient.indexOf('\uFFFD') >= 0, lenient);
        assertFalse(lenient.contains("José"), lenient);
        //The strict REPORT decoder must reject the file, so we take the legacy-charset path instead
        assertThrows(CharacterCodingException.class, () -> Config.decodeStrict(legacy, StandardCharsets.UTF_8));

        Config config = Config.get();
        assertEquals(new File(LEGACY_PATH), config.getCoreDataDir());
        assertEquals("José", config.getCoreDataDir().getParentFile().getName());

        config.writeRemainingConfig();

        byte[] rewritten = Files.readAllBytes(configFile.toPath());
        String utf8 = Config.decodeStrict(rewritten, StandardCharsets.UTF_8);
        assertTrue(utf8.contains(LEGACY_PATH), utf8);
        assertTrue(containsUtf8EAcute(rewritten));
        assertFalse(containsByte(rewritten, (byte)0xE9));

        Config.resetInstance();
        Config reloaded = Config.get();
        assertEquals(new File(LEGACY_PATH), reloaded.getCoreDataDir());
    }

    private static boolean containsByte(byte[] bytes, byte value) {
        for(byte b : bytes) {
            if(b == value) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsUtf8EAcute(byte[] bytes) {
        for(int i = 0; i < bytes.length - 1; i++) {
            if(bytes[i] == (byte)0xC3 && bytes[i + 1] == (byte)0xA9) {
                return true;
            }
        }
        return false;
    }
}
