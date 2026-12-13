package com.sparrowwallet.sparrow.gui;

import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.Labeled;
import javafx.scene.control.TextInputControl;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * What the promotional videos are made with: the real app on a virtual display, a real pointer moved and clicked with xdotool (so the app gets
 * real mouse and key events, and the recording shows the pointer), ffmpeg recording the display, and a list of timed captions written beside the
 * recording for the composing script (docs/promo/compose.sh) to burn in.
 */
final class PromoDriver {
    /** The app is drawn at this scale, so a 1280x800 window is recorded at 1920x1200 and stays sharp at 1080p */
    static final double SCALE = Double.parseDouble(System.getProperty("glass.gtk.uiScale", "1.5"));

    private final Path out;
    private final String name;
    private Process ffmpeg;
    private long startedAt;
    private final List<String> cues = new ArrayList<>();
    //record.sh starts the pointer in the middle of the display
    private double mouseX = 960, mouseY = 600;
    private boolean parking;

    PromoDriver(Path out, String name) {
        this.out = out;
        this.name = name;
    }

    // ---------------------------------------------------------------- recording

    void startRecording() throws Exception {
        Files.createDirectories(out);
        String display = System.getenv("DISPLAY");
        int w = (int)Math.round(1280 * SCALE), h = (int)Math.round(800 * SCALE);
        ffmpeg = new ProcessBuilder("ffmpeg", "-y", "-loglevel", "error", "-f", "x11grab", "-draw_mouse", "1", "-framerate", "30",
                "-video_size", w + "x" + h, "-i", display + "+0,0", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "12", "-pix_fmt", "yuv444p",
                out.resolve(name + "-raw.mkv").toString())
                .redirectErrorStream(true).redirectOutput(out.resolve(name + "-ffmpeg.log").toFile()).start();
        startedAt = System.currentTimeMillis();
        pause(400);
    }

    void stopRecording() throws Exception {
        if(ffmpeg == null) {
            return;
        }
        ffmpeg.getOutputStream().write('q');
        ffmpeg.getOutputStream().flush();
        if(!ffmpeg.waitFor(60, TimeUnit.SECONDS)) {
            ffmpeg.destroy();
        }
        Files.write(out.resolve(name + "-cues.tsv"), cues, StandardCharsets.UTF_8);
        ffmpeg = null;
    }

    long now() {
        return System.currentTimeMillis() - startedAt;
    }

    /** A caption shown from now for {@code millis}, waiting that long; the composing script draws it under the app */
    void caption(String text, long millis) throws InterruptedException {
        cues.add("caption\t" + now() + "\t" + (now() + millis) + "\t" + text.replace('\t', ' ').replace('\n', ' '));
        pause(millis);
    }

    /** A caption shown from now while {@code work} runs, plus {@code after} millis */
    void caption(String text, long after, ThrowingRunnable work) throws Exception {
        long from = now();
        work.run();
        pause(after);
        cues.add("caption\t" + from + "\t" + now() + "\t" + text.replace('\t', ' ').replace('\n', ' '));
    }

    /** Leaves out the recording from {@code from} to now, for a wait nobody needs to watch */
    void cutSince(long from, String why) {
        cues.add("cut\t" + from + "\t" + now() + "\t" + why);
    }

    /** Plays what {@code work} does {@code factor} times faster */
    void faster(double factor, ThrowingRunnable work) throws Exception {
        long from = now();
        work.run();
        cues.add("speed\t" + from + "\t" + now() + "\t" + factor);
    }

    // ---------------------------------------------------------------- JavaFX

    static <T> T fx(Supplier<T> work) throws Exception {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                result.set(work.get());
            } catch(Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        if(!done.await(60, TimeUnit.SECONDS)) {
            throw new AssertionError("JavaFX did not answer");
        }
        if(failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        return result.get();
    }

    static void fxRun(Runnable work) throws Exception {
        fx(() -> {
            work.run();
            return null;
        });
    }

    static void pause(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }

    static void collect(Node node, List<Node> into) {
        into.add(node);
        if(node instanceof Parent parent) {
            for(Node child : parent.getChildrenUnmodifiable()) {
                collect(child, into);
            }
        }
    }

    static List<Window> windowsNewestFirst() {
        List<Window> windows = new ArrayList<>(Window.getWindows());
        Collections.reverse(windows);
        return windows.stream().filter(w -> w.isShowing() && w.getScene() != null).toList();
    }

    /** Every showing node of the newest window first, then the others */
    static List<Node> allNodes() {
        List<Node> all = new ArrayList<>();
        for(Window window : windowsNewestFirst()) {
            collect(window.getScene().getRoot(), all);
        }
        return all;
    }

    static boolean shown(Node node) {
        for(Node up = node; up != null; up = up.getParent()) {
            if(!up.isVisible()) {
                return false;
            }
        }
        return node.getScene() != null && node.getScene().getWindow() != null && node.getScene().getWindow().isShowing();
    }

    static Node byId(String id) {
        for(Window window : windowsNewestFirst()) {
            Node node = window.getScene().getRoot().lookup("#" + id);
            if(node != null) {
                return node;
            }
        }
        return null;
    }

    /** The first shown node, newest window first, that matches */
    static Node find(Predicate<Node> match) {
        return allNodes().stream().filter(PromoDriver::shown).filter(match).findFirst().orElse(null);
    }

    /** A button (or a card that is a button) whose own text, or a label inside it, is this text; case and surrounding space ignored */
    static Predicate<Node> buttonText(String text) {
        return node -> {
            if(!(node instanceof ButtonBase button) || node.isDisabled()) {
                return false;
            }
            if(button.getText() != null && text.equalsIgnoreCase(button.getText().trim())) {
                return true;
            }
            List<Node> inside = new ArrayList<>();
            collect(button, inside);
            return inside.stream().anyMatch(n -> n instanceof Labeled l && l.getText() != null && text.equalsIgnoreCase(l.getText().trim()));
        };
    }

    static Predicate<Node> labelText(String text) {
        return node -> node instanceof Labeled l && l.getText() != null && text.equalsIgnoreCase(l.getText().trim());
    }

    /** Waits up to {@code millis} for a node to show */
    static Node await(Supplier<Node> lookup, long millis, String what) throws Exception {
        long deadline = System.currentTimeMillis() + millis;
        while(System.currentTimeMillis() < deadline) {
            Node node = fx(lookup);
            if(node != null && fx(() -> shown(node))) {
                return node;
            }
            pause(150);
        }
        throw new AssertionError("Not shown: " + what);
    }

    static Node awaitId(String id) throws Exception {
        return await(() -> byId(id), 15_000, "#" + id);
    }

    static Node awaitButton(String text) throws Exception {
        return await(() -> find(buttonText(text)), 15_000, "button " + text);
    }

    static Node awaitLabel(String text) throws Exception {
        return await(() -> find(labelText(text)), 15_000, "label " + text);
    }

    static Window mainWindow() {
        return AshigaruGui.get().getMainStage();
    }

    static void closeDialogs() throws Exception {
        fxRun(() -> {
            Stage main = AshigaruGui.get().getMainStage();
            for(Window window : new ArrayList<>(Window.getWindows())) {
                if(window != main && window.isShowing()) {
                    window.hide();
                }
            }
        });
    }

    // ---------------------------------------------------------------- the pointer and keyboard

    /** The centre of a node on the screen, in the display's pixels */
    static double[] centre(Node node, double fx, double fy) throws Exception {
        return fx(() -> {
            Bounds b = node.localToScreen(node.getLayoutBounds());
            if(b == null) {
                throw new AssertionError("not on screen: " + node);
            }
            return new double[] {(b.getMinX() + b.getWidth() * fx) * SCALE, (b.getMinY() + b.getHeight() * fy) * SCALE};
        });
    }

    /** Glides the pointer to (x, y) in display pixels, the way a hand would, over {@code millis} */
    void glide(double x, double y, long millis) throws Exception {
        //Where the pointer goes and when, for the mobile cut's crop to follow; a parked pointer is out of the way, not a place to look
        cues.add((parking ? "park" : "pointer") + "\t" + now() + "\t" + (now() + millis) + "\t" + Math.round(x) + "," + Math.round(y));
        int steps = Math.max(6, (int)(millis / 16));
        double x0 = mouseX, y0 = mouseY;
        for(int i = 1; i <= steps; i++) {
            double t = (double)i / steps;
            double e = t < 0.5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2;
            xdo("mousemove", String.valueOf(Math.round(x0 + (x - x0) * e)), String.valueOf(Math.round(y0 + (y - y0) * e)));
            pause(millis / steps);
        }
        mouseX = x;
        mouseY = y;
    }

    void moveTo(Node node) throws Exception {
        moveTo(node, 0.5, 0.5);
    }

    void moveTo(Node node, double fx, double fy) throws Exception {
        double[] c = centre(node, fx, fy);
        double distance = Math.hypot(c[0] - mouseX, c[1] - mouseY);
        glide(c[0], c[1], (long)Math.max(350, Math.min(1100, distance * 0.75)));
    }

    void click(Node node) throws Exception {
        moveTo(node);
        pause(220);
        xdo("click", "1");
        pause(450);
    }

    /**
     * For a button whose real action would reach the network (which the sandbox does not have): the pointer goes to it and presses, and
     * {@code instead} shows what the app shows next
     */
    void pressInstead(Node node, Runnable instead) throws Exception {
        moveTo(node);
        pause(250);
        fxRun(() -> {
            if(node instanceof ButtonBase button) {
                button.arm();
            }
        });
        pause(140);
        fxRun(() -> {
            if(node instanceof ButtonBase button) {
                button.disarm();
            }
        });
        Platform.runLater(instead);
        pause(450);
    }

    /** Puts the text on the clipboard, clicks into the field and pastes it with the keyboard */
    void pasteInto(Node field, String text) throws Exception {
        fxRun(() -> {
            javafx.scene.input.ClipboardContent content = new javafx.scene.input.ClipboardContent();
            content.putString(text);
            javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
        });
        click(field);
        key("ctrl+v");
    }

    void clickButton(String text) throws Exception {
        click(awaitButton(text));
    }

    void clickId(String id) throws Exception {
        click(awaitId(id));
    }

    void hover(Node node, long millis) throws Exception {
        moveTo(node);
        pause(millis);
    }

    /** Clicks into a field and types into it, a key at a time */
    void typeInto(Node field, String text, int delayMillis) throws Exception {
        click(field);
        fxRun(() -> ((TextInputControl)field).requestFocus());
        type(text, delayMillis);
    }

    void type(String text, int delayMillis) throws Exception {
        xdo("type", "--delay", String.valueOf(delayMillis), "--", text);
    }

    void key(String key) throws Exception {
        xdo("key", key);
        pause(200);
    }

    /** Scrolls with the mouse wheel over a node: positive is down */
    void scroll(Node over, int notches) throws Exception {
        moveTo(over);
        for(int i = 0; i < Math.abs(notches); i++) {
            xdo("click", notches > 0 ? "5" : "4");
            pause(90);
        }
        pause(300);
    }

    /** Parks the pointer somewhere out of the way */
    void park() throws Exception {
        parking = true;
        try {
            glide(1280 * SCALE - 40, 800 * SCALE - 40, 600);
        } finally {
            parking = false;
        }
    }

    /** Where the mobile cut should look from now, without moving the pointer: for what changes on screen while the pointer is parked */
    void focus(Node node) throws Exception {
        focus(node, 0.5, 0.5);
    }

    void focus(Node node, double fx, double fy) throws Exception {
        double[] c = centre(node, fx, fy);
        cues.add("focus\t" + now() + "\t" + now() + "\t" + Math.round(c[0]) + "," + Math.round(c[1]));
    }

    static void xdo(String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add("xdotool");
        Collections.addAll(command, args);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if(!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroy();
            throw new AssertionError("xdotool did not finish: " + command);
        }
        if(process.exitValue() != 0) {
            throw new AssertionError("xdotool " + command + ": " + new String(process.getInputStream().readAllBytes()));
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
