package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.event.ConnectionEvent;
import com.sparrowwallet.sparrow.event.ConnectionStartEvent;
import com.sparrowwallet.sparrow.event.TorBootStatusEvent;
import com.sparrowwallet.sparrow.event.TorReadyStatusEvent;
import javafx.application.ConditionalFeature;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The splash as it plays, for a screen recorder: the eagle flying in from the corner of the screen, Tor and the server pulsing and then
 * lit, and the circle closing. Run under a virtual display, with SPLASH_FRAMES naming a folder, and record the display meanwhile:
 *
 * <pre>SPLASH_FRAMES=/tmp/splash xvfb-run -a -s "-screen 0 1280x800x24" ./gradlew :test --tests '*SplashIntroFramesTest*'</pre>
 *
 * It also saves stills: splash-flight.png as the eagle crosses, splash-tor.png, splash-server.png and splash-whole.png.
 */
@EnabledIfEnvironmentVariable(named = "SPLASH_FRAMES", matches = ".+")
class SplashIntroFramesTest {
    private static final Path out = Path.of(System.getenv("SPLASH_FRAMES"));

    private static void fx(Runnable work) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                work.run();
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS));
    }

    private static void grab(String name) throws Exception {
        Process process = new ProcessBuilder("import", "-window", "root", out.resolve(name + ".png").toString()).redirectErrorStream(true).start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
    }

    @Test
    void frames() throws Exception {
        System.setProperty("prism.order", "sw");
        //SPLASH_VARIANT=classic records the earlier eagle, with drawn wingbeats
        if(System.getenv("SPLASH_VARIANT") != null) {
            System.setProperty(SplashEagleFrames.PROPERTY, System.getenv("SPLASH_VARIANT"));
        }
        Files.createDirectories(out);
        Platform.startup(() -> {});
        AshigaruSplashController[] controller = new AshigaruSplashController[1];
        Stage[] stage = new Stage[1];
        fx(() -> {
            try {
                FXMLLoader loader = new FXMLLoader(AshigaruGui.class.getResource("ashigaru-splash.fxml"));
                Parent root = loader.load();
                controller[0] = loader.getController();
                boolean seeThrough = Platform.isSupported(ConditionalFeature.TRANSPARENT_WINDOW);
                System.out.println("See-through windows: " + seeThrough);
                stage[0] = new Stage(seeThrough ? StageStyle.TRANSPARENT : StageStyle.UNDECORATED);
                if(!seeThrough) {
                    root.getStyleClass().add("splash-opaque");
                }
                Scene scene = new Scene(root);
                AppServices.addAshigaruStylesheets(scene.getStylesheets());
                scene.setFill(seeThrough ? Color.TRANSPARENT : Color.web("#0E0F12"));
                stage[0].setScene(scene);
                stage[0].show();
                controller[0].playIntro(stage[0], seeThrough);
            } catch(Exception e) {
                throw new RuntimeException(e);
            }
        });
        Files.writeString(out.resolve("live.txt"), "playing");
        Thread.sleep(700);
        grab("splash-flight");
        controller[0].torStatus(new TorBootStatusEvent());
        Thread.sleep(2600);
        grab("splash-tor");
        controller[0].torStatus(new TorReadyStatusEvent());
        Thread.sleep(900);
        controller[0].connectionStart(new ConnectionStartEvent("tcp://sample-server.example.org:50001"));
        Thread.sleep(2400);
        grab("splash-server");
        controller[0].connected(new ConnectionEvent(List.of("Sample server", "1.4"), "", 903_950, null, Map.of(), Set.of(), 1.0));
        Thread.sleep(1000);
        CountDownLatch whole = new CountDownLatch(1);
        fx(() -> controller[0].finish(whole::countDown));
        assertTrue(whole.await(10, TimeUnit.SECONDS), "the circle closes and the main window would open");
        assertTrue(controller[0].ring().isWhole());
        Thread.sleep(300);
        grab("splash-whole");
        Thread.sleep(1200);
        Files.deleteIfExists(out.resolve("live.txt"));
        fx(() -> {
            controller[0].stop();
            stage[0].close();
        });
    }
}
