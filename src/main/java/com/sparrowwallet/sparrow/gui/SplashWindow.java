package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.AppServices;
import javafx.application.ConditionalFeature;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/** Use per-pixel transparency where possible, otherwise shape the Linux window itself. */
final class SplashWindow {
    private static final Logger log = LoggerFactory.getLogger(SplashWindow.class);
    private static final String OS = System.getProperty("os.name", "");

    private SplashWindow() {}

    static Stage show(Parent root, String title, boolean seeThrough) {
        Stage stage = new Stage(seeThrough ? StageStyle.TRANSPARENT : StageStyle.UNDECORATED);
        stage.setTitle(title);
        stage.setResizable(false);
        if(!seeThrough) {
            root.getStyleClass().add("splash-opaque");
        }
        Scene scene = new Scene(root);
        AppServices.addAshigaruStylesheets(scene.getStylesheets());
        scene.setFill(seeThrough ? Color.TRANSPARENT : AshigaruGui.APP_BACKGROUND);
        stage.setScene(scene);

        if(!seeThrough && isLinux(OS)) {
            //Glass exposes the native window only once shown. Keep it invisible until the corners are gone.
            stage.setOpacity(0);
            stage.show();
            try {
                long shaped = LinuxSplashShape.apply(stage);
                if(shaped != 0) {
                    unshapeWhenResized(stage, shaped);
                }
            } catch(RuntimeException | LinkageError e) {
                log.debug("Window shaping unavailable for the Linux splash", e);
            } finally {
                stage.setOpacity(1);
            }
        } else {
            stage.show();
        }
        return stage;
    }

    /**
     * The shape fits the splash at its own width. A window manager that sizes windows itself (a tiling one) makes it wider, with the logo
     * centred in it and outside the shape, so the shape comes off and the whole window shows. Growing taller is the splash's own doing:
     * the Tor recovery controls, below the logo, which the shape leaves room for.
     */
    private static void unshapeWhenResized(Stage stage, long nativeWindow) {
        double width = stage.getWidth();
        javafx.beans.value.ChangeListener<Number> listener = new javafx.beans.value.ChangeListener<>() {
            @Override
            public void changed(javafx.beans.value.ObservableValue<? extends Number> observable, Number before, Number now) {
                if(!resizedByWindowManager(width, now.doubleValue())) {
                    return;
                }
                stage.widthProperty().removeListener(this);
                try {
                    LinuxSplashShape.clear(nativeWindow);
                    log.debug("The window manager resized the splash to " + now + " wide: shape removed");
                } catch(RuntimeException | LinkageError e) {
                    log.debug("Could not remove the Linux splash's shape", e);
                }
            }
        };
        stage.widthProperty().addListener(listener);
        //It may have been resized already, before the listener was added
        listener.changed(stage.widthProperty(), width, stage.getWidth());
    }

    /** Whether the window is no longer the width it was shaped at; a pixel either way is rounding */
    static boolean resizedByWindowManager(double shapedWidth, double width) {
        return Math.abs(width - shapedWidth) > 1;
    }

    static boolean canBeSeeThrough() {
        return canBeSeeThrough(OS, Platform.isSupported(ConditionalFeature.TRANSPARENT_WINDOW),
                Platform.isSupported(ConditionalFeature.SCENE3D));
    }

    /**
     * @param transparentWindows the toolkit says it can draw see-through windows (on Linux: a compositor is running)
     * @param graphicsCard       JavaFX draws with the graphics card: 3D needs it, so it is supported exactly then
     */
    static boolean canBeSeeThrough(String osName, boolean transparentWindows, boolean graphicsCard) {
        //On Linux the accelerated renderer can paint transparent pixels black, including in the eagle's flight window.
        return transparentWindows && (!isLinux(osName) || !graphicsCard);
    }

    private static boolean isLinux(String osName) {
        return osName.toLowerCase(Locale.ROOT).contains("linux");
    }
}
