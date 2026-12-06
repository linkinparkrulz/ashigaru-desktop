package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.BitcoinUnit;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.AshigaruTerminal;
import com.sparrowwallet.sparrow.control.QRDensity;
import com.sparrowwallet.sparrow.net.ExchangeSource;
import com.sparrowwallet.sparrow.net.FeeRatesSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T9 removed the hardware-wallet and webcam settings from Config, and the bitcoinfees fee source. A config file written by 1.5.0 or
 * earlier still has those keys: it must load with every other setting intact, and the next write leaves the removed keys out.
 */
class ConfigLegacyKeysTest {
    //Keys and values as an older release wrote them (pretty-printed Gson, as Config writes it)
    private static final String LEGACY_CONFIG = """
            {
              "mode": "ONLINE",
              "bitcoinUnit": "SATOSHIS",
              "feeRatesSource": "BITCOINFEES_EARN_COM",
              "exchangeSource": "COINGECKO",
              "groupByAddress": false,
              "checkNewVersions": true,
              "hwi": "/home/user/.sparrow/hwi",
              "enumerateHwPeriod": 30,
              "qrDensity": "LOW",
              "hdCapture": true,
              "mirrorCapture": false,
              "useZbar": true,
              "webcamDevice": "FaceTime HD Camera",
              "webcamDeviceId": "0x8020000005ac8514",
              "coreDataDir": "/home/user/.bitcoin",
              "maxServerTimeout": 42
            }
            """;

    private static final String[] REMOVED_KEYS = {"\"hwi\"", "\"enumerateHwPeriod\"", "\"hdCapture\"", "\"mirrorCapture\"", "\"useZbar\"",
            "\"webcamDevice\"", "\"webcamDeviceId\"", "BITCOINFEES_EARN_COM"};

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
    void anOldConfigWithRemovedKeysLoadsWithEverythingElseIntact() throws Exception {
        File configFile = new File(home.toFile(), Config.CONFIG_FILENAME);
        Files.writeString(configFile.toPath(), LEGACY_CONFIG, StandardCharsets.UTF_8);

        Config config = Config.get();
        assertEquals(BitcoinUnit.SATOSHIS, config.getBitcoinUnit());
        assertEquals(ExchangeSource.COINGECKO, config.getExchangeSource());
        assertFalse(config.isGroupByAddress());
        assertEquals(QRDensity.LOW, config.getQrDensity());
        assertEquals(new File("/home/user/.bitcoin"), config.getCoreDataDir());
        assertEquals(42, config.getMaxServerTimeout());
        //The removed fee source reads as mempool.space, not as no source at all
        assertEquals(FeeRatesSource.MEMPOOL_SPACE, config.getFeeRatesSource());
        //The file is kept as it was until something is written
        assertEquals(LEGACY_CONFIG, Files.readString(configFile.toPath(), StandardCharsets.UTF_8));
    }

    @Test
    void theNextWriteLeavesTheRemovedKeysOutAndKeepsTheRest() throws Exception {
        File configFile = new File(home.toFile(), Config.CONFIG_FILENAME);
        Files.writeString(configFile.toPath(), LEGACY_CONFIG, StandardCharsets.UTF_8);

        Config config = Config.get();
        config.setGroupByAddress(true);
        config.writeRemainingConfig();

        String rewritten = Files.readString(configFile.toPath(), StandardCharsets.UTF_8);
        for(String key : REMOVED_KEYS) {
            assertFalse(rewritten.contains(key), key + " in " + rewritten);
        }
        assertTrue(rewritten.contains("\"feeRatesSource\": \"MEMPOOL_SPACE\""), rewritten);
        assertTrue(rewritten.contains("\"bitcoinUnit\": \"SATOSHIS\""), rewritten);

        Config.resetInstance();
        Config reloaded = Config.get();
        assertEquals(FeeRatesSource.MEMPOOL_SPACE, reloaded.getFeeRatesSource());
        assertTrue(reloaded.isGroupByAddress());
        assertEquals(42, reloaded.getMaxServerTimeout());
    }
}
