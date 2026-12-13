package com.sparrowwallet.sparrow.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SplashRingTest {
    @Test
    void torProgressKeepsAVisibleStartAndFillsOnlyItsSector() {
        double full = SplashRing.lengthOf(SplashRing.GAP);
        assertTrue(SplashRing.bootstrapLength(0) < 0);
        assertTrue(SplashRing.bootstrapLength(0) > SplashRing.bootstrapLength(5));
        assertEquals(full / 2, SplashRing.bootstrapLength(50), 1e-9);
        assertEquals(full, SplashRing.bootstrapLength(100), 1e-9);
    }

    @Test
    void theSectorsRunClockwiseFromTheTopWithGapsBetween() {
        //JavaFX arc angles: counter-clockwise from three o'clock, so clockwise lengths are negative
        assertEquals(90 - SplashRing.GAP / 2, SplashRing.startOf(0, SplashRing.GAP), 1e-9, "Tor starts at twelve o'clock");
        double torEnd = SplashRing.startOf(0, SplashRing.GAP) + SplashRing.lengthOf(SplashRing.GAP);
        assertEquals(SplashRing.GAP, torEnd - SplashRing.startOf(1, SplashRing.GAP), 1e-9, "a gap before the server's sector");
        double walletsEnd = SplashRing.startOf(2, SplashRing.GAP) + SplashRing.lengthOf(SplashRing.GAP);
        assertEquals(SplashRing.GAP, walletsEnd - (SplashRing.startOf(0, SplashRing.GAP) - 360), 1e-9, "and one before Tor's again");
    }

    @Test
    void withTheGapsClosedTheyMakeAWholeCircle() {
        double total = 0;
        for(int i = 0; i < 3; i++) {
            total += -SplashRing.lengthOf(0);
            if(i > 0) {
                assertEquals(SplashRing.startOf(i - 1, 0) + SplashRing.lengthOf(0), SplashRing.startOf(i, 0), 1e-9, "each meets the next");
            }
        }
        assertEquals(360, total, 1e-9);
        assertEquals(SplashRing.startOf(0, 0) - 360, SplashRing.startOf(2, 0) + SplashRing.lengthOf(0), 1e-9, "the last meets the first");
    }
}
