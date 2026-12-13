package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.AshigaruTerminal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SwapNodesEditingConfigTest {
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
    void editNodesStaysSetUntilSwapsAreTurnedBackOn() throws Exception {
        Config config = Config.get();
        assertFalse(config.isSwapNodesEditing(), "a new config has not unlocked the nodes");
        config.setSwapNodesEditing(true);
        config.setSwapsEnabled(false);
        config.writeRemainingConfig();

        Config.resetInstance();
        Config reloaded = Config.get();
        assertTrue(reloaded.isSwapNodesEditing(), "closing Settings must not forget that Edit nodes turned swaps off");
        assertFalse(reloaded.isSwapsEnabled());

        String json = Files.readString(home.resolve(Config.CONFIG_FILENAME), StandardCharsets.UTF_8);
        assertTrue(json.contains("\"swapNodesEditing\": true") || json.contains("\"swapNodesEditing\":true"), json);

        reloaded.setSwapNodesEditing(false);
        reloaded.writeRemainingConfig();
        Config.resetInstance();
        assertFalse(Config.get().isSwapNodesEditing());
    }

    @Test
    void aConfigFromBeforeTheFlagLoadsAsNotEditing() throws Exception {
        Files.writeString(home.resolve(Config.CONFIG_FILENAME), "{\n  \"swapsEnabled\": true\n}\n", StandardCharsets.UTF_8);
        assertFalse(Config.get().isSwapNodesEditing());
        assertTrue(Config.get().isSwapsEnabled());
    }
}
