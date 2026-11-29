package com.sparrowwallet.sparrow.swap;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/** The two minutes makers take to answer are shown as a wait with a shape, not a list that looks stuck */
class OfferDiscoveryTest {
    private static final Instant START = Instant.parse("2026-11-29T12:00:00Z");

    private static OfferDiscovery at(int seconds, int offers) {
        return OfferDiscovery.of(false, true, START, START.plusSeconds(seconds), offers);
    }

    @Test
    void whileTheEngineStartsTheWaitIsSaidWithoutAClock() {
        OfferDiscovery starting = OfferDiscovery.of(true, false, null, START, 0);
        assertEquals(OfferDiscovery.Phase.STARTING, starting.phase());
        assertEquals(-1, starting.progress());
        assertTrue(starting.detail().contains("2 minutes"));
        assertFalse(OfferDiscovery.of(false, false, null, START, 0).showing(), "swaps off: nothing to wait for");
    }

    @Test
    void searchingFillsOverTheUsualTwoMinutesButNeverFinishesByTheClock() {
        OfferDiscovery early = at(42, 0);
        assertEquals(OfferDiscovery.Phase.SEARCHING, early.phase());
        assertEquals(0.35, early.progress(), 0.01);
        assertTrue(early.detail().startsWith("0:42 so far"), early.detail());
        assertEquals(0.95, at(170, 0).progress(), 1e-9, "only offers arriving can finish the bar");
    }

    @Test
    void offersArrivingAreCountedWhileMoreMayCome() {
        OfferDiscovery collecting = at(80, 3);
        assertEquals(OfferDiscovery.Phase.COLLECTING, collecting.phase());
        assertEquals("3 offers so far", collecting.headline());
        assertEquals("1 offer so far", at(80, 1).headline());
        assertFalse(at(151, 3).showing(), "after the window the list speaks for itself");
    }

    @Test
    void aSlowSearchSaysSoInsteadOfAStalledBar() {
        OfferDiscovery slow = at(200, 0);
        assertEquals(OfferDiscovery.Phase.SLOW, slow.phase());
        assertEquals(-1, slow.progress());
        assertTrue(slow.detail().contains("3:20"), slow.detail());
    }

    @Test
    void anEngineAlreadyRunningWithOffersShowsNothing() {
        assertFalse(at(600, 5).showing());
    }
}
