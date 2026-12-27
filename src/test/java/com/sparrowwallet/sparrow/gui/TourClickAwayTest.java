package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.event.Event;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A tour closes when the user clicks somewhere other than what its step is about: an account, Settings, another tool. Laid out as the
 * main window is: a sidebar, a status strip, and the content, which holds a tool's row of tabs over its page.
 */
class TourClickAwayTest {
    private Stage stage;
    private BorderPane tool;
    private TourManager tour;
    private final AtomicInteger exits = new AtomicInteger();

    @BeforeAll
    static void startToolkit() throws Exception {
        JavaFXTestSupport.ensureStarted();
        javafx.application.Platform.setImplicitExit(false);
    }

    @BeforeEach
    void window() throws Exception {
        TourManager.appInFront = () -> true;
        fx(() -> {
            Button depositBtn = button("depositBtn");
            Button badbankBtn = button("badbankBtn");
            Button toolsBtn = button("toolsBtn");
            Button settingsBtn = button("settingsBtn");
            VBox sidebar = new VBox(8, depositBtn, badbankBtn, toolsBtn, settingsBtn);

            Label swapLight = new Label("Swaps");
            swapLight.setId("swapLightLabel");
            Label blockHeight = new Label("Block 900000");
            blockHeight.setId("blockHeightLabel");
            HBox strip = new HBox(8, swapLight, blockHeight);

            ToggleButton swapsTab = new ToggleButton("Swaps");
            swapsTab.setId("swapsButton");
            ToggleButton signTab = new ToggleButton("Sign");
            signTab.setId("bip47SignerButton");
            tool = new BorderPane(page(), new HBox(8, swapsTab, signTab), null, null, null);
            BorderPane content = new BorderPane(tool);
            content.setId(TourManager.CONTENT_PANE_ID);

            BorderPane main = new BorderPane(new BorderPane(content, strip, null, null, null), null, null, null, sidebar);
            stage = new Stage();
            stage.setScene(new Scene(new StackPane(main), 900, 600));
            stage.show();
        });
    }

    @AfterEach
    void close() throws Exception {
        TourManager.appInFront = () -> true;
        //The box fades as it goes: closing the window under a popup still being drawn takes the virtual display's renderer down
        fx(() -> {
            if(tour != null && tour.currentBox() != null) {
                tour.currentBox().hide(javafx.util.Duration.ZERO);
            }
        });
        //Earlier tours' boxes may still be fading: wait for every popup to go, and for the frame without it to be drawn
        waitFor(() -> javafx.stage.Window.getWindows().stream().noneMatch(window -> window instanceof javafx.stage.PopupWindow));
        JavaFXTestSupport.awaitPulses(3);
        fx(() -> stage.close());
        JavaFXTestSupport.awaitPulses(1);
    }

    /** The Swaps page, built afresh as the app rebuilds a screen */
    private static StackPane page() {
        TextField address = new TextField();
        address.setId("xmrAddressField");
        StackPane page = new StackPane(new VBox(8, address, button("reviewBtn")));
        page.getStyleClass().add(TourManager.PAGE_STYLE_CLASS);
        return page;
    }

    private static Button button(String id) {
        Button button = new Button(id);
        button.setId(id);
        return button;
    }

    private void start(String... anchors) throws Exception {
        fx(() -> {
            List<TourManager.TourStep> steps = java.util.Arrays.stream(anchors).map(id -> new TourManager.TourStep(id, id, "About " + id)).toList();
            tour = new TourManager(stage, steps, null, exits::incrementAndGet);
            tour.start();
        });
        waitFor(() -> tour.currentStep() != null);
    }

    private void click(String id) throws Exception {
        fx(() -> {
            Node node = stage.getScene().lookup("#" + id);
            assertNotNull(node, id);
            Event.fireEvent(node, new MouseEvent(MouseEvent.MOUSE_PRESSED, 5, 5, 5, 5, MouseButton.PRIMARY, 1,
                    false, false, false, false, true, false, false, false, false, false, null));
        });
    }

    private boolean running() throws Exception {
        return call(() -> !tour.finished() && tour.currentStep() != null);
    }

    @Test
    void clicksOnTheToolItselfLeaveTheTourUp() throws Exception {
        start("xmrAddressField");
        assertTrue(call(() -> tour.currentArea().getStyleClass().contains(TourManager.PAGE_STYLE_CLASS)), "the tool's page, not just the field");
        click("xmrAddressField");
        click("reviewBtn");
        assertTrue(running());
    }

    @Test
    void anotherToolClosesTheTourWithoutGoingBackToTheList() throws Exception {
        start("xmrAddressField");
        click("bip47SignerButton");
        assertTrue(call(() -> tour.finished()));
        assertNull(call(() -> tour.currentBox()), "the box is gone");
        assertEquals(0, exits.get(), "the user chose where to go: the tour does not take them back to its list");
    }

    @Test
    void anAccountOrSettingsClosesTheTour() throws Exception {
        for(String elsewhere : new String[] {"depositBtn", "settingsBtn", "toolsBtn"}) {
            start("xmrAddressField");
            click(elsewhere);
            assertTrue(call(() -> tour.finished()), elsewhere);
        }
    }

    @Test
    void aStepInTheSidebarIsAboutItsOwnControl() throws Exception {
        start("badbankBtn", "xmrAddressField");
        click("badbankBtn");
        assertTrue(running(), "the control the step points at");
        click("depositBtn");
        assertTrue(call(() -> tour.finished()), "another account");
    }

    @Test
    void aStepOnTheStatusStripClosesOnAClickInTheContent() throws Exception {
        start("swapLightLabel");
        click("swapLightLabel");
        assertTrue(running());
        click("reviewBtn");
        assertTrue(call(() -> tour.finished()));
    }

    @Test
    void aStepPointingAtATabIsAboutTheWholeScreen() throws Exception {
        start("swapsButton");
        click("bip47SignerButton");
        click("reviewBtn");
        assertTrue(running());
        click("settingsBtn");
        assertTrue(call(() -> tour.finished()));
    }

    @Test
    void oncePastTheClickTheWindowIsLeftAlone() throws Exception {
        start("xmrAddressField");
        click("depositBtn");
        start("xmrAddressField");
        click("reviewBtn");
        assertTrue(running(), "the first tour's click watch went with it");
    }

    @Test
    void aClickWhileTheStepWaitsForItsScreenClosesTheTour() throws Exception {
        //A step whose control is not there yet, as while its screen loads: the tour keeps trying, with no box up
        fx(() -> {
            tour = new TourManager(stage, List.of(new TourManager.TourStep("notYetLoaded", "Later", "Loading", () -> {})), null, exits::incrementAndGet);
            tour.start();
        });
        Thread.sleep(200);
        assertNull(call(() -> tour.currentBox()));
        click("bip47SignerButton");
        assertTrue(call(() -> tour.finished()), "left alone, it would give up and move on to a screen the user has left");
        assertEquals(0, exits.get());
    }

    @Test
    void aClickOnAPageRebuiltUnderTheStepIsJudgedByThePageAsItIsNow() throws Exception {
        start("xmrAddressField");
        //A sync rebuilds the screen: the box's area is gone until the tour puts the step up again on the new one
        fx(() -> tool.setCenter(page()));
        click("reviewBtn");
        assertFalse(call(() -> tour.finished()), "the new page is still what the step is about");
        click("bip47SignerButton");
        assertTrue(call(() -> tour.finished()));
    }

    @Test
    void theClickThatBringsAshigaruBackDoesNotCloseTheTour() throws Exception {
        start("xmrAddressField");
        TourManager.appInFront = () -> false;
        waitFor(() -> tour.suspended());
        click("depositBtn");
        assertFalse(call(() -> tour.finished()), "the step was put away while Ashigaru was behind; it comes back with it");
        TourManager.appInFront = () -> true;
        waitFor(() -> tour.currentStep() != null);
    }

    private void waitFor(Callable<Boolean> condition) throws Exception {
        for(int i = 0; i < 100; i++) {
            if(call(condition)) {
                return;
            }
            Thread.sleep(30);
        }
        fail("timed out");
    }

    private static void fx(Runnable action) throws Exception {
        call(() -> {
            action.run();
            return null;
        });
    }

    private static <T> T call(Callable<T> action) throws Exception {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            try {
                result.set(action.call());
            } catch(Throwable t) {
                failure.set(t);
            }
        });
        if(failure.get() instanceof Error error) {
            throw error;
        }
        if(failure.get() instanceof Exception exception) {
            throw exception;
        }
        return result.get();
    }
}
