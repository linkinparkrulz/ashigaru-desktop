package com.sparrowwallet.sparrow.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WindowSizingTest {
    @Test
    void aRoomyScreenGetsMostOfIt() {
        //80% of the usable width, 85% of the height
        assertEquals(1536, WindowSizing.width(1920));
        assertEquals(884, WindowSizing.height(1040));
        assertEquals(2048, WindowSizing.width(2560));
        assertEquals(1190, WindowSizing.height(1400));
        //The minimum stays put however large the screen
        assertEquals(1280, WindowSizing.minWidth(1920));
        assertEquals(800, WindowSizing.minHeight(1040));
    }

    @Test
    void aMidSizedScreenStillGetsTheMinimum() {
        //80% of 1440 is less than the minimum: the window opens at the minimum rather than below it
        assertEquals(1280, WindowSizing.width(1440));
        assertEquals(800, WindowSizing.height(860));
    }

    @Test
    void theMinimumIsTheDefault() {
        assertEquals(WindowSizing.DEFAULT_WIDTH, WindowSizing.MIN_WIDTH);
        assertEquals(WindowSizing.DEFAULT_HEIGHT, WindowSizing.MIN_HEIGHT);
        assertEquals(1280, WindowSizing.MIN_WIDTH);
        assertEquals(800, WindowSizing.MIN_HEIGHT);
    }

    @Test
    void nothingExceedsTheUsableScreen() {
        //A window bigger than the usable area breaks maximize and tiling, so a small screen caps every size. The
        //minimum stays a pixel inside it: a minimum equal to the usable area also takes away maximize (Muffin, Mutter).
        assertEquals(1024, WindowSizing.width(1024));
        assertEquals(1023, WindowSizing.minWidth(1024));
        assertEquals(700, WindowSizing.height(700));
        assertEquals(499, WindowSizing.minHeight(500));
    }

    @Test
    void aLaptopScreenFitsTheDefaultButNotAboveIt() {
        assertEquals(1280, WindowSizing.width(1366));
        assertEquals(1280, WindowSizing.minWidth(1366));
        assertEquals(727, WindowSizing.minHeight(728));
        assertEquals(728, WindowSizing.height(728));
    }
}
