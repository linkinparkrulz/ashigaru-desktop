package com.sparrowwallet.sparrow.whirlpool;

import com.samourai.whirlpool.client.wallet.WhirlpoolEventService;
import com.samourai.whirlpool.client.wallet.beans.WhirlpoolServer;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.application.Platform;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Whirlpool's starting/stopping/mixing state is written from service and Whirlpool threads. The flags must read true at once on
 * any thread, the properties the UI listens to must only change on the FX thread, and work deferred until a start finishes must
 * run once it does rather than being polled for.
 */
class WhirlpoolStateTest {
    private Whirlpool whirlpool;

    @BeforeAll
    static void setUpToolkit() {
        JavaFXTestSupport.ensureStarted();
    }

    @BeforeEach
    void setUp() {
        whirlpool = new Whirlpool(Network.MAINNET, null);
    }

    @AfterEach
    void tearDown() {
        WhirlpoolEventService.getInstance().unregister(whirlpool);
    }

    private void set(String method, boolean value) throws Exception {
        Method setter = Whirlpool.class.getDeclaredMethod(method, boolean.class);
        setter.setAccessible(true);
        setter.invoke(whirlpool, value);
    }

    @Test
    void propertiesChangeOnlyOnTheFxThread() throws Exception {
        List<Boolean> onFxThread = new ArrayList<>();
        JavaFXTestSupport.runAndWait(() -> {
            whirlpool.startingProperty().addListener((obs, o, n) -> onFxThread.add(Platform.isFxApplicationThread()));
            whirlpool.stoppingProperty().addListener((obs, o, n) -> onFxThread.add(Platform.isFxApplicationThread()));
            whirlpool.mixingProperty().addListener((obs, o, n) -> onFxThread.add(Platform.isFxApplicationThread()));
        });

        set("setStarting", true);
        set("setStopping", true);
        set("setMixing", true);
        //Readable at once from this (non FX) thread
        assertTrue(whirlpool.isStarting());
        assertTrue(whirlpool.isStopping());
        assertTrue(whirlpool.isMixing());

        set("setStarting", false);
        set("setStopping", false);
        set("setMixing", false);
        JavaFXTestSupport.runAndWait(() -> {});

        assertEquals(6, onFxThread.size());
        assertTrue(onFxThread.stream().allMatch(Boolean::booleanValue), "every property change must be made on the FX thread");
        assertFalse(whirlpool.startingProperty().get());
        assertFalse(whirlpool.stoppingProperty().get());
        assertFalse(whirlpool.mixingProperty().get());
    }

    @Test
    void runWhenNotStartingRunsAtOnceWhenIdle() {
        AtomicInteger runs = new AtomicInteger();
        whirlpool.runWhenNotStarting(runs::incrementAndGet);
        assertEquals(1, runs.get());
    }

    @Test
    void runWhenNotStartingWaitsForTheStartToFinish() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        set("setStarting", true);
        whirlpool.runWhenNotStarting(runs::incrementAndGet);
        whirlpool.runWhenNotStarting(runs::incrementAndGet);
        assertEquals(0, runs.get());

        set("setStarting", false);
        assertEquals(2, runs.get());

        //Drained: a later start and finish does not run them again
        set("setStarting", true);
        set("setStarting", false);
        assertEquals(2, runs.get());
    }

    @Test
    void coordinatorForEachNetwork() {
        assertEquals(WhirlpoolServer.MAINNET, Whirlpool.whirlpoolServerFor(Network.MAINNET));
        //Network.TESTNET is named "testnet3", which has no WhirlpoolServer constant: valueOf() used to throw here
        assertEquals(WhirlpoolServer.TESTNET, Whirlpool.whirlpoolServerFor(Network.TESTNET));
        //Unchanged: testnet4 keeps the testnet coordinator it reached before through its name, "testnet"
        assertEquals(WhirlpoolServer.TESTNET, Whirlpool.whirlpoolServerFor(Network.TESTNET4));
        assertThrows(IllegalArgumentException.class, () -> Whirlpool.whirlpoolServerFor(Network.REGTEST));
        assertThrows(IllegalArgumentException.class, () -> Whirlpool.whirlpoolServerFor(Network.SIGNET));
    }

    @Test
    void everyWhirlpoolNetworkHasACoordinator() {
        for(Network network : Whirlpool.WHIRLPOOL_NETWORKS) {
            assertNotNull(Whirlpool.whirlpoolServerFor(network), network.toString());
        }
    }
}
