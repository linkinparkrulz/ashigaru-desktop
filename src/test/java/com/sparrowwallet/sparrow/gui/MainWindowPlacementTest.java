package com.sparrowwallet.sparrow.gui;

import javafx.geometry.Rectangle2D;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MainWindowPlacementTest {
    //A 1920 x 1080 monitor with a 40px panel, and a second one to its right
    private static final Rectangle2D LEFT = new Rectangle2D(0, 0, 1920, 1040);
    private static final Rectangle2D RIGHT = new Rectangle2D(1920, 0, 2560, 1400);
    private static final List<Rectangle2D> SCREENS = List.of(LEFT, RIGHT);

    @Test
    void reopensWhereItWasLeft() {
        assertEquals(new Rectangle2D(100, 50, 1500, 900), MainWindowPlacement.restorable(100d, 50d, 1500d, 900d, SCREENS, 1280, 800));
        assertEquals(new Rectangle2D(2000, 100, 2000, 1200), MainWindowPlacement.restorable(2000d, 100d, 2000d, 1200d, SCREENS, 1280, 800));
    }

    @Test
    void nothingSavedOpensAtTheDefault() {
        assertNull(MainWindowPlacement.restorable(null, null, null, null, SCREENS, 1280, 800));
        assertNull(MainWindowPlacement.restorable(null, null, 1280d, 800d, SCREENS, 1280, 800));
        assertNull(MainWindowPlacement.restorable(Double.NaN, 0d, 1280d, 800d, SCREENS, 1280, 800));
        assertNull(MainWindowPlacement.restorable(0d, 0d, 0d, 800d, SCREENS, 1280, 800));
    }

    @Test
    void aScreenThatIsGoneOpensAtTheDefault() {
        //Left on the right-hand monitor, which has since been unplugged
        assertNull(MainWindowPlacement.restorable(2000d, 100d, 1500d, 900d, List.of(LEFT), 1280, 800));
    }

    @Test
    void aWindowLargerThanItsScreenIsFittedToIt() {
        //Left at 2400 x 1350 on the big monitor, reopened on a setup where only the small one holds it
        assertEquals(new Rectangle2D(0, 0, 1920, 1040), MainWindowPlacement.restorable(10d, 10d, 2400d, 1350d, List.of(LEFT), 1280, 800));
    }

    @Test
    void aWindowHangingOffTheEdgeIsPulledBackOn() {
        //Its top is on screen but it runs past the bottom and the right: moved up and left to fit
        assertEquals(new Rectangle2D(420, 140, 1500, 900), MainWindowPlacement.restorable(600d, 600d, 1500d, 900d, List.of(LEFT), 1280, 800));
    }

    @Test
    void aSizeBelowTheMinimumIsRaisedToIt() {
        assertEquals(new Rectangle2D(0, 0, 1280, 800), MainWindowPlacement.restorable(0d, 0d, 400d, 300d, SCREENS, 1280, 800));
    }

    @Test
    void aSmallScreenCapsTheMinimumToo() {
        //1366 x 728 usable: the minimum height can't be more than the screen
        Rectangle2D laptop = new Rectangle2D(0, 0, 1366, 728);
        assertEquals(new Rectangle2D(0, 0, 1280, 728), MainWindowPlacement.restorable(0d, 0d, 1280d, 765d, List.of(laptop), 1280, 800));
    }
}
