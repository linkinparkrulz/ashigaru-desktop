package com.sparrowwallet.sparrow.gui;

import javafx.animation.Interpolator;
import javafx.animation.Transition;
import javafx.scene.Node;
import javafx.scene.effect.BlurType;
import javafx.scene.effect.DropShadow;
import javafx.scene.paint.Color;
import javafx.scene.transform.Affine;
import javafx.util.Duration;

/**
 * The splash's opening: the red circle fades in while the eagle flies in from the lower right (the corner of the screen, when the
 * window can be see-through). It climbs with its wings beating for the
 * first half or so, then levels off and soars into its place in the logo, growing as it comes closer. The logo is two images for this, the
 * circle and the eagle, which at rest draw it exactly. It waits for nothing: the startup steps run
 * underneath it.
 *
 * <p>The eagle in the logo faces left (its head is on the left) with its wings spread along the diagonal, so it flies in head first,
 * turned to the way it is going. A wing beat is drawn by shortening its wingspan and lengthening it again, which in a silhouette seen
 * from below reads as the wings rising and falling.
 */
public final class SplashIntro extends Transition {
    /** Long enough for two unhurried wingbeats on the way in, about three quarters of a second each, before it soars */
    static final Duration DURATION = Duration.millis(2600);
    /** A moment for the window to appear before anything moves */
    static final Duration DELAY = Duration.millis(120);

    /** The way the eagle faces in the logo, from its tail to its head (in the artwork's pixels, y down): left and a little up */
    private static final double HEADING_X = -410, HEADING_Y = -35;
    /** The line of its wings, from one tip to the other, and the point between them they beat about, in the artwork's 1000 px */
    private static final double WING_ANGLE = Math.toDegrees(Math.atan2(-610, 690));
    private static final double SHOULDER_X = 520, SHOULDER_Y = 480, ARTWORK = 1000;
    /**
     * The curve the eagle flies, a cubic from where it starts to where it rests. The first control point is about two thirds of the way
     * back to the start, so it climbs up and to the left at first; the second lies behind its resting place along the way it faces in the
     * logo, so the last stretch lines up with that and it arrives level, in its place.
     */
    private static final double CLIMB_X = 0.63, CLIMB_Y = 0.66, APPROACH = 0.68;
    /** Where it starts when no start is given: below and to the right of the logo, as offsets in logo widths */
    private static final double DEFAULT_START_X = 3.64, DEFAULT_START_Y = 2.84;
    private static final double START_SCALE = 0.35;
    /** Wing beats while it climbs, and how far the wingspan shortens at the top of a beat */
    private static final int BEATS = 3;
    private static final double BEAT_DEPTH = 0.42;
    /** Up to here it flaps (three beats of about a third of a second each); from here it soars */
    static final double FLAP_UNTIL = 0.6;

    private final Node circle;
    private final Node eagle;
    private final double size;
    private final double startX, startY;
    private final Affine wings = new Affine();
    private Runnable onLanded = () -> {};
    /** Whether the wing beats are drawn by changing the wingspan: not for an eagle whose own wings move (SplashRealEagle) */
    private boolean drawnWingbeats = true;
    /** Told where the intro is, from 0 to 1, as it plays, so a flying eagle of frames can follow it */
    private java.util.function.DoubleConsumer onProgress = t -> {};
    //A soft rim keeps the black silhouette visible against dark desktops while it flies in.
    private static final double GLOW_OPACITY = 0.46;
    private final DropShadow glow = new DropShadow(BlurType.GAUSSIAN, Color.rgb(255, 255, 255, GLOW_OPACITY), 9, 0.12, 0, 0);

    /** An intro within the logo's own window: the eagle starts below and to its right */
    public SplashIntro(Node circle, Node eagle, double size) {
        this(circle, eagle, size, DEFAULT_START_X * size, DEFAULT_START_Y * size);
    }

    /**
     * @param size   the logo's width
     * @param startX where the eagle's centre starts, as an offset in pixels from where it rests (right is positive)
     * @param startY likewise, down being positive
     */
    public SplashIntro(Node circle, Node eagle, double size, double startX, double startY) {
        this.circle = circle;
        this.eagle = eagle;
        this.size = size;
        this.startX = startX;
        this.startY = startY;
        eagle.getTransforms().add(wings);
        setCycleDuration(DURATION);
        setDelay(DELAY);
        setInterpolator(Interpolator.LINEAR);
        setOnFinished(event -> {
            rest();
            onLanded.run();
        });
    }

    public void setDrawnWingbeats(boolean drawnWingbeats) {
        this.drawnWingbeats = drawnWingbeats;
    }

    public void setOnProgress(java.util.function.DoubleConsumer onProgress) {
        this.onProgress = onProgress == null ? t -> {} : onProgress;
    }

    /** What happens once the eagle has landed: not when the intro is skipped */
    public void setOnLanded(Runnable onLanded) {
        this.onLanded = onLanded;
    }

    /**
     * Where everything is at a point in the intro
     *
     * @param span the eagle's wingspan, 1 as drawn: less while a wing beat lifts its wings
     */
    record Pose(double circleOpacity, double circleScale, double x, double y, double scale, double rotate, double span, double opacity,
                double glow) {}

    /** The pose at time t for an 88 px logo, the eagle starting at the default place */
    static Pose pose(double t) {
        return pose(t, DEFAULT_START_X * 88, DEFAULT_START_Y * 88, 88);
    }

    /** The pose at time t, from 0 (start) to 1 (the logo as it rests); x and y are offsets in pixels from where the eagle rests */
    static Pose pose(double t, double startX, double startY, double size) {
        double length = Math.hypot(HEADING_X, HEADING_Y);
        //On the shorter in-ring flight the approach must also be shorter or the eagle turns back on itself.
        double approach = Math.min(APPROACH * size, startX * 0.45);
        double[] PATH = {startX, startY, CLIMB_X * startX, CLIMB_Y * startY, -approach * HEADING_X / length,
                -approach * HEADING_Y / length, 0, 0};
        t = clamp(t);
        double c = easeOut(clamp(t / 0.4));
        //The eagle sets off just after the circle starts to show, and slows as it comes in to land
        double u = flight(t);
        double p = 1 - Math.pow(1 - u, 1.7);
        double q = 1 - p;
        double x = q * q * q * PATH[0] + 3 * q * q * p * PATH[2] + 3 * q * p * p * PATH[4] + p * p * p * PATH[6];
        double y = q * q * q * PATH[1] + 3 * q * q * p * PATH[3] + 3 * q * p * p * PATH[5] + p * p * p * PATH[7];
        //Turned to the way it is flying: nose up while it climbs, level as it soars in
        double dx = q * q * (PATH[2] - PATH[0]) + 2 * q * p * (PATH[4] - PATH[2]) + p * p * (PATH[6] - PATH[4]);
        double dy = q * q * (PATH[3] - PATH[1]) + 2 * q * p * (PATH[5] - PATH[3]) + p * p * (PATH[7] - PATH[5]);
        double rotate = Math.toDegrees(Math.atan2(dy, dx) - Math.atan2(HEADING_Y, HEADING_X));
        rotate = rotate > 180 ? rotate - 360 : rotate < -180 ? rotate + 360 : rotate;
        //The wing beats, fading out as the flapping half ends so the wings come to rest spread, without a jolt
        double beat = 0.5 - 0.5 * Math.cos(2 * Math.PI * BEATS * Math.min(u, FLAP_UNTIL) / FLAP_UNTIL);
        double span = 1 - BEAT_DEPTH * (1 - smoothstep(FLAP_UNTIL * 0.6, FLAP_UNTIL, u)) * beat;
        double glow = 1 - smoothstep(0.7, 1, u);
        return new Pose(c, 0.9 + 0.1 * c, x, y, START_SCALE + (1 - START_SCALE) * p, rotate, span, clamp(u / 0.15), glow);
    }

    @Override
    protected void interpolate(double frac) {
        apply(pose(frac, startX, startY, size));
        onProgress.accept(frac);
    }

    /** Before it plays: the circle hidden, the eagle out of sight, so the window never shows the logo and then takes it away */
    public void prepare() {
        apply(pose(0, startX, startY, size));
        onProgress.accept(0);
    }

    /** The logo as it rests, exactly: for the end of the intro, and when it is cut short */
    public void rest() {
        apply(pose(1, startX, startY, size));
        onProgress.accept(1);
        //Exactly as drawn, with no rounding left over from the curve
        eagle.setRotate(0);
        wings.setToIdentity();
        eagle.setEffect(null);
    }

    public void skip() {
        stop();
        rest();
    }

    /** Takes this intro's wing transform off the eagle, so that another intro can fly the same eagle */
    void release() {
        eagle.getTransforms().remove(wings);
    }

    private void apply(Pose pose) {
        circle.setOpacity(pose.circleOpacity());
        circle.setScaleX(pose.circleScale());
        circle.setScaleY(pose.circleScale());
        eagle.setTranslateX(pose.x());
        eagle.setTranslateY(pose.y());
        eagle.setScaleX(pose.scale());
        eagle.setScaleY(pose.scale());
        eagle.setRotate(pose.rotate());
        //The wingspan, shortened along the line of the wings about the point between them
        double px = SHOULDER_X / ARTWORK * size, py = SHOULDER_Y / ARTWORK * size;
        Affine span = new Affine();
        span.appendTranslation(px, py);
        span.appendRotation(WING_ANGLE);
        span.appendScale(drawnWingbeats ? pose.span() : 1, 1);
        span.appendRotation(-WING_ANGLE);
        span.appendTranslation(-px, -py);
        wings.setToTransform(span);
        eagle.setOpacity(pose.opacity());
        if(pose.glow() > 0.001) {
            glow.setColor(Color.rgb(255, 255, 255, GLOW_OPACITY * pose.glow()));
            eagle.setEffect(glow);
        } else {
            eagle.setEffect(null);
        }
    }

    /** How far through its flight the eagle is at time t, 0 to 1: it sets off just after the circle starts to show */
    static double flight(double t) {
        return clamp((clamp(t) - 0.04) / 0.96);
    }

    private static double easeOut(double x) {
        double r = 1 - x;
        return 1 - r * r * r;
    }

    private static double smoothstep(double from, double to, double x) {
        double s = clamp((x - from) / (to - from));
        return s * s * (3 - 2 * s);
    }

    private static double clamp(double x) {
        return Math.max(0, Math.min(1, x));
    }
}
