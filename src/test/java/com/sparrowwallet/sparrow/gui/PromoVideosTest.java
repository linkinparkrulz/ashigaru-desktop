package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AshigaruTerminal;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

import static com.sparrowwallet.sparrow.gui.PromoDriver.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Records the raw footage of the promotional videos from the real application, with a made-up wallet and simulated network answers (the sandbox
 * this runs in has no Tor, servers, Dojos, makers or coordinator). One video per run, since the app starts once per JVM:
 *
 * <pre>docs/promo/record.sh swaps|overview|mix</pre>
 *
 * which runs this under a 1920x1200 virtual display with PROMO_VIDEOS naming the output folder and PROMO_VIDEO the video, then
 * docs/promo/compose.py turns the footage and its captions into the finished 1080p video.
 */
@EnabledIfEnvironmentVariable(named = "PROMO_VIDEOS", matches = ".+")
class PromoVideosTest {
    private static final Path out = Path.of(System.getenv().getOrDefault("PROMO_VIDEOS", "build/promo"));
    private static final String video = System.getenv().getOrDefault("PROMO_VIDEO", "swaps");

    private static File walletFile;

    static File prepareWallet(Path home, String name) throws Exception {
        Files.createDirectories(home.resolve("wallets"));
        Wallet wallet = SampleWallets.whirlpoolWallet(name);
        Date now = new Date();
        SampleWallets.fund(wallet, 0, 5_000_000, 903_100, new Date(now.getTime() - 9 * 86_400_000L), "Exchange withdrawal");
        SampleWallets.fund(wallet, 1, 1_250_000, 903_950, new Date(now.getTime() - 2 * 86_400_000L), "Salary");
        Wallet postmix = wallet.getChildWallet(StandardAccount.WHIRLPOOL_POSTMIX);
        SampleWallets.fund(postmix, 0, 1_000_000, 903_500, new Date(now.getTime() - 5 * 86_400_000L), null);
        SampleWallets.fund(postmix, 1, 1_000_000, 903_500, new Date(now.getTime() - 5 * 86_400_000L), null);
        SampleWallets.fund(postmix, 2, 5_000_000, 903_500, new Date(now.getTime() - 5 * 86_400_000L), null);
        Wallet badbank = wallet.getChildWallet(StandardAccount.WHIRLPOOL_BADBANK);
        SampleWallets.fund(badbank, 0, 5_000_000, 903_520, new Date(now.getTime() - 5 * 86_400_000L), "Tx0 change");

        Storage storage = new Storage(Storage.getWalletFile(wallet.getName()));
        storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
        storage.saveWallet(wallet);
        for(Wallet child : wallet.getChildWallets()) {
            storage.saveWallet(child);
        }
        return storage.getWalletFile();
    }

    /** Starts the app with a throw-away home folder; {@code configure} sets up the config before it starts */
    static void startApp(boolean withWallet, Consumer<Config> configure, PromoDriver recorder) throws Exception {
        System.setProperty("prism.order", "sw");
        System.setProperty("glass.gtk.uiScale", String.valueOf(PromoDriver.SCALE));
        Path home = Files.createTempDirectory("ashigaru-promo-home");
        System.setProperty(AshigaruTerminal.APP_HOME_PROPERTY, home.toString());
        if(withWallet) {
            walletFile = prepareWallet(home, "Sample");
        }
        Config config = Config.get();
        config.setUpdateCheckConsent(false);
        configure.accept(config);
        TourManager.appInFront = () -> true;

        Platform.startup(() -> {});
        fx(() -> {
            org.controlsfx.glyphfont.GlyphFontRegistry.register(new com.sparrowwallet.sparrow.glyphfont.FontAwesome5());
            return null;
        });
        if(recorder != null) {
            recorder.startRecording();
        }
        Thread app = new Thread(() -> AshigaruTerminal.main(new String[] {"--dir", home.toString(), "-n", "mainnet"}), "app");
        app.setDaemon(true);
        app.start();

        long deadline = System.currentTimeMillis() + 90_000;
        Stage stage = null;
        while(System.currentTimeMillis() < deadline) {
            stage = fx(() -> {
                AshigaruGui gui = AshigaruGui.get();
                return gui == null || gui.getMainStage() == null || !gui.getMainStage().isShowing() ? null : gui.getMainStage();
            });
            if(stage != null) {
                break;
            }
            pause(200);
        }
        assertNotNull(stage, "the main window did not appear");
    }

    static void openSampleWallet() throws Exception {
        fxRun(() -> {
            AshigaruGui.get().getMainController().setPendingSelectFile(walletFile);
            AshigaruGui.get().getMainController().openWalletFile(walletFile);
        });
    }

    private static volatile boolean keepConnected;
    private static volatile boolean guarding;

    /**
     * Keeps the simulated connection showing: the real app, finding no server or Tor here, reports the connection lost now and then, and
     * each time the made-up connection is put straight back
     */
    public static class ConnectionGuard {
        @com.google.common.eventbus.Subscribe
        public void lost(com.sparrowwallet.sparrow.event.DisconnectionEvent event) {
            reconnect();
        }

        @com.google.common.eventbus.Subscribe
        public void failed(com.sparrowwallet.sparrow.event.ConnectionFailedEvent event) {
            reconnect();
        }

        @com.google.common.eventbus.Subscribe
        public void torFailed(com.sparrowwallet.sparrow.event.TorFailedStatusEvent event) {
            reconnect();
        }

        /** A message about Tor or a server not being there, which here is only true of the sandbox, is taken off the top bar */
        @com.google.common.eventbus.Subscribe
        public void status(com.sparrowwallet.sparrow.event.StatusEvent event) {
            String text = event.getStatus() == null ? "" : event.getStatus();
            if(keepConnected && (text.contains("Tor") || text.contains("connect") || text.contains("server"))) {
                Platform.runLater(() -> Platform.runLater(PromoVideosTest::settleStatus));
            }
        }

        private static void reconnect() {
            if(keepConnected) {
                Platform.runLater(() -> com.sparrowwallet.sparrow.EventManager.get().post(connectionEvent()));
            }
        }
    }

    static com.sparrowwallet.sparrow.event.ConnectionEvent connectionEvent() {
        return new com.sparrowwallet.sparrow.event.ConnectionEvent(List.of("Sample server", "1.4"), "", 903_950, null,
                new java.util.TreeMap<>(java.util.Map.of(1, 9.0, 2, 7.0, 3, 6.0, 6, 4.0, 12, 3.0, 25, 2.0, 144, 1.0)), java.util.Set.of(), 1.0);
    }

    static void settleStatus() {
        Object line = field(AshigaruGui.get().getMainController(), AshigaruMainController.class, "statusLine");
        call(line, StatusLine.class, "settle", new Class<?>[0]);
    }

    /** A healthy connection to the made-up server, and the coordinator light on, as a connected app shows them */
    static void connected(String server) throws Exception {
        if(!guarding) {
            guarding = true;
            com.sparrowwallet.sparrow.EventManager.get().register(new ConnectionGuard());
        }
        keepConnected = true;
        com.sparrowwallet.sparrow.EventManager.get().post(connectionEvent());
        pause(600);
        fxRun(PromoVideosTest::settleStatus);
        com.sparrowwallet.sparrow.whirlpool.CoordinatorStatus.get().startupSucceeded();
        fxRun(() -> {
            try {
                java.lang.reflect.Method refresh = AshigaruMainController.class.getDeclaredMethod("refreshLights");
                refresh.setAccessible(true);
                refresh.invoke(AshigaruGui.get().getMainController());
            } catch(ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        });
    }

    // ------------------------------------------------------------------ reflection, for what the sandbox cannot do for real

    static Object field(Object target, Class<?> type, String name) {
        try {
            java.lang.reflect.Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch(ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static void setField(Object target, Class<?> type, String name, Object value) {
        try {
            java.lang.reflect.Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch(ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static Object call(Object target, Class<?> type, String name, Class<?>[] types, Object... args) {
        try {
            java.lang.reflect.Method m = type.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return m.invoke(target, args);
        } catch(ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    // ------------------------------------------------------------------ video 1: swaps

    static final String XMR_ADDRESS = "4q2Dkq6ozw8yQ3t9g3QygMp3xMYfnw6f2mr16unD8uzXkyQBS7As25AhCje1UdemiPgTYu21LugRY98q6ZvjEKvdgq2mtVY";
    static final String SWAP_ID = "3f9a21c0-7b64-4d3e-9a10-0c2b7d1e4f55";
    static final long COIN = 5_000_000, FEE = 1_240, LOCK = COIN - FEE;
    static final long OFFERED = 14_816_324_640_000L, FINAL = 14_312_000_000_000L, DEPOSIT = 99_975;
    static final String MAKER = "12D3KooW…b3f9";
    static final String MARKET = "Market price: 1 BTC ≈ 298.80 XMR (ChartXMR, over Tor). For comparison only.";

    /** Six made-up makers, as the engine would list them */
    static List<com.sparrowwallet.sparrow.swap.SwapEngine.Quote> makers() {
        double[] rates = {297.35, 296.90, 296.40, 296.10, 295.60, 295.20};
        double[] deposits = {0.02, 0, 0, 0.05, 0, 0.02};
        List<com.sparrowwallet.sparrow.swap.SwapEngine.Quote> quotes = new java.util.ArrayList<>();
        for(int i = 0; i < rates.length; i++) {
            String policy = deposits[i] == 0 ? "{\"type\":\"FullRefund\"}"
                    : "{\"type\":\"PartialRefund\",\"content\":{\"anti_spam_deposit_ratio\":" + deposits[i] + "}}";
            quotes.add(new com.sparrowwallet.sparrow.swap.SwapEngine.Quote("12D3KooWMaker" + i + "abcdefghijklmnopqrstuvwxyz", "/onion3/maker" + (i + 1) + ":9939", "5.1.0",
                    (long)(1e8 / rates[i]), 100_000, 100_000_000, policy));
        }
        return quotes;
    }

    static SwapOffersPane.State offersState(List<com.sparrowwallet.sparrow.swap.SwapEngine.Quote> shown, String empty, String working) {
        return new SwapOffersPane.State(List.of(), true, COIN, "Sample", LOCK, FEE, null, shown,
                shown.isEmpty() ? "" : "Hidden: 2 priced below market (these makers refuse swaps), 1 running eigenwallet 4 or older.",
                MARKET, 1 / 298.80, true, empty, quote -> null, working, null, shown.isEmpty() ? null : java.time.Instant.now(),
                com.sparrowwallet.sparrow.swap.SwapSource.BADBANK);
    }

    /** The whole main window, for the mobile cut to look at a part of it */
    static javafx.scene.Node screen() throws Exception {
        return fx(() -> mainWindow().getScene().getRoot());
    }

    static <T extends javafx.scene.Node> T findIn(Class<T> type) {
        List<javafx.scene.Node> all = new java.util.ArrayList<>();
        collect(AshigaruGui.get().getMainStage().getScene().getRoot(), all);
        return all.stream().filter(type::isInstance).map(type::cast).findFirst().orElseThrow(() -> new AssertionError("no " + type.getSimpleName()));
    }

    /** The Swaps screen's controller, with its own clocks stopped, so what is shown here stays until the next step replaces it */
    static SwapsToolController swapsController() throws Exception {
        return fx(() -> {
            SwapOffersPane offers = findIn(SwapOffersPane.class);
            Object listener = field(offers, SwapOffersPane.class, "listener");
            SwapsToolController controller = (SwapsToolController)field(listener, listener.getClass(), "this$0");
            ((javafx.animation.Timeline)field(controller, SwapsToolController.class, "refresher")).stop();
            ((javafx.animation.Timeline)field(controller, SwapsToolController.class, "ticker")).stop();
            return controller;
        });
    }

    /** The engine is not really running here: the status line and the top bar's light are kept to what a running engine shows */
    static javafx.animation.Timeline keepSwapsOn() throws Exception {
        return fx(() -> {
            javafx.animation.Timeline keeper = new javafx.animation.Timeline(new javafx.animation.KeyFrame(javafx.util.Duration.millis(250), e -> {
                ((javafx.beans.property.ReadOnlyStringWrapper)field(com.sparrowwallet.sparrow.swap.SwapService.get(), com.sparrowwallet.sparrow.swap.SwapService.class, "status"))
                        .set("Swap engine running. Using 2 public Monero nodes, which must agree before a swap releases your BTC.");
                javafx.scene.Node light = byId("swapLightLabel");
                if(light != null) {
                    call(null, AshigaruMainController.class, "setLight", new Class<?>[] {javafx.scene.control.Label.class, String.class, String.class, String.class},
                            light, "Swaps · on", "The swap engine is running", "connected");
                }
            }));
            keeper.setCycleCount(javafx.animation.Animation.INDEFINITE);
            keeper.play();
            return keeper;
        });
    }

    static void showDashboard(SwapsToolController controller, com.sparrowwallet.sparrow.swap.SwapProgress.Step step, String detail, long minutesIn, boolean complete)
            throws Exception {
        fxRun(() -> {
            call(controller, SwapsToolController.class, "hideReview", new Class<?>[0]);
            SwapDashboardPane dashboard = findIn(SwapDashboardPane.class);
            com.sparrowwallet.sparrow.swap.SwapDetails terms = new com.sparrowwallet.sparrow.swap.SwapDetails(LOCK, FEE, FINAL, DEPOSIT, false, XMR_ADDRESS, MAKER);
            com.sparrowwallet.sparrow.swap.SwapProgress.Status status = new com.sparrowwallet.sparrow.swap.SwapProgress.Status(step, detail,
                    java.time.Instant.now().minusSeconds(minutesIn * 60), complete);
            com.sparrowwallet.sparrow.swap.SwapTimelock lock = step.ordinal() >= com.sparrowwallet.sparrow.swap.SwapProgress.Step.MAKER_LOCK.ordinal() && !complete
                    ? new com.sparrowwallet.sparrow.swap.SwapTimelock(com.sparrowwallet.sparrow.swap.SwapTimelock.Phase.BEFORE_CANCEL, 26, java.time.Instant.now()) : null;
            dashboard.show(SWAP_ID, com.sparrowwallet.sparrow.swap.SwapDashboard.of(new com.sparrowwallet.sparrow.swap.SwapDashboard.Input(SWAP_ID, status, lock, !complete, terms,
                    false, java.time.Instant.now())), new SwapDashboardPane.Connections(List.of("Tor", "Bitcoin server", "Swap engine"), List.of()));
            for(javafx.scene.Node up = dashboard.getParent(); up != null && !"mainView".equals(up.getId()); up = up.getParent()) {
                if(!up.visibleProperty().isBound()) {
                    up.setVisible(true);
                }
            }
            javafx.scene.Node offersView = byId("offersView");
            if(offersView != null) {
                offersView.setVisible(false);
            }
        });
    }

    /** Ticks the first coin in the list with a real click on its box */
    static javafx.scene.Node firstCoinBox() throws Exception {
        return await(() -> find(n -> n instanceof javafx.scene.control.CheckBox && n.getScene() != null
                && n.getScene().getWindow() == AshigaruGui.get().getMainStage()), 10_000, "a coin's tick box");
    }

    private void swaps(PromoDriver d) throws Exception {
        startApp(true, config -> {
            config.setFirstRun(false);
            config.setTourShown(true);
            config.setSwapsEnabled(true);
            config.setServerType(com.sparrowwallet.sparrow.net.ServerType.ELECTRUM_SERVER);
            config.setElectrumServer(new com.sparrowwallet.sparrow.io.Server("tcp://sample-server.example.org:50001", "Sample server (mainnet)"));
        }, d);
        setField(com.sparrowwallet.sparrow.swap.SwapService.get(), com.sparrowwallet.sparrow.swap.SwapService.class, "available", Boolean.TRUE);
        pause(3000);
        openSampleWallet();
        pause(5000);
        connected("Sample server (mainnet)");
        keepSwapsOn();
        pause(1500);
        d.cutSince(0, "start-up");

        d.caption("Ashigaru Desktop 2.0 swaps bitcoin for Monero, from inside the wallet.", 1400, () -> {
            pause(1600);
            d.moveTo(awaitId("badbankBtn"));
        });
        d.caption("Badbank holds the change from Tx0. Pick a leftover coin.", 4200, () -> {
            d.clickId("badbankBtn");
            pause(1200);
            d.click(firstCoinBox());
            pause(900);
        });
        //Finding offers, then the offers as they come in
        java.time.Instant engineStart = java.time.Instant.now().minusSeconds(40);
        SwapsToolController[] found = {null};
        d.caption("Swap to XMR swaps the whole coin, over Tor only.", 1600, () -> {
            javafx.scene.Node swap = awaitId("swapBtn");
            d.moveTo(swap);
            pause(250);
            //The real click, and the sample offers put in before the screen has drawn the real, engine-less state
            Platform.runLater(() -> ((javafx.scene.control.ButtonBase)swap).fire());
            long deadline = System.currentTimeMillis() + 5000;
            while(found[0] == null && System.currentTimeMillis() < deadline) {
                try {
                    found[0] = swapsController();
                } catch(Throwable notYet) {
                    pause(20);
                }
            }
            fxRun(() -> {
                SwapOffersPane offers = findIn(SwapOffersPane.class);
                offers.show(offersState(List.of(), "No makers yet.", null));
                offers.setDiscovery(com.sparrowwallet.sparrow.swap.OfferDiscovery.of(false, true, engineStart, java.time.Instant.now(), 0));
            });
        });
        SwapsToolController controller = found[0];
        assertNotNull(controller, "the Swaps screen did not open");
        d.park();
        d.focus(fx(() -> findIn(SwapOffersPane.class)), 0.5, 0.25);
        d.caption("Makers are found over Tor. Nothing is sent until you approve.", 3000);
        for(int i = 1; i <= 3; i++) {
            int count = i * 2;
            pause(1000);
            fxRun(() -> {
                SwapOffersPane offers = findIn(SwapOffersPane.class);
                offers.show(offersState(makers().subList(0, count), null, null));
                offers.setDiscovery(com.sparrowwallet.sparrow.swap.OfferDiscovery.of(false, true, engineStart, java.time.Instant.now(), count));
            });
        }
        pause(800);
        fxRun(() -> findIn(SwapOffersPane.class).setDiscovery(null));
        d.caption("Offers are compared on the XMR you'd actually receive, and what comes back if a swap is cancelled.", 1400, () -> {
            d.scroll(awaitId("offersTable"), 6);
            pause(1200);
            d.moveTo(awaitId("offersTable"), 0.25, 0.45);
            pause(1600);
            d.moveTo(awaitId("offersTable"), 0.45, 0.45);
            pause(1200);
        });
        d.caption("Sort by most XMR, best refund or maker. The market price is a reference only, fetched over Tor.", 1400, () -> {
            d.clickButton("Best refund");
            pause(1600);
            d.clickButton("Most XMR");
        });
        d.caption("Paste your Monero address. It is checked as you paste.", 1800, () -> {
            d.scroll(awaitId("offersTable"), -6);
            d.pasteInto(awaitId("xmrAddressField"), XMR_ADDRESS);
        });
        d.scroll(awaitId("xmrAddressField"), 6);

        //Review offer: the maker answers with its final terms, which here are worse than the offer chosen
        javafx.scene.Node review = awaitButton("Review offer");
        d.pressInstead(review, () -> {
            SwapOffersPane offers = findIn(SwapOffersPane.class);
            offers.show(offersState(makers(), null, "Agreeing terms with the maker…"));
        });
        d.caption("The maker sends its final terms.", 2200);
        Platform.runLater(() -> PriceWarningDialog.show(AshigaruGui.get().getMainStage(), new com.sparrowwallet.sparrow.swap.SwapTermsCheck.Result(
                com.sparrowwallet.sparrow.swap.SwapTermsCheck.Verdict.WARN, com.sparrowwallet.sparrow.swap.SwapTermsCheck.Reason.LESS_XMR, 3.4, OFFERED, FINAL), 60));
        javafx.scene.Node reject = awaitButton("Reject swap");
        d.caption("More than 2% less XMR than the offer you chose? Ashigaru asks first, and Reject is the default.", 3000, () -> d.hover(reject, 1500));
        d.caption("More than 5% less, or a changed refund policy, and the swap is refused outright.", 3400);
        d.clickButton("Accept new price");

        boolean[] approved = {false};
        fxRun(() -> call(controller, SwapsToolController.class, "showReview", new Class<?>[] {com.sparrowwallet.sparrow.swap.SwapReview.class},
                com.sparrowwallet.sparrow.swap.SwapReview.commit(COIN, LOCK, FEE, FINAL, DEPOSIT, false, XMR_ADDRESS, MAKER, java.time.Instant.now().plusSeconds(88),
                        new com.sparrowwallet.sparrow.swap.SwapReview.Decision() {
                            @Override
                            public void confirm() {
                                approved[0] = true;
                            }

                            @Override
                            public void decline() {
                            }
                        }, 3.4)));
        pause(600);
        d.caption("The final review: what you send, what you receive, the maker's deposit and how recovery works.", 5200, () -> {
            d.park();
            d.focus(screen(), 0.6, 0.45);
            pause(1800);
        });
        javafx.scene.Node approve = awaitButton("Approve and publish BTC lock");
        d.caption("Nothing is published until you approve.", 1200, () -> {
            d.moveTo(approve);
            pause(1400);
        });
        d.click(approve);
        assertTrue(approved[0], "the review's Approve did not answer");

        showDashboard(controller, com.sparrowwallet.sparrow.swap.SwapProgress.Step.LOCK_CONFIRM, "1 confirmation · 0ad8c9aa…eff81c7d", 8, false);
        d.park();
        d.focus(fx(() -> findIn(SwapDashboardPane.class)), 0.5, 0.3);
        d.caption("A dashboard says where your funds are, and whether you need to do anything.", 4600);
        showDashboard(controller, com.sparrowwallet.sparrow.swap.SwapProgress.Step.MAKER_LOCK, "4 confirmations · 0ad8c9aa…eff81c7d", 29, false);
        d.caption("If the maker never locks its XMR, Ashigaru cancels the swap and refunds your BTC.", 4800);
        showDashboard(controller, com.sparrowwallet.sparrow.swap.SwapProgress.Step.CLAIM, "Sending the XMR to your address", 2, false);
        d.caption("The maker's XMR is verified before Ashigaru releases its side.", 3600);
        showDashboard(controller, com.sparrowwallet.sparrow.swap.SwapProgress.Step.DONE, "", 0, true);
        d.caption("Done: XMR sent to your address.", 3800);
    }

    // ------------------------------------------------------------------ video 3: Dojo Bay, restore a wallet, mix

    static final String ALICE_CODE = "PM8TJTLJbPRGxSbc8EJi42Wrr6QbNSaSSVJ5Y3E4pbCYiTHUskHg13935Ubb7q8tx9GVbh2UuRnBc3WSyJHhUrw8KhprKnn9eDznYGieTzFcwQRya4GA";
    static final String BOB_CODE = "PM8TJS2JxQ5ztXUpBBRnpTbcUXbUHy2T1abfrb3KkAAtMEGNbey4oumH7Hc578WgQJhPjBxteQ5GHHToTYHE3A1w6p7tU6KSoFmWBVbFGjKPisZDbP97";
    static final long DEPOSIT_COIN = 8_000_000, DENOMINATION = 2_500_000, POOL_FEE = 125_000, PREMIX_FEE = 588, TX0_FEE = 1_830;
    static final int PREMIXES = 3;
    static final long PREMIX_VALUE = DENOMINATION + PREMIX_FEE, TX0_CHANGE = DEPOSIT_COIN - PREMIXES * PREMIX_VALUE - POOL_FEE - TX0_FEE;

    /** A made-up onion address, the same for the same name */
    static String onion(String name) {
        byte[] a = com.sparrowwallet.drongo.protocol.Sha256Hash.hash(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] b = com.sparrowwallet.drongo.protocol.Sha256Hash.hash((name + "/2").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] key = new byte[35];
        System.arraycopy(a, 0, key, 0, 32);
        System.arraycopy(b, 0, key, 32, 3);
        return com.google.common.io.BaseEncoding.base32().omitPadding().lowerCase().encode(key) + ".onion";
    }

    static com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Listing dojo(String name, String paynym, String country, String jurisdiction, boolean online,
                                                                          String code, boolean addressSigned, com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Problem problem) {
        String host = onion(name);
        return new com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Listing(name.toLowerCase().replace(' ', '-'), name, paynym, country, jurisdiction, "1.27.0", online,
                code, "tcp://" + host + ":50001", "http://" + onion(name + " explorer") + "/", null, null, addressSigned, problem);
    }

    static final com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Listing CHOSEN = dojo("Ironbark Dojo", "+quietharbor7f2", "Iceland", "EEA", true, ALICE_CODE, false, null);
    static final com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Listing UNSIGNED = dojo("Quickstart Node", null, null, null, true, null, false,
            com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Problem.MISSING_SIGNATURE);
    static final List<com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Listing> DOJOS = List.of(
            dojo("Kestrel Dojo", "+mellowfield3a1", "Switzerland", "", true, BOB_CODE, true, null),
            CHOSEN,
            dojo("Northwind", "+palecanyon9c4", "Canada", "", true, ALICE_CODE, false, null),
            UNSIGNED,
            dojo("Saltmarsh Dojo", "+drysummit2e8", "Netherlands", "EEA", false, BOB_CODE, true, null),
            dojo("Moonfield", "+coldriver5b7", "Brazil", "", true, ALICE_CODE, false,
                    com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Problem.ENDPOINT_UNVERIFIABLE));

    /** The list as the sandbox cannot fetch it: read "over Tor" after a moment */
    static Task<com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Result> dojoBayList() {
        return new Task<>() {
            @Override
            protected com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Result call() throws Exception {
                Thread.sleep(2600);
                return new com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Result(DOJOS, null, java.time.Instant.now());
            }
        };
    }

    /** The open wallet's view, and the wallet forms it shows */
    static AshigaruWalletController walletController() {
        return (AshigaruWalletController)field(AshigaruGui.get().getMainController(), AshigaruMainController.class, "currentWalletController");
    }

    static com.sparrowwallet.sparrow.wallet.WalletForm masterForm() throws Exception {
        return fx(() -> (com.sparrowwallet.sparrow.wallet.WalletForm)field(walletController(), AshigaruWalletController.class, "currentWalletForm"));
    }

    static com.sparrowwallet.sparrow.wallet.WalletForm accountForm(StandardAccount account) throws Exception {
        com.sparrowwallet.sparrow.wallet.WalletForm master = masterForm();
        if(account == StandardAccount.ACCOUNT_0) {
            return master;
        }
        return fx(() -> master.getNestedWalletForms().stream().filter(f -> f.getWallet().getStandardAccountType() == account).findFirst()
                .orElseThrow(() -> new AssertionError("no " + account + " account")));
    }

    /** What a server's answer does to the open wallet: the accounts' coins and transactions are read again and the view redrawn */
    static void historyChanged(com.sparrowwallet.sparrow.wallet.WalletForm... forms) throws Exception {
        for(com.sparrowwallet.sparrow.wallet.WalletForm form : forms) {
            fxRun(() -> {
                form.getWalletUtxosEntry().updateUtxos();
                form.getWalletTransactionsEntry().updateTransactions();
            });
            com.sparrowwallet.sparrow.EventManager.get().post(new com.sparrowwallet.sparrow.event.WalletHistoryChangedEvent(form.getWallet(), form.getStorage(),
                    List.of(), List.of()));
        }
        pause(300);
    }

    static void syncing(com.sparrowwallet.sparrow.wallet.WalletForm form, boolean started) {
        com.sparrowwallet.sparrow.EventManager.get().post(started
                ? new com.sparrowwallet.sparrow.event.WalletHistoryStartedEvent(form.getWallet(), java.util.Set.of())
                : new com.sparrowwallet.sparrow.event.WalletHistoryFinishedEvent(form.getWallet()));
    }

    static void mixStep(com.sparrowwallet.sparrow.wallet.WalletForm form, com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex coin,
                        com.samourai.whirlpool.client.mix.listener.MixStep step) {
        com.sparrowwallet.sparrow.EventManager.get().post(new com.sparrowwallet.sparrow.event.WhirlpoolMixEvent(form.getWallet(), coin,
                new com.samourai.whirlpool.client.wallet.beans.MixProgress(null, step)));
    }

    /** Marks a coin spent by a made-up transaction, as the server would once it is seen */
    static void spend(com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex coin, String by, int height) {
        com.sparrowwallet.drongo.protocol.Sha256Hash txid = com.sparrowwallet.drongo.protocol.Sha256Hash.of(by.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        coin.setSpentBy(new com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex(txid, height, new Date(), 0L, 0, coin.getValue()));
    }

    /**
     * The real Tx0 dialog, with the pool and its preview put in as the coordinator would have sent them, and Broadcast running the dialog's own
     * animation without signing or sending anything. Returns once the dialog has closed.
     */
    static void showTx0(com.sparrowwallet.sparrow.wallet.WalletForm form, List<com.sparrowwallet.sparrow.wallet.UtxoEntry> entries) throws Exception {
        javafx.fxml.FXMLLoader loader = new javafx.fxml.FXMLLoader(AshigaruTx0Controller.class.getResource("ashigaru-tx0.fxml"));
        javafx.scene.control.DialogPane pane = loader.load();
        AshigaruTx0Controller ctrl = loader.getController();
        Class<AshigaruTx0Controller> type = AshigaruTx0Controller.class;
        String walletId = form.getMasterWalletId();
        setField(ctrl, type, "walletId", walletId);
        setField(ctrl, type, "walletForm", form);
        setField(ctrl, type, "utxoEntries", entries);

        javafx.scene.control.Dialog<com.sparrowwallet.drongo.protocol.Sha256Hash> dialog = new javafx.scene.control.Dialog<>();
        dialog.setTitle(form.getWallet().getFullDisplayName() + " — Transaction Zero");
        dialog.setDialogPane(pane);
        setField(ctrl, type, "dialog", dialog);
        javafx.scene.control.Button broadcast = (javafx.scene.control.Button)pane.lookupButton((javafx.scene.control.ButtonType)field(ctrl, type, "broadcastBtnType"));
        broadcast.setDisable(true);
        setField(ctrl, type, "broadcastBtn", broadcast);
        setField(ctrl, type, "cancelBtn", pane.getButtonTypes().stream().filter(bt -> bt.getButtonData() == javafx.scene.control.ButtonBar.ButtonData.CANCEL_CLOSE)
                .findFirst().map(bt -> pane.lookupButton(bt)).orElse(null));
        broadcast.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            e.consume();
            call(ctrl, type, "showOverlay", new Class<?>[0]);
            javafx.scene.control.Label status = (javafx.scene.control.Label)field(ctrl, type, "broadcastStatus");
            javafx.animation.Timeline steps = new javafx.animation.Timeline(
                    new javafx.animation.KeyFrame(javafx.util.Duration.seconds(1.2), ev -> {
                        call(ctrl, type, "markStep", new Class<?>[] {javafx.scene.control.Label.class, String.class}, field(ctrl, type, "stepBroadcasting"), "Broadcasting");
                        status.setText("Broadcasting premix transaction…");
                    }),
                    new javafx.animation.KeyFrame(javafx.util.Duration.seconds(2.8), ev -> {
                        ((javafx.animation.RotateTransition)field(ctrl, type, "broadcastSpin")).stop();
                        call(ctrl, type, "markStep", new Class<?>[] {javafx.scene.control.Label.class, String.class}, field(ctrl, type, "stepComplete"), "Complete");
                        status.setText("✓ Broadcast complete");
                    }),
                    new javafx.animation.KeyFrame(javafx.util.Duration.seconds(3.9), ev -> {
                        dialog.setResult(com.sparrowwallet.drongo.protocol.Sha256Hash.of("sample tx0".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                        dialog.close();
                    }));
            steps.play();
        });
        dialog.initModality(javafx.stage.Modality.APPLICATION_MODAL);
        dialog.initOwner(AshigaruGui.get().getMainStage());
        setField(ctrl, type, "dialogStage", dialog.getDialogPane().getScene().getWindow());
        dialog.setResultConverter(btn -> null);

        com.samourai.whirlpool.client.whirlpool.beans.Pool pool = new com.samourai.whirlpool.client.whirlpool.beans.Pool();
        pool.setPoolId("0.025btc");
        pool.setDenomination(DENOMINATION);
        pool.setFeeValue(POOL_FEE);
        pool.setMinAnonymitySet(5);
        com.samourai.whirlpool.client.whirlpool.beans.Tx0Data data = new com.samourai.whirlpool.client.whirlpool.beans.Tx0Data(pool.getPoolId(), BOB_CODE, POOL_FEE, 0, 0,
                null, new byte[] {0}, null);
        com.samourai.whirlpool.client.tx0.Tx0Preview preview = new com.samourai.whirlpool.client.tx0.Tx0Preview(pool, data, TX0_FEE, PREMIX_FEE, PREMIX_FEE, 5, 5,
                PREMIX_VALUE, TX0_CHANGE, PREMIXES);
        setField(ctrl, type, "tx0Previews", new com.samourai.whirlpool.client.tx0.Tx0Previews(java.util.Map.of(pool.getPoolId(), preview)));
        com.sparrowwallet.sparrow.whirlpool.Whirlpool wp = com.sparrowwallet.sparrow.AppServices.getWhirlpoolServices().getWhirlpool(walletId);
        com.sparrowwallet.drongo.wallet.MixConfig mixConfig = form.getWallet().getMasterMixConfig();
        wp.setScode(mixConfig.getScode() != null ? mixConfig.getScode() : "");
        wp.setTx0FeeTarget(com.samourai.whirlpool.client.wallet.beans.Tx0FeeTarget.BLOCKS_2);

        Platform.runLater(() -> Platform.runLater(() -> {
            @SuppressWarnings("unchecked")
            javafx.scene.control.ComboBox<AshigaruTx0Controller.DisplayPool> pools = (javafx.scene.control.ComboBox<AshigaruTx0Controller.DisplayPool>)field(ctrl, type, "poolCombo");
            pools.setDisable(false);
            pools.setItems(javafx.collections.FXCollections.observableArrayList(new AshigaruTx0Controller.DisplayPool(pool)));
            pools.getSelectionModel().selectFirst();
        }));
        dialog.showAndWait();
    }

    /** The mix engine is not running here: what the wallet shows while it is, and nothing else */
    static void engineMixing(com.sparrowwallet.sparrow.wallet.WalletForm form, boolean mixing) {
        com.sparrowwallet.sparrow.whirlpool.Whirlpool wp = com.sparrowwallet.sparrow.AppServices.getWhirlpoolServices().getWhirlpool(form.getMasterWalletId());
        setField(wp, com.sparrowwallet.sparrow.whirlpool.Whirlpool.class, "mixing", mixing);
    }

    private void mix(PromoDriver d) throws Exception {
        startApp(false, config -> {
            config.setFirstRun(false);
            config.setTourShown(true);
            config.setMode(com.sparrowwallet.sparrow.Mode.ONLINE);
        }, d);
        javafx.scene.Node browse = await(() -> find(buttonText("Browse Dojo Bay")), 60_000, "the server prompt");
        pause(1200);
        d.cutSince(0, "start-up");

        //Choose a Dojo: the list and the endpoint check are made up, the dialogs are the app's own
        d.caption("Ashigaru never connects to an unsigned default server. You choose one.", 3600, () -> d.hover(browse, 1200));
        com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Listing[] chosen = {null};
        javafx.scene.Node later = await(() -> find(buttonText("Later")), 5000, "Later");
        d.pressInstead(browse, () -> {
            ((javafx.scene.control.ButtonBase)later).fire();
            Platform.runLater(() -> chosen[0] = DojoBayDialog.show(AshigaruGui.get().getMainStage(), PromoVideosTest::dojoBayList, listing -> {
                Thread.sleep(2800);
                return listing.indexerUrl();
            }).orElse(null));
        });
        javafx.scene.Node cont = awaitButton("Continue");
        d.caption("Dojo Bay lists community Dojos. It is read over Tor, and nothing is sent to a Dojo until you connect.", 3800, () -> {
            pause(1200);
            d.moveTo(cont);
        });
        d.click(cont);
        d.park();
        d.focus(screen(), 0.5, 0.5);
        d.caption("Every listing is checked against its operator's BIP47 signature.", 2000, () -> {
            await(() -> find(n -> n instanceof javafx.scene.control.Labeled l && l.getText() != null && l.getText().contains("Dojos verified")), 15_000, "the list");
            pause(1600);
        });
        javafx.scene.Node unsigned = await(() -> find(n -> n instanceof javafx.scene.control.ListCell<?> c && c.getItem() == UNSIGNED), 5000, "an unsigned Dojo");
        d.caption("A Dojo that fails the check is dimmed, says why, and can't be chosen.", 1000, () -> {
            d.click(unsigned);
            pause(2600);
        });
        javafx.scene.Node row = await(() -> find(n -> n instanceof javafx.scene.control.ListCell<?> c && c.getItem() == CHOSEN), 5000, "the chosen Dojo");
        d.caption("Pick a verified Dojo and review it.", 1000, () -> {
            d.click(row);
            pause(900);
            d.clickButton("Review");
        });
        javafx.scene.Node connect = awaitButton("Connect");
        d.caption("Who signed it, where it runs, and the Electrum address you'll use.", 1000, () -> {
            d.moveTo(awaitLabel("Electrum server"), 0.5, 0.5);
            pause(2600);
            d.moveTo(connect);
            pause(500);
        });
        d.caption("Before connecting, that address is checked with the operator's own signed Dojo, over Tor.", 1000, () -> {
            d.click(connect);
            pause(2200);
        });
        long waited = System.currentTimeMillis() + 10_000;
        while(chosen[0] == null && System.currentTimeMillis() < waited) {
            pause(100);
        }
        assertNotNull(chosen[0], "no Dojo was chosen");
        fxRun(() -> {
            AshigaruMainController main = AshigaruGui.get().getMainController();
            com.sparrowwallet.sparrow.preferences.ServerPreferencesController.applyDojoBayListing(chosen[0]);
            Config.get().setMode(com.sparrowwallet.sparrow.Mode.ONLINE);
            call(main, AshigaruMainController.class, "setConnState", new Class<?>[] {AshigaruMainController.ConnState.class}, AshigaruMainController.ConnState.CONNECTING);
            ((StatusLine)field(main, AshigaruMainController.class, "statusLine")).message("Connecting to " + chosen[0].displayName() + "…", 10);
        });
        d.caption("Connecting through Tor.", 2400);
        connected(chosen[0].displayName());
        d.caption("Connected to a Dojo you chose and verified.", 3000, () -> d.moveTo(awaitId("serverLabel"), 0.5, 0.5));

        //Restore a wallet from its seed words, typed for real
        d.caption("Now restore a wallet from its seed words.", 1000, () -> d.clickId("createWalletBtn"));
        javafx.scene.Node name = await(() -> find(n -> n instanceof javafx.scene.control.TextField && n.getScene().getWindow() != mainWindow()), 10_000, "the wallet name");
        d.typeInto(name, "Sample", 90);
        pause(400);
        d.clickButton("Continue");
        d.clickButton("Hot wallet");
        d.clickButton("12 words");
        await(() -> find(n -> n instanceof javafx.scene.control.TextField && n.getScene().getWindow() != mainWindow()), 10_000, "the seed words");
        //The word fields, 1 to 12: numbered down each column
        List<javafx.scene.Node> fields = fx(() -> allNodes().stream()
                .filter(n -> n instanceof javafx.scene.control.TextField && shown(n) && n.getScene().getWindow() != mainWindow())
                .sorted(java.util.Comparator.<javafx.scene.Node>comparingDouble(n -> Math.round(n.localToScreen(0, 0).getX()))
                        .thenComparingDouble(n -> n.localToScreen(0, 0).getY()))
                .toList());
        assertEquals(12, fields.size(), "the seed word fields");
        d.click(fields.get(0));
        d.caption("Each word autocompletes from the BIP39 list, and the checksum is checked before you can go on.", 200, () -> {
            String[] words = com.sparrowwallet.sparrow.testutil.SampleWallets.MNEMONIC.split(" ");
            for(int i = 0; i < words.length; i++) {
                javafx.scene.Node field = fields.get(i);
                if(!fx(field::isFocused)) {
                    d.click(field);
                }
                d.type(words[i], 55);
                pause(300);
                //Tab takes the word and moves on; after the last it closes the suggestions, which would otherwise take the click on OK
                d.key("Tab");
                pause(250);
            }
            pause(800);
        });
        d.clickButton("OK");
        javafx.scene.Node restore = awaitButton("Restore Wallet");
        d.caption("A restored wallet keeps its own BIP39 passphrase, if it had one. The fingerprint shows you typed it right.", 4200, () -> {
            d.moveTo(awaitLabel("Master fingerprint:"), 0.5, 0.5);
            pause(1500);
        });
        d.click(restore);
        //Account discovery asks the server for past transactions; the sandbox has none to ask, so it is let go after a moment
        long discovering = d.now();
        try {
            javafx.scene.Node cancel = await(() -> {
                javafx.scene.Node title = find(labelText("Discovering accounts"));
                return title == null ? null : find(n -> n instanceof javafx.scene.control.Button b && "Cancel".equals(b.getText()) && n.getScene() == title.getScene());
            }, 4000, "account discovery");
            d.caption("Ashigaru looks for the wallet's past transactions through your Dojo.", 2600);
            fxRun(() -> ((javafx.scene.control.ButtonBase)cancel).fire());
        } catch(AssertionError none) {
            d.cutSince(discovering, "no discovery shown");
        }
        javafx.scene.Node password = await(() -> find(n -> n instanceof javafx.scene.control.PasswordField && n.getScene().getWindow() != mainWindow()), 130_000,
                "the password");
        d.caption("Then protect it with a password.", 600, () -> {
            d.typeInto(password, "sample-password", 70);
            pause(500);
        });
        d.clickButton("OK");
        long encrypting = d.now();
        await(() -> byId("depositBtn") != null && walletController() != null ? byId("depositBtn") : null, 60_000, "the restored wallet");
        pause(1500);
        d.cutSince(encrypting + 1500, "encrypting");

        //The wallet's coin, as the Dojo would answer for it
        com.sparrowwallet.sparrow.wallet.WalletForm deposit = accountForm(StandardAccount.ACCOUNT_0);
        syncing(deposit, true);
        d.caption("The wallet syncs through your Dojo.", 2200);
        com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex coin = com.sparrowwallet.sparrow.testutil.SampleWallets.fund(deposit.getWallet(), 0, DEPOSIT_COIN, 903_940,
                new Date(System.currentTimeMillis() - 3 * 86_400_000L), "Exchange withdrawal");
        historyChanged(deposit);
        syncing(deposit, false);
        pause(1200);

        //Tx0
        d.caption("To mix, tick a coin and preview its Tx0.", 1000, () -> {
            d.click(firstCoinBox());
            pause(900);
        });
        javafx.scene.Node preview = awaitId("mixSelectedBtn");
        List<com.sparrowwallet.sparrow.wallet.UtxoEntry> ticked = fx(() -> deposit.getWalletUtxosEntry().getChildren().stream()
                .map(com.sparrowwallet.sparrow.wallet.UtxoEntry.class::cast).toList());
        d.pressInstead(preview, () -> {
            try {
                showTx0(deposit, ticked);
            } catch(Throwable e) {
                e.printStackTrace();
            }
        });
        javafx.scene.Node broadcast = awaitButton("Broadcast");
        pause(900);
        d.caption("Tx0 splits the coin into equal Premix outputs for the 0.025 BTC pool, and shows every fee first.", 5200, () -> {
            d.moveTo(awaitId("flow"), 0.5, 0.5);
            pause(1800);
        });
        d.caption("Leftover change goes to Badbank, kept apart from your mixed coins.", 3400, () -> d.moveTo(awaitId("unmixedChangeValue"), 0.5, 0.5));
        d.click(broadcast);
        d.park();
        d.focus(screen(), 0.5, 0.5);
        d.caption("Signed and broadcast from your own wallet.", 3300);

        //The Tx0's outputs, then the mixes
        spend(coin, "sample tx0", 903_955);
        com.sparrowwallet.sparrow.wallet.WalletForm premix = accountForm(StandardAccount.WHIRLPOOL_PREMIX);
        com.sparrowwallet.sparrow.wallet.WalletForm postmix = accountForm(StandardAccount.WHIRLPOOL_POSTMIX);
        com.sparrowwallet.sparrow.wallet.WalletForm badbank = accountForm(StandardAccount.WHIRLPOOL_BADBANK);
        List<com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex> premixes = new java.util.ArrayList<>();
        for(int i = 0; i < PREMIXES; i++) {
            premixes.add(com.sparrowwallet.sparrow.testutil.SampleWallets.fund(premix.getWallet(), i, PREMIX_VALUE, 903_955, new Date(), null));
        }
        com.sparrowwallet.sparrow.testutil.SampleWallets.fund(badbank.getWallet(), 0, TX0_CHANGE, 903_955, new Date(), "Tx0 change");
        historyChanged(deposit, premix, badbank, postmix);
        fxRun(() -> AshigaruGui.get().getMainController().openPremix());
        pause(600);
        historyChanged(premix);
        d.caption("Three coins of 0.025 BTC, ready to mix.", 2600);

        javafx.scene.Node start = awaitId("startMixBtn");
        d.caption("Start mixing. Ashigaru talks to the coordinator over Tor.", 1000, () -> {
            d.pressInstead(start, () -> engineMixing(premix, true));
            for(com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex p : premixes) {
                mixStep(premix, p, com.samourai.whirlpool.client.mix.listener.MixStep.CONNECTING);
            }
            pause(1200);
            for(com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex p : premixes) {
                mixStep(premix, p, com.samourai.whirlpool.client.mix.listener.MixStep.REGISTERED_INPUT);
            }
            d.park();
            d.focus(awaitId("utxoTable"), 0.5, 0.25);
            pause(1600);
        });
        com.samourai.whirlpool.client.mix.listener.MixStep[] round = {
                com.samourai.whirlpool.client.mix.listener.MixStep.CONFIRMING_INPUT, com.samourai.whirlpool.client.mix.listener.MixStep.CONFIRMED_INPUT,
                com.samourai.whirlpool.client.mix.listener.MixStep.REGISTERING_OUTPUT, com.samourai.whirlpool.client.mix.listener.MixStep.REGISTERED_OUTPUT,
                com.samourai.whirlpool.client.mix.listener.MixStep.SIGNING, com.samourai.whirlpool.client.mix.listener.MixStep.SIGNED,
                com.samourai.whirlpool.client.mix.listener.MixStep.SUCCESS};
        d.caption("Each coin waits for a round with other users' coins, then is mixed to a fresh address.", 200, () -> {
            for(com.samourai.whirlpool.client.mix.listener.MixStep step : round) {
                mixStep(premix, premixes.get(0), step);
                pause(900);
            }
        });
        d.caption("Mixing goes on in the background, round after round.", 200, () -> {
            for(com.samourai.whirlpool.client.mix.listener.MixStep step : round) {
                mixStep(premix, premixes.get(1), step);
                pause(600);
            }
            pause(600);
        });

        //Two coins mixed: they are in Postmix now
        Wallet master = masterForm().getWallet();
        for(int i = 0; i < 2; i++) {
            spend(premixes.get(i), "sample mix " + i, 903_958);
            com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex mixed = com.sparrowwallet.sparrow.testutil.SampleWallets.fund(postmix.getWallet(), i, DENOMINATION, 903_958,
                    new Date(), null);
            master.getUtxoMixes().put(com.sparrowwallet.drongo.protocol.Sha256Hash.of(mixed.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                    new com.sparrowwallet.drongo.wallet.UtxoMixData(1, null));
        }
        historyChanged(premix, postmix);
        d.caption("Mixed coins land in Postmix.", 1000, () -> d.clickId("postmixBtn"));
        historyChanged(postmix);
        pause(1600);
        d.caption("The Whirlpool view shows every coin and how many times it has mixed.", 1000, () -> {
            d.clickId("whirlpoolViewBtn");
            d.park();
            d.focus(awaitId("whirlpoolView"), 0.5, 0.5);
            pause(3600);
        });
        d.caption("Mixed coins remix for free, for as long as you leave Ashigaru running.", 4200);
    }

    // ------------------------------------------------------------------ video 2: why Ashigaru exists

    private void overview(PromoDriver d) throws Exception {
        startApp(true, config -> {
            config.setFirstRun(false);
            config.setTourShown(true);
            config.setSwapsEnabled(true);
            config.setServerType(com.sparrowwallet.sparrow.net.ServerType.ELECTRUM_SERVER);
            config.setElectrumServer(new com.sparrowwallet.sparrow.io.Server("tcp://sample-dojo.example.org:50001", "Your Dojo"));
        }, d);
        setField(com.sparrowwallet.sparrow.swap.SwapService.get(), com.sparrowwallet.sparrow.swap.SwapService.class, "available", Boolean.TRUE);
        pause(3000);
        openSampleWallet();
        pause(5000);
        connected("Your Dojo");
        pause(1500);
        d.cutSince(0, "start-up");

        d.caption("When Samourai Wallet was shut down, its privacy tools didn't have to go with it.", 4200, () -> {
            d.park();
            d.focus(screen(), 0.6, 0.4);
        });
        d.caption("Ashigaru Desktop carries them on: Whirlpool, PayNyms, Sentinel and your own Dojo, in one desktop wallet.", 4600);

        //The accounts, and the privacy they add up to
        d.caption("A wallet is split into accounts, so coins waiting to mix and coins already mixed never meet.", 1000, () -> {
            d.hover(awaitId("depositBtn"), 900);
            d.hover(awaitId("premixBtn"), 700);
            d.hover(awaitId("postmixBtn"), 700);
            d.hover(awaitId("badbankBtn"), 900);
        });
        d.caption("Wallet privacy shows how much of your bitcoin has been through Whirlpool.", 1000, () -> {
            d.moveTo(awaitLabel("WALLET PRIVACY"), 0.5, 4.5);
            pause(3000);
        });
        d.caption("Whirlpool mixes your coins with other people's, then keeps remixing them for free.", 1000, () -> {
            d.clickId("postmixBtn");
            pause(1200);
            d.clickId("whirlpoolViewBtn");
            d.park();
            d.focus(awaitId("whirlpoolView"), 0.5, 0.5);
            pause(3600);
        });

        //The network
        d.caption("Everything goes over Tor, to a server you chose: your own Dojo, or one whose operator signed it.", 1000, () -> {
            d.hover(awaitId("connectionLabel"), 1600);
            d.hover(awaitId("serverLabel"), 2200);
        });
        d.caption("There is no silent default server to leak your addresses to.", 3400, () -> d.park());

        //Sentinel
        d.caption("Pair Sentinel, the watch-only phone app, without exposing your seed.", 1000, () -> {
            d.clickId("depositBtn");
            pause(900);
            d.clickId("walletMenuBtn");
            pause(700);
            d.click(awaitLabel("Pair with Sentinel…"));
            awaitButton("Copy pairing text");
            d.park();
            d.focus(screen(), 0.5, 0.5);
            pause(3400);
        });
        d.clickButton("Close");

        //Tools: signing with a PayNym
        d.caption("Sign and verify messages with your PayNym's payment code.", 1000, () -> {
            d.clickId("toolsBtn");
            pause(900);
            d.clickId("bip47SignerButton");
            pause(700);
            d.typeInto(awaitId("messageArea"), "I control this payment code.", 45);
            pause(400);
            //Sign is below the fold at this window size: its shortcut, as the page offers it
            d.key("ctrl+Return");
            pause(2800);
        });

        //New in 2.0: swaps, offers made up as in the swaps video
        java.time.Instant engineStart = java.time.Instant.now().minusSeconds(40);
        d.caption("New in 2.0: swap bitcoin for Monero, from inside the wallet, over Tor.", 1000, () -> {
            d.clickId("badbankBtn");
            pause(1200);
            d.click(firstCoinBox());
            pause(700);
            javafx.scene.Node swap = awaitId("swapBtn");
            d.moveTo(swap);
            pause(250);
            Platform.runLater(() -> ((javafx.scene.control.ButtonBase)swap).fire());
            SwapsToolController found = null;
            long deadline = System.currentTimeMillis() + 5000;
            while(found == null && System.currentTimeMillis() < deadline) {
                try {
                    found = swapsController();
                } catch(Throwable notYet) {
                    pause(20);
                }
            }
            assertNotNull(found, "the Swaps screen did not open");
            keepSwapsOn();
            fxRun(() -> {
                SwapOffersPane offers = findIn(SwapOffersPane.class);
                offers.show(offersState(makers(), null, null));
                offers.setDiscovery(null);
            });
            d.park();
            d.focus(fx(() -> findIn(SwapOffersPane.class)), 0.5, 0.25);
            pause(3400);
        });
        d.caption("Nothing is locked until you review the maker's final terms and approve.", 3200);

        //Updates
        d.caption("Updates are checked against a signed release message and the build's attestation before you install.", 1000, () -> {
            d.clickId("settingsBtn");
            pause(900);
            d.clickId("updatePrefsBtn");
            d.park();
            d.focus(screen(), 0.5, 0.35);
            pause(3800);
        });
        d.caption("Free and open source. No accounts. Your keys stay on your desktop.", 4200);
    }

    @Test
    void record() throws Exception {
        PromoDriver d = new PromoDriver(out, video);
        try {
            switch(video) {
                case "swaps" -> swaps(d);
                case "mix" -> mix(d);
                case "overview" -> overview(d);
                default -> fail("No video " + video);
            }
        } finally {
            d.stopRecording();
        }
    }
}
