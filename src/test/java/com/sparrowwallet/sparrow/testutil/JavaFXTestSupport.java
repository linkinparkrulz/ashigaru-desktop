package com.sparrowwallet.sparrow.testutil;

import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Minimal JavaFX toolkit bootstrap for tests that need to run code on the JavaFX Application
 * Thread (e.g. anything wrapped in Platform.runLater, or touching javafx.beans properties) but
 * don't need a full UI test framework. No Stage/Scene is ever shown.
 */
public final class JavaFXTestSupport {
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);

    private JavaFXTestSupport() {
    }

    public static void ensureStarted() {
        if (STARTED.compareAndSet(false, true)) {
            try {
                Platform.startup(() -> {});
            } catch (IllegalStateException e) {
                // Toolkit already started by another test class in this JVM - fine.
            }
        }
    }

    /**
     * A press of the platform's shortcut combination with this key: Ctrl off a Mac, Cmd on one. KeyEvent.isShortcutDown()
     * reads the platform's own modifier, so an event built with controlDown alone is the shortcut only off a Mac.
     */
    public static KeyEvent shortcut(KeyCode code) {
        boolean mac = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
        return new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, !mac, false, mac);
    }

    /**
     * Runs action on the JavaFX Application Thread and blocks until it completes. Also useful
     * as a no-op "flush" after calling production code that itself does Platform.runLater(...):
     * since the FX Application Thread processes its queue in submission order, waiting on a
     * runnable queued after that call guarantees the earlier one has already finished.
     * Whatever action throws, a failed assertion included, is thrown again here, so that it fails the test
     * instead of ending on the JavaFX thread.
     */
    public static void runAndWait(Runnable action) throws InterruptedException {
        ensureStarted();
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                action.run();
            } catch(Throwable t) {
                failure.set(t);
            } finally {
                latch.countDown();
            }
        });
        if (!latch.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for the JavaFX Application Thread");
        }
        if(failure.get() instanceof Error error) {
            throw error;
        }
        if(failure.get() instanceof RuntimeException exception) {
            throw exception;
        }
    }

    /** Waits until JavaFX has drawn this many frames, so that what was shown or closed before has reached the renderer */
    public static void awaitPulses(int count) throws InterruptedException {
        ensureStarted();
        CountDownLatch pulses = new CountDownLatch(count);
        runAndWait(() -> new AnimationTimer() {
            @Override
            public void handle(long now) {
                pulses.countDown();
                if(pulses.getCount() == 0) {
                    stop();
                }
            }
        }.start());
        if(!pulses.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for JavaFX to draw");
        }
    }
}
