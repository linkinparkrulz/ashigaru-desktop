package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.scene.layout.Region;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MixSpinnerTest {
    @Test
    void mixingIconsTurnTogetherAndTheClockStopsWithTheLast() throws Exception {
        Region first = new Region(), second = new Region();
        JavaFXTestSupport.runAndWait(() -> {
            MixSpinner.start(first);
            MixSpinner.start(second);
            //Starting twice is harmless
            MixSpinner.start(first);
            assertTrue(MixSpinner.isTicking());
            assertTrue(first.rotateProperty().isBound());
        });
        //Two steps' worth of time: both icons have moved, and to the same angle
        Thread.sleep((long)(MixSpinner.TURN.toMillis() / MixSpinner.STEPS * 2.5));
        AtomicReference<double[]> angles = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> angles.set(new double[] {first.getRotate(), second.getRotate()}));
        assertTrue(angles.get()[0] > 0, "the icon turned");
        assertEquals(angles.get()[0], angles.get()[1], "both icons are at the same angle");
        assertEquals(0, angles.get()[0] % (360.0 / MixSpinner.STEPS), 1e-9, "it moves in whole steps");

        JavaFXTestSupport.runAndWait(() -> {
            MixSpinner.stop(first);
            assertEquals(0, first.getRotate(), "a stopped icon stands upright");
            assertFalse(first.rotateProperty().isBound());
            assertTrue(MixSpinner.isTicking(), "still ticking for the other icon");
            MixSpinner.stop(second);
            assertFalse(MixSpinner.isTicking(), "nothing left to turn");
            //Stopping an icon that is not turning is harmless
            MixSpinner.stop(second);
        });
    }
}
