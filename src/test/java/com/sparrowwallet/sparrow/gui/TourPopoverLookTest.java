package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Path;
import javafx.stage.Stage;
import org.controlsfx.control.PopOver;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** The tour's box: its arrow is the card's colour, and where popups cannot be see-through it has no arrow at all */
class TourPopoverLookTest {
    @BeforeAll
    static void startToolkit() {
        JavaFXTestSupport.ensureStarted();
        Platform.setImplicitExit(false);
    }

    private static void onFx(Runnable action) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            try {
                action.run();
            } catch(Throwable t) {
                failure.set(t);
            }
        });
        if(failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    @Test
    void theArrowIsTheCardsColourWhateverItPointsAt() throws Exception {
        AtomicReference<Stage> stage = new AtomicReference<>();
        AtomicReference<PopOver> popOver = new AtomicReference<>();
        onFx(() -> {
            //A control in a pane that carries the app's stylesheets itself, as Tools, Settings and the mix screens do
            Button anchor = new Button("Preview Tx");
            VBox page = new VBox(anchor);
            page.getStylesheets().addAll(AppServices.class.getResource("general.css").toExternalForm(),
                    AppServices.class.getResource("gui/ashigaru.css").toExternalForm());
            Scene scene = new Scene(new VBox(page), 400, 300);
            AppServices.addAshigaruStylesheets(scene.getStylesheets());
            Stage window = new Stage();
            window.setScene(scene);
            window.show();
            stage.set(window);

            VBox card = new VBox(new Label("Mix safely"));
            card.setId("tourPopover");
            AppServices.addAshigaruStylesheets(card.getStylesheets());
            PopOver po = new PopOver(card);
            po.setDetachable(false);
            po.setArrowLocation(PopOver.ArrowLocation.TOP_CENTER);
            //As the tour does: themed before it is shown, and again as it opens
            TourManager.applyAppTheme(po);
            po.skinProperty().addListener((obs, was, is) -> TourManager.applyAppTheme(po));
            po.setOnShown(e -> TourManager.applyAppTheme(po));
            po.show(anchor);
            popOver.set(po);
        });
        onFx(() -> {
            PopOver po = popOver.get();
            po.getScene().getRoot().applyCss();
            Path border = (Path)po.getScene().getRoot().lookup(".border");
            assertNotNull(border, "the popover's bubble and arrow");
            assertEquals(Color.web("#1E2026"), border.getFill(), "the arrow is the card's colour, not the popover library's white");
            assertEquals(Color.web("#cc1111"), border.getStroke(), "the bubble has the accent edge");
            po.hide(javafx.util.Duration.ZERO);
            stage.get().close();
        });
    }

    @Test
    void aBoxPointsWithAnArrowOnlyWherePopupsCanBeSeeThrough() {
        assertTrue(TourManager.pointsWithArrow(true));
        assertFalse(TourManager.pointsWithArrow(false), "no arrow where its corner of the popup would be painted solid");
    }
}
