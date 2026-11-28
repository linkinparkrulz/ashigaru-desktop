package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.AppServices;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.controlsfx.control.PopOver;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Drives the "live" portion of the guided tour: a sequence of coach-marks, each a
 * ControlsFX {@link PopOver} anchored to a real UI node (resolved by fx:id via
 * {@code Scene#lookup}).
 *
 * <p>A step may carry an {@code onEnter} action that runs before its popover shows — used to
 * establish the right view first (e.g. open the Settings screen). Steps with an {@code onEnter}
 * are always kept; steps without one are skipped when their anchor is not currently visible. This
 * lets the same list work on first launch (only sidebar + status bar on screen), on replay with a
 * wallet open, and for the Settings walk-through whose anchors do not exist until entered.
 *
 * <p>A step with no anchor is drawn as a card over the middle of the window with no arrow. Those
 * explain screens that are not in the main window yet, such as the steps of the New / Restore
 * wizard, whose dialogs a coach-mark cannot point into. A step may also carry an action, shown as
 * the primary button: it ends the tour and then runs, e.g. "Start now" opening that wizard.
 */
public class TourManager {
    private static final String HIGHLIGHT_CLASS = "tour-highlight";
    /** Node id on the popover card; paired with the #tourPopover rules in ashigaru.css. */
    private static final String POPOVER_ID = "tourPopover";
    /** Fixed card width, so every coach-mark is identically sized. */
    private static final double CARD_WIDTH = 320;
    /** How many times to wait for a step's anchor to lay out before skipping the step. */
    private static final int MAX_ANCHOR_ATTEMPTS = 5;
    private static final Duration ANCHOR_RETRY_DELAY = Duration.millis(60);

    /**
     * A single coach-mark: the fx:id of the node to point at, its copy, and an optional
     * {@code onEnter} action run just before the popover is shown (to set up the view).
     */
    public record TourStep(String anchorId, String title, String body, Runnable onEnter, String actionLabel, Runnable action) {
        public TourStep(String anchorId, String title, String body) {
            this(anchorId, title, body, null, null, null);
        }

        public TourStep(String anchorId, String title, String body, Runnable onEnter) {
            this(anchorId, title, body, onEnter, null, null);
        }

        /** A card over the middle of the window, pointing at nothing */
        public static TourStep card(String title, String body, Runnable onEnter) {
            return new TourStep(null, title, body, onEnter, null, null);
        }

        /** This step with a primary button that ends the tour and then runs {@code action} */
        public TourStep withAction(String label, Runnable action) {
            return new TourStep(anchorId, title, body, onEnter, label, action);
        }

        boolean centred() {
            return anchorId == null;
        }
    }

    private final Stage stage;
    private final List<TourStep> steps;
    private final Runnable onComplete;
    private final Runnable onExit;
    /** The topic's name, shown small above each step's title so the user knows which tour they are in */
    private String topic;

    private List<TourStep> active = List.of();
    private int index = -1;
    /** Direction of travel, +1 forward / -1 back, so an unresolvable anchor is skipped the way the user is moving. */
    private int direction = 1;
    /** Layout attempts spent on the current step; reset by showStep, bounded by MAX_ANCHOR_ATTEMPTS. */
    private int anchorAttempts;
    private PopOver popOver;
    private Node highlighted;

    public TourManager(Stage stage, List<TourStep> steps) {
        this(stage, steps, null, null);
    }

    public TourManager(Stage stage, List<TourStep> steps, Runnable onComplete) {
        this(stage, steps, onComplete, null);
    }

    /**
     * @param onComplete run when the user finishes the last step (Done); not on Skip.
     * @param onExit     run on any termination (finish or Skip); use to restore the underlying view.
     */
    public TourManager(Stage stage, List<TourStep> steps, Runnable onComplete, Runnable onExit) {
        this.stage = stage;
        this.steps = steps;
        this.onComplete = onComplete;
        this.onExit = onExit;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    /** Begin the walkthrough. Keeps steps that have an onEnter action or whose anchor is visible now. */
    public void start() {
        Scene scene = stage.getScene();
        if (scene == null) {
            return;
        }

        active = new ArrayList<>();
        for (TourStep step : steps) {
            if (step.onEnter() != null || step.centred() || resolve(step.anchorId()) != null) {
                active.add(step);
            }
        }
        if (active.isEmpty()) {
            return;
        }

        showStep(0);
    }

    /** Resolve a node by fx:id, returning null unless it is present, in-scene, and visible. */
    private Node resolve(String anchorId) {
        Scene scene = stage.getScene();
        if (scene == null) {
            return null;
        }
        Node node = scene.lookup("#" + anchorId);
        if (node == null || node.getScene() == null || !node.isVisible()) {
            return null;
        }
        Bounds bounds = node.getBoundsInLocal();
        if (bounds.getWidth() <= 0 || bounds.getHeight() <= 0) {
            return null;
        }
        return node;
    }

    private void showStep(int i) {
        hideCurrent();
        index = i;
        anchorAttempts = 0;

        Runnable onEnter = active.get(i).onEnter();
        if (onEnter != null) {
            onEnter.run();
        }
        // Defer so any view change from onEnter (and normal layout) settles before anchoring.
        Platform.runLater(() -> present(i));
    }

    private void present(int i) {
        if (i != index) {
            return;
        }

        TourStep step = active.get(i);
        if (step.centred()) {
            presentCentred(step, i);
            return;
        }

        Node node = resolve(step.anchorId());
        if (node == null) {
            // onEnter may have swapped the whole content pane — leaving Settings reloads the wallet
            // view — which cannot lay out within a single pulse. Retry on a real timer rather than a
            // nested runLater, which is not guaranteed to yield a frame between attempts.
            if (++anchorAttempts < MAX_ANCHOR_ATTEMPTS) {
                PauseTransition retry = new PauseTransition(ANCHOR_RETRY_DELAY);
                retry.setOnFinished(e -> present(i));
                retry.play();
            } else {
                skipUnresolved(i);
            }
            return;
        }

        highlight(node);
        popOver = buildPopOver(step, i);
        popOver.setArrowLocation(arrowLocationFor(node));
        popOver.show(node);
    }

    /**
     * A card with no arrow, a little above the middle of the window. It is placed by its top edge,
     * so the top third rather than the centre keeps a tall card on screen.
     */
    private void presentCentred(TourStep step, int i) {
        Scene scene = stage.getScene();
        Node root = scene.getRoot();
        Bounds inScreen = root.localToScreen(root.getBoundsInLocal());
        if (inScreen == null) {
            skipUnresolved(i);
            return;
        }
        popOver = buildPopOver(step, i);
        popOver.setArrowSize(0);
        popOver.setArrowIndent(0);
        popOver.setArrowLocation(PopOver.ArrowLocation.TOP_CENTER);
        popOver.show(root, inScreen.getMinX() + inScreen.getWidth() / 2, inScreen.getMinY() + inScreen.getHeight() * 0.22);
    }

    /**
     * The anchor never appeared (e.g. mixSelectedBtn is hidden outside Premix/Postmix). Continue the
     * way the user was travelling — always skipping forward used to bounce Back into the step it
     * came from, trapping the tour at the Settings boundary.
     */
    private void skipUnresolved(int i) {
        int target = i + direction;
        if (target >= 0 && target < active.size()) {
            showStep(target);
        } else if (direction < 0) {
            // Ran off the front going back: return to the step we came from rather than leaving the
            // tour running with no popover on screen.
            direction = 1;
            if (i < active.size() - 1) {
                showStep(i + 1);
            } else {
                finish(true);
            }
        } else {
            finish(true);
        }
    }

    private void next() {
        direction = 1;
        if (index < active.size() - 1) {
            showStep(index + 1);
        } else {
            finish(true);
        }
    }

    private void back() {
        direction = -1;
        if (index > 0) {
            showStep(index - 1);
        }
    }

    private void finish(boolean completed) {
        hideCurrent();
        index = active.size();
        if (completed && onComplete != null) {
            onComplete.run();
        }
        if (onExit != null) {
            onExit.run();
        }
    }

    private PopOver buildPopOver(TourStep step, int i) {
        Label title = new Label(step.title());
        title.getStyleClass().add("tour-pop-title");

        Label body = new Label(step.body());
        body.setWrapText(true);
        // The card is CARD_WIDTH wide with #tourPopover's 16px side padding, so this is the
        // real inner width. Letting the body ask for more made the card's width follow the
        // length of each step's copy.
        body.setMaxWidth(CARD_WIDTH - 32);
        // Wrapped labels report a single line's preferred height unless pinned, which clips
        // the longer step bodies at the width cap.
        body.setMinHeight(Region.USE_PREF_SIZE);
        body.getStyleClass().add("tour-pop-body");

        Label counter = new Label((i + 1) + " / " + active.size());
        counter.getStyleClass().add("tour-pop-counter");

        Button backButton = new Button("Back");
        backButton.getStyleClass().add("action-btn");
        backButton.setDisable(i == 0);
        backButton.setOnAction(e -> back());

        Button skipButton = new Button("Skip");
        skipButton.getStyleClass().add("action-btn");
        skipButton.setOnAction(e -> finish(false));

        boolean last = i == active.size() - 1;
        Button nextButton = new Button(last ? "Done" : "Next");
        nextButton.setOnAction(e -> next());

        List<Region> controls = new ArrayList<>(List.of(counter, backButton));
        if (step.action() != null) {
            // The action is what the step is leading up to, so it is the primary button. On the last
            // step it replaces Skip, which would mean the same as Done.
            Button actionButton = new Button(step.actionLabel());
            actionButton.getStyleClass().add("primary-btn");
            actionButton.setDefaultButton(true);
            actionButton.setOnAction(e -> {
                finish(true);
                Platform.runLater(step.action());
            });
            nextButton.getStyleClass().add("action-btn");
            if (!last) {
                controls.add(skipButton);
            }
            controls.add(nextButton);
            controls.add(actionButton);
        } else {
            nextButton.getStyleClass().add("primary-btn");
            nextButton.setDefaultButton(true);
            controls.add(skipButton);
            controls.add(nextButton);
        }

        // Without a pinned minimum these shrink to an ellipsis ("Ba…", "Ne…", "6 / …") whenever
        // the popover is width-constrained, e.g. anchored near a screen edge.
        for(Region control : controls) {
            control.setMinWidth(Region.USE_PREF_SIZE);
        }

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox buttons = new HBox(8);
        buttons.getChildren().add(controls.get(0));
        buttons.getChildren().add(spacer);
        buttons.getChildren().addAll(controls.subList(1, controls.size()));
        buttons.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(10);
        if (topic != null) {
            Label topicLabel = new Label(topic.toUpperCase(Locale.ROOT));
            topicLabel.getStyleClass().add("tour-pop-topic");
            content.getChildren().add(new VBox(3, topicLabel, title));
        } else {
            content.getChildren().add(title);
        }
        content.getChildren().addAll(body, buttons);
        // The card is keyed by id rather than style class so its rules carry ID-level specificity,
        // which outranks any number of classes. A popup's content counts as a styleable descendant
        // of the node it is anchored to, so without this a broad rule in the anchor's own stylesheet
        // can repaint the card.
        content.setId(POPOVER_ID);
        // Pin all three so every coach-mark is the same width, whatever its copy.
        content.setMinWidth(CARD_WIDTH);
        content.setPrefWidth(CARD_WIDTH);
        content.setMaxWidth(CARD_WIDTH);
        AppServices.addAshigaruStylesheets(content.getStylesheets());

        PopOver po = new PopOver(content);
        po.setDetachable(false);
        po.setHeaderAlwaysVisible(false);
        po.setCloseButtonEnabled(false);
        po.setAutoHide(false);
        // The popover lives in its own PopupControl scene, which defaults to the Modena light
        // theme, so the bubble skin (.popover > .border, including the arrow) is only themed
        // once the app stylesheets are attached there. Attach before show() so the very first
        // paint is themed: doing it only in setOnShown re-applies CSS after the bubble is
        // already on screen, which is what made otherwise-identical steps look different.
        applyAppTheme(po);
        po.setOnShown(e -> applyAppTheme(po));
        return po;
    }

    /** Theme the popover's own scene, if it exists yet. Safe to call more than once. */
    private static void applyAppTheme(PopOver po) {
        Scene poScene = po.getScene();
        if (poScene != null) {
            AppServices.addAshigaruStylesheets(poScene.getStylesheets());
        }
    }

    /**
     * Choose which side of the popover the arrow sits on, from the node's position in
     * the scene: left-column nodes get a popover to their right, bottom nodes (status
     * bar) get one above, everything else gets one below.
     */
    private PopOver.ArrowLocation arrowLocationFor(Node node) {
        Scene scene = stage.getScene();
        Bounds inScene = node.localToScene(node.getBoundsInLocal());
        double cx = (inScene.getMinX() + inScene.getMaxX()) / 2.0;
        double cy = (inScene.getMinY() + inScene.getMaxY()) / 2.0;
        double w = scene.getWidth();
        double h = scene.getHeight();

        if (cx < w * 0.33) {
            return PopOver.ArrowLocation.LEFT_CENTER;
        } else if (cy > h * 0.66) {
            return PopOver.ArrowLocation.BOTTOM_CENTER;
        } else {
            return PopOver.ArrowLocation.TOP_CENTER;
        }
    }

    private void highlight(Node node) {
        if (!node.getStyleClass().contains(HIGHLIGHT_CLASS)) {
            node.getStyleClass().add(HIGHLIGHT_CLASS);
        }
        highlighted = node;
    }

    private void clearHighlight() {
        if (highlighted != null) {
            highlighted.getStyleClass().remove(HIGHLIGHT_CLASS);
            highlighted = null;
        }
    }

    private void hideCurrent() {
        clearHighlight();
        if (popOver != null) {
            popOver.hide();
            popOver = null;
        }
    }
}
