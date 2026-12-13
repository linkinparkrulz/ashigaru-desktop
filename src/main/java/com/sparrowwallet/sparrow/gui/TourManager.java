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
 *
 * <p>A click in the main window outside the area the step is about closes the tour, as Skip does but without going back anywhere: the
 * user has gone somewhere else, such as an account, Settings or another of the Tools, and the box stays behind no longer. See
 * {@link #areaOf}.
 */
public class TourManager {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TourManager.class);
    private static final String HIGHLIGHT_CLASS = "tour-highlight";
    /** Node id on the popover card; paired with the #tourPopover rules in ashigaru.css. */
    private static final String POPOVER_ID = "tourPopover";
    /** Fixed card width, so every coach-mark is identically sized. */
    private static final double CARD_WIDTH = 320;
    /**
     * About a second and a half: a step that opens a screen (an account, Settings, a tool) waits for it to load before it gives up
     * on its control. A third of a second was too short for a wallet view, and a tour skipped one step after another to its end.
     */
    private static final int MAX_ANCHOR_ATTEMPTS = 25;
    private static final Duration ANCHOR_RETRY_DELAY = Duration.millis(60);
    /** The main window's content, right of the sidebar and under the status strip (ashigaru-main.fxml) */
    static final String CONTENT_PANE_ID = "contentPane";
    /** The page of one Settings section or one tool, under their row of tabs (preferences.fxml, tools.fxml) */
    static final String PAGE_STYLE_CLASS = "preferences-content";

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
    /** What the step on screen is about: a click outside it closes the tour. Null between steps, and for a card pointing at nothing */
    private Node area;
    private Scene clickAwayScene;
    private final javafx.event.EventHandler<javafx.scene.input.MouseEvent> clickAway = this::onMousePressed;
    /** The topic's name, shown small above each step's title so the user knows which tour they are in */
    private String topic;

    private List<TourStep> active = List.of();
    //Only written on the JavaFX thread; volatile so that what finished() and currentStep() read is the latest from any thread
    private volatile int index = -1;
    /** Direction of travel, +1 forward / -1 back, so an unresolvable anchor is skipped the way the user is moving. */
    private int direction = 1;
    /** Layout attempts spent on the current step; reset by showStep, bounded by MAX_ANCHOR_ATTEMPTS. */
    private int anchorAttempts;
    private PopOver popOver;
    private Node highlighted;
    //Keeps the box on its control while it is up: the screen can be rebuilt underneath (a wallet syncs, a view reloads)
    private javafx.animation.Timeline watch;
    private Bounds watchedAt;
    //How often the step on screen has been put up again; bounded, so a box that cannot be placed does not flicker for ever
    private int repairs;
    private static final int MAX_REPAIRS = 6;

    //The tour on screen, for tests that walk the tours
    private static volatile TourManager current;

    /**
     * Whether Ashigaru is the app in front: one of its windows has the focus and the main window is not minimised. The box is a popup
     * window, and on macOS popups float over every app and every desktop: a tester found a step over their Signal window, on another
     * desktop. Replaced by tests, whose virtual display has no window manager to give focus.
     */
    static java.util.function.BooleanSupplier appInFront = TourManager::anyStageFocused;
    /** Checks of appInFront in a row that found Ashigaru behind; two, so focus passing between its own windows does not hide the box */
    private static final int AWAY_CHECKS = 2;
    private javafx.animation.Timeline presence;
    private int awayChecks;
    /** The step is put away while Ashigaru is behind another app, and shown again when it comes back */
    private boolean suspended;

    /**
     * A bright green ring that closes onto the step's control, pulses and fades, so the eye finds it at once: on a large screen a
     * tester did not see where the first box was. It is drawn on a layer over the window, so the control's own layout is untouched.
     */
    private javafx.scene.layout.Pane beaconLayer;
    private Region beaconRing;
    private javafx.animation.Timeline beacon;
    static final Duration BEACON_DURATION = Duration.millis(2000);
    /** How far outside the control the ring starts, sweeping in, and how far each pulse takes it out again, in pixels */
    private static final double BEACON_START = 36, BEACON_PULSE = 8;

    /** The tour last started, or null; for tests */
    static TourManager current() {
        return current;
    }

    /** The step on screen, or null between steps and after the tour ends; for tests */
    TourStep currentStep() {
        return popOver != null && popOver.isShowing() && index >= 0 && index < active.size() ? active.get(index) : null;
    }

    /** The box on screen, or null; for tests */
    PopOver currentBox() {
        return popOver != null && popOver.isShowing() ? popOver : null;
    }

    /** What the step on screen points at: null for a centred card, or while nothing is shown; for tests */
    Node currentAnchor() {
        return popOver != null && popOver.isShowing() ? highlighted : null;
    }

    /** Whether the step on screen is the last; for tests */
    boolean isLastStep() {
        return index == active.size() - 1;
    }

    /** Whether the tour has ended */
    boolean finished() {
        return index >= active.size();
    }

    public TourManager(Stage stage, List<TourStep> steps) {
        this(stage, steps, null, null);
    }

    public TourManager(Stage stage, List<TourStep> steps, Runnable onComplete) {
        this(stage, steps, onComplete, null);
    }

    /**
     * @param onComplete run when the user finishes the last step (Done); not on Skip.
     * @param onExit     run when the tour ends by Done or Skip, to restore the underlying view; not when a click elsewhere closes it, as
     *                   the user has chosen where to go.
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

        //One tour at a time: one still running (started before this one from the list of topics) ends, so two never fight over the screen
        TourManager running = current;
        if (running != null && running != this && !running.finished()) {
            running.finish(false, false);
        }
        current = this;
        clickAwayScene = scene;
        scene.addEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, clickAway);
        watchPresence();
        showStep(0);
    }

    private static boolean anyStageFocused() {
        return javafx.stage.Window.getWindows().stream().anyMatch(window -> window instanceof Stage && window.isFocused());
    }

    /** Puts the step away while Ashigaru is behind another app or minimised, and brings it back when Ashigaru is in front again */
    private void watchPresence() {
        presence = new javafx.animation.Timeline(new javafx.animation.KeyFrame(Duration.millis(250), e -> {
            if (finished()) {
                presence.stop();
                return;
            }
            boolean front = appInFront.getAsBoolean() && !stage.isIconified();
            if (!front) {
                if (!suspended && ++awayChecks >= AWAY_CHECKS) {
                    suspended = true;
                    hideCurrent();
                }
                return;
            }
            awayChecks = 0;
            if (suspended) {
                suspended = false;
                anchorAttempts = 0;
                repairs = 0;
                int i = index;
                Platform.runLater(() -> present(i));
            }
        }));
        presence.setCycleCount(javafx.animation.Animation.INDEFINITE);
        presence.play();
    }

    /**
     * The area a step pointing at {@code anchor} is about. In a Settings section or a tool, that page under the row of tabs, so another
     * tab is outside it; elsewhere in the content, the whole screen (a wallet's account, or the tabs themselves when the step points at
     * one). In the sidebar or the status strip, the control itself: the next account, Tools or Settings are somewhere else.
     */
    static Node areaOf(Node anchor) {
        for (Node n = anchor; n != null; n = n.getParent()) {
            if (n.getStyleClass().contains(PAGE_STYLE_CLASS)) {
                return n;
            }
        }
        for (Node n = anchor; n != null; n = n.getParent()) {
            if (CONTENT_PANE_ID.equals(n.getId())) {
                return n;
            }
        }
        return anchor;
    }

    /** The area of the step on screen, or null; for tests */
    Node currentArea() {
        return area;
    }

    private void onMousePressed(javafx.scene.input.MouseEvent event) {
        //Put away while Ashigaru was behind another app: this click may be the one bringing it back, and the step comes back with it
        if (finished() || suspended || !(event.getTarget() instanceof Node target)) {
            return;
        }
        TourStep step = active.get(index);
        Node within = area;
        if (within == null || within.getScene() == null) {
            //No box up: the step is waiting for its screen to load, or the screen was rebuilt under it. The step's control as it is now
            //says where the user is meant to be; with none, there is nothing on screen to stay for. Left alone, the step would come back
            //where the user no longer is, or give up and take them to the next step's screen.
            if (step.centred()) {
                return;
            }
            //Not resolve: a control just rebuilt has no size until the next layout, and it is where it is, not whether it can be pointed at
            Node anchor = stage.getScene().getRoot().lookupAll("#" + step.anchorId()).stream()
                    .filter(node -> node.getScene() != null && isShowing(node)).findFirst().orElse(null);
            within = anchor == null ? null : areaOf(anchor);
        }
        for (Node n = target; within != null && n != null; n = n.getParent()) {
            if (n == within) {
                return;
            }
        }
        log.info("Guided tour: closed by a click outside \"" + step.title() + "\"");
        finish(false, false);
    }

    /** Whether the step is put away because Ashigaru is behind another app; for tests */
    boolean suspended() {
        return suspended;
    }

    /** The beacon ring while it is on screen, or null; for tests */
    Region currentBeacon() {
        return beaconRing != null && beaconRing.getParent() != null ? beaconRing : null;
    }

    /**
     * Resolve a node by fx:id, returning null unless it can really be seen: in the scene, with a size, and it and every container
     * around it visible. A control inside a hidden form (the public server's fields while a private server is chosen) used to count,
     * and the box pointed at the empty space where it would have been.
     */
    private Node resolve(String anchorId) {
        Scene scene = stage.getScene();
        if (scene == null) {
            return null;
        }
        for (Node node : scene.getRoot().lookupAll("#" + anchorId)) {
            if (node.getScene() != null && isShowing(node)) {
                Bounds bounds = node.getBoundsInLocal();
                if (bounds.getWidth() > 0 && bounds.getHeight() > 0) {
                    return node;
                }
            }
        }
        return null;
    }

    /** Whether the box is on the main window, at least in part */
    private boolean insideWindow(PopOver box) {
        Node content = box.getContentNode();
        Bounds card = content == null ? null : content.localToScreen(content.getBoundsInLocal());
        if (card == null || card.getWidth() <= 0 || card.getHeight() <= 0) {
            return false;
        }
        return card.intersects(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
    }

    /** Whether the node and every container it sits in are visible */
    static boolean isShowing(Node node) {
        for (Node n = node; n != null; n = n.getParent()) {
            if (!n.isVisible() || n.getOpacity() == 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Scrolls every scroll view the node sits in so that it is in sight. Returns true when anything moved: the layout then has to settle
     * before the box can point at it.
     */
    private static boolean scrollIntoView(Node node) {
        boolean moved = false;
        for (Node n = node.getParent(); n != null; n = n.getParent()) {
            if (n instanceof javafx.scene.control.ScrollPane scroll && scroll.getContent() != null) {
                Node content = scroll.getContent();
                Bounds inContent = content.sceneToLocal(node.localToScene(node.getBoundsInLocal()));
                Bounds viewport = scroll.getViewportBounds();
                double contentHeight = content.getBoundsInLocal().getHeight();
                double scrollable = contentHeight - viewport.getHeight();
                if (inContent == null || scrollable <= 0) {
                    continue;
                }
                double top = (scroll.getVvalue() - scroll.getVmin()) / (scroll.getVmax() - scroll.getVmin()) * scrollable;
                if (inContent.getMinY() < top || inContent.getMaxY() > top + viewport.getHeight()) {
                    //Some room above it, so the box can sit there
                    double wanted = Math.max(0, Math.min(scrollable, inContent.getMinY() - 80));
                    scroll.setVvalue(scroll.getVmin() + wanted / scrollable * (scroll.getVmax() - scroll.getVmin()));
                    moved = true;
                }
            }
        }
        return moved;
    }

    private void showStep(int i) {
        hideCurrent();
        index = i;
        anchorAttempts = 0;
        repairs = 0;

        Runnable onEnter = active.get(i).onEnter();
        if (onEnter != null) {
            onEnter.run();
        }
        // Defer so any view change from onEnter (and normal layout) settles before anchoring.
        Platform.runLater(() -> present(i));
    }

    private void present(int i) {
        if (i != index || suspended) {
            return;
        }

        TourStep step = active.get(i);
        if (step.centred()) {
            presentCentred(step, i);
            return;
        }

        Node node = resolve(step.anchorId());
        //Below the fold (the swaps list under the offers): bring it up, then point once the layout has moved
        if (node != null && scrollIntoView(node) && ++anchorAttempts < MAX_ANCHOR_ATTEMPTS) {
            PauseTransition settle = new PauseTransition(ANCHOR_RETRY_DELAY);
            settle.setOnFinished(e -> present(i));
            settle.play();
            return;
        }
        if (node == null) {
            // onEnter may have swapped the whole content pane — leaving Settings reloads the wallet
            // view — which cannot lay out within a single pulse. Retry on a real timer rather than a
            // nested runLater, which is not guaranteed to yield a frame between attempts.
            if (++anchorAttempts < MAX_ANCHOR_ATTEMPTS) {
                PauseTransition retry = new PauseTransition(ANCHOR_RETRY_DELAY);
                retry.setOnFinished(e -> present(i));
                retry.play();
            } else {
                log.info("Guided tour: skipped \"" + step.title() + "\", as #" + step.anchorId() + " is not on screen");
                skipUnresolved(i);
            }
            return;
        }

        highlight(node);
        area = areaOf(node);
        popOver = buildPopOver(step, i);
        if (!pointsWithArrow(SplashWindow.canBeSeeThrough())) {
            popOver.setArrowSize(0);
            popOver.setArrowIndent(0);
        }
        popOver.setArrowLocation(arrowLocationFor(node));
        popOver.show(node);
        beacon(node);
        watch(node, i);
    }

    /**
     * While the box is up, checks its control is still the one on screen, where it was. A screen rebuilt underneath (a sync redraws the
     * wallet view) left the box pointing at a control that was gone, and one that moved left it pointing beside it: either way the
     * step is shown again, on the control as it is now, or skipped if it has gone for good.
     */
    private void watch(Node node, int i) {
        //Where the control is, taken at the first check: the highlight, drawn with the box, can nudge a control's size and so its place
        //(a right-aligned button), and a box measured before that was taken down and put up again every check, as if it had moved
        watchedAt = null;
        watch = new javafx.animation.Timeline(new javafx.animation.KeyFrame(Duration.millis(400), e -> {
            if (i != index || popOver == null) {
                return;
            }
            Bounds now = node.getScene() == null ? null : node.localToScreen(node.getLayoutBounds());
            boolean gone = node.getScene() == null || !isShowing(node) || now == null;
            if (!gone && watchedAt == null) {
                watchedAt = now;
                return;
            }
            boolean moved = !gone && watchedAt != null
                    && (Math.abs(now.getMinX() - watchedAt.getMinX()) > 4 || Math.abs(now.getMinY() - watchedAt.getMinY()) > 4);
            //Closed by something other than the tour (a popup of the window below took it down), or put where it cannot be seen (a
            //tester's first tour highlighted its control with no box in sight): put it back
            boolean closed = !popOver.isShowing();
            boolean outside = !closed && !insideWindow(popOver);
            if ((gone || moved || closed || outside) && repairs++ < MAX_REPAIRS) {
                hideCurrent();
                anchorAttempts = 0;
                present(i);
            }
        }));
        watch.setCycleCount(javafx.animation.Animation.INDEFINITE);
        watch.play();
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
        finish(completed, true);
    }

    private void finish(boolean completed, boolean restoreView) {
        hideCurrent();
        index = active.size();
        if (clickAwayScene != null) {
            clickAwayScene.removeEventFilter(javafx.scene.input.MouseEvent.MOUSE_PRESSED, clickAway);
            clickAwayScene = null;
        }
        if (presence != null) {
            presence.stop();
            presence = null;
        }
        if (beaconLayer != null && beaconLayer.getParent() instanceof javafx.scene.layout.Pane parent) {
            parent.getChildren().remove(beaconLayer);
        }
        beaconLayer = null;
        if (completed && onComplete != null) {
            onComplete.run();
        }
        if (onExit != null && restoreView) {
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

        List<Region> controls = new ArrayList<>();
        //A one-step tour has no count to give
        controls.add(active.size() > 1 ? counter : new Region());
        //On the first step Back can do nothing; with an action as well there is no room for it, and "Open the wizard" was cut off
        if (i > 0 || step.action() == null) {
            controls.add(backButton);
        }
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

        //An action with three other controls (the count, Back or Skip, and Next or Done) is more than the card's width holds: "Open the
        //wizard" was cut off. Then the action takes a row of its own, under the others and to the right, where the eye ends up.
        Region actionRow = null;
        if (step.action() != null && controls.size() > 3) {
            Region action = controls.remove(controls.size() - 1);
            Region actionSpacer = new Region();
            HBox.setHgrow(actionSpacer, Priority.ALWAYS);
            HBox row = new HBox(actionSpacer, action);
            row.setAlignment(Pos.CENTER_RIGHT);
            actionRow = row;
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
        if (actionRow != null) {
            content.getChildren().add(actionRow);
        }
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
        //The bubble's pane only exists once the skin does, which is created as CSS first reaches the popup, after it is shown
        po.skinProperty().addListener((obs, was, is) -> applyAppTheme(po));
        po.setOnShown(e -> applyAppTheme(po));
        return po;
    }

    /** The bubble and arrow: the card's colour (-ag-bg-light) with the accent edge (-ag-accent) */
    static final String BUBBLE_STYLE = "-fx-fill: #1E2026; -fx-stroke: #cc1111; -fx-stroke-width: 1.25;";

    /**
     * Theme the popover's own scene and its bubble, as far as they exist yet. Safe to call more than once. The bubble's pane carries the
     * popover library's own stylesheet, which outranks the app's however they are attached: the arrow, the only part of the bubble not
     * under the card, came out the library's white. So the bubble's colours are set on it inline, which no stylesheet outranks.
     */
    static void applyAppTheme(PopOver po) {
        Scene poScene = po.getScene();
        if (poScene != null) {
            AppServices.addAshigaruStylesheets(poScene.getStylesheets());
        }
        if (po.getSkin() != null && po.getSkin().getNode() instanceof javafx.scene.Parent bubble) {
            for (Node border : bubble.lookupAll(".border")) {
                String style = border.getStyle() == null ? "" : border.getStyle();
                if (!border.styleProperty().isBound() && !style.contains(BUBBLE_STYLE)) {
                    border.setStyle(BUBBLE_STYLE + style);
                }
            }
        }
    }

    /**
     * Whether a box points at its control with an arrow. The arrow sits in a strip of the popup window beside the card, clear but for
     * the arrow itself. Where popups cannot be see-through (X11 without a compositor; Linux drawing with the graphics card), that strip
     * is painted solid, a dark band across the box with the arrow in it: there the box sits beside the control with no arrow, and the
     * highlight and beacon on the control show what it is about.
     */
    static boolean pointsWithArrow(boolean popupsCanBeSeeThrough) {
        return popupsCanBeSeeThrough;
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
        return arrowLocation(cx, cy, scene.getWidth(), scene.getHeight());
    }

    /**
     * Where the arrow sits, for a control centred at (cx, cy) in a window w by h: beside a control in the left column, else below it
     * (above it near the bottom), with the card centred on it. A card centred on a control near the right edge (Preview Tx0, the top
     * bar's lights) hung off the window, so there it extends to the left of the arrow, and near the left edge to the right.
     */
    static PopOver.ArrowLocation arrowLocation(double cx, double cy, double w, double h) {
        if (cx < w * 0.33 && cx < 260) {
            return PopOver.ArrowLocation.LEFT_CENTER;
        }
        boolean below = cy <= h * 0.66;
        double half = CARD_WIDTH / 2 + EDGE_MARGIN;
        if (cx + half > w) {
            return below ? PopOver.ArrowLocation.TOP_RIGHT : PopOver.ArrowLocation.BOTTOM_RIGHT;
        }
        if (cx - half < 0) {
            return below ? PopOver.ArrowLocation.TOP_LEFT : PopOver.ArrowLocation.BOTTOM_LEFT;
        }
        return below ? PopOver.ArrowLocation.TOP_CENTER : PopOver.ArrowLocation.BOTTOM_CENTER;
    }

    /** Room kept between a card and the window's edge */
    private static final double EDGE_MARGIN = 16;

    private void highlight(Node node) {
        if (!node.getStyleClass().contains(HIGHLIGHT_CLASS)) {
            node.getStyleClass().add(HIGHLIGHT_CLASS);
        }
        highlighted = node;
    }

    /**
     * The ring starts well outside the control and closes onto it as it fades in, pulses twice, then fades out: about two seconds.
     * Its size is driven directly, not by scaling, so its line stays the same width on a long, flat control.
     */
    private void beacon(Node node) {
        stopBeacon();
        javafx.scene.layout.Pane layer = beaconLayer();
        Bounds bounds = layer == null ? null : layer.sceneToLocal(node.localToScene(node.getLayoutBounds()));
        if (bounds == null || bounds.getWidth() <= 0) {
            return;
        }
        Region ring = new Region();
        ring.getStyleClass().add("tour-beacon");
        ring.setManaged(false);
        ring.setMouseTransparent(true);
        ring.setOpacity(0);
        javafx.beans.property.DoubleProperty grow = new javafx.beans.property.SimpleDoubleProperty();
        double pad = 5;
        Runnable place = () -> {
            double out = pad + grow.get();
            ring.resizeRelocate(bounds.getMinX() - out, bounds.getMinY() - out, bounds.getWidth() + 2 * out, bounds.getHeight() + 2 * out);
        };
        grow.addListener((obs, was, now) -> place.run());
        grow.set(BEACON_START);
        place.run();
        layer.getChildren().add(ring);
        beaconRing = ring;

        javafx.animation.Interpolator ease = javafx.animation.Interpolator.EASE_BOTH;
        beacon = new javafx.animation.Timeline(
                new javafx.animation.KeyFrame(Duration.ZERO, new javafx.animation.KeyValue(grow, BEACON_START), new javafx.animation.KeyValue(ring.opacityProperty(), 0)),
                new javafx.animation.KeyFrame(Duration.millis(320), new javafx.animation.KeyValue(grow, 0, javafx.animation.Interpolator.EASE_OUT),
                        new javafx.animation.KeyValue(ring.opacityProperty(), 1, javafx.animation.Interpolator.EASE_OUT)),
                new javafx.animation.KeyFrame(Duration.millis(570), new javafx.animation.KeyValue(grow, BEACON_PULSE, ease)),
                new javafx.animation.KeyFrame(Duration.millis(820), new javafx.animation.KeyValue(grow, 0, ease)),
                new javafx.animation.KeyFrame(Duration.millis(1070), new javafx.animation.KeyValue(grow, BEACON_PULSE, ease)),
                new javafx.animation.KeyFrame(Duration.millis(1320), new javafx.animation.KeyValue(grow, 0, ease),
                        new javafx.animation.KeyValue(ring.opacityProperty(), 1)),
                new javafx.animation.KeyFrame(BEACON_DURATION, new javafx.animation.KeyValue(ring.opacityProperty(), 0, ease)));
        beacon.setOnFinished(e -> stopBeacon());
        beacon.play();
    }

    /** A see-through layer over the whole window for the beacon, added to the window's root (a stack of the content and the dialog scrim) */
    private javafx.scene.layout.Pane beaconLayer() {
        if (beaconLayer != null && beaconLayer.getScene() == stage.getScene()) {
            return beaconLayer;
        }
        Scene scene = stage.getScene();
        if (scene == null || !(scene.getRoot() instanceof javafx.scene.layout.StackPane root)) {
            return null;
        }
        beaconLayer = new javafx.scene.layout.Pane();
        beaconLayer.setMouseTransparent(true);
        beaconLayer.setPickOnBounds(false);
        root.getChildren().add(beaconLayer);
        return beaconLayer;
    }

    private void stopBeacon() {
        if (beacon != null) {
            beacon.stop();
            beacon = null;
        }
        if (beaconRing != null && beaconRing.getParent() instanceof javafx.scene.layout.Pane parent) {
            parent.getChildren().remove(beaconRing);
        }
        beaconRing = null;
    }

    private void clearHighlight() {
        if (highlighted != null) {
            highlighted.getStyleClass().remove(HIGHLIGHT_CLASS);
            highlighted = null;
        }
    }

    private void hideCurrent() {
        if (watch != null) {
            watch.stop();
            watch = null;
        }
        stopBeacon();
        clearHighlight();
        area = null;
        if (popOver != null) {
            popOver.hide();
            popOver = null;
        }
    }
}
