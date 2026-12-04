package com.sparrowwallet.sparrow.gui;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The wallet tours explain the wizard on its own screens: the right note for each tour, and none outside a tour */
class WizardGuideTest {
    @AfterEach
    void endGuide() {
        WizardGuide.end();
    }

    @Test
    void everyScreenATourGoesThroughHasItsNote() {
        for(String screen : List.of("Name your wallet", "Choose wallet type", "Seed length", "Seed words", "A passphrase, not a password",
                "No dice?", "Word 3", "Your passphrase", "BIP39 passphrase")) {
            assertNotNull(WizardGuide.noteFor(WizardGuide.Kind.CREATE, screen), screen);
            assertNotNull(WizardGuide.noteFor(WizardGuide.Kind.RESTORE, screen), screen);
        }
        for(String screen : List.of("Name your wallet", "Choose wallet type", "Watch-only wallet")) {
            assertNotNull(WizardGuide.noteFor(WizardGuide.Kind.WATCH_ONLY, screen), screen);
        }
        assertNotNull(WizardGuide.noteFor(WizardGuide.Kind.RESTORE, "Discovering accounts"));
    }

    @Test
    void eachTourSaysWhatToChooseForItself() {
        assertTrue(WizardGuide.noteFor(WizardGuide.Kind.CREATE, "Choose wallet type").contains("Hot wallet"));
        assertTrue(WizardGuide.noteFor(WizardGuide.Kind.WATCH_ONLY, "Choose wallet type").contains("Watch-only"));
        assertTrue(WizardGuide.noteFor(WizardGuide.Kind.CREATE, "Seed length").contains("12 or 24"), "both lengths are offered");
        assertTrue(WizardGuide.noteFor(WizardGuide.Kind.RESTORE, "Seed length").contains("your backup"));
        assertTrue(WizardGuide.noteFor(WizardGuide.Kind.CREATE, "Seed words").contains("Generate New"));
        assertTrue(WizardGuide.noteFor(WizardGuide.Kind.RESTORE, "Seed words").contains("in order"));
        assertTrue(WizardGuide.noteFor(WizardGuide.Kind.RESTORE, "BIP39 passphrase").contains("exactly"));
    }

    @Test
    void outsideATourTheWizardIsAsItWas() {
        assertNull(WizardGuide.active());
        assertNull(WizardGuide.noteFor(null, "Name your wallet"));
        assertNull(WizardGuide.note(null, "Name your wallet"));
        assertNull(WizardGuide.noteFor(WizardGuide.Kind.CREATE, "Some other screen"));
        WizardGuide.begin(WizardGuide.Kind.CREATE);
        assertEquals(WizardGuide.Kind.CREATE, WizardGuide.active());
        WizardGuide.end();
        assertNull(WizardGuide.active());
    }
}
