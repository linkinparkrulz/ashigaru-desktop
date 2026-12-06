package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.AshigaruTerminal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class ConfigFlushStateTest {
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
        Config instance;
        try {
            instance = Config.get();
        } catch(Exception e) {
            instance = null;
        }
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
    void aSerializedConfigDoesNotContainFlushFlags() throws Exception {
        Config config = Config.get();
        config.setTourShown(true);
        config.writeRemainingConfig();

        String json = Files.readString(configFile().toPath(), StandardCharsets.UTF_8);
        assertFalse(json.contains("configDirty"), json);
        assertFalse(json.contains("flushScheduled"), json);
        assertTrue(json.contains("\"tourShown\": true") || json.contains("\"tourShown\":true"), json);
    }

    @Test
    void aSavedFlushScheduledTrueDoesNotBlockLaterFlushes() throws Exception {
        Files.writeString(configFile().toPath(), """
                {
                  "tourShown": false,
                  "flushScheduled": true,
                  "configDirty": true
                }
                """, StandardCharsets.UTF_8);

        Config config = Config.get();
        assertFalse(config.isTourShown());
        config.setTourShown(true);

        //Must go through the delayed flush() path, not writeRemainingConfig: that path
        //clears flushScheduled itself and would hide a stuck flag.
        waitUntil(Duration.ofSeconds(2), () -> {
            if(!configFile().exists()) {
                return false;
            }
            String json = Files.readString(configFile().toPath(), StandardCharsets.UTF_8);
            return json.contains("\"tourShown\": true") || json.contains("\"tourShown\":true");
        });

        String json = Files.readString(configFile().toPath(), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"tourShown\": true") || json.contains("\"tourShown\":true"), json);
        assertFalse(json.contains("flushScheduled"), json);
        assertFalse(json.contains("configDirty"), json);
    }

    @Test
    void boundsOfAWindowNeverShownAreIgnoredAndTheRestIsStillWritten() throws Exception {
        Config config = Config.get();
        config.setAppBounds(10, 20, 1300, 850);
        config.setAppBounds(Double.NaN, Double.NaN, Double.NaN, Double.NaN);
        config.setTourShown(true);
        config.writeRemainingConfig();

        assertEquals(10.0, config.getAppX());
        assertEquals(1300.0, config.getAppWidth());
        String json = Files.readString(configFile().toPath(), StandardCharsets.UTF_8);
        assertFalse(json.contains("NaN"), json);
        assertTrue(json.contains("\"tourShown\": true") || json.contains("\"tourShown\":true"), json);
        assertTrue(json.contains("\"appWidth\": 1300.0") || json.contains("\"appWidth\":1300.0"), json);
    }

    @Test
    void whetherTheWindowWasMaximizedIsWritten() throws Exception {
        Config config = Config.get();
        config.setAppMaximized(true);
        config.writeRemainingConfig();

        String json = Files.readString(configFile().toPath(), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"appMaximized\": true") || json.contains("\"appMaximized\":true"), json);
    }

    private File configFile() {
        return new File(home.toFile(), Config.CONFIG_FILENAME);
    }

    private static void waitUntil(Duration timeout, Check check) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        Exception last = null;
        while(System.nanoTime() < deadline) {
            try {
                if(check.ok()) {
                    return;
                }
            } catch(Exception e) {
                last = e;
            }
            Thread.sleep(20);
        }
        if(last != null) {
            throw last;
        }
        fail("timed out waiting for the config file to be flushed");
    }

    @FunctionalInterface
    private interface Check {
        boolean ok() throws Exception;
    }
}
