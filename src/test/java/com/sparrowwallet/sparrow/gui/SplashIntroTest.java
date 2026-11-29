package com.sparrowwallet.sparrow.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SplashIntroTest {
    @Test
    void endsWithTheLogoExactlyAsItRests() {
        SplashIntro.Pose end = SplashIntro.pose(1);
        assertEquals(1, end.circleOpacity(), 1e-9);
        assertEquals(1, end.circleScale(), 1e-9);
        assertEquals(0, end.x(), 1e-9);
        assertEquals(0, end.y(), 1e-9);
        assertEquals(1, end.scale(), 1e-9);
        assertEquals(0, end.rotate(), 1e-6);
        assertEquals(1, end.span(), 1e-9);
        assertEquals(1, end.opacity(), 1e-9);
        assertEquals(0, end.glow(), 1e-9);
    }

    @Test
    void startsWithNothingShowingAndTheEagleLowerRight() {
        SplashIntro.Pose start = SplashIntro.pose(0);
        assertEquals(0, start.circleOpacity(), 1e-9);
        assertEquals(0, start.opacity(), 1e-9);
        assertTrue(start.x() > 200 && start.y() > 200, "lower right of its place");
        assertTrue(start.scale() < 0.5);
        assertTrue(start.rotate() > 20, "nose up, climbing: turned clockwise from facing left");
    }

    @Test
    void flapsForTheFirstHalfThenSoars() {
        int beats = 0;
        boolean closing = false;
        double last = 1;
        for(int i = 0; i <= 1000; i++) {
            double t = i / 1000.0;
            double span = SplashIntro.pose(t).span();
            if(t > 0.64) {
                assertEquals(1, span, 1e-9, "soaring at " + t);
            }
            if(span < last - 1e-9) {
                closing = true;
            } else if(closing && span > last + 1e-9) {
                beats++;
                closing = false;
            }
            last = span;
        }
        assertEquals(3, beats);
        assertTrue(SplashIntro.pose(0.7).rotate() < SplashIntro.pose(0.1).rotate(), "levels off as it soars");
    }

    @Test
    void movesSmoothlyWithNoJumps() {
        SplashIntro.Pose last = SplashIntro.pose(0);
        for(int i = 1; i <= 1000; i++) {
            SplashIntro.Pose pose = SplashIntro.pose(i / 1000.0);
            assertTrue(Math.hypot(pose.x() - last.x(), pose.y() - last.y()) < 2, "at " + i);
            assertTrue(Math.abs(pose.rotate() - last.rotate()) < 0.5, "at " + i);
            assertTrue(Math.abs(pose.span() - last.span()) < 0.02, "at " + i);
            assertTrue(pose.scale() >= last.scale() - 1e-9, "it only grows");
            assertTrue(pose.circleOpacity() >= last.circleOpacity() - 1e-9, "the circle only fades in");
            last = pose;
        }
    }

    @Test
    void fromTheCornerOfTheScreenItStillLandsInPlace() {
        SplashIntro.Pose start = SplashIntro.pose(0, 760, 520, 420);
        assertEquals(760, start.x(), 1e-9);
        assertEquals(520, start.y(), 1e-9);
        SplashIntro.Pose end = SplashIntro.pose(1, 760, 520, 420);
        assertEquals(0, end.x(), 1e-9);
        assertEquals(0, end.y(), 1e-9);
        assertEquals(0, end.rotate(), 1e-6);
        SplashIntro.Pose last = start;
        for(int i = 1; i <= 1000; i++) {
            SplashIntro.Pose pose = SplashIntro.pose(i / 1000.0, 760, 520, 420);
            assertTrue(pose.x() <= last.x() + 1e-9, "always making for the logo, never back towards the corner, at " + i);
            last = pose;
        }
    }

    @Test
    void outsideTheRangeHoldsTheEnds() {
        assertEquals(SplashIntro.pose(0), SplashIntro.pose(-1));
        assertEquals(SplashIntro.pose(1), SplashIntro.pose(2));
    }
}
