package com.sparrowwallet.sparrow.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SplashWindowTest {
    @Test
    void seeThroughWhereItIsDrawnClear() {
        assertTrue(SplashWindow.canBeSeeThrough("Mac OS X", true, true));
        assertTrue(SplashWindow.canBeSeeThrough("Windows 11", true, true));
        assertTrue(SplashWindow.canBeSeeThrough("Linux", true, false), "Linux with the software renderer");
    }

    @Test
    void avoidPerPixelTransparencyWhereItWouldComeOutBlack() {
        assertFalse(SplashWindow.canBeSeeThrough("Linux", true, true), "Linux with the graphics card: the clear parts are drawn black");
        assertFalse(SplashWindow.canBeSeeThrough("Linux", false, false), "no compositor");
    }

    @Test
    void nativeShapeExcludesCornersButKeepsTheRingAndTorRecoveryControls() {
        for(double scale : new double[]{1, 1.25, 1.5, 2}) {
            short[] rows = LinuxSplashShape.rectangles(scale);
            int size = (int)(AshigaruSplashController.ORB * scale);
            double centre = size / 2.0;
            double ring = scale * (AshigaruSplashController.RING_RADIUS + AshigaruSplashController.RING_STROKE / 2);
            for(int y = 0; y < size; y++) {
                int left = rows[4 * y], right = left + rows[4 * y + 2];
                assertEquals(y, rows[4 * y + 1]);
                assertEquals(1, rows[4 * y + 3]);
                assertEquals(size - left, right);
                assertEquals(centre, Math.hypot(centre - left, centre - (y + 0.5)), 0.51);
                assertTrue(Math.hypot(centre - left, centre - (y + 0.5)) > ring);
            }
            int card = 4 * size;
            assertEquals(0, rows[card]);
            assertEquals(size, rows[card + 1]);
            assertEquals(size, rows[card + 2]);
            assertTrue(rows[card + 3] >= 150 * scale);
        }
    }
}
