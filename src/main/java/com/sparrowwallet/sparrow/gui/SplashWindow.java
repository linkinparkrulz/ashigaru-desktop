package com.sparrowwallet.sparrow.gui;

import javafx.application.ConditionalFeature;
import javafx.application.Platform;

import java.util.Locale;

/** Whether the splash can be the logo alone, in a see-through window, or needs a dark square around it */
final class SplashWindow {
    private SplashWindow() {}

    static boolean canBeSeeThrough() {
        return canBeSeeThrough(System.getProperty("os.name", ""), Platform.isSupported(ConditionalFeature.TRANSPARENT_WINDOW),
                Platform.isSupported(ConditionalFeature.SCENE3D));
    }

    /**
     * @param transparentWindows the toolkit says it can draw see-through windows (on Linux: a compositor is running)
     * @param graphicsCard       JavaFX draws with the graphics card: 3D needs it, so it is supported exactly then
     */
    static boolean canBeSeeThrough(String osName, boolean transparentWindows, boolean graphicsCard) {
        if(!transparentWindows) {
            return false;
        }
        //On Linux, JavaFX's graphics-card renderer draws a see-through window's clear parts black: only its software renderer, which
        //Ashigaru uses there unless told otherwise, draws them clear. Asked for the graphics card, the splash keeps a dark square instead.
        return !osName.toLowerCase(Locale.ROOT).contains("linux") || !graphicsCard;
    }
}
