package com.sparrowwallet.sparrow.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SplashWindowTest {
    @Test
    void seeThroughWhereItIsDrawnClear() {
        assertTrue(SplashWindow.canBeSeeThrough("Mac OS X", true, true));
        assertTrue(SplashWindow.canBeSeeThrough("Windows 11", true, true));
        assertTrue(SplashWindow.canBeSeeThrough("Linux", true, false), "Linux with the software renderer, Ashigaru's default there");
    }

    @Test
    void aDarkSquareWhereItWouldComeOutBlack() {
        assertFalse(SplashWindow.canBeSeeThrough("Linux", true, true), "Linux with the graphics card: the clear parts are drawn black");
        assertFalse(SplashWindow.canBeSeeThrough("Linux", false, false), "no compositor");
    }
}
