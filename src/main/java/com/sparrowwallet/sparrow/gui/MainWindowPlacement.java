package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.io.Config;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.geometry.Rectangle2D;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.util.List;

/**
 * Where the main window opens and how it stays on screen.
 *
 * <p>It reopens where it was left, at the size it was left, maximized if it was, as long as the screen it was on is
 * still there. Before, every launch opened at the same fixed size, which on a large monitor is a small window in the
 * middle of it.
 *
 * <p>On X11 window managers such as Cinnamon's Muffin the title bar is added after the window is shown, and JavaFX only
 * learns its height then. A window fitted to the screen before that is one title bar too tall: its bottom, with Tools and
 * Settings, ends up under the panel. So the window is fitted again whenever its decorated size settles in the first
 * moments after it opens.
 */
public final class MainWindowPlacement {
    /** How long after opening the window is fitted again as the window manager decorates and places it */
    private static final Duration SETTLE = Duration.seconds(3);
    /** How much of the title bar must be on a screen for the saved place to be used: enough to grab it and move the window */
    private static final double GRAB_WIDTH = 120;

    private MainWindowPlacement() {}

    /**
     * The saved window bounds to reopen at, fitted to the screen whose usable area holds the top of the window, or null
     * when nothing was saved or no screen holds it any more (a monitor that has been unplugged).
     */
    static Rectangle2D restorable(Double x, Double y, Double width, Double height, List<Rectangle2D> screens,
                                  double minWidth, double minHeight) {
        if(!usable(x) || !usable(y) || !usable(width) || !usable(height) || width <= 0 || height <= 0) {
            return null;
        }
        double grab = Math.min(GRAB_WIDTH, width);
        Rectangle2D screen = screens.stream()
                .filter(s -> s.contains(x + width / 2, y + 1) || s.contains(x + grab / 2, y + 1))
                .findFirst().orElse(null);
        if(screen == null) {
            return null;
        }
        double w = Math.min(Math.max(width, Math.min(minWidth, screen.getWidth())), screen.getWidth());
        double h = Math.min(Math.max(height, Math.min(minHeight, screen.getHeight())), screen.getHeight());
        double fx = Math.max(screen.getMinX(), Math.min(x, screen.getMaxX() - w));
        double fy = Math.max(screen.getMinY(), Math.min(y, screen.getMaxY() - h));
        return new Rectangle2D(fx, fy, w, h);
    }

    private static boolean usable(Double value) {
        return value != null && !value.isNaN() && !value.isInfinite();
    }

    /** Puts the window where it was left, before it is shown, and starts remembering where it is left this time */
    public static void restore(Stage stage) {
        Config config = Config.get();
        List<Rectangle2D> screens = Screen.getScreens().stream().map(Screen::getVisualBounds).toList();
        Rectangle2D saved = restorable(config.getAppX(), config.getAppY(), config.getAppWidth(), config.getAppHeight(),
                screens, stage.getMinWidth(), stage.getMinHeight());
        if(saved != null) {
            stage.setX(saved.getMinX());
            stage.setY(saved.getMinY());
            stage.setWidth(saved.getWidth());
            stage.setHeight(saved.getHeight());
        }
        if(saved != null && config.isAppMaximized()) {
            //Asked for before the window is shown, X11 window managers drop it: ask once it is on screen
            stage.showingProperty().addListener(new javafx.beans.value.ChangeListener<>() {
                @Override
                public void changed(javafx.beans.value.ObservableValue<? extends Boolean> obs, Boolean was, Boolean is) {
                    if(is) {
                        stage.showingProperty().removeListener(this);
                        Platform.runLater(() -> stage.setMaximized(true));
                    }
                }
            });
        }
        track(stage);
    }

    //The window's last size and place while neither maximized nor minimised: what to reopen at and to come back to
    private static Rectangle2D normalBounds;

    private static void track(Stage stage) {
        InvalidationListener remember = obs -> {
            if(stage.isShowing() && !stage.isMaximized() && !stage.isIconified() && !stage.isFullScreen()) {
                Rectangle2D now = new Rectangle2D(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
                //A maximize can report the new size a moment before the window says it is maximized. Look again once
                //that has settled, so the maximized size is not taken for the size to come back to.
                Platform.runLater(() -> {
                    if(!stage.isMaximized() && !stage.isIconified() && !stage.isFullScreen()) {
                        normalBounds = now;
                    }
                });
            }
        };
        stage.xProperty().addListener(remember);
        stage.yProperty().addListener(remember);
        stage.widthProperty().addListener(remember);
        stage.heightProperty().addListener(remember);
    }

    /** Saves where the window is, for the next launch */
    public static void save(Stage stage) {
        Config config = Config.get();
        Rectangle2D bounds = normalBounds;
        //A window that was never shown (quit from a startup dialog) has NaN bounds: nothing to save then
        if(bounds == null && !stage.isMaximized() && usable(stage.getX()) && usable(stage.getY())
                && usable(stage.getWidth()) && usable(stage.getHeight())) {
            bounds = new Rectangle2D(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
        }
        if(bounds != null) {
            config.setAppBounds(bounds.getMinX(), bounds.getMinY(), bounds.getWidth(), bounds.getHeight());
        }
        config.setAppMaximized(stage.isMaximized());
    }

    /**
     * Lowers the minimum size, once the title bar's size is known, so the window manager still offers maximize on a small
     * screen. Muffin (Cinnamon) and Mutter take maximize away from a window whose minimum fills the usable area, and after a
     * modal dialog has been over the window Muffin measures that with the title bar counted twice: on a 1366 x 768 laptop
     * the 1280 x 800 minimum, capped to the screen, left the window with no maximize button at all.
     */
    static void keepMaximizeAvailable(Stage stage) {
        if(stage.getScene() == null) {
            return;
        }
        double decorationHeight = stage.getHeight() - stage.getScene().getHeight();
        double decorationWidth = stage.getWidth() - stage.getScene().getWidth();
        if(decorationHeight <= 0 && decorationWidth <= 0) {
            //Not decorated yet: the window manager has not said how large its title bar is
            return;
        }
        Rectangle2D usable = Screen.getScreensForRectangle(stage.getX(), stage.getY(), 1, 1).stream().findFirst()
                .orElse(Screen.getPrimary()).getVisualBounds();
        double maxMinHeight = usable.getHeight() - Math.max(0, decorationHeight) - 1;
        double maxMinWidth = usable.getWidth() - Math.max(0, decorationWidth) - 1;
        if(stage.getMinHeight() > maxMinHeight) {
            stage.setMinHeight(maxMinHeight);
        }
        if(stage.getMinWidth() > maxMinWidth) {
            stage.setMinWidth(maxMinWidth);
        }
    }

    /**
     * Fits the window to the screen now, and again each time its decorated size or place changes while the window manager
     * is still decorating and placing it. Call right after the window is shown.
     */
    public static void keepOnScreenWhileSettling(Stage stage) {
        Runnable fit = () -> {
            if(!stage.isMaximized() && !stage.isFullScreen() && !stage.isIconified()) {
                keepMaximizeAvailable(stage);
                AppServices.clampToScreen(stage);
            }
        };
        fit.run();
        InvalidationListener refit = obs -> Platform.runLater(fit);
        stage.widthProperty().addListener(refit);
        stage.heightProperty().addListener(refit);
        stage.xProperty().addListener(refit);
        stage.yProperty().addListener(refit);
        PauseTransition settled = new PauseTransition(SETTLE);
        settled.setOnFinished(e -> {
            stage.widthProperty().removeListener(refit);
            stage.heightProperty().removeListener(refit);
            stage.xProperty().removeListener(refit);
            stage.yProperty().removeListener(refit);
            fit.run();
        });
        settled.play();
    }
}
