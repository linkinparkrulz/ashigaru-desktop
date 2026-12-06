package com.sparrowwallet.sparrow.whirlpool;

import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.TabData;
import com.sparrowwallet.sparrow.WalletTabData;
import com.sparrowwallet.sparrow.event.WalletTabsClosedEvent;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The tab-closing teardown (WalletTabsClosedEvent), which T11 merged with closeWallet() into one helper. As in WhirlpoolServicesTest, no engine
 * is started, so this covers the "not started" shutdown branch and the Mix To unlink: a wallet that mixes into a closed wallet loses the link,
 * unless it is closing in the same event.
 */
class WhirlpoolServicesTabsClosedTest {
    @TempDir
    Path dir;

    @BeforeAll
    static void setUpToolkit() {
        JavaFXTestSupport.ensureStarted();
    }

    @Test
    void closingTheMixToWalletAloneUnlinksTheWalletMixingIntoIt() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        Whirlpool target = engine("target-id", null);
        Whirlpool mixer = engine("mixer-id", "target-id");
        put(services, "target-id", target);
        put(services, "mixer-id", mixer);

        services.walletTabsClosed(new WalletTabsClosedEvent(List.of(tab("target-id"))));
        JavaFXTestSupport.runAndWait(() -> {});

        assertNull(map(services).get("target-id"));
        assertSame(mixer, map(services).get("mixer-id"));
        assertNull(mixer.getMixToWalletId(), "the wallet mixing into the closed one loses its Mix To link");

        services.closeWallet("mixer-id");
        JavaFXTestSupport.runAndWait(() -> {});
    }

    @Test
    void closingBothWalletsTogetherLeavesTheMixToLinkAlone() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        Whirlpool target = engine("target-id", null);
        Whirlpool mixer = engine("mixer-id", "target-id");
        put(services, "target-id", target);
        put(services, "mixer-id", mixer);

        services.walletTabsClosed(new WalletTabsClosedEvent(List.of(tab("target-id"), tab("mixer-id"))));
        JavaFXTestSupport.runAndWait(() -> {});

        assertTrue(map(services).isEmpty(), "both engines are removed");
        assertEquals("target-id", mixer.getMixToWalletId(), "a wallet closing in the same event keeps its setting");
    }

    @Test
    void closeWalletLeavesAWalletMixingIntoItselfAlone() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        Whirlpool self = engine("self-id", "self-id");
        put(services, "self-id", self);

        services.closeWallet("self-id");
        JavaFXTestSupport.runAndWait(() -> {});

        assertTrue(map(services).isEmpty());
        assertEquals("self-id", self.getMixToWalletId());
    }

    private WalletTabData tab(String walletId) {
        Wallet wallet = new Wallet(walletId);
        Storage storage = new Storage(new File(dir.toFile(), walletId + ".mv.db")) {
            @Override
            public String getWalletId(Wallet w) {
                return walletId;
            }
        };
        return new WalletTabData(TabData.TabType.WALLET, new WalletForm(storage, wallet));
    }

    private static Whirlpool engine(String walletId, String mixToWalletId) throws Exception {
        Whirlpool whirlpool = new Whirlpool(Network.MAINNET, null);
        set(whirlpool, "walletId", walletId);
        set(whirlpool, "mixToWalletId", mixToWalletId);
        return whirlpool;
    }

    private static void set(Whirlpool whirlpool, String name, Object value) throws Exception {
        Field field = Whirlpool.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(whirlpool, value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Whirlpool> map(WhirlpoolServices services) throws Exception {
        Field field = WhirlpoolServices.class.getDeclaredField("whirlpoolMap");
        field.setAccessible(true);
        return (Map<String, Whirlpool>) field.get(services);
    }

    private static void put(WhirlpoolServices services, String walletId, Whirlpool whirlpool) throws Exception {
        map(services).put(walletId, whirlpool);
    }
}
