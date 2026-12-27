package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** The syncing bar's icon turns in steps on MixSpinner's clock, only while the bar is shown in a view that is still on screen */
class SyncingSpinnerTest {
    @Test
    void theIconTurnsOnlyWhileTheBarShowsInAView() throws Exception {
        //Gathered on the FX thread and asserted here: runAndWait does not report a failed assertion
        List<Boolean> turning = new ArrayList<>();
        AtomicReference<String> spoken = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            try {
                FXMLLoader loader = new FXMLLoader(AshigaruWalletController.class.getResource("ashigaru-wallet.fxml"));
                Parent view = loader.load();
                try {
                    Node bar = (Node)loader.getNamespace().get("syncingBar");
                    Node icon = bar.lookup(".syncing-spinner");
                    spoken.set(icon.getAccessibleText());
                    StackPane window = new StackPane();
                    new Scene(window);
                    Runnable record = () -> turning.add(MixSpinner.isSpinning(icon));

                    bar.setVisible(true);
                    record.run(); //0: the view is not in a window yet
                    window.getChildren().add(view);
                    record.run(); //1: shown
                    bar.setVisible(false);
                    record.run(); //2: the sync finished
                    bar.setVisible(true);
                    record.run(); //3: another sync
                    window.getChildren().clear();
                    record.run(); //4: the view was replaced mid-sync
                    bar.setVisible(false);
                    bar.setVisible(true);
                    record.run(); //5: a late sync event to the replaced view
                    window.getChildren().add(view);
                    record.run(); //6: back on screen, still syncing
                    window.getChildren().clear();
                    record.run(); //7: and gone again
                } finally {
                    EventManager.get().unregister(loader.getController());
                }
            } catch(Throwable t) {
                failure.set(t);
            }
        });
        assertNull(failure.get());
        assertEquals(List.of(false, true, false, true, false, false, true, false), turning);
        assertEquals("Syncing", spoken.get(), "a screen reader is not left with an icon font's character");
    }
}
