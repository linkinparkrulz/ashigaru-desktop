package com.sparrowwallet.sparrow.gui;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.*;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.geometry.Bounds;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.ResourceBundle;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The startup splash: the logo alone, in a round see-through window. The eagle flies in from the corner of the screen and lands on the
 * circle, and the ring around it shows how startup is going (see {@link SplashRing}): Tor, then the server, each pulsing while under way
 * and lit once done, then the last sector sweeps round and the circle closes as the workspace opens.
 *
 * <p>It listens to what the application already broadcasts while starting (Tor bootstrap, the server connection) rather than animating
 * regardless. There is no status line: what it would say is spoken to screen readers instead, as the window's accessible text.
 */
public class AshigaruSplashController implements Initializable {
    private static final Logger log = LoggerFactory.getLogger(AshigaruSplashController.class);

    /** Tor reports bootstrap progress in its own log lines */
    private static final Pattern BOOTSTRAPPED = Pattern.compile("Bootstrapped (\\d{1,3})%");

    /** The logo's width, the square the logo and its ring are drawn in, and the ring */
    static final double LOGO = 420;
    static final double ORB = 500;
    static final double RING_RADIUS = 230;
    static final double RING_STROKE = 8;
    /** How far beyond the screen's corner the eagle sets off, so it flies in rather than appearing */
    static final double OFF_SCREEN = 60;

    @FXML private VBox splashRoot;
    @FXML private StackPane orb;
    @FXML private ImageView logoCircle;
    @FXML private ImageView logoEagle;
    @FXML private VBox failureBox;
    @FXML private Label failureLabel;

    private SplashRing ring;
    private SplashIntro intro;
    /** The see-through window the eagle crosses the screen in, from the corner to the logo; closed when it lands */
    private Stage flight;
    /** The eagle with beating wings (the default), and the eagle while it flies within the splash's own window */
    private SplashEagleFrames beatingEagle;
    private javafx.animation.Animation landedBeat;
    private Node inOrb;
    private boolean landed = true;
    private final List<Runnable> afterLanding = new ArrayList<>();
    private boolean finishing;
    private Runnable onOpenNow;
    private volatile boolean stopped;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        ring = new SplashRing(ORB, RING_RADIUS, RING_STROKE);
        orb.getChildren().add(0, ring);
        //Keep the ring concentric with the circle as it grows into place.
        ring.opacityProperty().bind(logoCircle.opacityProperty());
        ring.scaleXProperty().bind(logoCircle.scaleXProperty());
        ring.scaleYProperty().bind(logoCircle.scaleYProperty());
        logoCircle.setOpacity(0);
        logoEagle.setOpacity(0);
        splashRoot.setAccessibleText("Ashigaru is starting");
        //Its frames start loading now, before the window shows
        if(SplashEagleFrames.chosen()) {
            beatingEagle = new SplashEagleFrames(LOGO, logoEagle.getImage());
        }
        EventManager.get().register(this);
    }

    /** What "Open without waiting" does: the caller reveals the main window straight away. */
    public void setOnOpenNow(Runnable onOpenNow) {
        this.onOpenNow = onOpenNow;
    }

    /**
     * Plays the intro, once the splash window is showing. With a see-through window the eagle sets off from the corner of the screen,
     * crossing it in a window of its own; otherwise it swoops in within the ring. Startup carries on under it.
     */
    public void playIntro(Stage splash, boolean seeThrough) {
        ring.startOrbit();
        landed = false;
        try {
            if(seeThrough) {
                intro = flyAcrossScreen(splash);
            }
        } catch(Exception e) {
            log.debug("Could not fly the eagle in across the screen", e);
            closeFlight();
            intro = null;
        }
        if(intro == null) {
            playInOrb(0);
            return;
        }
        intro.setOnLanded(this::land);
        intro.prepare();
        intro.play();
    }

    /** The eagle swoops in within the ring, from {@code from} of the way through the intro (0 to 1) */
    private void playInOrb(double from) {
        Node eagle = logoEagle;
        if(beatingEagle != null) {
            eagle = flier();
            orb.getChildren().add(eagle);
            inOrb = eagle;
        }
        intro = intro(eagle, LOGO * 0.29, LOGO * 0.22);
        intro.setOnLanded(this::land);
        intro.prepare();
        if(from > 0) {
            intro.jumpTo(SplashIntro.DURATION.multiply(from));
        }
        intro.play();
    }

    /**
     * The window the eagle crosses the screen in did not stay where it was put, or the splash moved from under it: a tiling window
     * manager (Hyprland, sway, i3) gave one of them a place and size of its own. The eagle would fly in a tile beside the logo, so it
     * carries on within the ring instead, from as far as it had got.
     */
    private void abandonCrossing() {
        if(flight == null || intro == null || stopped) {
            return;
        }
        double from = Math.min(1, Math.max(0, intro.getCurrentTime().toMillis() / SplashIntro.DURATION.toMillis()));
        log.debug("The window manager placed the splash's windows itself: the eagle flies in within the ring");
        intro.setOnLanded(() -> {});
        intro.stop();
        intro.release();
        closeFlight();
        playInOrb(from);
    }

    /** Whether a window is not where it was put, or not the size it was given; a pixel either way is rounding */
    static boolean moved(double x, double y, double width, double height, double wantedX, double wantedY, double wantedWidth, double wantedHeight) {
        return Math.abs(x - wantedX) > 1 || Math.abs(y - wantedY) > 1 || Math.abs(width - wantedWidth) > 1 || Math.abs(height - wantedHeight) > 1;
    }

    private SplashIntro flyAcrossScreen(Stage splash) {
        Bounds logo = logoCircle.localToScreen(logoCircle.getLayoutBounds());
        double centreX = logo.getCenterX(), centreY = logo.getCenterY();
        List<Screen> screens = Screen.getScreensForRectangle(centreX, centreY, 1, 1);
        Rectangle2D screen = (screens.isEmpty() ? Screen.getPrimary() : screens.get(0)).getVisualBounds();

        //From the splash's top left to the screen's bottom right corner: the eagle's whole way, and nothing more
        double left = Math.min(splash.getX(), screen.getMinX() + screen.getWidth() / 2);
        double top = Math.min(splash.getY(), screen.getMinY() + screen.getHeight() / 2);
        double width = screen.getMaxX() - left, height = screen.getMaxY() - top;
        if(width < ORB || height < ORB) {
            return null;
        }

        Node eagle = flier();
        eagle.setLayoutX(centreX - LOGO / 2 - left);
        eagle.setLayoutY(centreY - LOGO / 2 - top);
        Pane sky = new Pane(eagle);
        sky.setStyle("-fx-background-color: transparent;");
        sky.setMouseTransparent(true);
        Scene scene = new Scene(sky, width, height, Color.TRANSPARENT);

        flight = new Stage(StageStyle.TRANSPARENT);
        flight.initOwner(splash);
        flight.setScene(scene);
        flight.setX(left);
        flight.setY(top);
        SplashIntro crossing = intro(eagle, screen.getMaxX() + OFF_SCREEN - centreX, screen.getMaxY() + OFF_SCREEN - centreY);
        crossing.prepare();
        flight.show();
        watchPlacement(flight, left, top, width, height);
        watchPlacement(splash, splash.getX(), splash.getY(), splash.getWidth(), splash.getHeight());
        return crossing;
    }

    /** Until the eagle lands, the crossing is given up if the window does not keep the place and size it has now */
    private void watchPlacement(Stage window, double x, double y, double width, double height) {
        Stage crossing = flight;
        javafx.beans.InvalidationListener check = new javafx.beans.InvalidationListener() {
            @Override
            public void invalidated(javafx.beans.Observable observable) {
                if(flight != crossing) {
                    unwatch(window, this);
                } else if(moved(window.getX(), window.getY(), window.getWidth(), window.getHeight(), x, y, width, height)) {
                    unwatch(window, this);
                    abandonCrossing();
                }
            }
        };
        window.xProperty().addListener(check);
        window.yProperty().addListener(check);
        window.widthProperty().addListener(check);
        window.heightProperty().addListener(check);
    }

    private static void unwatch(Stage window, javafx.beans.InvalidationListener check) {
        window.xProperty().removeListener(check);
        window.yProperty().removeListener(check);
        window.widthProperty().removeListener(check);
        window.heightProperty().removeListener(check);
    }

    /**
     * The eagle that flies in: the logo's silhouette with its wings beating (SplashEagleFrames), or with -Dashigaru.splash=classic the
     * still silhouette, its wingbeats drawn by SplashIntro. Either is the logo's width, so it lands exactly on the logo.
     */
    private Node flier() {
        if(beatingEagle != null) {
            return beatingEagle.node();
        }
        ImageView eagle = new ImageView(logoEagle.getImage());
        eagle.setFitWidth(LOGO);
        eagle.setFitHeight(LOGO);
        eagle.setPreserveRatio(true);
        eagle.setSmooth(true);
        return eagle;
    }

    private SplashIntro intro(Node eagle, double startX, double startY) {
        SplashIntro flight = new SplashIntro(logoCircle, eagle, LOGO, startX, startY);
        if(beatingEagle != null) {
            //Its own wings beat in the frames, and the frames follow the flight
            flight.setDrawnWingbeats(false);
            flight.setOnProgress(beatingEagle::show);
        }
        return flight;
    }

    /** The eagle is on the logo: from now on it is the splash's own, and the window it crossed the screen in goes */
    private void land() {
        logoEagle.setOpacity(1);
        if(inOrb != null) {
            orb.getChildren().remove(inOrb);
            inOrb = null;
        }
        //The window it crossed the screen in goes a moment later: closed at once, it went before the splash had drawn its own eagle, and the
        //eagle blinked out for a frame as it landed. The two are in the same place, so for that moment they draw as one
        Stage crossed = flight;
        flight = null;
        if(crossed != null) {
            javafx.animation.PauseTransition later = new javafx.animation.PauseTransition(javafx.util.Duration.millis(150));
            later.setOnFinished(e -> crossed.close());
            later.play();
        }
        //A third wingbeat on the logo itself, then it has landed: the ring closes and the workspace opens only after it, so it is never cut short
        if(beatingEagle != null && !stopped) {
            landedBeat = beatingEagle.beatOn(logoEagle);
            landedBeat.setOnFinished(e -> settle());
            landedBeat.play();
        } else {
            settle();
        }
    }

    /** The eagle is at rest on the logo */
    private void settle() {
        landedBeat = null;
        landed = true;
        List<Runnable> waiting = new ArrayList<>(afterLanding);
        afterLanding.clear();
        waiting.forEach(Runnable::run);
    }

    private void closeFlight() {
        if(flight != null) {
            flight.close();
            flight = null;
        }
    }

    /**
     * Startup is done: the last sector sweeps round and the circle closes, then {@code then} runs (the main window opens). Once the eagle
     * has landed, so the intro is never cut short.
     */
    public void finish(Runnable then) {
        if(finishing || stopped) {
            return;
        }
        finishing = true;
        Runnable fulfil = () -> ring.fulfil(then);
        if(landed) {
            fulfil.run();
        } else {
            afterLanding.add(fulfil);
        }
    }

    private void showFailure(String message) {
        failureLabel.setText(message);
        failureBox.setVisible(message != null);
        failureBox.setManaged(message != null);
        Window window = splashRoot.getScene() == null ? null : splashRoot.getScene().getWindow();
        if(window != null) {
            window.sizeToScene();
        }
    }

    @FXML
    private void onOpenNow() {
        if(onOpenNow != null) {
            onOpenNow.run();
        }
    }

    @FXML
    private void onRetryTor() {
        if(AppServices.get().restartTor()) {
            showFailure(null);
            ring.setTor(SplashRing.Phase.ACTIVE);
            setStatus("Restarting Tor");
        } else {
            showFailure("Tor could not be restarted from here. Open the app and check Settings, Server.");
        }
    }

    /**
     * Called when the main window takes over. Unregistering matters: the splash stage is closed immediately afterwards, and a subscriber
     * left registered would keep posting into discarded nodes for the life of the application.
     */
    public void stop() {
        if(!stopped) {
            stopped = true;
            if(intro != null) {
                intro.skip();
            }
            if(landedBeat != null) {
                landedBeat.stop();
                logoEagle.setImage(beatingEagle.restImage());
            }
            if(inOrb != null) {
                orb.getChildren().remove(inOrb);
                inOrb = null;
                logoEagle.setOpacity(1);
            }
            closeFlight();
            ring.stop();
            try {
                EventManager.get().unregister(this);
            } catch(Exception e) {
                log.debug("Could not unregister splash from the event bus", e);
            }
        }
    }

    /** What startup is doing, in words: for screen readers, as the splash has no status line */
    public void setStatus(String message) {
        onFx(() -> splashRoot.setAccessibleText(message));
    }

    @Subscribe
    public void torStatus(TorStatusEvent event) {
        if(event instanceof TorFailedStatusEvent) {
            onFx(() -> {
                ring.setTor(SplashRing.Phase.FAILED);
                showFailure(event.getStatus());
                splashRoot.setAccessibleText("Tor failed to start");
            });
            return;
        }
        if(event instanceof TorReadyStatusEvent || event instanceof TorExternalStatusEvent) {
            onFx(() -> {
                ring.setTor(SplashRing.Phase.DONE);
                splashRoot.setAccessibleText("Tor ready");
            });
            return;
        }
        if(event instanceof TorBootStatusEvent) {
            onFx(() -> {
                ring.setTor(SplashRing.Phase.ACTIVE);
                splashRoot.setAccessibleText("Starting Tor");
            });
            return;
        }
        //Everything else on this event is a raw message relayed from the Tor manager. Only the bootstrap percentage means anything here.
        Matcher matcher = BOOTSTRAPPED.matcher(event.getStatus() == null ? "" : event.getStatus());
        if(matcher.find()) {
            int percent = Math.min(100, Integer.parseInt(matcher.group(1)));
            onFx(() -> {
                ring.setTorProgress(percent);
                splashRoot.setAccessibleText("Bootstrapping Tor, " + percent + "%");
            });
        }
    }

    @Subscribe
    public void connectionStart(ConnectionStartEvent event) {
        onFx(() -> {
            ring.setServer(SplashRing.Phase.ACTIVE);
            splashRoot.setAccessibleText(event.getStatus());
        });
    }

    @Subscribe
    public void connected(ConnectionEvent event) {
        onFx(() -> {
            //Connected through Tor means Tor is up, whatever it reported on the way
            if(ring.tor() == SplashRing.Phase.ACTIVE) {
                ring.setTor(SplashRing.Phase.DONE);
            }
            ring.setServer(SplashRing.Phase.DONE);
            splashRoot.setAccessibleText("Connected at block " + event.getBlockHeight());
        });
    }

    @Subscribe
    public void connectionFailed(ConnectionFailedEvent event) {
        onFx(() -> {
            ring.setServer(SplashRing.Phase.FAILED);
            splashRoot.setAccessibleText("Could not connect to the server");
        });
    }

    /** Bitcoin Core syncing or rescanning through Cormorant: the server is still under way */
    @Subscribe
    public void cormorantStatus(CormorantStatusEvent event) {
        onFx(() -> {
            ring.setServer(SplashRing.Phase.ACTIVE);
            splashRoot.setAccessibleText(event.getStatus());
        });
    }

    /** For paths that never reach the steps (offline mode): they are shown as not needed, in grey */
    public void skipRemaining() {
        onFx(() -> {
            if(ring.tor() == SplashRing.Phase.PENDING) {
                ring.setTor(SplashRing.Phase.SKIPPED);
            }
            if(ring.server() == SplashRing.Phase.PENDING) {
                ring.setServer(SplashRing.Phase.SKIPPED);
            }
        });
    }

    /** For tests and screenshots */
    SplashRing ring() {
        return ring;
    }

    SplashIntro intro() {
        return intro;
    }

    /**
     * Events arrive off the FX thread. Updates are dropped once stopped, so a late event cannot touch nodes belonging to a closed stage.
     */
    private void onFx(Runnable action) {
        if(stopped) {
            return;
        }
        Platform.runLater(() -> {
            if(!stopped) {
                try {
                    action.run();
                } catch(Exception e) {
                    log.debug("Could not update splash", e);
                }
            }
        });
    }
}
