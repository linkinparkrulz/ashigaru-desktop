package com.sparrowwallet.sparrow.gui;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class SplashRealEagleTest {
    @Test
    void everyFrameIsThere() {
        for(int i = 0; i < SplashRealEagle.FRAMES; i++) {
            assertNotNull(SplashRealEagle.class.getResource(String.format(Locale.ROOT, "/image/splash-real-eagle/frame-%02d.png", i)), "frame " + i);
        }
        assertNull(SplashRealEagle.class.getResource(String.format(Locale.ROOT, "/image/splash-real-eagle/frame-%02d.png", SplashRealEagle.FRAMES)));
    }

    @Test
    void chosenOnlyWhenAskedFor() {
        String before = System.getProperty(SplashRealEagle.PROPERTY);
        try {
            System.clearProperty(SplashRealEagle.PROPERTY);
            if(System.getenv("ASHIGARU_SPLASH") == null) {
                assertFalse(SplashRealEagle.chosen(), "the drawn eagle stays the default");
            }
            System.setProperty(SplashRealEagle.PROPERTY, "real");
            assertTrue(SplashRealEagle.chosen());
            System.setProperty(SplashRealEagle.PROPERTY, "drawn");
            assertFalse(SplashRealEagle.chosen());
        } finally {
            if(before == null) {
                System.clearProperty(SplashRealEagle.PROPERTY);
            } else {
                System.setProperty(SplashRealEagle.PROPERTY, before);
            }
        }
    }

    @Test
    void itIsRealInFlightAndTheLogoWhenItLands() {
        assertEquals(0, SplashRealEagle.darkness(0.3), 1e-9);
        assertEquals(0, SplashRealEagle.swap(0.5), 1e-9);
        assertEquals(1, SplashRealEagle.darkness(0.9), 1e-9, "a silhouette before it lands");
        assertEquals(1, SplashRealEagle.swap(1), 1e-9, "the logo's own eagle at rest");
    }
}
