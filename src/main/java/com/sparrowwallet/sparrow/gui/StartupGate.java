package com.sparrowwallet.sparrow.gui;

import java.util.function.Consumer;

/**
 * Decides when the main window may open while a server is configured: as soon as Tor is up (or not needed), not when the server has answered,
 * which over Tor can take most of a minute. Wallets open from disk meanwhile, and sync once connected. It does wait for Tor, so nothing in the
 * main window runs before there is a proxy to go through; if Tor takes too long, the timeout opens the window anyway. Used on the JavaFX thread.
 */
final class StartupGate {
    private final Consumer<String> open;
    private boolean opened;

    /** @param open runs once, with what to tell screen readers */
    StartupGate(Consumer<String> open) {
        this.open = open;
    }

    void torReady() {
        open("Opening workspace while the server connects\u2026");
    }

    void connected() {
        open("Connected. Opening workspace\u2026");
    }

    void timedOut() {
        open("Opening workspace while network connects\u2026");
    }

    private void open(String status) {
        if(!opened) {
            opened = true;
            open.accept(status);
        }
    }
}
