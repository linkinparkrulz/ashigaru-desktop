package com.sparrowwallet.sparrow.gui;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.scene.Node;
import javafx.util.Duration;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Turns the Whirlpool icon on every coin that is mixing, all of them together and in steps; the syncing bar's icon too.
 *
 * <p>Each mixing coin used to spin its own icon smoothly, which redraws the window every frame, 60 times a second, for as
 * long as any coin is mixing; in Postmix that is most coins, for hours. On Linux the whole window is redrawn each frame
 * (see AshigaruTerminal), and where JavaFX falls back to drawing in software (a VM, missing graphics drivers) one spinning
 * 18px icon cost a full CPU core. Turning in 12 steps a turn needs a redraw only about five times a second, and sharing
 * one clock means ten mixing coins still need only those five: measured, 18% of a core instead of 109%.
 */
final class MixSpinner {
    /** One turn, as long as the smooth spin took */
    static final Duration TURN = Duration.seconds(2.5);
    static final int STEPS = 12;

    private static final DoubleProperty ANGLE = new SimpleDoubleProperty();
    private static final Timeline TICKER = new Timeline(new KeyFrame(TURN.divide(STEPS),
            e -> ANGLE.set((ANGLE.get() + 360.0 / STEPS) % 360)));
    //Weak, so an icon whose row was dropped without being stopped does not keep the clock running for good
    private static final Set<Node> SPINNING = Collections.newSetFromMap(new WeakHashMap<>());

    static {
        TICKER.setCycleCount(Animation.INDEFINITE);
    }

    private MixSpinner() {}

    /** Starts turning the icon with the others; nothing changes if it is already turning */
    static void start(Node icon) {
        if(SPINNING.add(icon)) {
            icon.rotateProperty().bind(ANGLE);
            if(TICKER.getStatus() != Animation.Status.RUNNING) {
                TICKER.play();
            }
        }
    }

    /** Stops turning the icon and puts it upright; the clock stops with the last icon */
    static void stop(Node icon) {
        if(SPINNING.remove(icon)) {
            icon.rotateProperty().unbind();
            icon.setRotate(0);
        }
        if(SPINNING.isEmpty() && TICKER.getStatus() == Animation.Status.RUNNING) {
            TICKER.stop();
        }
    }

    static boolean isSpinning(Node icon) {
        return SPINNING.contains(icon);
    }

    static boolean isTicking() {
        return TICKER.getStatus() == Animation.Status.RUNNING;
    }
}
