package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AshigaruTerminal;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.Parent;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextInputControl;
import javafx.stage.Window;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Takes the pictures in docs/images by running the real application (its real main window, menus and dialogs) under a virtual display, with a
 * throw-away home folder and a made-up wallet, and capturing the screen. Run it with a 1280x800 display:
 *
 * <pre>DOC_SCREENSHOTS=/tmp/shots xvfb-run -a -s "-screen 0 1280x800x24" ./gradlew :test --tests '*DocScreenshotsTest*'</pre>
 *
 * It only runs when DOC_SCREENSHOTS names a folder, so the normal test run does not start the application.
 */
@EnabledIfEnvironmentVariable(named = "DOC_SCREENSHOTS", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DocScreenshotsTest {
    private static final Path out = Path.of(System.getenv("DOC_SCREENSHOTS"));

    /** Runs on the JavaFX thread and waits for the result */
    private static <T> T fx(Supplier<T> work) throws Exception {
        java.util.concurrent.atomic.AtomicReference<T> result = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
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
        assertTrue(done.await(60, TimeUnit.SECONDS), "JavaFX did not answer");
        if(failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        return result.get();
    }

    private static void pause(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }

    /** Saves the whole virtual screen */
    private void shot(String name) throws Exception {
        shot(name, () -> {});
    }

    /** {@code lastMinute} runs just before the picture, for what the screen's own timers would otherwise undo */
    private void shot(String name, ThrowingRunnable lastMinute) throws Exception {
        com.sparrowwallet.sparrow.EventManager.get().post(new com.sparrowwallet.sparrow.event.ConnectionEvent(List.of("Sample server", "1.4"), "", 903_950, null,
                java.util.Map.of(), java.util.Set.of(), 1.0));
        pause(900);
        //The sample server and coordinator do not exist, so what the real start-up reported to the top bar is replaced by a healthy state
        com.sparrowwallet.sparrow.whirlpool.CoordinatorStatus.get().startupSucceeded();
        fx(() -> {
            try {
                java.lang.reflect.Method refresh = AshigaruMainController.class.getDeclaredMethod("refreshLights");
                refresh.setAccessible(true);
                refresh.invoke(AshigaruGui.get().getMainController());
            } catch(ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            return null;
        });
        pause(300);
        lastMinute.run();
        if(swapsOn) {
            fx(() -> {
                try {
                    java.lang.reflect.Method light = AshigaruMainController.class.getDeclaredMethod("setLight", javafx.scene.control.Label.class, String.class, String.class, String.class);
                    light.setAccessible(true);
                    light.invoke(null, byId("swapLightLabel"), "Swaps \u00b7 on", null, "connected");
                } catch(ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
                return null;
            });
        }
        pause(150);
        Path file = out.resolve(name + ".png");
        Process process = new ProcessBuilder("import", "-window", "root", file.toString()).redirectErrorStream(true).start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes()));
        assertTrue(Files.size(file) > 5_000, name);
    }

    private static File walletFile;
    /** True while the Swaps screens are drawn: the engine is not really running here, so the top bar light is set to what a running engine shows */
    private static boolean swapsOn;

    private static File prepareHome(Path home) throws Exception {
        System.setProperty(AshigaruTerminal.APP_HOME_PROPERTY, home.toString());
        Files.createDirectories(home.resolve("wallets"));

        Wallet wallet = SampleWallets.whirlpoolWallet("Sample");
        Date now = new Date();
        SampleWallets.fund(wallet, 0, 5_000_000, 903_100, new Date(now.getTime() - 9 * 86_400_000L), "Exchange withdrawal");
        SampleWallets.fund(wallet, 1, 1_250_000, 903_950, new Date(now.getTime() - 2 * 86_400_000L), "Salary");
        Wallet postmix = wallet.getChildWallet(StandardAccount.WHIRLPOOL_POSTMIX);
        SampleWallets.fund(postmix, 0, 1_000_000, 903_500, new Date(now.getTime() - 5 * 86_400_000L), null);
        SampleWallets.fund(postmix, 1, 1_000_000, 903_500, new Date(now.getTime() - 5 * 86_400_000L), null);
        SampleWallets.fund(postmix, 2, 5_000_000, 903_500, new Date(now.getTime() - 5 * 86_400_000L), null);
        //A mixed coin spent, with its change back in Postmix: the one kind of Postmix coin that can be swapped
        com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex spentMix = SampleWallets.fund(postmix, 3, 1_000_000, 903_500, new Date(now.getTime() - 5 * 86_400_000L), null);
        SampleWallets.spendWithChange(postmix, spentMix, 600_000, 398_760, 0, 903_800, new Date(now.getTime() - 3 * 86_400_000L));

        //Saved the way the app saves a new wallet that has no password
        Storage storage = new Storage(Storage.getWalletFile(wallet.getName()));
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        storage.saveWallet(wallet);
        for(Wallet child : wallet.getChildWallets()) {
            storage.saveWallet(child);
        }
        return storage.getWalletFile();
    }


    /** The node with this fx:id in any open window, newest window first */
    private static Node byId(String id) {
        List<Window> windows = new java.util.ArrayList<>(Window.getWindows());
        java.util.Collections.reverse(windows);
        for(Window window : windows) {
            if(window.isShowing() && window.getScene() != null) {
                Node node = window.getScene().getRoot().lookup("#" + id);
                if(node != null) {
                    return node;
                }
            }
        }
        return null;
    }

    private static <T extends Node> T need(String id) {
        @SuppressWarnings("unchecked") T node = (T)byId(id);
        assertNotNull(node, "no node with id " + id);
        return node;
    }

    private static void fire(String id) throws Exception {
        fx(() -> {
            Node node = need(id);
            if(node instanceof ButtonBase button) {
                button.fire();
            } else {
                throw new AssertionError(id + " is not a button");
            }
            return null;
        });
    }

    /** For buttons that open a dialog with showAndWait, which does not return until the dialog is closed */
    private static void fireAndLeave(String id) throws Exception {
        Platform.runLater(() -> {
            Node node = byId(id);
            if(node instanceof ButtonBase button) {
                button.fire();
            }
        });
        pause(1500);
    }

    /** The newest showing window other than the main one, or the main window when there is none */
    private static Window topWindow() {
        List<Window> windows = new java.util.ArrayList<>(Window.getWindows());
        java.util.Collections.reverse(windows);
        Stage main = AshigaruGui.get().getMainStage();
        return windows.stream().filter(w -> w != main && w.isShowing() && w.getScene() != null).findFirst().orElse(main);
    }

    private static void collect(Node node, List<Node> into) {
        into.add(node);
        if(node instanceof Parent parent) {
            for(Node child : parent.getChildrenUnmodifiable()) {
                collect(child, into);
            }
        }
    }

    /** Presses the button with this text (case does not matter) in the newest dialog, without waiting for the dialog to close */
    private static void fireText(String text) throws Exception {
        Platform.runLater(() -> {
            List<Node> all = new java.util.ArrayList<>();
            collect(topWindow().getScene().getRoot(), all);
            ButtonBase button = all.stream().filter(n -> n instanceof ButtonBase b && b.getText() != null && text.equalsIgnoreCase(b.getText().trim())).map(n -> (ButtonBase)n).findFirst()
                    .orElseThrow(() -> new AssertionError("no button " + text));
            button.fire();
        });
        pause(1500);
    }

    private static void typeFirstInput(String text) throws Exception {
        fx(() -> {
            List<Node> all = new java.util.ArrayList<>();
            collect(topWindow().getScene().getRoot(), all);
            TextInputControl field = all.stream().filter(n -> n instanceof TextInputControl && n.isVisible()).map(n -> (TextInputControl)n).findFirst()
                    .orElseThrow(() -> new AssertionError("no input"));
            field.setText(text);
            return null;
        });
    }

    /** Clicks a card-like node by the text of a label inside it */
    private static void clickLabel(String text) throws Exception {
        Platform.runLater(() -> {
            List<Node> all = new java.util.ArrayList<>();
            collect(topWindow().getScene().getRoot(), all);
            Node label = all.stream().filter(n -> n instanceof javafx.scene.control.Labeled l && l.getText() != null && text.equalsIgnoreCase(l.getText().trim())).findFirst()
                    .orElseThrow(() -> new AssertionError("no label " + text));
            for(Node up = label; up != null; up = up.getParent()) {
                if(up instanceof ButtonBase button) {
                    button.fire();
                    return;
                }
            }
            javafx.event.Event.fireEvent(label, new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0,
                    javafx.scene.input.MouseButton.PRIMARY, 1, false, false, false, false, true, false, false, true, false, false, null));
        });
        pause(1500);
    }

    /** Presses the first button (or card) whose text or label contains one of these, in order of preference, else the first that is not Cancel */
    private static boolean advance(String... preferred) throws Exception {
        boolean[] done = {false};
        fx(() -> {
            Window window = topWindow();
            if(window == AshigaruGui.get().getMainStage()) {
                return null;
            }
            List<Node> all = new java.util.ArrayList<>();
            collect(window.getScene().getRoot(), all);
            List<ButtonBase> buttons = all.stream().filter(n -> n instanceof ButtonBase && n.isVisible() && !n.isDisabled()).map(n -> (ButtonBase)n).toList();
            for(String want : preferred) {
                for(ButtonBase button : buttons) {
                    List<Node> inside = new java.util.ArrayList<>();
                    collect(button, inside);
                    boolean match = inside.stream().anyMatch(n -> n instanceof javafx.scene.control.Labeled l && l.getText() != null && l.getText().toLowerCase().contains(want.toLowerCase()));
                    if(match) {
                        button.fire();
                        done[0] = true;
                        return null;
                    }
                }
            }
            for(ButtonBase button : buttons) {
                if(!"Cancel".equalsIgnoreCase(button.getText())) {
                    button.fire();
                    done[0] = true;
                    return null;
                }
            }
            return null;
        });
        pause(1800);
        return done[0];
    }

    /** Types one dice roll, a digit per box, into the visible boxes of the newest dialog */
    private static void roll(String digits) throws Exception {
        fx(() -> {
            List<Node> all = new java.util.ArrayList<>();
            collect(topWindow().getScene().getRoot(), all);
            List<TextInputControl> boxes = all.stream().filter(n -> n instanceof TextInputControl && n.isVisible()).map(n -> (TextInputControl)n).toList();
            assertEquals(digits.length(), boxes.size(), "dice boxes");
            for(int i = 0; i < boxes.size(); i++) {
                boxes.get(i).setText(digits.substring(i, i + 1));
            }
            return null;
        });
        pause(400);
    }

    /** Lists the window's title, labels and buttons, to see what a dialog offers */
    private static void describe(String where) throws Exception {
        String text = fx(() -> {
            Window window = topWindow();
            List<Node> all = new java.util.ArrayList<>();
            collect(window.getScene().getRoot(), all);
            StringBuilder b = new StringBuilder("== " + where + " (" + window.getClass().getSimpleName() + ")\n");
            for(Node n : all) {
                if(n.isVisible() && n instanceof javafx.scene.control.Labeled l && l.getText() != null && !l.getText().isBlank()) {
                    b.append(n instanceof ButtonBase ? "  [button] " : "  [label] ").append(l.getText().replace('\n', ' ')).append(n.getId() != null ? "  #" + n.getId() : "").append('\n');
                } else if(n.isVisible() && n instanceof TextInputControl t) {
                    b.append("  [input] ").append(t.getPromptText()).append("  #").append(n.getId()).append('\n');
                }
            }
            return b.toString();
        });
        System.out.println("DESCRIBE " + text);
    }

    private static void type(String id, String text) throws Exception {
        fx(() -> {
            TextInputControl field = need(id);
            field.setText(text);
            return null;
        });
    }

    /** Closes every window but the main one */
    private static void closeDialogs() throws Exception {
        fx(() -> {
            Stage main = AshigaruGui.get().getMainStage();
            for(Window window : new java.util.ArrayList<>(Window.getWindows())) {
                if(window != main && window.isShowing()) {
                    window.hide();
                }
            }
            return null;
        });
    }

    private final java.util.List<String> failures = new java.util.ArrayList<>();

    /** One picture; a failure is noted and the rest are still taken */
    private void step(String name, ThrowingRunnable work) {
        step(name, work, () -> {});
    }

    private void step(String name, ThrowingRunnable work, ThrowingRunnable lastMinute) {
        try {
            work.run();
            shot(name, lastMinute);
        } catch(Throwable t) {
            failures.add(name + ": " + t);
            t.printStackTrace();
            try {
                closeDialogs();
            } catch(Exception ignored) {
            }
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    @BeforeAll
    static void startTheApp() throws Exception {
        System.setProperty("prism.order", "sw");
        Path home = Files.createTempDirectory("ashigaru-doc-home");
        walletFile = prepareHome(home);
        Files.createDirectories(out);

        Config config = Config.get();
        config.setFirstRun(false);
        config.setTourShown(true);
        config.setUpdateCheckConsent(false);
        config.setServerType(com.sparrowwallet.sparrow.net.ServerType.ELECTRUM_SERVER);
        config.setElectrumServer(new com.sparrowwallet.sparrow.io.Server("tcp://sample-server.example.org:50001", "Sample server (mainnet)"));

        //The virtual display has no window manager to give a window the focus: the tour's boxes would be put away as if Ashigaru were behind
        //another app. tours() checks that putting away and bringing back with this replaced
        TourManager.appInFront = () -> true;

        //The icon font is registered by the module system in the real app; here the toolkit is started first so it can be registered by hand
        Platform.startup(() -> {});
        fx(() -> {
            org.controlsfx.glyphfont.GlyphFontRegistry.register(new com.sparrowwallet.sparrow.glyphfont.FontAwesome5());
            return null;
        });

        Thread app = new Thread(() -> AshigaruTerminal.main(new String[] {"--dir", home.toString(), "-n", "mainnet"}), "app");
        app.setDaemon(true);
        app.start();

        //Touching JavaFX classes on this thread before the toolkit runs would break it, so wait for it with runLater first
        long deadline = System.currentTimeMillis() + 90_000;
        boolean up = false;
        while(!up && System.currentTimeMillis() < deadline) {
            try {
                Platform.runLater(() -> {});
                up = true;
            } catch(IllegalStateException notYet) {
                pause(500);
            }
        }
        assertTrue(up, "JavaFX did not start");
        Stage stage = null;
        while(System.currentTimeMillis() < deadline) {
            stage = fx(() -> {
                AshigaruGui gui = AshigaruGui.get();
                return gui == null || gui.getMainStage() == null || !gui.getMainStage().isShowing() ? null : gui.getMainStage();
            });
            if(stage != null) {
                break;
            }
            pause(500);
        }
        assertNotNull(stage, "the main window did not appear");
        pause(3000);

    }

    /** Before a wallet is open: the first things a new user sees */
    @Test
    @Order(1)
    void firstRun() throws Exception {
        step("welcome", () -> {});

        step("tour-1", () -> {
            fire("toolsBtn");
            pause(800);
            fire("tourButton");
            pause(500);
            fireAndLeave("startTourBtn");
        });
        step("tour-3", () -> {
            fireText("Next");
            fireText("Next");
        });
        closeDialogs();

        step("create-wallet-name", () -> {
            fireAndLeave("createWalletBtn");
        });
        typeFirstInput("Savings");
        fireText("Continue");
        step("create-wallet-type", () -> {});
        advance("hot wallet");
        step("create-wallet-length", () -> {});
        advance("24 words");
        advance("generate new");
        advance("ok");
        step("create-wallet-passphrase", () -> {});
        advance("yes, i have dice");
        String[] rolls = {"31425", "26134", "54213", "12645", "43561", "65324"};
        for(int word = 1; word <= rolls.length; word++) {
            roll(rolls[word - 1]);
            if(word == 3) {
                shot("create-wallet-dice");
            }
            fireText("Add word");
        }
        step("create-wallet-diceware", () -> {});
        closeDialogs();

        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /** A made-up wallet with coins, shown the way a connected app shows it */
    @Test
    @Order(2)
    void withAWallet() throws Exception {
        closeDialogs();
        fx(() -> {
            AshigaruGui.get().getMainController().setPendingSelectFile(walletFile);
            AshigaruGui.get().getMainController().openWalletFile(walletFile);
            return null;
        });
        pause(8000);

        step("main", () -> fire("depositBtn"));
        step("utxos-selected", () -> fire("selectAllUtxosBtn"));
        fire("selectAllUtxosBtn");
        step("receive", () -> fireAndLeave("receiveBtn"));
        closeDialogs();
        step("postmix", () -> fire("postmixBtn"));
        step("whirlpool", () -> fire("whirlpoolViewBtn"));
        fire("depositBtn");
        step("wallet-menu", () -> fx(() -> {
            ((MenuButton)need("walletMenuBtn")).show();
            return null;
        }));
        fx(() -> {
            ((MenuButton)need("walletMenuBtn")).hide();
            return null;
        });
        step("pair-sentinel", () -> {
            Platform.runLater(() -> {
                MenuButton menu = need("walletMenuBtn");
                menu.getItems().stream().filter(item -> "sentinelPairBtn".equals(item.getId())).findFirst().orElseThrow().fire();
            });
            pause(2500);
        });
        closeDialogs();

        step("tools-sign", () -> {
            fire("toolsBtn");
            pause(800);
            fire("bip47SignerButton");
            pause(600);
            type("messageArea", "I control this payment code.");
            fire("signBtn");
        });
        step("tools-verifier", () -> {
            String block = fx(() -> ((TextInputControl)need("blockArea")).getText());
            String code = fx(() -> ((TextInputControl)need("paymentCodeField")).getText());
            fire("bip47VerifierButton");
            pause(600);
            type("paymentCodeField", code);
            type("signedBlockArea", block);
            fire("verifyBtn");
        });
        //Tools → Guided Tour's topics, then one step of a topic on a real control and one on a card
        step("tour-topics", () -> {
            fire("tourButton");
            pause(600);
        });
        step("tour-topic-step", () -> {
            fire("tour-sign-verify");
            pause(1200);
            fireText("Next");
        });
        fireText("Skip");
        //The wallet tours are one step now: New / Restore, and the button that opens the guided wizard
        step("tour-topic-wallet", () -> {
            fire("tour-restore-wallet");
            pause(1200);
        });
        pressInTour("Done");
        pause(800);
        for(String[] page : new String[][] {{"generalPrefsBtn", "settings-general"}, {"updatePrefsBtn", "settings-update"},
                {"swapsPrefsBtn", "settings-swaps"}}) {
            step(page[1], () -> {
                if(page[0].equals("generalPrefsBtn")) {
                    fire("settingsBtn");
                    pause(800);
                }
                fire(page[0]);
            });
        }

        //A named private server keeps its name and port when Settings → Server is opened: filling in the fields used to save it as
        //tcp://host.onion, with neither, every time
        Config config = Config.get();
        com.sparrowwallet.sparrow.net.ServerType previousType = config.getServerType();
        com.sparrowwallet.sparrow.io.Server previousServer = config.getElectrumServer();
        com.sparrowwallet.sparrow.io.Server named = new com.sparrowwallet.sparrow.io.Server(
                "tcp://iuo6acfdicxhrovyqrekefh4rg2b7vgmzeeohc5cbwegawwhqpdxkgad.onion:50001", "My Dojo");
        fx(() -> {
            config.addRecentElectrumServer(named);
            config.setElectrumServer(named);
            config.setServerType(com.sparrowwallet.sparrow.net.ServerType.ELECTRUM_SERVER);
            return null;
        });
        fire("settingsBtn");
        pause(800);
        fire("serverPrefsBtn");
        pause(800);
        String kept = fx(() -> {
            com.sparrowwallet.sparrow.io.Server saved = config.getElectrumServer();
            String shown = ((TextInputControl)need("electrumHost")).getText();
            return saved == null ? "no server saved" : saved.toString() + " shown as " + shown;
        });
        if(!kept.equals(named.toString() + " shown as My Dojo")) {
            failures.add("Opening Settings → Server changed the server: " + kept);
        }
        fx(() -> {
            config.setServerType(previousType);
            config.setElectrumServer(previousServer);
            return null;
        });
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    private static final String ADDRESS = "4q2Dkq6ozw8yQ3t9g3QygMp3xMYfnw6f2mr16unD8uzXkyQBS7As25AhCje1UdemiPgTYu21LugRY98q6ZvjEKvdgq2mtVY";
    private static final String SWAP_ID = "3f9a21c0-7b64-4d3e-9a10-0c2b7d1e4f55";

    /** Shows or hides a node the screen's own logic would normally decide, leaving a bound property alone */
    private static void display(Node node, boolean show) {
        if(!node.visibleProperty().isBound()) {
            node.setVisible(show);
        }
        if(!node.managedProperty().isBound()) {
            node.setManaged(show);
        }
    }

    private static <T extends Node> T find(Class<T> type) {
        List<Node> all = new java.util.ArrayList<>();
        collect(AshigaruGui.get().getMainStage().getScene().getRoot(), all);
        return all.stream().filter(type::isInstance).map(type::cast).findFirst().orElseThrow(() -> new AssertionError("no " + type.getSimpleName()));
    }

    /** Nine made-up makers, the way the offers list shows them */
    private static List<com.sparrowwallet.sparrow.swap.SwapEngine.Quote> makers() {
        double[] rates = {297.35, 296.90, 296.40, 296.10, 295.60, 295.20};
        double[] deposits = {0.02, 0, 0, 0.05, 0, 0.02};
        List<com.sparrowwallet.sparrow.swap.SwapEngine.Quote> quotes = new java.util.ArrayList<>();
        for(int i = 0; i < rates.length; i++) {
            String policy = deposits[i] == 0 ? "{\"type\":\"FullRefund\"}"
                    : "{\"type\":\"PartialRefund\",\"content\":{\"anti_spam_deposit_ratio\":" + deposits[i] + "}}";
            quotes.add(new com.sparrowwallet.sparrow.swap.SwapEngine.Quote("12D3KooWMaker" + i + "abcdefghijklmnopqrstuvwxyz", "/ip4/10.0.0." + (i + 1) + "/tcp/9939", "5.0.4",
                    (long)(1e8 / rates[i]), 100_000, 100_000_000, policy));
        }
        return quotes;
    }

    private static void setSwapStatus() {
        try {
            java.lang.reflect.Field status = com.sparrowwallet.sparrow.swap.SwapService.class.getDeclaredField("status");
            status.setAccessible(true);
            ((javafx.beans.property.ReadOnlyStringWrapper)status.get(com.sparrowwallet.sparrow.swap.SwapService.get()))
                    .set("Swap engine running. Using 2 public Monero nodes, which must agree before a swap releases your BTC.");
        } catch(ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** The Swaps tool, with a Badbank coin chosen and the maker list filled in, on the real screen */
    @Test
    @Order(3)
    void swaps() throws Exception {
        Config.get().setSwapsEnabled(true);
        java.lang.reflect.Field available = com.sparrowwallet.sparrow.swap.SwapService.class.getDeclaredField("available");
        available.setAccessible(true);
        available.set(com.sparrowwallet.sparrow.swap.SwapService.get(), Boolean.TRUE);
        swapsOn = true;
        fire("toolsBtn");
        pause(800);
        fire("swapsButton");
        pause(1500);
        step("swap-offers", () -> {}, () -> fx(() -> {
            setSwapStatus();
            SwapOffersPane offers = find(SwapOffersPane.class);
            offers.show(new SwapOffersPane.State(List.of(), true, 5_000_000, "Sample", 4_998_760, 1_240, null, makers(),
                    "Hidden: 3 priced below market (these makers refuse swaps), 1 running outdated software.",
                    "Market price: 1 BTC \u2248 298.80 XMR (Kraken, over Tor). For comparison only.", 1 / 298.80, true, null, quote -> null, null, null,
                    java.time.Instant.now()));
            for(Node node : offers.lookupAll(".text-field")) {
                if(node instanceof javafx.scene.control.TextField field) {
                    field.setText(ADDRESS);
                    break;
                }
            }
            return null;
        }));

        //The engine could not reach the server: the reason wraps inside the page, as it did not from the field
        step("swap-not-started", () -> {}, () -> fx(() -> {
            SwapOffersPane offers = find(SwapOffersPane.class);
            offers.setMessage(com.sparrowwallet.sparrow.swap.SwapService.notStartedMessage(List.of("Bitcoin server (Electrum): Failed to subscribe to header "
                    + "notifications: 1 errors occurred\n  1: Made one or multiple attempts, all errored:\n    - invalid peer certificate: Other(OtherError(CaUsedAsEndEntity))"),
                    "ssl://iuo6acfdicxhrovyqrekefh4rg2b7vgmzeeohc5cbwegawwhqpdxkgad.onion:50002"));
            return null;
        }));
        String overflow = fx(() -> {
            SwapOffersPane offers = find(SwapOffersPane.class);
            for(Node child : offers.getChildrenUnmodifiable()) {
                //Laid-out size, not bounds in parent, which also hold a card's drop shadow
                double left = child.getLayoutX();
                double right = left + child.getLayoutBounds().getWidth();
                if(child.isVisible() && (left < -0.5 || right > offers.getWidth() + 0.5)) {
                    return "a part of the offers runs outside the page: " + left + " to " + right + " in " + offers.getWidth();
                }
            }
            offers.setMessage(null);
            return null;
        });
        if(overflow != null) {
            failures.add(overflow);
        }

        //Finding offers: the wait is shown with its stage, a bar and the usual time, then the offers as they come in
        java.time.Instant engineStart = java.time.Instant.now().minusSeconds(42);
        step("swap-finding-offers", () -> {}, () -> fx(() -> {
            SwapOffersPane offers = find(SwapOffersPane.class);
            offers.show(new SwapOffersPane.State(List.of(), true, 5_000_000, "Sample", 4_998_760, 1_240, null, List.of(), "",
                    "Market price: 1 BTC \u2248 139.87 XMR (CoinGecko, over Tor). For comparison only.", 139.87, true,
                    "No makers yet.", quote -> null, null, null, null));
            offers.setDiscovery(com.sparrowwallet.sparrow.swap.OfferDiscovery.of(false, true, engineStart, java.time.Instant.now(), 0));
            //Checked here: the screen's own clock puts the real state (no engine in this test) back within a second
            if(byId("offerDiscovery") == null) {
                failures.add("no finding-offers panel");
            } else {
                //The bar must take room: it was laid out 0 high and never showed
                javafx.scene.Parent box = (javafx.scene.Parent)byId("offerDiscovery");
                box.getScene().getRoot().applyCss();
                box.getScene().getRoot().layout();
                box.getChildrenUnmodifiable().stream().filter(n -> n instanceof javafx.scene.control.ProgressBar)
                        .filter(bar -> bar.getLayoutBounds().getHeight() < 2).findFirst()
                        .ifPresent(bar -> failures.add("the finding-offers bar has no height"));
            }
            return null;
        }));
        step("swap-collecting-offers", () -> {}, () -> fx(() -> {
            SwapOffersPane offers = find(SwapOffersPane.class);
            offers.show(new SwapOffersPane.State(List.of(), true, 5_000_000, "Sample", 4_998_760, 1_240, null, makers(),
                    "", "Market price: 1 BTC \u2248 139.87 XMR (CoinGecko, over Tor). For comparison only.", 139.87, true,
                    null, quote -> null, null, null, java.time.Instant.now()));
            offers.setDiscovery(com.sparrowwallet.sparrow.swap.OfferDiscovery.of(false, true, java.time.Instant.now().minusSeconds(85),
                    java.time.Instant.now(), makers().size()));
            return null;
        }));

        //A tester had to type the receiving address again each time Swaps was opened: it is kept for the session now
        fx(() -> {
            AshigaruGui.get().getMainController().openTool(ToolsController.Tool.TOUR);
            return null;
        });
        pause(1000);
        fx(() -> {
            AshigaruGui.get().getMainController().openTool(ToolsController.Tool.SWAPS);
            return null;
        });
        pause(1500);
        String kept = fx(() -> find(SwapOffersPane.class).getAddress());
        if(!ADDRESS.equals(kept)) {
            failures.add("the receiving XMR address was not kept when Swaps was opened again: \"" + kept + "\"");
        }
        step("swap-address-kept", () -> {});

        step("swap-progress", () -> {}, () -> fx(() -> {
            setSwapStatus();
            SwapDashboardPane dashboard = find(SwapDashboardPane.class);
            com.sparrowwallet.sparrow.swap.SwapDetails terms = new com.sparrowwallet.sparrow.swap.SwapDetails(4_998_760, 1_240, 14_816_324_640_000L, 99_975, false, ADDRESS,
                    "12D3KooW\u2026b3f9");
            java.time.Instant since = java.time.Instant.now().minusSeconds(29 * 60);
            com.sparrowwallet.sparrow.swap.SwapProgress.Status status = new com.sparrowwallet.sparrow.swap.SwapProgress.Status(
                    com.sparrowwallet.sparrow.swap.SwapProgress.Step.MAKER_LOCK, "4 confirmations \u00b7 0ad8c9aa\u2026eff81c7d", since, false);
            dashboard.show(SWAP_ID, com.sparrowwallet.sparrow.swap.SwapDashboard.of(new com.sparrowwallet.sparrow.swap.SwapDashboard.Input(SWAP_ID, status,
                    new com.sparrowwallet.sparrow.swap.SwapTimelock(com.sparrowwallet.sparrow.swap.SwapTimelock.Phase.BEFORE_CANCEL, 26, java.time.Instant.now()), true, terms, false,
                    java.time.Instant.now())), new SwapDashboardPane.Connections(List.of("Tor", "Bitcoin server", "Swap engine"), List.of()));
            display(dashboard.getParent(), true);
            display(byId("offersView"), false);
            return null;
        }));

        step("swap-review", () -> {}, () -> fx(() -> {
            SwapReviewPane review = find(SwapReviewPane.class);
            review.show(com.sparrowwallet.sparrow.swap.SwapReview.commit(5_000_000, 4_998_760, 1_240, 14_816_324_640_000L, 99_975, false, ADDRESS, "12D3KooW\u2026b3f9",
                    java.time.Instant.now().plusSeconds(81), new com.sparrowwallet.sparrow.swap.SwapReview.Decision() {
                        @Override
                        public void confirm() {
                        }

                        @Override
                        public void decline() {
                        }
                    }));
            for(Node sibling : review.getParent().getChildrenUnmodifiable()) {
                sibling.setVisible(sibling == review);
            }
            return null;
        }));

        step("swap-price-warning", () -> {
            Platform.runLater(() -> PriceWarningDialog.show(AshigaruGui.get().getMainStage(), new com.sparrowwallet.sparrow.swap.SwapTermsCheck.Result(
                    com.sparrowwallet.sparrow.swap.SwapTermsCheck.Verdict.WARN, com.sparrowwallet.sparrow.swap.SwapTermsCheck.Reason.LESS_XMR, 3.4,
                    14_816_324_640_000L, 14_312_000_000_000L), 60));
            pause(2000);
        });
        closeDialogs();

        //Postmix: Swap to XMR is there, refuses a mixed coin with the reason, and takes the change coin. Postmix is chosen straight from
        //Tools → Swaps in the sidebar, as from the field: Swap to XMR then did nothing, as Tools was still taken to be open
        fire("postmixBtn");
        pause(1500);
        step("postmix-mixed-not-swappable", () -> {
            String tooltip = fx(() -> {
                tickPostmix(false);
                Button swap = need("swapBtn");
                assertTrue(swap.isVisible(), "Swap to XMR shows in Postmix with swaps on");
                assertTrue(swap.isDisabled(), "a mixed coin can't be swapped");
                return swap.getTooltip().getText();
            });
            assertTrue(tooltip.startsWith("Mixed coins can't be swapped"), tooltip);
        });
        step("postmix-change-swap", () -> {
            String tooltip = fx(() -> {
                tickPostmix(true);
                Button swap = need("swapBtn");
                assertFalse(swap.isDisabled(), "Postmix change can be swapped");
                return swap.getTooltip().getText();
            });
            assertEquals(com.sparrowwallet.sparrow.swap.SwapCopy.POSTMIX_CHANGE_COIN, tooltip);
        });
        fire("swapBtn");
        pause(1500);
        String opened = fx(() -> {
            Label crumb = need("crumbLabel");
            javafx.scene.control.ToggleButton swaps = need("swapsButton");
            com.sparrowwallet.sparrow.swap.SwapService.Coin chosen = com.sparrowwallet.sparrow.swap.SwapService.get().coinProperty().get();
            if(!"TOOLS".equals(crumb.getText()) || !swaps.isSelected()) {
                return "Swap to XMR stayed on " + crumb.getText();
            }
            if(chosen == null || chosen.source() != com.sparrowwallet.sparrow.swap.SwapSource.POSTMIX_CHANGE) {
                return "the Postmix change coin was not chosen";
            }
            return null;
        });
        if(opened != null) {
            failures.add(opened);
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /**
     * Every topic tour, step by step, with a wallet open: each box must point at a control that is really on screen (it and every
     * container it sits in visible, inside the window and any scroll view), or be a card in the middle of the window. A box pointing
     * at nothing is what testers saw when a tour did not open the screen its step was about. Writes tour-walk.txt beside the pictures.
     */
    @Test
    @Order(4)
    void tours() throws Exception {
        List<String> report = new java.util.ArrayList<>();
        List<String> problems = new java.util.ArrayList<>();
        boolean beaconChecked = false;
        for(GuidedTours.Topic topic : GuidedTours.Topic.values()) {
            if(topic == GuidedTours.Topic.GETTING_STARTED
                    || System.getenv("TOUR_ONLY") != null && !topic.getId().equals(System.getenv("TOUR_ONLY"))) {
                continue;
            }
            closeDialogs();
            fx(() -> {
                AshigaruGui.get().getMainController().openTool(ToolsController.Tool.TOUR);
                return null;
            });
            pause(1000);
            fire("tour-" + topic.getId());
            pause(2000);
            for(int n = 1; n <= 14; n++) {
                //A step that opens a screen waits for it, and one whose control never appears is skipped: give either time
                String step = fx(DocScreenshotsTest::describeTourStep);
                for(int wait = 0; wait < 12 && step.startsWith("no box") && !fx(() -> TourManager.current() == null || TourManager.current().finished()); wait++) {
                    pause(500);
                    step = fx(DocScreenshotsTest::describeTourStep);
                }
                if(step.startsWith("no box") && fx(() -> TourManager.current() != null && TourManager.current().finished())) {
                    report.add(topic.getId() + " " + n + ": (the tour ended)");
                    break;
                }
                report.add(topic.getId() + " " + n + ": " + step);
                if(!beaconChecked && !step.startsWith("no box") && fx(() -> TourManager.current().currentAnchor() != null)) {
                    beaconChecked = true;
                    checkBeaconAndPresence(topic.getId(), problems);
                }
                if(step.contains("NOT ON SCREEN") || step.startsWith("no box")) {
                    problems.add(topic.getId() + " step " + n + ": " + step);
                }
                if(step.startsWith("no box")) {
                    break;
                }
                Files.write(out.resolve("tour-walk.txt"), report);
                shot("tourwalk-" + topic.getId() + "-" + n);
                //The picture's connection event redraws the screen: the box must find its control again by itself
                pause(1200);
                String after = fx(DocScreenshotsTest::describeTourStep);
                //A control the redraw took away is skipped: wait for the box to come back on the next one
                for(int wait = 0; wait < 24 && after.startsWith("no box") && !fx(() -> TourManager.current().finished()); wait++) {
                    pause(500);
                    after = fx(DocScreenshotsTest::describeTourStep);
                }
                if(!after.equals(step)) {
                    report.add(topic.getId() + " " + n + " after a redraw: " + after);
                    if(after.contains("NOT ON SCREEN") || after.startsWith("no box") && !fx(() -> TourManager.current().finished())) {
                        problems.add(topic.getId() + " step " + n + " after a redraw: " + after);
                        break;
                    }
                    if(after.startsWith("no box")) {
                        break;
                    }
                }
                boolean last = fx(() -> TourManager.current() != null && TourManager.current().currentStep() != null
                        && TourManager.current().isLastStep());
                pressInTour(last ? "Done" : "Next");
                pause(1500);
                if(last) {
                    break;
                }
            }
        }
        Files.write(out.resolve("tour-walk.txt"), report);
        //A tester found the accounts still highlighted after leaving a tour
        String left = fx(() -> {
            Set<Node> highlighted = AshigaruGui.get().getMainStage().getScene().getRoot().lookupAll(".tour-highlight");
            return highlighted.isEmpty() ? null : "still highlighted after the tours: " + highlighted;
        });
        if(left != null) {
            problems.add(left);
        }

        //The wallet tours open the real wizard, whose screens carry the tour's notes
        closeDialogs();
        fx(() -> {
            AshigaruGui.get().getMainController().openTool(ToolsController.Tool.TOUR);
            return null;
        });
        pause(1000);
        fire("tour-create-wallet");
        pause(2000);
        pressInTour("Open the wizard");
        pause(2000);
        step("tour-wizard-name", () -> {
            String note = fx(() -> guideNote());
            assertTrue(note.contains("CREATE A NEW WALLET") && note.contains("name"), note);
        });
        typeFirstInput("Guided");
        fireText("Continue");
        step("tour-wizard-type", () -> {
            String note = fx(() -> guideNote());
            assertTrue(note.contains("Hot wallet"), note);
        });
        //A tester chose Watch-only, changed their mind, and could only cancel the whole wizard: Back goes to the screen before
        clickLabel("Watch-only");
        pause(1500);
        step("tour-wizard-watch-only", () -> {
            String note = fx(() -> guideNote());
            assertTrue(note.contains("xpub"), note);
        });
        fireText("Back");
        step("tour-wizard-back-to-type", () -> {
            String note = fx(() -> guideNote());
            assertTrue(note.contains("Hot wallet"), "back on the type screen, with the tour's note: " + note);
        });
        fireText("Back");
        step("tour-wizard-back-to-name", () -> {
            String name = fx(() -> {
                List<Node> all = new java.util.ArrayList<>();
                collect(topWindow().getScene().getRoot(), all);
                return all.stream().filter(n -> n instanceof TextInputControl && n.isVisible()).map(n -> ((TextInputControl)n).getText()).findFirst().orElse(null);
            });
            assertEquals("Guided", name, "the name typed before is kept");
        });
        closeDialogs();
        pause(1500);
        assertNull(fx(WizardGuide::active), "the guide ends with the wizard");
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /**
     * The green beacon draws the eye to a box's control and fades; and a box is put away while Ashigaru is behind another app (a tester
     * found one over their Signal window, on another desktop) and comes back with Ashigaru
     */
    private static void checkBeaconAndPresence(String topic, List<String> problems) throws Exception {
        if(!fx(() -> TourManager.current().currentBeacon() != null)) {
            problems.add(topic + ": no beacon when the box opened");
        }
        Process grab = new ProcessBuilder("import", "-window", "root", out.resolve("tour-beacon.png").toString()).redirectErrorStream(true).start();
        assertTrue(grab.waitFor(30, TimeUnit.SECONDS));
        pause((long)TourManager.BEACON_DURATION.toMillis() + 600);
        if(fx(() -> TourManager.current().currentBeacon() != null)) {
            problems.add(topic + ": the beacon was still there after it should have faded");
        }
        TourManager.appInFront = () -> false;
        pause(1000);
        if(fx(() -> TourManager.current().currentBox() != null || !TourManager.current().suspended())) {
            problems.add(topic + ": the box stayed up with Ashigaru behind another app");
        }
        TourManager.appInFront = () -> true;
        pause(1500);
        if(fx(() -> TourManager.current().currentBox() == null)) {
            problems.add(topic + ": the box did not come back with Ashigaru");
        }
    }

    /** The text of the guided tour's note on the wizard screen on top */
    private static String guideNote() {
        Node guide = topWindow().getScene().getRoot().lookup("#wizardGuide");
        if(guide == null) {
            return "no note on " + topWindow();
        }
        List<Node> all = new java.util.ArrayList<>();
        collect(guide, all);
        StringBuilder text = new StringBuilder();
        all.stream().filter(n -> n instanceof Label).forEach(n -> text.append(((Label)n).getText()).append(' '));
        return text.toString();
    }

    /** Presses a button of the tour's own box: the newest window may be another popup */
    private static void pressInTour(String text) throws Exception {
        fx(() -> {
            org.controlsfx.control.PopOver box = TourManager.current() == null ? null : TourManager.current().currentBox();
            if(box == null) {
                throw new AssertionError("no tour box to press " + text + " in");
            }
            List<Node> all = new java.util.ArrayList<>();
            collect(box.getContentNode(), all);
            ButtonBase button = all.stream().filter(n -> n instanceof ButtonBase b && b.getText() != null && text.equalsIgnoreCase(b.getText().trim()))
                    .map(n -> (ButtonBase)n).findFirst().orElseThrow(() -> new AssertionError("no button " + text + " in the tour's box"));
            button.fire();
            return null;
        });
    }

    /** What the tour's box on screen points at, and whether that is really there to see */
    private static String describeTourStep() {
        TourManager tour = TourManager.current();
        TourManager.TourStep step = tour == null ? null : tour.currentStep();
        if(step == null) {
            return "no box on screen";
        }
        if(step.anchorId() == null) {
            return "card \u201c" + step.title() + "\u201d";
        }
        Node anchor = tour.currentAnchor();
        String where = "\u201c" + step.title() + "\u201d \u2192 #" + step.anchorId();
        String why = whyNotOnScreen(anchor);
        if(why == null) {
            why = boxOutsideWindow(tour.currentBox());
        }
        org.controlsfx.control.PopOver dbg = tour.currentBox();
        String box = dbg == null ? "" : String.format(java.util.Locale.ROOT, " [box at %.0f,%.0f %.0fx%.0f opacity %.2f arrow %s]", dbg.getX(), dbg.getY(),
                dbg.getWidth(), dbg.getHeight(), dbg.getOpacity(), dbg.getArrowLocation());
        return (why == null ? where + " ok" : where + " NOT ON SCREEN: " + why) + (System.getenv("TOUR_ONLY") != null ? box : "");
    }

    /** Null when the box sits inside the main window, else where it hangs out */
    static String boxOutsideWindow(org.controlsfx.control.PopOver box) {
        if(box == null) {
            return "the box is not showing";
        }
        Stage main = AshigaruGui.get().getMainStage();
        javafx.geometry.Bounds card = box.getRoot().localToScreen(box.getRoot().getBoundsInLocal());
        Node content = box.getContentNode();
        if(content != null && content.localToScreen(content.getBoundsInLocal()) != null) {
            card = content.localToScreen(content.getBoundsInLocal());
        }
        double left = main.getX(), top = main.getY(), right = main.getX() + main.getWidth(), bottom = main.getY() + main.getHeight();
        if(card == null) {
            return "the box has no place";
        }
        //Every button whole inside the card: a long one ran past its edge and was cut off
        List<Node> all = new java.util.ArrayList<>();
        collect(content, all);
        for(Node n : all) {
            if(n instanceof ButtonBase button && button.isVisible()) {
                javafx.geometry.Bounds b = button.localToScreen(button.getLayoutBounds());
                if(b != null && b.getMaxX() > card.getMaxX() + 1) {
                    return "the button \u201c" + button.getText() + "\u201d runs past the edge of the box";
                }
            }
        }
        if(card.getMinX() < left - 1 || card.getMaxX() > right + 1 || card.getMinY() < top - 1 || card.getMaxY() > bottom + 1) {
            return String.format(java.util.Locale.ROOT, "the box hangs outside the window (%.0f..%.0f x %.0f..%.0f, window %.0f..%.0f x %.0f..%.0f)",
                    card.getMinX(), card.getMaxX(), card.getMinY(), card.getMaxY(), left, right, top, bottom);
        }
        return null;
    }

    /** Null when the node can be seen, else why not */
    static String whyNotOnScreen(Node node) {
        if(node == null || node.getScene() == null) {
            return "not in the window";
        }
        javafx.geometry.Bounds bounds = node.localToScene(node.getBoundsInLocal());
        if(bounds.getWidth() <= 0 || bounds.getHeight() <= 0) {
            return "no size";
        }
        for(Node n = node; n != null; n = n.getParent()) {
            if(!n.isVisible() || n.getOpacity() == 0) {
                return "inside hidden " + n.getClass().getSimpleName() + (n.getId() == null ? "" : " #" + n.getId());
            }
            if(n instanceof javafx.scene.control.ScrollPane scroll && n != node) {
                Node viewport = scroll.lookup(".viewport");
                if(viewport != null) {
                    javafx.geometry.Bounds view = viewport.localToScene(viewport.getBoundsInLocal());
                    if(!view.intersects(bounds)) {
                        return "scrolled out of view";
                    }
                }
            }
        }
        Scene scene = node.getScene();
        if(bounds.getMaxX() < 0 || bounds.getMaxY() < 0 || bounds.getMinX() > scene.getWidth() || bounds.getMinY() > scene.getHeight()) {
            return "outside the window";
        }
        return null;
    }

    /** Ticks exactly one Postmix coin: the change coin, or a mixed one */
    private static void tickPostmix(boolean change) {
        try {
            java.lang.reflect.Field current = AshigaruMainController.class.getDeclaredField("currentWalletController");
            current.setAccessible(true);
            Object controller = current.get(AshigaruGui.get().getMainController());
            java.lang.reflect.Field rowsField = AshigaruWalletController.class.getDeclaredField("utxoRows");
            rowsField.setAccessible(true);
            boolean ticked = false;
            for(Object row : (List<?>)rowsField.get(controller)) {
                AshigaruWalletController.UtxoRow utxoRow = (AshigaruWalletController.UtxoRow)row;
                java.lang.reflect.Field entryField = AshigaruWalletController.UtxoRow.class.getDeclaredField("utxoEntry");
                entryField.setAccessible(true);
                com.sparrowwallet.sparrow.wallet.UtxoEntry entry = (com.sparrowwallet.sparrow.wallet.UtxoEntry)entryField.get(utxoRow);
                java.lang.reflect.Field selectedField = AshigaruWalletController.UtxoRow.class.getDeclaredField("selected");
                selectedField.setAccessible(true);
                javafx.beans.property.BooleanProperty selected = (javafx.beans.property.BooleanProperty)selectedField.get(utxoRow);
                boolean isChange = entry != null && entry.getNode().getKeyPurpose() == com.sparrowwallet.drongo.KeyPurpose.CHANGE;
                boolean tick = !ticked && entry != null && isChange == change;
                selected.set(tick);
                ticked |= tick;
            }
            assertTrue(ticked, "no " + (change ? "change" : "mixed") + " coin in Postmix");
        } catch(ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
