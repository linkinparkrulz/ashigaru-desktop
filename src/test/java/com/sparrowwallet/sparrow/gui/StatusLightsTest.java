package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.gui.StatusLights.Light;
import com.sparrowwallet.sparrow.swap.SwapLight;
import com.sparrowwallet.sparrow.whirlpool.CoordinatorStatus;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/** T10: the light texts moved out of AshigaruMainController.refreshLights, and what each swap state reads from the swap service */
class StatusLightsTest {
    @Test
    void coordinatorLights() {
        assertEquals(new Light("Coordinator", "d", "connected"), StatusLights.coordinator(CoordinatorStatus.State.OK, "d"));
        assertEquals(new Light("Coordinator \u00b7 connecting\u2026", "d", "connecting"), StatusLights.coordinator(CoordinatorStatus.State.CONNECTING, "d"));
        assertEquals(new Light("Coordinator \u00b7 unreachable", null, "unreachable"), StatusLights.coordinator(CoordinatorStatus.State.UNREACHABLE, null));
        assertEquals(new Light("Coordinator \u00b7 idle", "d", null), StatusLights.coordinator(CoordinatorStatus.State.UNKNOWN, "d"));
    }

    /** Records which of the swap service's values a state reads, in order */
    private static final class Reads {
        final List<String> log = new ArrayList<>();
        int unfinished;
        int older;
        IntSupplier unfinished() { return () -> { log.add("unfinished"); return unfinished; }; }
        IntSupplier older() { return () -> { log.add("older"); return older; }; }
        Supplier<String> status() { return () -> { log.add("status"); return "STATUS"; }; }
    }

    private static Light swap(SwapLight.State state, Reads reads) {
        return StatusLights.swap(state, reads.unfinished(), reads.older(), reads.status());
    }

    @Test
    void runningStartingAndFailedReadOnlyTheStatus() {
        Reads reads = new Reads();
        assertEquals(new Light("Swaps", "STATUS", "connected"), swap(SwapLight.State.OK, reads));
        assertEquals(new Light("Swaps \u00b7 starting\u2026", "STATUS", "connecting"), swap(SwapLight.State.STARTING, reads));
        assertEquals(new Light("Swaps \u00b7 not running", "STATUS", "unreachable"), swap(SwapLight.State.FAILED, reads));
        assertEquals(List.of("status", "status", "status"), reads.log);
    }

    @Test
    void hiddenReadsNothing() {
        Reads reads = new Reads();
        assertEquals(Light.HIDDEN, swap(SwapLight.State.HIDDEN, reads));
        assertNull(Light.HIDDEN.text());
        assertTrue(reads.log.isEmpty());
    }

    @Test
    void unfinishedWhileDownCountsThenReadsTheStatus() {
        Reads reads = new Reads();
        reads.unfinished = 1;
        Light one = swap(SwapLight.State.UNFINISHED_DOWN, reads);
        assertEquals("Swaps \u00b7 1 unfinished, not running", one.text());
        assertTrue(one.tooltip().startsWith("1 swap still holds BTC, and nothing is working to complete or refund it while"), one.tooltip());
        assertTrue(one.tooltip().endsWith("keep Ashigaru open. STATUS"), one.tooltip());
        assertEquals("unreachable", one.styleClass());
        assertEquals(List.of("unfinished", "status"), reads.log);

        reads.unfinished = 3;
        Light three = swap(SwapLight.State.UNFINISHED_DOWN, reads);
        assertEquals("Swaps \u00b7 3 unfinished, not running", three.text());
        assertTrue(three.tooltip().startsWith("3 swaps still hold BTC, and nothing is working to complete or refund them"), three.tooltip());
    }

    @Test
    void anUnknownUnfinishedCountSaysSoRatherThanZero() {
        Reads reads = new Reads();
        reads.unfinished = -1;
        Light unknown = swap(SwapLight.State.UNFINISHED_DOWN, reads);
        assertEquals("Swaps \u00b7 unfinished unknown, not running", unknown.text());
        assertTrue(unknown.tooltip().startsWith("Ashigaru has swap data but does not know whether any swap is unfinished"), unknown.tooltip());
        assertTrue(unknown.tooltip().endsWith("so the engine can check. STATUS"), unknown.tooltip());
        assertEquals("unreachable", unknown.styleClass());
        assertEquals(List.of("unfinished", "status"), reads.log);
    }

    @Test
    void olderIdentityCountsAndDoesNotReadTheStatus() {
        Reads reads = new Reads();
        reads.older = 1;
        Light one = swap(SwapLight.State.OLDER_IDENTITY_UNFINISHED, reads);
        assertEquals("Swaps \u00b7 1 unfinished under an older identity", one.text());
        assertTrue(one.tooltip().startsWith("1 swap recorded under an earlier swap identity is unfinished."), one.tooltip());
        assertTrue(one.tooltip().contains("refunding it."), one.tooltip());
        reads.older = 2;
        Light two = swap(SwapLight.State.OLDER_IDENTITY_UNFINISHED, reads);
        assertTrue(two.tooltip().startsWith("2 swaps recorded under an earlier swap identity are unfinished."), two.tooltip());
        assertTrue(two.tooltip().endsWith("ask for help before starting a new swap."), two.tooltip());
        assertEquals("unreachable", two.styleClass());
        assertEquals(List.of("older", "older"), reads.log);
    }

    @Test
    void everySwapStateHasALight() {
        for(SwapLight.State state : SwapLight.State.values()) {
            assertNotNull(swap(state, new Reads()), state.name());
        }
    }
}
