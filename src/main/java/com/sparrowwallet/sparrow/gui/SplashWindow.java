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
                LinuxSplashShape.apply(stage);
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
