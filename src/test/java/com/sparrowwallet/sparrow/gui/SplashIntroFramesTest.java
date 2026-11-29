package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.AppServices;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pictures of the splash intro: stills at points through it, and the real thing playing, for checking how it looks. Run under a virtual
 * display, with SPLASH_FRAMES naming a folder:
 *
 * <pre>SPLASH_FRAMES=/tmp/splash xvfb-run -a -s "-screen 0 600x400x24" ./gradlew :test --tests '*SplashIntroFramesTest*'</pre>
 *
 * Stills are splash-NN.png; while it plays, live.txt exists, for a screen recorder to watch for.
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
        Thread.sleep(250);
        Process process = new ProcessBuilder("import", "-window", "root", out.resolve(name + ".png").toString()).redirectErrorStream(true).start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue());
    }

    @Test
    void frames() throws Exception {
        System.setProperty("prism.order", "sw");
        Files.createDirectories(out);
        Platform.startup(() -> {});
        AshigaruSplashController[] controller = new AshigaruSplashController[1];
        SplashIntro[] intro = new SplashIntro[1];
        fx(() -> {
            try {
                FXMLLoader loader = new FXMLLoader(AshigaruGui.class.getResource("ashigaru-splash.fxml"));
                Parent root = loader.load();
                controller[0] = loader.getController();
                Stage stage = new Stage(StageStyle.UNDECORATED);
                Scene scene = new Scene(root, 600, 400);
                AppServices.addAshigaruStylesheets(scene.getStylesheets());
                scene.setFill(javafx.scene.paint.Color.web("#0E0F12"));
                stage.setScene(scene);
                stage.setX(0);
                stage.setY(0);
                stage.show();
                java.lang.reflect.Field field = AshigaruSplashController.class.getDeclaredField("intro");
                field.setAccessible(true);
                intro[0] = (SplashIntro)field.get(controller[0]);
            } catch(Exception e) {
                throw new RuntimeException(e);
            }
        });
        double[] at = {0, 0.04, 0.08, 0.12, 0.16, 0.2, 0.24, 0.28, 0.32, 0.36, 0.4, 0.45, 0.5, 0.6, 0.7, 0.85, 1};
        for(int i = 0; i < at.length; i++) {
            double t = at[i];
            fx(() -> intro[0].interpolate(t));
            if(t >= 1) {
                fx(() -> intro[0].rest());
            }
            grab(String.format("splash-%02d", i));
        }
        //Then the real thing, twice, for a recorder
        for(int run = 0; run < 2; run++) {
            fx(() -> intro[0].prepare());
            Thread.sleep(600);
            Files.writeString(out.resolve("live.txt"), "playing");
            fx(() -> controller[0].playIntro());
            Thread.sleep(2200);
        }
        Files.deleteIfExists(out.resolve("live.txt"));
        fx(() -> controller[0].stop());
    }
}
