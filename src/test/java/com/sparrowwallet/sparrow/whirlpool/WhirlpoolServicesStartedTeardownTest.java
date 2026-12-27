package com.sparrowwallet.sparrow.whirlpool;

import com.samourai.whirlpool.client.wallet.WhirlpoolEventService;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The branch of WhirlpoolServices.teardownWhirlpool that WhirlpoolServicesTest and WhirlpoolServicesTabsClosedTest leave out: an engine
 * that is started goes down through Whirlpool.ShutdownService, a javafx.concurrent.Service that runs the shutdown off the FX thread and
 * unregisters the engine and clears its seed on the FX thread afterwards, whether the shutdown succeeded or failed.
 *
 * No coordinator, Tor or network is involved: the engines here are Whirlpool subclasses whose isStarted(), shutdown() and
 * clearHDWallet() are replaced by recorders, so everything else (the map, the Mix To link, the service, the event bus) is the real code.
 */
class WhirlpoolServicesStartedTeardownTest {
    @TempDir
    Path dir;

    @BeforeAll
    static void setUpToolkit() {
        JavaFXTestSupport.ensureStarted();
    }

    /** An engine as WhirlpoolServices sees a running one, recording what is done to it */
    private static class RecordingEngine extends Whirlpool {
        private final boolean started;
        private final RuntimeException shutdownFailure;
        final AtomicInteger shutdowns = new AtomicInteger();
        final AtomicInteger seedClears = new AtomicInteger();
        final AtomicBoolean stoppingDuringShutdown = new AtomicBoolean();
        final AtomicReference<Boolean> shutdownOnFxThread = new AtomicReference<>();
        final CountDownLatch shutdownDone = new CountDownLatch(1);
        final CountDownLatch seedCleared = new CountDownLatch(1);

        RecordingEngine(String walletId, boolean started, RuntimeException shutdownFailure) {
            super(Network.MAINNET, null);
            this.started = started;
            this.shutdownFailure = shutdownFailure;
            try {
                //The id the engine reports as its own: WhirlpoolServices compares it with the ids of the wallets that are closing
                Field field = Whirlpool.class.getDeclaredField("walletId");
                field.setAccessible(true);
                field.set(this, walletId);
            } catch(ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public boolean isStarted() {
            return started;
        }

        @Override
        public void shutdown() {
            shutdowns.incrementAndGet();
            stoppingDuringShutdown.set(isStopping());
            shutdownOnFxThread.set(javafx.application.Platform.isFxApplicationThread());
            shutdownDone.countDown();
            if(shutdownFailure != null) {
                throw shutdownFailure;
            }
        }

        @Override
        public void clearHDWallet() {
            seedClears.incrementAndGet();
            seedCleared.countDown();
        }
    }

    private static RecordingEngine started(String walletId) {
        return new RecordingEngine(walletId, true, null);
    }

    private static RecordingEngine notStarted(String walletId) {
        return new RecordingEngine(walletId, false, null);
    }

    private static void mixInto(Whirlpool whirlpool, String mixToWalletId) throws Exception {
        set(whirlpool, "mixToWalletId", mixToWalletId);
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

    private static void await(CountDownLatch latch, String what) throws Exception {
        assertTrue(latch.await(10, TimeUnit.SECONDS), "timed out waiting for " + what);
        //Whatever the service queued on the FX thread after the latch fired has run once this returns
        JavaFXTestSupport.runAndWait(() -> {});
    }

    /** Guava's EventBus refuses to unregister a listener it does not hold, so this tells registered from not */
    private static boolean isRegisteredOnTheEventBus(Whirlpool whirlpool) {
        try {
            WhirlpoolEventService.getInstance().unregister(whirlpool);
            return true;
        } catch(IllegalArgumentException e) {
            return false;
        }
    }

    @Test
    void aStartedEngineIsShutDownOffTheFxThreadThenUnregisteredAndItsSeedCleared() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        RecordingEngine engine = started("closed-id");
        map(services).put("closed-id", engine);
        assertTrue(isRegisteredOnTheEventBus(engine), "the engine registers itself when it is built");
        //Put it back on the bus the way the constructor left it, so teardown has something to unregister
        WhirlpoolEventService.getInstance().register(engine);

        services.closeWallet("closed-id");
        await(engine.seedCleared, "the seed to be cleared");

        assertNull(map(services).get("closed-id"), "removed from the map straight away");
        assertEquals(1, engine.shutdowns.get(), "shut down once, through the service");
        assertEquals(Boolean.FALSE, engine.shutdownOnFxThread.get(), "the shutdown runs on the service's thread, not the FX thread");
        assertTrue(engine.stoppingDuringShutdown.get(), "marked as stopping while it shuts down");
        assertFalse(engine.isStopping(), "and no longer once it is down");
        assertEquals(1, engine.seedClears.get());
        assertFalse(isRegisteredOnTheEventBus(engine), "unregistered from the event service");
    }

    @Test
    void aFailedShutdownStillUnregistersTheEngineAndClearsItsSeed() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        RecordingEngine engine = new RecordingEngine("closed-id", true, new IllegalStateException("shutdown failed"));
        map(services).put("closed-id", engine);

        services.closeWallet("closed-id");
        await(engine.seedCleared, "the seed to be cleared after the failure");

        assertNull(map(services).get("closed-id"));
        assertEquals(1, engine.shutdowns.get());
        assertEquals(1, engine.seedClears.get(), "the seed is cleared on the failure path as well");
        assertFalse(isRegisteredOnTheEventBus(engine), "and the engine is unregistered on the failure path");
        assertFalse(engine.isStopping(), "the stopping mark is lifted even though shutdown threw");
    }

    @Test
    void anEngineThatIsNotStartedIsShutDownAtOnceOnTheFxThreadWithoutTheService() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        RecordingEngine engine = notStarted("closed-id");
        map(services).put("closed-id", engine);

        services.closeWallet("closed-id");
        JavaFXTestSupport.runAndWait(() -> {});

        assertEquals(1, engine.shutdowns.get(), "http clients are shut down");
        assertEquals(Boolean.TRUE, engine.shutdownOnFxThread.get(), "directly, in the same FX-thread pass");
        assertFalse(engine.stoppingDuringShutdown.get(), "not through ShutdownService, so never marked as stopping");
        assertEquals(1, engine.seedClears.get());
        assertFalse(isRegisteredOnTheEventBus(engine));
    }

    @Test
    void aStartedWalletMixingIntoTheClosedOneLosesItsLinkAndIsStoppedSoItRestarts() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        RecordingEngine target = notStarted("target-id");
        RecordingEngine mixer = started("mixer-id");
        mixInto(mixer, "target-id");
        map(services).put("target-id", target);
        map(services).put("mixer-id", mixer);

        services.walletTabsClosed(new WalletTabsClosedEvent(List.of(tab("target-id"))));
        await(mixer.shutdownDone, "the mixing engine to be stopped");

        assertNull(mixer.getMixToWalletId(), "the Mix To link is cleared");
        assertSame(mixer, map(services).get("mixer-id"), "the mixing engine stays in the map: it is stopped, not torn down");
        assertEquals(1, mixer.shutdowns.get(), "stopped once so that it restarts without the link");
        assertEquals(0, mixer.seedClears.get(), "its seed stays: its own wallet is still open");
        assertTrue(isRegisteredOnTheEventBus(mixer), "and it stays registered");
        WhirlpoolEventService.getInstance().register(mixer);
    }

    @Test
    void aMixingWalletThatIsNotStartedIsUnlinkedWithoutBeingStopped() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        RecordingEngine target = started("target-id");
        RecordingEngine mixer = notStarted("mixer-id");
        mixInto(mixer, "target-id");
        map(services).put("target-id", target);
        map(services).put("mixer-id", mixer);

        services.closeWallet("target-id");
        await(target.seedCleared, "the closed wallet's engine to finish");

        assertNull(mixer.getMixToWalletId());
        assertEquals(0, mixer.shutdowns.get(), "nothing to stop on an engine that never started");
        assertEquals(1, target.shutdowns.get());
    }

    @Test
    void whenBothWalletsCloseTogetherTheMixingOneKeepsItsLinkAndIsTornDownOnce() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        RecordingEngine target = started("target-id");
        RecordingEngine mixer = started("mixer-id");
        mixInto(mixer, "target-id");
        map(services).put("target-id", target);
        map(services).put("mixer-id", mixer);

        services.walletTabsClosed(new WalletTabsClosedEvent(List.of(tab("target-id"), tab("mixer-id"))));
        await(target.seedCleared, "the target to be torn down");
        await(mixer.seedCleared, "the mixer to be torn down");

        assertTrue(map(services).isEmpty(), "both engines are removed");
        assertEquals("target-id", mixer.getMixToWalletId(), "a wallet that is closing keeps its setting");
        assertEquals(1, target.shutdowns.get());
        assertEquals(1, mixer.shutdowns.get(), "torn down once, not a second time for the unlink");
        assertEquals(1, mixer.seedClears.get());
    }

    @Test
    void aWalletReopenedStraightAwayKeepsItsNewEngine() throws Exception {
        WhirlpoolServices services = new WhirlpoolServices();
        RecordingEngine old = notStarted("reopened-id");
        RecordingEngine reopened = notStarted("reopened-id");
        map(services).put("reopened-id", old);

        AtomicReference<Exception> failure = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            services.closeWallet("reopened-id");
            try {
                map(services).put("reopened-id", reopened);
            } catch(Exception e) {
                failure.set(e);
            }
        });
        JavaFXTestSupport.runAndWait(() -> {});

        assertNull(failure.get());
        assertEquals(1, old.shutdowns.get());
        assertSame(reopened, map(services).get("reopened-id"));
        assertEquals(0, reopened.shutdowns.get(), "only the engine of the wallet that closed is torn down");
    }

    @Test
    void anEngineClosedWhileItIsStartingIsShutDownOnceItHasStarted() throws Exception {
        CountDownLatch startReached = new CountDownLatch(1);
        CountDownLatch letItStart = new CountDownLatch(1);
        AtomicBoolean running = new AtomicBoolean();
        CountDownLatch stoppedAfterStarting = new CountDownLatch(1);
        Whirlpool engine = new Whirlpool(Network.MAINNET, null) {
            @Override
            public com.samourai.whirlpool.client.wallet.WhirlpoolWallet getWhirlpoolWallet() {
                startReached.countDown();
                //Like a start that is past the point of being interrupted
                boolean waiting = true;
                while(waiting) {
                    try {
                        letItStart.await();
                        waiting = false;
                    } catch(InterruptedException e) {
                        //keep going
                    }
                }
                running.set(true);
                throw new IllegalStateException("no coordinator in a unit test");
            }

            @Override
            public void shutdown() {
                if(running.getAndSet(false)) {
                    stoppedAfterStarting.countDown();
                }
            }
        };
        WhirlpoolServices services = new WhirlpoolServices();
        map(services).put("closed-id", engine);
        JavaFXTestSupport.runAndWait(() -> engine.createStartupService().start());
        assertTrue(startReached.await(10, TimeUnit.SECONDS));

        services.closeWallet("closed-id");
        JavaFXTestSupport.runAndWait(() -> {});
        letItStart.countDown();

        await(stoppedAfterStarting, "the late start to be stopped");
        assertFalse(running.get());
    }

    @Test
    void aClosedEngineDoesNotStartAgain() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        CountDownLatch refused = new CountDownLatch(1);
        Whirlpool engine = new Whirlpool(Network.MAINNET, null) {
            @Override
            public com.samourai.whirlpool.client.wallet.WhirlpoolWallet getWhirlpoolWallet() {
                starts.incrementAndGet();
                throw new IllegalStateException("not reached");
            }
        };
        WhirlpoolServices services = new WhirlpoolServices();
        map(services).put("closed-id", engine);
        services.closeWallet("closed-id");
        JavaFXTestSupport.runAndWait(() -> {
            Whirlpool.StartupService startup = engine.createStartupService();
            startup.setOnFailed(event -> {
                startup.cancel();
                refused.countDown();
            });
            startup.start();
        });

        await(refused, "the start to be refused");
        assertEquals(0, starts.get());
    }
}
