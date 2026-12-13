package com.sparrowwallet.sparrow.gui;

import javafx.animation.Animation;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.scene.Group;
import javafx.scene.effect.DropShadow;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Arc;
import javafx.scene.shape.ArcType;
import javafx.scene.shape.StrokeLineCap;
import javafx.util.Duration;

/**
 * The ring that orbits the splash's logo and shows how startup is going, in place of a status line. It has three sectors, clockwise from
 * the top: Tor, the server, and opening the wallets. Tor pulses and fills as it bootstraps and, once ready, stays lit. The server pulses while
 * it connects. The last sector then sweeps round, the gaps between the sectors close, and the circle is whole: the workspace opens.
 * The whole ring turns slowly all the while.
 */
public class SplashRing extends Pane {
    public enum Phase {
        /** Not started: only the faint track shows */
        PENDING,
        /** Under way: the sector pulses */
        ACTIVE,
        /** Done: lit, and it stays lit */
        DONE,
        /** Not needed on this start (offline, or no Tor in use): lit in grey, so the circle can still close */
        SKIPPED,
        /** Failed: lit in the warning colour */
        FAILED
    }

    /** The logo's own red (198, 21, 0 in the artwork), so the ring and the circle are one colour */
    static final Color LIT = Color.rgb(198, 21, 0);
    static final Color GLOW = Color.rgb(198, 21, 0, 0.75);
    static final Color SKIPPED_COLOUR = Color.web("#6B6F7A");
    static final Color FAILED_COLOUR = Color.web("#F2B53A");
    static final Color TRACK = Color.rgb(140, 143, 153, 0.32);

    /** Each sector's share of the circle, the gap between neighbours, and how long a turn of the ring takes */
    static final double SECTOR = 120;
    static final double GAP = 9;
    static final Duration ORBIT = Duration.seconds(36);
    static final Duration PULSE = Duration.millis(850);
    static final Duration SWEEP = Duration.millis(650);
    static final Duration CLOSE = Duration.millis(350);
    /** At the low point of a pulse */
    static final double DIM = 0.22;

    private final Arc[] sectors = new Arc[3];
    private final Phase[] phases = {Phase.PENDING, Phase.PENDING, Phase.PENDING};
    private final Timeline[] pulses = new Timeline[3];
    private final Group orbit = new Group();
    private final Timeline spin;
    private Timeline bootstrap;
    private Timeline closing;

    /**
     * @param size   the width and height of the area the ring is drawn in, with the logo at its centre
     * @param radius the ring's radius, to the middle of its stroke
     * @param stroke the ring's thickness
     */
    public SplashRing(double size, double radius, double stroke) {
        setPrefSize(size, size);
        setMinSize(size, size);
        setMaxSize(size, size);
        setMouseTransparent(true);
        getStyleClass().add("splash-ring");

        double centre = size / 2;
        for(int i = 0; i < 3; i++) {
            Arc track = arc(centre, radius, i, stroke * 0.6, TRACK);
            Arc arc = arc(centre, radius, i, stroke, LIT);
            arc.setVisible(false);
            sectors[i] = arc;
            orbit.getChildren().addAll(track, arc);
        }
        getChildren().add(orbit);

        //Turns about the logo's centre, the middle of this pane, whatever the arcs' own bounds
        javafx.scene.transform.Rotate turn = new javafx.scene.transform.Rotate(0, centre, centre);
        orbit.getTransforms().add(turn);
        spin = new Timeline(new KeyFrame(Duration.ZERO, new KeyValue(turn.angleProperty(), 0)),
                new KeyFrame(ORBIT, new KeyValue(turn.angleProperty(), 360, Interpolator.LINEAR)));
        spin.setCycleCount(Animation.INDEFINITE);
    }

    private static Arc arc(double centre, double radius, int sector, double stroke, Color colour) {
        Arc arc = new Arc(centre, centre, radius, radius, startOf(sector, GAP), lengthOf(GAP));
        arc.setType(ArcType.OPEN);
        arc.setFill(null);
        arc.setStroke(colour);
        arc.setStrokeWidth(stroke);
        arc.setStrokeLineCap(StrokeLineCap.ROUND);
        return arc;
    }

    /** Where sector i starts, in JavaFX's arc angles (counter-clockwise from three o'clock): clockwise from twelve, with half a gap first */
    static double startOf(int sector, double gap) {
        return 90 - SECTOR * sector - gap / 2;
    }

    /** A sector's length when full, drawn clockwise (negative in JavaFX's arc angles) */
    static double lengthOf(double gap) {
        return -(SECTOR - gap);
    }

    public void startOrbit() {
        spin.play();
    }

    public void setTor(Phase phase) {
        set(0, phase);
    }

    void setTorProgress(int percent) {
        if(isWhole() || tor() == Phase.FAILED || tor() == Phase.DONE || tor() == Phase.SKIPPED) {
            return;
        }
        if(percent >= 100) {
            setTor(Phase.DONE);
            return;
        }
        setTor(Phase.ACTIVE);
        stopBootstrap();
        Arc tor = sectors[0];
        bootstrap = new Timeline(new KeyFrame(Duration.millis(250),
                new KeyValue(tor.lengthProperty(), bootstrapLength(percent), Interpolator.EASE_OUT)));
        bootstrap.play();
    }

    static double bootstrapLength(int percent) {
        //Keep a small pulsing mark visible even before the first percentage arrives.
        return lengthOf(GAP) * Math.max(0.03, percent / 100.0);
    }

    private void stopBootstrap() {
        if(bootstrap != null) {
            bootstrap.stop();
            bootstrap = null;
        }
    }

    public void setServer(Phase phase) {
        set(1, phase);
    }

    public Phase tor() {
        return phases[0];
    }

    public Phase server() {
        return phases[1];
    }

    public boolean isWhole() {
        return phases[2] == Phase.DONE;
    }

    private void set(int i, Phase phase) {
        if(phases[i] == phase || phases[2] == Phase.DONE) {
            return;
        }
        phases[i] = phase;
        Arc arc = sectors[i];
        stopPulse(i);
        if(i == 0) {
            stopBootstrap();
        }
        if(phase == Phase.PENDING) {
            arc.setVisible(false);
            return;
        }
        arc.setVisible(true);
        arc.setStartAngle(startOf(i, GAP));
        arc.setLength(i == 0 && phase == Phase.ACTIVE ? bootstrapLength(0) : lengthOf(GAP));
        arc.setStroke(phase == Phase.SKIPPED ? SKIPPED_COLOUR : phase == Phase.FAILED ? FAILED_COLOUR : LIT);
        arc.setEffect(phase == Phase.DONE || phase == Phase.ACTIVE ? new DropShadow(14, GLOW) : null);
        if(phase == Phase.ACTIVE) {
            arc.setOpacity(DIM);
            Timeline pulse = new Timeline(new KeyFrame(Duration.ZERO, new KeyValue(arc.opacityProperty(), DIM, Interpolator.EASE_BOTH)),
                    new KeyFrame(PULSE, new KeyValue(arc.opacityProperty(), 1, Interpolator.EASE_BOTH)));
            pulse.setAutoReverse(true);
            pulse.setCycleCount(Animation.INDEFINITE);
            pulses[i] = pulse;
            pulse.play();
        } else {
            //Done stays at the top of the pulse: lit
            arc.setOpacity(1);
        }
    }

    private void stopPulse(int i) {
        if(pulses[i] != null) {
            pulses[i].stop();
            pulses[i] = null;
        }
    }

    /**
     * The last sector sweeps round from where it starts to meet Tor's at the top, then the gaps close and the circle is whole. Anything
     * still pending by then was not needed on this start and is drawn grey, so the circle closes all the same. {@code then} runs once it
     * is whole.
     */
    public void fulfil(Runnable then) {
        if(phases[2] == Phase.DONE) {
            then.run();
            return;
        }
        for(int i = 0; i < 2; i++) {
            if(phases[i] == Phase.PENDING || phases[i] == Phase.ACTIVE) {
                set(i, phases[i] == Phase.PENDING ? Phase.SKIPPED : Phase.DONE);
            }
        }
        phases[2] = Phase.DONE;
        Arc last = sectors[2];
        last.setStroke(LIT);
        last.setEffect(new DropShadow(14, GLOW));
        last.setOpacity(1);
        last.setStartAngle(startOf(2, GAP));
        last.setLength(0);
        last.setVisible(true);

        closing = new Timeline();
        closing.getKeyFrames().add(new KeyFrame(SWEEP, new KeyValue(last.lengthProperty(), lengthOf(GAP), Interpolator.EASE_OUT)));
        Duration whole = SWEEP.add(CLOSE);
        for(int i = 0; i < 3; i++) {
            Arc arc = sectors[i];
            if(i < 2) {
                //Held as they are until the sweep arrives
                closing.getKeyFrames().add(new KeyFrame(SWEEP, new KeyValue(arc.startAngleProperty(), startOf(i, GAP)),
                        new KeyValue(arc.lengthProperty(), lengthOf(GAP))));
            }
            closing.getKeyFrames().add(new KeyFrame(whole, new KeyValue(arc.startAngleProperty(), startOf(i, 0), Interpolator.EASE_BOTH),
                    new KeyValue(arc.lengthProperty(), lengthOf(0), Interpolator.EASE_BOTH)));
        }
        closing.setOnFinished(event -> then.run());
        closing.play();
    }

    /** Stops every animation, for when the splash closes */
    public void stop() {
        spin.stop();
        stopBootstrap();
        for(int i = 0; i < 3; i++) {
            stopPulse(i);
        }
        if(closing != null) {
            closing.stop();
        }
    }

    /** For tests and screenshots: the sector's arc */
    Arc sector(int i) {
        return sectors[i];
    }
}
