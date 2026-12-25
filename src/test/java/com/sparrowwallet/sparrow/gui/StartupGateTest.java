package com.sparrowwallet.sparrow.gui;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The main window opens once Tor is up, without waiting for the server */
class StartupGateTest {
    private final List<String> opened = new ArrayList<>();
    private final StartupGate gate = new StartupGate(opened::add);

    @Test
    void torIsEnoughToOpen() {
        assertTrue(opened.isEmpty(), "nothing opens before there is a proxy to go through");
        gate.torReady();
        assertEquals(List.of("Opening workspace while the server connects…"), opened);
    }

    @Test
    void itOpensOnce() {
        gate.torReady();
        gate.connected();
        gate.timedOut();
        gate.torReady();
        assertEquals(1, opened.size());
    }

    @Test
    void theTimeoutOpensWhenTorNeverComesUp() {
        gate.timedOut();
        gate.torReady();
        assertEquals(List.of("Opening workspace while network connects…"), opened);
    }
}
