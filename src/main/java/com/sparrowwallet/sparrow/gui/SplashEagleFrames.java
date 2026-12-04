package com.sparrowwallet.sparrow.gui;

import javafx.scene.Node;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The splash's eagle with its wings really beating. The frames are the logo's own silhouette in motion, from the tester's animation of the
 * logo: one full wingbeat, from the logo's pose, the lower wing sweeping down and the upper folding in, and back to the logo's pose. While
 * the eagle flaps it plays that beat twice, faster than the clip; when it levels out to soar it is the logo's eagle itself, and once it has
 * landed it beats its wings a third time, slower, on the logo.
 * {@link SplashIntro} moves it along the flight; this only chooses the frame.
 *
 * <p>The default. -Dashigaru.splash=classic (or ASHIGARU_SPLASH=classic) gives the earlier eagle, whose wingbeats were drawn by shortening
 * the still silhouette's wingspan, for comparison.
 *
 * <p>The frames (image/splash-eagle-beat) were cut out of the clip's frames 15 to 107, every fourth one: each pixel's darkness against the
 * logo's red or white behind it gives the eagle's alpha. The clip's circle fills its frame, so scaling it to the logo's 1000 px places the eagle
 * exactly; at rest it covers the logo's eagle to 99%.
 */
final class SplashEagleFrames {
    static final int FRAMES = 24;
    static final String PROPERTY = "ashigaru.splash";
    /** Beats while the eagle flaps: the clip's one beat, played twice */
    static final int BEATS = 2;

    private final List<Image> frames = new ArrayList<>();
    private final Image rest;
    private final ImageView view = new ImageView();
    private Image shown;

    /** Whether the beating eagle is used: unless the earlier, drawn wingbeats were asked for */
    static boolean chosen() {
        String choice = System.getProperty(PROPERTY, System.getenv("ASHIGARU_SPLASH"));
        return choice == null || !choice.trim().toLowerCase(Locale.ROOT).equals("classic");
    }

    /**
     * @param size the logo's width
     * @param rest the logo's eagle, which it is when not beating its wings
     */
    SplashEagleFrames(double size, Image rest) {
        this.rest = rest;
        for(int i = 0; i < FRAMES; i++) {
            //In the background, so the splash window's first paint does not wait for them
            frames.add(new Image(SplashEagleFrames.class.getResource(String.format(Locale.ROOT, "/image/splash-eagle-beat/frame-%02d.png", i)).toExternalForm(),
                    size * 2, size * 2, true, true, true));
        }
        view.setFitWidth(size);
        view.setFitHeight(size);
        view.setPreserveRatio(true);
        view.setSmooth(true);
        view.setMouseTransparent(true);
        show(0);
    }

    Node node() {
        return view;
    }

    /** The logo's eagle, at rest */
    Image restImage() {
        return rest;
    }

    /** Where the intro is, from 0 to 1 */
    void show(double t) {
        int frame = frame(SplashIntro.flight(t));
        Image image = frame < 0 ? rest : frames.get(frame);
        //A frame still loading is skipped: the one before stays up
        if(image != shown && (image == rest || image.getProgress() >= 1 && !image.isError())) {
            view.setImage(image);
            shown = image;
        }
    }

    /** The third beat, in place once the eagle has landed: slower than in flight, as it settles on the logo */
    static final javafx.util.Duration LANDED_BEAT = javafx.util.Duration.millis(1300);

    /**
     * One wingbeat on the logo itself, drawn in {@code eagle} (the splash's own eagle), which is back in the logo's pose when it ends. The
     * frames still loading by then are left out.
     */
    javafx.animation.Animation beatOn(ImageView eagle) {
        javafx.animation.Timeline beat = new javafx.animation.Timeline();
        double step = LANDED_BEAT.toMillis() / FRAMES;
        for(int i = 0; i < FRAMES; i++) {
            Image frame = frames.get(i);
            beat.getKeyFrames().add(new javafx.animation.KeyFrame(javafx.util.Duration.millis(i * step), e -> {
                if(frame.getProgress() >= 1 && !frame.isError()) {
                    eagle.setImage(frame);
                }
            }));
        }
        beat.getKeyFrames().add(new javafx.animation.KeyFrame(LANDED_BEAT, e -> eagle.setImage(rest)));
        return beat;
    }

    /** The frame for a point in the flight, or -1 for the logo's own pose: before it sets off, and once it soars */
    static int frame(double flight) {
        if(flight <= 0 || flight >= SplashIntro.FLAP_UNTIL) {
            return -1;
        }
        double beat = flight / SplashIntro.FLAP_UNTIL * BEATS;
        return Math.min(FRAMES - 1, (int)((beat - Math.floor(beat)) * FRAMES));
    }
}
