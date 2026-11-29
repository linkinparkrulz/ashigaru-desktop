package com.sparrowwallet.sparrow.gui;

import javafx.animation.Interpolator;
import javafx.animation.Transition;
import javafx.scene.Node;
import javafx.scene.effect.BlurType;
import javafx.scene.effect.DropShadow;
import javafx.scene.paint.Color;
import javafx.util.Duration;

/**
 * The splash's opening: the red circle fades in while the eagle glides in from the lower left, on a curve, banking and growing, and
 * settles into its place in the logo. The logo is two images for this, the circle and the eagle, which at rest draw it exactly. It
 * takes about a second and a quarter and waits for nothing: the startup steps run underneath it. The wings stay still; it glides.
 */
public final class SplashIntro extends Transition {
    static final Duration DURATION = Duration.millis(1200);
    /** A moment for the window to appear before anything moves */
    static final Duration DELAY = Duration.millis(120);

    /** The curve the eagle flies, as offsets in pixels from where it rests in an 88 px logo: it starts out beside the card's lower left */
    private static final double[] PATH = {-150, 150, -90, 160, -45, 60, 0, 0};
    private static final double START_SCALE = 0.35;
    /** The eagle is drawn climbing to the right; turned this far clockwise at the start, it flies level along the start of the curve */
    private static final double START_BANK = 32;
    private static final double LOGO_SIZE = 88;

    private final Node circle;
    private final Node eagle;
    private final double size;
    //The eagle is black and the card nearly so: a pale glow shows its outline on the way in, and fades as it lands on the circle
    private static final double GLOW_OPACITY = 0.7;
    private final DropShadow glow = new DropShadow(BlurType.GAUSSIAN, Color.rgb(255, 255, 255, GLOW_OPACITY), 9, 0.3, 0, 0);

    public SplashIntro(Node circle, Node eagle, double size) {
        this.circle = circle;
        this.eagle = eagle;
        this.size = size;
        setCycleDuration(DURATION);
        setDelay(DELAY);
        setInterpolator(Interpolator.LINEAR);
        setOnFinished(event -> rest());
    }

    /** Where everything is at a point in the intro */
    record Pose(double circleOpacity, double circleScale, double x, double y, double scale, double rotate, double opacity, double glow) {}

    /** The pose at time t, from 0 (start) to 1 (the logo as it rests), for an 88 px logo */
    static Pose pose(double t) {
        t = clamp(t);
        double c = easeOut(clamp(t / 0.45));
        //The eagle sets off just after the circle starts to show, fast, and slows as it comes in to land
        double u = clamp((t - 0.05) / 0.95);
        double p = 1 - Math.pow(1 - u, 2.2);
        double q = 1 - p;
        double x = q * q * q * PATH[0] + 3 * q * q * p * PATH[2] + 3 * q * p * p * PATH[4] + p * p * p * PATH[6];
        double y = q * q * q * PATH[1] + 3 * q * q * p * PATH[3] + 3 * q * p * p * PATH[5] + p * p * p * PATH[7];
        //Level at first, then a gentle bank the other way before it settles upright
        double rotate = START_BANK * q * q - 18 * p * q;
        double glow = 1 - smoothstep(0.7, 1, u);
        return new Pose(c, 0.9 + 0.1 * c, x, y, START_SCALE + (1 - START_SCALE) * p, rotate, clamp(u / 0.2), glow);
    }

    @Override
    protected void interpolate(double frac) {
        apply(pose(frac));
    }

    /** Before it plays: the circle hidden, the eagle out of sight, so the window never shows the logo and then takes it away */
    public void prepare() {
        apply(pose(0));
    }

    /** The logo as it rests, exactly: for the end of the intro, and when it is cut short */
    public void rest() {
        Pose end = pose(1);
        apply(end);
        eagle.setEffect(null);
    }

    public void skip() {
        stop();
        rest();
    }

    private void apply(Pose pose) {
        double k = size / LOGO_SIZE;
        circle.setOpacity(pose.circleOpacity());
        circle.setScaleX(pose.circleScale());
        circle.setScaleY(pose.circleScale());
        eagle.setTranslateX(pose.x() * k);
        eagle.setTranslateY(pose.y() * k);
        eagle.setScaleX(pose.scale());
        eagle.setScaleY(pose.scale());
        eagle.setRotate(pose.rotate());
        eagle.setOpacity(pose.opacity());
        if(pose.glow() > 0.001) {
            glow.setColor(Color.rgb(255, 255, 255, GLOW_OPACITY * pose.glow()));
            eagle.setEffect(glow);
        } else {
            eagle.setEffect(null);
        }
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
