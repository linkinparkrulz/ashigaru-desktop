package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** T10b: a scene the rings view has left no longer holds on to it through a window listener */
class WhirlpoolViewListenerTest {
    @Test
    void aSceneTheViewLeftLetsItGo() throws Exception {
        JavaFXTestSupport.ensureStarted();
        javafx.application.Platform.setImplicitExit(false);
        AtomicReference<javafx.stage.Stage> stage = new AtomicReference<>();
        AtomicReference<StackPane> first = new AtomicReference<>();
        AtomicReference<WeakReference<WhirlpoolView>> view = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            WhirlpoolView whirlpoolView = new WhirlpoolView();
            first.set(new StackPane(whirlpoolView));
            stage.set(new javafx.stage.Stage());
            stage.get().setScene(new Scene(first.get(), 400, 300));
            stage.get().show();
            view.set(new WeakReference<>(whirlpoolView));
        });
        pulses();
        JavaFXTestSupport.runAndWait(() -> {
            //Out of the shown scene, into another one, and out of that too; the first scene and its window stay
            WhirlpoolView whirlpoolView = view.get().get();
            first.get().getChildren().clear();
            StackPane second = new StackPane(whirlpoolView);
            new Scene(second);
            second.getChildren().clear();
        });
        pulses();

        try {
            for(int i = 0; i < 50 && view.get().get() != null; i++) {
                System.gc();
                Thread.sleep(20);
            }
            assertNull(view.get().get(), "the first scene is still showing and must not keep the view");
        } finally {
            JavaFXTestSupport.runAndWait(() -> stage.get().close());
        }
    }

    private static void pulses() throws Exception {
        for(int i = 0; i < 3; i++) {
            java.util.concurrent.CountDownLatch pulse = new java.util.concurrent.CountDownLatch(1);
            JavaFXTestSupport.runAndWait(() -> {
                javafx.animation.AnimationTimer timer = new javafx.animation.AnimationTimer() {
                    @Override
                    public void handle(long now) {
                        stop();
                        pulse.countDown();
                    }
                };
                timer.start();
            });
            assertTrue(pulse.await(5, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test
    void theViewStillFollowsTheWindowOfTheSceneItIsIn() throws Exception {
        JavaFXTestSupport.ensureStarted();
        //Closing the only window would end JavaFX for the tests after this one
        javafx.application.Platform.setImplicitExit(false);
        JavaFXTestSupport.runAndWait(() -> {
            WhirlpoolView whirlpoolView = new WhirlpoolView();
            StackPane root = new StackPane(whirlpoolView);
            Scene scene = new Scene(root);
            //Leaving and coming back to the same scene keeps one window listener working
            root.getChildren().clear();
            root.getChildren().add(whirlpoolView);
            javafx.stage.Stage stage = new javafx.stage.Stage();
            try {
                stage.setScene(scene);
                stage.show();
                assertSame(stage, whirlpoolView.getScene().getWindow());
            } finally {
                stage.close();
            }
        });
    }

    /** Every account switch builds a new view, so a picture held by each view is decoded again on every switch */
    @Test
    void viewsShareTheLogoRatherThanEachDecodingIt() {
        List<String> perView = Arrays.stream(WhirlpoolView.class.getDeclaredFields())
                .filter(field -> field.getType() == Image.class && !Modifier.isStatic(field.getModifiers()))
                .map(Field::getName).toList();
        assertEquals(List.of(), perView);
    }
}
