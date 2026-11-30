package com.sparrowwallet.sparrow.gui;

import javafx.scene.Node;
import javafx.scene.effect.ColorAdjust;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A prototype of the splash with a real eagle: it flies in from a video, its own wings beating and then gliding, and as it reaches the
 * logo it darkens to a silhouette and dissolves into the logo's own eagle. It flies the same path as the drawn eagle ({@link SplashIntro}),
 * which moves it; this only chooses the frame and how dark it is. Chosen with -Dashigaru.splash=real or ASHIGARU_SPLASH=real, so the two
 * can be compared; the drawn eagle stays the default.
 *
 * <p>The frames (image/splash-real-eagle) were cut out of the tester's clip of a white-tailed eagle: frames 49 to 121, every second one,
 * keyed against the clip's blue forest by colour and laid on a 630 px square at the logo's scale, the gliding wingspan matching the logo
 * eagle's and centred where it sits.
 */
final class SplashRealEagle {
    static final int FRAMES = 37;
    static final String PROPERTY = "ashigaru.splash";

    private final List<Image> frames = new ArrayList<>();
    private final ImageView real = new ImageView();
    private final ImageView silhouette;
    private final ColorAdjust dark = new ColorAdjust();
    private final StackPane node;
    private int shown = -1;

    /** Whether this splash was chosen for this run */
    static boolean chosen() {
        String choice = System.getProperty(PROPERTY, System.getenv("ASHIGARU_SPLASH"));
        return choice != null && choice.trim().toLowerCase(Locale.ROOT).equals("real");
    }

    /**
     * @param size              the logo's width
     * @param silhouetteImage   the logo's eagle, which the real one becomes as it lands
     */
    SplashRealEagle(double size, Image silhouetteImage) {
        for(int i = 0; i < FRAMES; i++) {
            //Loaded in the background: decoding them all first held up the splash window's first paint
            frames.add(new Image(SplashRealEagle.class.getResource(String.format(Locale.ROOT, "/image/splash-real-eagle/frame-%02d.png", i)).toExternalForm(),
                    size * 1.5, size * 1.5, true, true, true));
        }
        real.setFitWidth(size);
        real.setFitHeight(size);
        real.setSmooth(true);
        real.setEffect(dark);
        silhouette = new ImageView(silhouetteImage);
        silhouette.setFitWidth(size);
        silhouette.setFitHeight(size);
        silhouette.setPreserveRatio(true);
        silhouette.setSmooth(true);
        node = new StackPane(real, silhouette);
        node.setMinSize(size, size);
        node.setPrefSize(size, size);
        node.setMaxSize(size, size);
        node.setMouseTransparent(true);
        show(0);
    }

    /** What flies: the real eagle with the silhouette it becomes, one on the other */
    Node node() {
        return node;
    }

    /** Where the intro is, from 0 to 1 */
    void show(double t) {
        t = Math.max(0, Math.min(1, t));
        int frame = Math.min(FRAMES - 1, (int)(t * FRAMES));
        //A frame still loading is skipped: the one before stays up
        if(frame != shown && frames.get(frame).getProgress() >= 1 && !frames.get(frame).isError()) {
            real.setImage(frames.get(frame));
            shown = frame;
        }
        //Into the logo's colours: dark from about two thirds of the way, then the logo's own eagle in its place as it lands
        dark.setBrightness(-darkness(t));
        double swap = swap(t);
        real.setOpacity(1 - swap);
        silhouette.setOpacity(swap);
    }

    static double darkness(double t) {
        return smoothstep(0.55, 0.82, t);
    }

    static double swap(double t) {
        return smoothstep(0.8, 0.97, t);
    }

    private static double smoothstep(double from, double to, double x) {
        double s = Math.max(0, Math.min(1, (x - from) / (to - from)));
        return s * s * (3 - 2 * s);
    }
}
