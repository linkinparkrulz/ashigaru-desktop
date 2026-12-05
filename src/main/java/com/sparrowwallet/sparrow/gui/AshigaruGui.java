package com.sparrowwallet.sparrow.gui;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.*;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.swap.SwapService;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Rectangle2D;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.Region;
import javafx.collections.ListChangeListener;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

public class AshigaruGui extends Application {
    private static final Logger log = LoggerFactory.getLogger(AshigaruGui.class);
    /** -ag-bg in ashigaru.css. */
    static final Color APP_BACKGROUND = Color.web("#0E0F12");
    private static AshigaruGui instance;

    private Stage mainStage;
    private AshigaruMainController mainController;
    private volatile Runnable onTorReadyForSplash;

    // Mirrors SparrowTerminal.walletData — keyed by walletId, master wallets only
    private final Map<String, WalletForm> walletForms = new LinkedHashMap<>();

    // Dummy window used for event list construction (same pattern as SparrowTerminal)
    private static final Window DEFAULT_WINDOW = new Window() {};

    // -------------------------------------------------------------------------
    // JavaFX Application lifecycle
    // -------------------------------------------------------------------------

    @Override
    public void init() throws Exception {
        Thread.setDefaultUncaughtExceptionHandler((t, e) ->
                log.error("Exception in thread \"" + t.getName() + "\"", e));
        //Late errors from network calls whose caller gave up are expected: DEBUG, not an ERROR stack trace (AD-43)
        UndeliverableErrors.install();
        AppServices.initialize(this, new AshigaruInteractionServices());
        instance = this;
        AppServices.setExternalLinkHandler(ExposureDialogs::openOutsideTor);
        EventManager.get().register(this);
        // Start each session with no discovered Dojo listings (covers an unclean prior shutdown);
        // discovery re-populates them once connected.
        Config.get().clearDiscoveredServers();
    }

    @Override
    public void start(Stage stage) throws Exception {
        this.mainStage = stage;

        Font.loadFont(AppServices.class.getResourceAsStream("/font/RobotoMono-Regular.ttf"), 13);
        //Roboto is the reading face: every sentence in the UI, and the swap screens. Regular and Bold
        //register as "Roboto", Medium as "Roboto Medium". Nikkyou Sans stays on titles, labels and buttons.
        Font.loadFont(AppServices.class.getResourceAsStream("/font/Roboto-Regular.ttf"), 14);
        Font.loadFont(AppServices.class.getResourceAsStream("/font/Roboto-Medium.ttf"), 14);
        Font.loadFont(AppServices.class.getResourceAsStream("/font/Roboto-Bold.ttf"), 14);
        //Registers the family name "Nikkyou Sans" for titles and key headings. Loaded here rather than
        //lazily because the splash is built further down this same method and would otherwise
        //fall back to the default face without any error.
        Font.loadFont(AppServices.class.getResourceAsStream("/font/NikkyouSans.ttf"), 13);

        FXMLLoader loader = new FXMLLoader(getClass().getResource("ashigaru-main.fxml"));
        Parent content = loader.load();
        mainController = loader.getController();
        //The scrim sits over the whole window and is shown while a dialog owned by it is open.
        Region scrim = new Region();
        scrim.getStyleClass().add("dialog-scrim");
        scrim.setVisible(false);
        scrim.setMouseTransparent(true);
        StackPane root = new StackPane(content, scrim);
        installDialogScrim(stage, scrim);

        //Size to the usable screen area (excluding panels/docks). Window managers pass the minimum size
        //on as a hint, and one as large as the usable area greys out maximize, refuses tiling and lets
        //the panel cover the bottom of the window, so the minimum stays inside it and the initial size
        //may not exceed it. The sidebar scrolls instead of setting the minimum height.
        Rectangle2D visualBounds = Screen.getPrimary().getVisualBounds();
        Scene scene = new Scene(root, WindowSizing.width(visualBounds.getWidth()), WindowSizing.height(visualBounds.getHeight()));
        AppServices.addAshigaruStylesheets(scene.getStylesheets());
        //Every text field's right-click menu in the look of the app's other menus
        TextFieldMenu.install(scene);
        //The scene fill also becomes the native window background, which is what shows in the area a
        //resize exposes before the next layout pass. Left at the default white it flashes on every drag.
        scene.setFill(APP_BACKGROUND);

        stage.setTitle("Ashigaru Desktop " + AshigaruTerminal.APP_VERSION + AshigaruTerminal.APP_VERSION_SUFFIX);
        stage.setMinWidth(WindowSizing.minWidth(visualBounds.getWidth()));
        stage.setMinHeight(WindowSizing.minHeight(visualBounds.getHeight()));
        stage.setScene(scene);
        //Reopens where it was left, at the size it was left
        MainWindowPlacement.restore(stage);

        // Set app icon (window + macOS Dock). Use the padded variant: the full-bleed circle logo
        // touches the canvas edges, so the OS renders it larger than neighbouring dock icons (which
        // follow the ~80% content / transparent-margin convention). Dock_ has that safe-area margin.
        // macOS icons are rounded squares, so there the square logo in that shape is used, as in the app bundle.
        String iconResource = System.getProperty("os.name", "").startsWith("Mac")
                ? "/image/Ashigaru_Terminal_Logo_Mac.png" : "/image/Ashigaru_Terminal_Logo_Dock.png";
        try {
            Image icon = new Image(getClass().getResourceAsStream(iconResource));
            stage.getIcons().add(icon);
            try {
                if (java.awt.Taskbar.isTaskbarSupported()) {
                    java.awt.Taskbar taskbar = java.awt.Taskbar.getTaskbar();
                    if (taskbar.isSupported(java.awt.Taskbar.Feature.ICON_IMAGE)) {
                        try (java.io.InputStream iconStream = getClass().getResourceAsStream(iconResource)) {
                            if (iconStream != null) {
                                java.awt.image.BufferedImage awtIcon = javax.imageio.ImageIO.read(iconStream);
                                taskbar.setIconImage(awtIcon);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.warn("Could not set taskbar icon", e);
            }
        } catch(Exception e) {
            log.warn("Could not load application icon", e);
        }

        // Show splash and hold main window until connected (or timeout)
        Stage splashStage = showSplash();
        AtomicBoolean shown = new AtomicBoolean(false);
        AshigaruSplashController splashCtrl = splashStage != null && splashStage.getUserData() instanceof AshigaruSplashController ctrl ? ctrl : null;

        Runnable showMain = () -> {
            if (shown.compareAndSet(false, true)) {
                Platform.runLater(() -> showMainWindow(splashStage, stage));
            }
        };
        //Startup is done: the splash's ring closes into a full circle first (well under a second), then the main window opens
        Runnable revealMain = () -> {
            if (splashCtrl == null) {
                showMain.run();
            } else {
                Platform.runLater(() -> splashCtrl.finish(showMain));
            }
        };

        if (splashCtrl != null) {
            splashCtrl.setOnOpenNow(showMain);
        }

        AppServices.get().start();

        if (Config.get().getMode() != Mode.ONLINE) {
            setSplashStatus(splashStage, "Offline mode enabled. Opening workspace\u2026");
            skipRemainingSplashSteps(splashStage);
            PauseTransition offlineDelay = new PauseTransition(Duration.seconds(3));
            offlineDelay.setOnFinished(e -> revealMain.run());
            offlineDelay.play();
        } else if (!Config.get().hasServer()) {
            //No Electrum server chosen yet (first run on mainnet, or migrated from a retired default):
            //boot Tor and open the workspace as soon as Tor is ready so the user can pick a verified Dojo or private server.
            setSplashStatus(splashStage, "Starting Tor\u2026");
            PauseTransition timeout = new PauseTransition(Duration.seconds(30));
            Runnable openWithoutServer = () -> {
                onTorReadyForSplash = null;
                timeout.stop();
                skipRemainingSplashSteps(splashStage);
                revealMain.run();
            };
            timeout.setOnFinished(e -> {
                setSplashStatus(splashStage, "Opening workspace while Tor starts\u2026");
                openWithoutServer.run();
            });
            if (!Config.get().requiresInternalTor() || AppServices.isTorRunning()) {
                PauseTransition readyDelay = new PauseTransition(Duration.seconds(2));
                readyDelay.setOnFinished(e -> openWithoutServer.run());
                readyDelay.play();
            } else {
                onTorReadyForSplash = () -> Platform.runLater(() -> {
                    setSplashStatus(splashStage, "Tor ready. Opening workspace\u2026");
                    openWithoutServer.run();
                });
                timeout.play();
            }
        } else {
            setSplashStatus(splashStage, "Starting network services\u2026");
            PauseTransition timeout = new PauseTransition(Duration.seconds(30));
            timeout.setOnFinished(e -> {
                setSplashStatus(splashStage, "Opening workspace while network connects\u2026");
                revealMain.run();
            });

            AppServices.onlineProperty().addListener((obs, wasOnline, isOnline) -> {
                if (isOnline) {
                    setSplashStatus(splashStage, "Connected. Opening workspace\u2026");
                    timeout.stop();
                    revealMain.run();
                }
            });

            timeout.play();
        }
    }

    /**
     * Dims the main window whenever a dialog (or any other stage) owned by it is showing. Watching the
     * window list covers every dialog in one place, including the ones built by inherited Sparrow code.
     * Popups (menus, tooltips, the tour popover) are not stages and leave the window lit.
     */
    private static void installDialogScrim(Stage owner, Region scrim) {
        Runnable update = () -> scrim.setVisible(Window.getWindows().stream()
                .anyMatch(w -> w instanceof Stage child && child != owner && child.isShowing() && child.getOwner() == owner));
        Window.getWindows().addListener((ListChangeListener<Window>) change -> update.run());
    }

    private Stage showSplash() {
        try {
            FXMLLoader splashLoader = new FXMLLoader(getClass().getResource("ashigaru-splash.fxml"));
            Parent splashRoot = splashLoader.load();
            AshigaruSplashController splashCtrl = splashLoader.getController();

            //The splash is the round logo in a see-through window; where windows cannot be see-through, a dark square around it
            boolean seeThrough = SplashWindow.canBeSeeThrough();
            Stage splashStage = new Stage();
            splashStage.initStyle(seeThrough ? StageStyle.TRANSPARENT : StageStyle.UNDECORATED);
            splashStage.setTitle("Ashigaru Desktop " + AshigaruTerminal.APP_VERSION + AshigaruTerminal.APP_VERSION_SUFFIX);
            if (!seeThrough) {
                splashRoot.getStyleClass().add("splash-opaque");
            }
            Scene splashScene = new Scene(splashRoot);
            AppServices.addAshigaruStylesheets(splashScene.getStylesheets());
            splashScene.setFill(seeThrough ? Color.TRANSPARENT : APP_BACKGROUND);
            splashStage.setScene(splashScene);
            splashStage.setUserData(splashCtrl);
            splashStage.getIcons().addAll(mainStage.getIcons());
            splashStage.show();
            splashCtrl.playIntro(splashStage, seeThrough);
            return splashStage;
        } catch (Exception e) {
            log.warn("Could not load splash screen", e);
            return null;
        }
    }

    private void setSplashStatus(Stage splashStage, String message) {
        if (splashStage == null) return;

        Object userData = splashStage.getUserData();
        if (userData instanceof AshigaruSplashController ctrl) {
            Platform.runLater(() -> ctrl.setStatus(message));
        }
    }

    private void skipRemainingSplashSteps(Stage splashStage) {
        if (splashStage == null) return;

        if (splashStage.getUserData() instanceof AshigaruSplashController ctrl) {
            ctrl.skipRemaining();
        }
    }

    private void showMainWindow(Stage splashStage, Stage mainStage) {
        if (splashStage != null) {
            Object userData = splashStage.getUserData();
            if (userData instanceof AshigaruSplashController ctrl) ctrl.stop();
            splashStage.close();
        }

        mainStage.setOnCloseRequest(event -> {
            if(SwapService.get().isSwapActive() && !SwapsToolController.confirmQuitDuringSwap(mainStage)) {
                event.consume();
            }
        });
        mainStage.show();
        //Swaps run whenever they are turned on, whichever wallets are open
        SwapService.get().startIfEnabled();
        //Must follow show(): JavaFX only centres the stage, and only knows its decorated size, once
        //it is on screen. Before that getX/getY/getHeight have nothing useful to clamp. On X11 window
        //managers the title bar arrives a moment later still, so it is fitted again as that settles.
        MainWindowPlacement.keepOnScreenWhileSettling(mainStage);

        // Collect wallet files: recent list (preserves order) + full wallets-dir scan
        // so wallets appear in the dropdown even if never explicitly "opened" before.
        LinkedHashSet<File> toLoad = new LinkedHashSet<>();

        List<File> recentWalletFiles = Config.get().getRecentWalletFiles();
        if (recentWalletFiles != null) {
            recentWalletFiles.stream().filter(File::exists).forEach(toLoad::add);
        }

        File walletsDir = Storage.getWalletsDir();
        File[] dirFiles = walletsDir.listFiles();
        if (dirFiles != null) {
            Arrays.stream(dirFiles)
                    .filter(f -> f.isFile() && isWalletFile(f))
                    .sorted(Comparator.comparing(File::getName))
                    .forEach(toLoad::add);
        }

        for (File walletFile : toLoad) {
            mainController.addRecentWalletFile(walletFile);
        }

        // Reopen the wallets that were open when Ashigaru last closed, so mixing resumes after a restart.
        // The first-run tour and other startup prompts follow once that is done, so they never stack with a
        // password prompt, and an unanswered prompt cannot hold up wallets that reopen without one.
        // A first run has no recent wallets, so the tour then shows straight away.
        List<File> toReopen = WalletReopen.walletsToReopen(recentWalletFiles, Config.get().isLoadRecentWallets(), File::isFile);
        Platform.runLater(() -> mainController.reopenWallets(toReopen, mainController::maybeShowFirstRunTour));
    }

    private static boolean isWalletFile(File file) {
        String name = file.getName();
        return name.endsWith(".mv.db") || name.endsWith(".json");
    }

    @Subscribe
    public void torReady(TorReadyStatusEvent event) {
        Runnable ready = onTorReadyForSplash;
        if (ready != null) {
            onTorReadyForSplash = null;
            ready.run();
        }
    }

    @Subscribe
    public void torFailed(TorFailedStatusEvent event) {
        Runnable ready = onTorReadyForSplash;
        if (ready != null) {
            onTorReadyForSplash = null;
            ready.run();
        }
    }

    @Override
    public void stop() throws Exception {
        AppServices.get().stop();
        // Discovered Dojo listings are ephemeral: drop them on shutdown so they don't persist on disk
        // while closed and are re-discovered fresh next launch.
        Config.get().clearDiscoveredServers();
        MainWindowPlacement.save(mainStage);
        mainStage.close();
        AshigaruTerminal.Instance inst = AshigaruTerminal.getSparrowInstance();
        if (inst != null) inst.freeLock();
    }

    // -------------------------------------------------------------------------
    // Static singleton accessor
    // -------------------------------------------------------------------------

    public static AshigaruGui get() {
        return instance;
    }

    public Stage getMainStage() {
        return mainStage;
    }

    public AshigaruMainController getMainController() {
        return mainController;
    }

    public Map<String, WalletForm> getWalletForms() {
        return walletForms;
    }

    // -------------------------------------------------------------------------
    // Wallet registration — mirrors SparrowTerminal.addWallet()
    // -------------------------------------------------------------------------

    public static void addWallet(Storage storage, Wallet wallet) {
        if (wallet.isNested() || wallet.isWhirlpoolChildWallet()) {
            // BIP47 payment-code wallets and Whirlpool child wallets (Premix/Postmix/Badbank)
            // all go into the master wallet's nested forms list
            String masterId = storage.getWalletId(wallet.getMasterWallet());
            WalletForm masterForm = instance.walletForms.get(masterId);
            if (masterForm != null) {
                // Avoid duplicates when called multiple times
                boolean alreadyAdded = masterForm.getNestedWalletForms().stream()
                        .anyMatch(f -> f.getWallet().equals(wallet));
                if (!alreadyAdded) {
                    WalletForm childForm = new WalletForm(storage, wallet);
                    EventManager.get().register(childForm);
                    masterForm.getNestedWalletForms().add(childForm);
                    if (wallet.isValid()) {
                        Platform.runLater(() -> childForm.refreshHistory(AppServices.getCurrentBlockHeight()));
                    }
                }

                publishOpenWalletsEvent();
            }
        } else {
            EventManager.get().post(new WalletOpeningEvent(storage, wallet));

            WalletForm walletForm = new WalletForm(storage, wallet);
            EventManager.get().register(walletForm);
            instance.walletForms.put(walletForm.getWalletId(), walletForm);

            publishOpenWalletsEvent();

            if (wallet.isValid()) {
                Platform.runLater(() -> walletForm.refreshHistory(AppServices.getCurrentBlockHeight()));
            }

            // Config.recentWalletFiles is kept by AppServices.openWallets() as the master wallets open right now
            // (it runs on every OpenWalletsEvent, so on open, lock and delete), which is what reopens on launch.
        }

        EventManager.get().post(new WalletOpenedEvent(storage, wallet));
    }

    public static void removeWallet(String walletId) {
        WalletForm form = instance.walletForms.remove(walletId);
        if (form != null) {
            SwapService.get().walletUnloaded(form.getWallet());
            EventManager.get().unregister(form);
            for (WalletForm nested : form.getNestedWalletForms()) {
                EventManager.get().unregister(nested);
            }
            // Mirror the cleanup WalletForm.walletTabsClosed() normally performs
            if (form.getWallet().isMasterWallet()) {
                form.getStorage().close();
            }
            if (form.getWallet().isValid()) {
                AppServices.clearTransactionHistoryCache(form.getWallet());
            }
            // Premix/Postmix/Badbank are child (not nested) wallets, so the master's clear above does not reach their script hashes
            for (WalletForm nested : form.getNestedWalletForms()) {
                if (nested.getWallet().isValid()) {
                    AppServices.clearTransactionHistoryCache(nested.getWallet());
                }
            }
        }

        // Sync AppServices.walletWindows — without this, getOpenWallets() returns a stale
        // entry for the deleted wallet, breaking all subsequent commands that call it.
        publishOpenWalletsEvent();
    }

    private static void publishOpenWalletsEvent() {
        List<WalletTabData> tabDataList = instance.walletForms.values().stream()
                .flatMap(form -> {
                    List<WalletForm> forms = new ArrayList<>();
                    forms.add(form);
                    forms.addAll(form.getNestedWalletForms());
                    return forms.stream();
                })
                .map(form -> new WalletTabData(TabData.TabType.WALLET, form))
                .collect(Collectors.toList());
        EventManager.get().post(new OpenWalletsEvent(DEFAULT_WINDOW, tabDataList));
    }

}
