package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.AppServices;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pictures of the tour's beacon as it closes in, pulses and fades. Run under a virtual display with BEACON_FRAMES naming a folder:
 *
 * <pre>BEACON_FRAMES=/tmp/beacon xvfb-run -a -s "-screen 0 640x400x24" ./gradlew :test --tests '*TourBeaconFramesTest*'</pre>
 */
@EnabledIfEnvironmentVariable(named = "BEACON_FRAMES", matches = ".+")
class TourBeaconFramesTest {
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

    @Test
    void frames() throws Exception {
        System.setProperty("prism.order", "sw");
        Path out = Path.of(System.getenv("BEACON_FRAMES"));
        Files.createDirectories(out);
        Platform.startup(() -> {});
        TourManager.appInFront = () -> true;
        TourManager[] tour = new TourManager[1];
        fx(() -> {
            Button target = new Button("Wallet actions");
            target.setId("target");
            VBox content = new VBox(target);
            content.setStyle("-fx-padding: 120 0 0 60; -fx-background-color: #0E0F12;");
            StackPane root = new StackPane(content, new Region());
            Stage stage = new Stage();
            Scene scene = new Scene(root, 640, 400);
            AppServices.addAshigaruStylesheets(scene.getStylesheets());
            stage.setScene(scene);
            stage.setX(0);
            stage.setY(0);
            stage.show();
            tour[0] = new TourManager(stage, List.of(new TourManager.TourStep("target", "Wallet actions", "Everything you can do to a wallet.")));
            tour[0].start();
        });
        long start = System.currentTimeMillis();
        for(long at : new long[] {150, 300, 500, 700, 950, 1200, 1500, 1800}) {
            long wait = start + at - System.currentTimeMillis();
            if(wait > 0) {
                Thread.sleep(wait);
            }
            Process grab = new ProcessBuilder("import", "-window", "root", out.resolve(String.format("beacon-%04d.png", at)).toString()).start();
            assertTrue(grab.waitFor(30, TimeUnit.SECONDS));
        }
        Thread.sleep(800);
        boolean[] gone = new boolean[1];
        fx(() -> gone[0] = tour[0].currentBeacon() == null);
        assertTrue(gone[0], "the beacon fades and is removed");
    }
}
