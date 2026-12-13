package com.sparrowwallet.sparrow.gui;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ToggleButton;
import javafx.stage.Window;
import org.controlsfx.control.PopOver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.ArrayList;
import java.util.List;

import static com.sparrowwallet.sparrow.gui.PromoDriver.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A tester's report, in the real app: part way through a guided tour, without Done or Skip, they went to Tools → Sign, and the tour came
 * back over it. Every step of every topic is left that way with a real pointer, and the tour must be gone for good and the user still on
 * Sign. Run on a virtual display, on its own (the app starts once per JVM):
 *
 * <pre>TOUR_APP=1 xvfb-run -a -s "-screen 0 1920x1200x24" ./gradlew :test --tests '*TourClickAwayAppTest*' --rerun</pre>
 */
@EnabledIfEnvironmentVariable(named = "TOUR_APP", matches = ".+")
class TourClickAwayAppTest {
    private final PromoDriver d = new PromoDriver(java.nio.file.Path.of("build"), "tour-click-away");

    @Test
    void goingToToolsSignPartWayThroughATourEndsIt() throws Exception {
        PromoVideosTest.startApp(true, config -> {
            config.setFirstRun(false);
            config.setTourShown(true);
            config.setSwapsEnabled(true);
            config.setServerType(com.sparrowwallet.sparrow.net.ServerType.ELECTRUM_SERVER);
            config.setElectrumServer(new com.sparrowwallet.sparrow.io.Server("tcp://sample-dojo.example.org:50001", "Your Dojo"));
        }, null);
        //The swap engine cannot start here; as available, Swaps shows in Tools and Swap to XMR in Badbank, which the Swaps tour points at
        PromoVideosTest.setField(com.sparrowwallet.sparrow.swap.SwapService.get(), com.sparrowwallet.sparrow.swap.SwapService.class, "available", Boolean.TRUE);
        pause(3000);
        PromoVideosTest.openSampleWallet();
        pause(5000);

        List<String> failures = new ArrayList<>();
        //TOUR_TOPICS=sign-verify,swaps runs only those
        List<String> only = List.of(System.getenv().getOrDefault("TOUR_TOPICS", "").split(","));
        for(GuidedTours.Topic topic : GuidedTours.Topic.values()) {
            if(!only.get(0).isEmpty() && !only.contains(topic.getId())) {
                continue;
            }
            int steps = startTopic(topic);
            for(int k = 0; k < steps; k++) {
                if(k > 0) {
                    startTopic(topic);
                    //A step whose control is hidden here is skipped, so a topic can show fewer steps than its count
                    boolean reached = true;
                    for(int i = 0; i < k && reached; i++) {
                        reached = next();
                    }
                    if(!reached) {
                        fxRun(() -> nextButton().fire());
                        break;
                    }
                }
                String where = topic.getId() + " step " + (k + 1) + " (" + fx(() -> TourManager.current().currentStep().title()) + ")";
                d.clickId("toolsBtn");
                shot(topic.getId() + "-" + k);
                d.clickId("bip47SignerButton");
                String problem = settledAway();
                System.out.println("TOUR " + where + ": " + (problem == null ? "closed, on Sign" : problem));
                if(problem != null) {
                    failures.add(where + ": " + problem);
                }
            }
        }

        //A click as one step gives way to the next, while no box is up
        startTopic(GuidedTours.Topic.SIGN_VERIFY);
        d.moveTo(awaitId("bip47VerifierButton"));
        pause(300);
        fxRun(() -> nextButton().fire());
        xdo("click", "1");
        String problem = settledOn("bip47VerifierButton");
        System.out.println("TOUR click between steps: " + (problem == null ? "closed, on Verifier" : problem));
        if(problem != null) {
            failures.add("between steps: " + problem);
        }

        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    private static void shot(String name) throws Exception {
        String dir = System.getenv("TOUR_SHOTS");
        if(dir != null) {
            new ProcessBuilder("import", "-window", "root", dir + "/" + name + ".png").start().waitFor();
        }
    }

    /** Starts a topic from Tools → Guided Tour and waits for its first box; returns how many steps it has */
    private int startTopic(GuidedTours.Topic topic) throws Exception {
        if(topic == GuidedTours.Topic.GETTING_STARTED) {
            Platform.runLater(() -> AshigaruGui.get().getMainController().startTopic(topic));
            //The welcome slides offer the tour on their last page
            awaitButton("Next");
            for(int page = 0; page < 20; page++) {
                Node take = fx(() -> find(buttonText("Take the tour")));
                if(take != null) {
                    fxRun(() -> ((Button)take).fire());
                    break;
                }
                Node nextPage = fx(() -> find(buttonText("Next")));
                fxRun(() -> ((Button)nextPage).fire());
                pause(300);
            }
        } else {
            fxRun(() -> AshigaruGui.get().getMainController().startTopic(topic));
        }
        awaitBox();
        String counter = counter();
        return Integer.parseInt(counter.substring(counter.indexOf('/') + 1).strip());
    }

    /** Moves to the next step; false, without moving, on the last */
    private boolean next() throws Exception {
        String at = counter();
        String[] parts = at.split("/");
        if(parts[0].strip().equals(parts[1].strip())) {
            return false;
        }
        fxRun(() -> nextButton().fire());
        for(int i = 0; i < 300; i++) {
            pause(50);
            String now = counter();
            if(now != null && !now.equals(at)) {
                pause(500);
                return true;
            }
        }
        shot("stuck-" + at.replace(" / ", "-of-"));
        throw new AssertionError("the tour did not move on from " + at + "; it shows " + counter());
    }

    /** The box's "k / n", or null with no box */
    private static String counter() throws Exception {
        return fx(() -> {
            PopOver box = TourManager.current() == null ? null : TourManager.current().currentBox();
            if(box == null) {
                return null;
            }
            for(Node n : box.getContentNode().lookupAll(".tour-pop-counter")) {
                return ((javafx.scene.control.Label)n).getText();
            }
            return "1 / 1";
        });
    }

    private static Button nextButton() {
        return TourManager.current().currentBox().getContentNode().lookupAll(".button").stream()
                .map(Button.class::cast).filter(b -> b.getText().equals("Next") || b.getText().equals("Done")).findFirst().orElseThrow();
    }

    private void awaitBox() throws Exception {
        for(int i = 0; i < 100; i++) {
            if(fx(() -> TourManager.current() != null && TourManager.current().currentBox() != null)) {
                pause(600);
                return;
            }
            pause(50);
        }
        fail("no box");
    }

    private String settledAway() throws Exception {
        return settledOn("bip47SignerButton");
    }

    /** Watches for four seconds (the tour retries a missing control for one and a half): null if no box came back and the tab stayed */
    private String settledOn(String tab) throws Exception {
        for(int i = 0; i < 40; i++) {
            pause(100);
            //The tour's own box: one it has just put away fades out for a fifth of a second, its window still open
            boolean box = fx(() -> TourManager.current() != null && TourManager.current().currentBox() != null);
            if(box) {
                return "a tour box is showing " + (i + 1) * 100 + " ms after the click, on \""
                        + fx(() -> TourManager.current().currentStep() == null ? "?" : TourManager.current().currentStep().title()) + "\"";
            }
        }
        if(fx(() -> Window.getWindows().stream().anyMatch(w -> w instanceof PopOver && w.isShowing()))) {
            return "a tour box is still on screen";
        }
        if(!fx(() -> TourManager.current().finished())) {
            return "the tour is still running";
        }
        Node selected = byId(tab);
        if(selected == null || !fx(() -> ((ToggleButton)selected).isSelected() && selected.getScene() != null)) {
            return "the user was taken away from #" + tab;
        }
        return null;
    }
}
