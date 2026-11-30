package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.preferences.PreferenceGroup;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The tours' content, from a tester's notes */
class GuidedToursTest {
    private static final GuidedTours.Navigator NAV = new GuidedTours.Navigator() {
        @Override
        public void showWallet() {}

        @Override
        public void showSettings(PreferenceGroup group) {}

        @Override
        public void showTool(ToolsController.Tool tool) {}

        @Override
        public void showAccount(GuidedTours.Account account) {}

        @Override
        public boolean hasWallet() {
            return true;
        }

        @Override
        public void startWalletCreation(WizardGuide.Kind kind) {}
    };

    private static List<TourManager.TourStep> steps(GuidedTours.Topic topic) {
        return GuidedTours.steps(topic, NAV);
    }

    private static TourManager.TourStep titled(GuidedTours.Topic topic, String title) {
        return steps(topic).stream().filter(step -> step.title().equals(title)).findFirst()
                .orElseThrow(() -> new AssertionError("no step \"" + title + "\" in " + topic));
    }

    @Test
    void mixingStartsByChoosingAWalletAndSaysHowToMixSafely() {
        assertEquals("walletSelector", steps(GuidedTours.Topic.MIXING).get(0).anchorId());
        String safely = titled(GuidedTours.Topic.MIXING, "Mix safely").body();
        assertTrue(safely.contains("links every coin you tick") && safely.contains("Badbank"), safely);
        assertTrue(titled(GuidedTours.Topic.MIXING, "Start Mixing").body().contains("never leave your wallet"));
    }

    @Test
    void theServerTourPointsAtTheBlockHeightOnItsOwn() {
        assertEquals("blockHeightLabel", titled(GuidedTours.Topic.SERVER, "Block height").anchorId());
        assertEquals("serverLabel", titled(GuidedTours.Topic.SERVER, "Your server").anchorId());
    }

    @Test
    void theSwapsTourPointsAtTheAddressFieldForTheAddress() {
        assertEquals("xmrAddressField", titled(GuidedTours.Topic.SWAPS, "Your Monero address").anchorId());
        assertEquals("offersTable", titled(GuidedTours.Topic.SWAPS, "Choose an offer").anchorId());
        assertFalse(titled(GuidedTours.Topic.SWAPS, "The swap light").body().contains("how many swaps are unfinished"));
    }

    @Test
    void gettingStartedSaysWhatItShows() {
        List<TourManager.TourStep> steps = steps(GuidedTours.Topic.GETTING_STARTED);
        steps.forEach(step -> assertFalse(step.body().contains("at the bottom"), step.title()));
        assertFalse(titled(GuidedTours.Topic.GETTING_STARTED, "Current wallet").body().contains("at all times"));
        assertTrue(titled(GuidedTours.Topic.GETTING_STARTED, "Connection & network").body().contains("coordinator"));
        assertTrue(titled(GuidedTours.Topic.GETTING_STARTED, "Your balance").body().contains("not counting the change"));
    }
}
