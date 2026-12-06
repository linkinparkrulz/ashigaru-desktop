package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** T10b: the account view's button tooltips are reused instead of made again on every tick */
class ButtonTooltipsTest {
    @BeforeAll
    static void fx() {
        JavaFXTestSupport.ensureStarted();
        Platform.setImplicitExit(false);
    }

    @Test
    void aButtonWithoutATooltipGetsOne() throws Exception {
        JavaFXTestSupport.runAndWait(() -> {
            Button button = new Button("Swap to XMR");
            ButtonTooltips.set(button, "Tick one coin");
            assertNotNull(button.getTooltip());
            assertEquals("Tick one coin", button.getTooltip().getText());
        });
    }

    @Test
    void anOffScreenTooltipIsReusedWithTheNewText() throws Exception {
        JavaFXTestSupport.runAndWait(() -> {
            Button button = new Button("Swap to XMR");
            ButtonTooltips.set(button, "Tick one coin");
            Tooltip first = button.getTooltip();
            ButtonTooltips.set(button, "Swap this whole coin for XMR");
            assertSame(first, button.getTooltip());
            assertEquals("Swap this whole coin for XMR", button.getTooltip().getText());
        });
    }

    @Test
    void aTooltipOnScreenIsReplacedAsBeforeSoItCloses() throws Exception {
        AtomicReference<Stage> stage = new AtomicReference<>();
        AtomicReference<Button> button = new AtomicReference<>();
        AtomicReference<Tooltip> first = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            button.set(new Button("Start Mixing"));
            stage.set(new Stage());
            stage.get().setScene(new Scene(new StackPane(button.get()), 300, 200));
            stage.get().show();
            ButtonTooltips.set(button.get(), "Connect to start mixing.");
            first.set(button.get().getTooltip());
            first.get().setShowDelay(javafx.util.Duration.millis(10));
            //The pointer comes to rest on the button, as when someone reads the tooltip
            javafx.geometry.Point2D centre = button.get().localToScreen(button.get().getWidth() / 2, button.get().getHeight() / 2);
            javafx.event.Event.fireEvent(button.get(), new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_MOVED,
                    button.get().getWidth() / 2, button.get().getHeight() / 2, centre.getX(), centre.getY(), javafx.scene.input.MouseButton.NONE, 0,
                    false, false, false, false, false, false, false, false, false, false, null));
        });
        try {
            for(int i = 0; i < 100; i++) {
                AtomicReference<Boolean> showing = new AtomicReference<>();
                JavaFXTestSupport.runAndWait(() -> showing.set(first.get().isShowing()));
                if(showing.get()) break;
                Thread.sleep(20);
            }
            AtomicReference<String> failure = new AtomicReference<>();
            JavaFXTestSupport.runAndWait(() -> {
                try {
                    assertTrue(first.get().isShowing(), "the tooltip came up on hover");
                    ButtonTooltips.set(button.get(), "Wait for the wallet to finish syncing.");
                    assertNotSame(first.get(), button.get().getTooltip());
                    assertFalse(first.get().isShowing(), "replacing the tooltip closes the one on screen, as a new Tooltip always did");
                    assertEquals("Wait for the wallet to finish syncing.", button.get().getTooltip().getText());
                } catch(Throwable e) {
                    failure.set(String.valueOf(e));
                }
            });
            assertNull(failure.get(), failure.get());
        } finally {
            JavaFXTestSupport.runAndWait(() -> stage.get().close());
        }
    }

    @Test
    void aReusedTooltipShowsTheSameSizeAsANewOne() throws Exception {
        AtomicReference<String> failure = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            Stage stage = new Stage();
            try {
                Button button = new Button("Swap to XMR");
                stage.setScene(new Scene(new StackPane(button), 300, 200));
                stage.show();
                String longText = "Tick one Postmix change coin to swap it for XMR. The whole coin is swapped, with no change.";

                ButtonTooltips.set(button, "Swap");
                Tooltip reused = button.getTooltip();
                reused.show(stage);
                reused.hide();
                ButtonTooltips.set(button, longText);
                assertSame(reused, button.getTooltip());
                reused.show(stage);
                double reusedWidth = reused.getWidth();
                double reusedHeight = reused.getHeight();
                reused.hide();

                Tooltip fresh = new Tooltip(longText);
                fresh.show(stage);
                assertEquals(fresh.getWidth(), reusedWidth, 0.5);
                assertEquals(fresh.getHeight(), reusedHeight, 0.5);
                fresh.hide();
            } catch(Throwable e) {
                failure.set(String.valueOf(e));
            } finally {
                stage.close();
            }
        });
        assertNull(failure.get(), failure.get());
    }
}
