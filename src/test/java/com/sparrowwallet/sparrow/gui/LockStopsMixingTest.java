package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import com.sparrowwallet.sparrow.whirlpool.Whirlpool;
import com.sparrowwallet.sparrow.whirlpool.WhirlpoolServices;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** The Lock dialog promises that mixing stops. It only did when the last open wallet was locked, so here another one stays open. */
class LockStopsMixingTest {
    @TempDir
    Path dir;

    @BeforeAll
    static void setUp() {
        JavaFXTestSupport.ensureStarted();
        if(AppServices.get() == null) {
            AppServices.initialize(null);
        }
    }

    private static class RunningEngine extends Whirlpool {
        final CountDownLatch stopped = new CountDownLatch(1);
        final CountDownLatch seedCleared = new CountDownLatch(1);

        RunningEngine() {
            super(Network.MAINNET, null);
        }

        @Override
        public boolean isStarted() {
            return stopped.getCount() > 0;
        }

        @Override
        public void shutdown() {
            stopped.countDown();
        }

        @Override
        public void clearHDWallet() {
            seedCleared.countDown();
        }
    }

    private WalletForm form(String walletId) {
        return new WalletForm(new Storage(new File(dir.toFile(), walletId + ".mv.db")) {
            @Override
            public String getWalletId(Wallet wallet) {
                return walletId;
            }
        }, new Wallet(walletId));
    }

    private static Object field(Class<?> type, Object target, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @Test
    @SuppressWarnings("unchecked")
    void lockingOneOfTwoWalletsStopsItsMixingAndLeavesTheOtherAlone() throws Exception {
        Field instance = AshigaruGui.class.getDeclaredField("instance");
        instance.setAccessible(true);
        Object previous = instance.get(null);
        Map<String, Whirlpool> engines = (Map<String, Whirlpool>)field(WhirlpoolServices.class, AppServices.getWhirlpoolServices(), "whirlpoolMap");
        RunningEngine locked = new RunningEngine();
        RunningEngine open = new RunningEngine();
        try {
            AshigaruGui gui = new AshigaruGui();
            instance.set(null, gui);
            for(String walletId : List.of("locked-id", "open-id")) {
                WalletForm form = form(walletId);
                EventManager.get().register(form);
                gui.getWalletForms().put(walletId, form);
            }
            engines.put("locked-id", locked);
            engines.put("open-id", open);

            JavaFXTestSupport.runAndWait(() -> AshigaruGui.removeWallet("locked-id"));

            assertTrue(locked.seedCleared.await(10, TimeUnit.SECONDS), "the locked wallet's mixing stops and its seed is cleared");
            assertFalse(locked.isStarted());
            assertFalse(engines.containsKey("locked-id"));
            assertTrue(open.isStarted(), "the wallet still open keeps mixing");
            assertSame(open, engines.get("open-id"));
        } finally {
            engines.remove("locked-id");
            engines.remove("open-id");
            JavaFXTestSupport.runAndWait(() -> AshigaruGui.removeWallet("open-id"));
            instance.set(null, previous);
        }
    }
}
