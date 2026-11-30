package com.sparrowwallet.sparrow.gui;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class SplashEagleFramesTest {
    private static String frame(int i) {
        return String.format(Locale.ROOT, "/image/splash-eagle-beat/frame-%02d.png", i);
    }

    @Test
    void everyFrameIsThere() {
        for(int i = 0; i < SplashEagleFrames.FRAMES; i++) {
            assertNotNull(SplashEagleFrames.class.getResource(frame(i)), frame(i));
        }
        assertNull(SplashEagleFrames.class.getResource(frame(SplashEagleFrames.FRAMES)));
    }

    /** The beat starts from the logo's pose, so the eagle sets off and lands as the logo with no jump */
    @Test
    void theBeatStartsFromTheLogosPose() throws Exception {
        BufferedImage first = ImageIO.read(SplashEagleFrames.class.getResource(frame(0)));
        BufferedImage logo = ImageIO.read(SplashEagleFrames.class.getResource("/image/splash-eagle.png"));
        int both = 0, either = 0;
        for(int y = 0; y < 100; y++) {
            for(int x = 0; x < 100; x++) {
                boolean a = (first.getRGB(x * first.getWidth() / 100, y * first.getHeight() / 100) >>> 24) > 127;
                boolean b = (logo.getRGB(x * logo.getWidth() / 100, y * logo.getHeight() / 100) >>> 24) > 127;
                both += a && b ? 1 : 0;
                either += a || b ? 1 : 0;
            }
        }
        assertTrue((double)both / either > 0.95, "overlap " + (double)both / either);
    }

    @Test
    void itBeatsWhileFlappingThenSoarsAsTheLogo() {
        assertEquals(-1, SplashEagleFrames.frame(0), "the logo's pose before it sets off");
        assertEquals(-1, SplashEagleFrames.frame(SplashIntro.FLAP_UNTIL), "and once it soars");
        assertEquals(-1, SplashEagleFrames.frame(1));
        int changes = 0, last = -1;
        for(int i = 1; i < 1000; i++) {
            int frame = SplashEagleFrames.frame(SplashIntro.FLAP_UNTIL * i / 1000);
            assertTrue(frame >= 0 && frame < SplashEagleFrames.FRAMES);
            if(frame < last) {
                changes++;
            }
            last = frame;
        }
        assertEquals(SplashEagleFrames.BEATS - 1, changes, "the beat starts over once between the two beats");
    }

    @Test
    void theBeatingEagleIsTheDefault() {
        String before = System.getProperty(SplashEagleFrames.PROPERTY);
        try {
            System.clearProperty(SplashEagleFrames.PROPERTY);
            if(System.getenv("ASHIGARU_SPLASH") == null) {
                assertTrue(SplashEagleFrames.chosen());
            }
            System.setProperty(SplashEagleFrames.PROPERTY, "classic");
            assertFalse(SplashEagleFrames.chosen(), "the earlier eagle on request");
        } finally {
            if(before == null) {
                System.clearProperty(SplashEagleFrames.PROPERTY);
            } else {
                System.setProperty(SplashEagleFrames.PROPERTY, before);
            }
        }
    }
}
