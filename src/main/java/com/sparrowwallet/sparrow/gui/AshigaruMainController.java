package com.sparrowwallet.sparrow.gui;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.crypto.InvalidPasswordException;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.whirlpool.Whirlpool;
import javafx.css.PseudoClass;
import com.samourai.whirlpool.client.mix.listener.MixStep;
import com.sparrowwallet.sparrow.swap.SwapLight;
import com.sparrowwallet.sparrow.swap.SwapService;
import com.sparrowwallet.sparrow.whirlpool.CoordinatorStatus;
import com.sparrowwallet.sparrow.whirlpool.WhirlpoolServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.Mode;
import com.sparrowwallet.sparrow.control.SeedDisplayDialog;
import com.sparrowwallet.sparrow.control.WalletPasswordDialog;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.preferences.PreferencesController;
import com.sparrowwallet.sparrow.preferences.PreferenceGroup;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Server;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.io.StorageException;
import com.sparrowwallet.sparrow.io.WalletAndKey;
import com.sparrowwallet.sparrow.net.TorUtils;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.fxml.FXMLLoader;
import javafx.fxml.Initializable;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.net.URL;
import java.util.*;
import javafx.concurrent.Task;

public class AshigaruMainController implements Initializable, GuidedTours.Navigator {
    private static final Logger log = LoggerFactory.getLogger(AshigaruMainController.class);

    @FXML private Label networkLabel;
    @FXML private Label connectionLabel;
    @FXML private Label blockHeightLabel;
    @FXML private ComboBox<WalletListItem> walletSelector;
    @FXML private BorderPane contentPane;
    @FXML private Label statusLabel;
    @FXML private StackPane welcomePane;

    // Account sidebar controls
    @FXML private VBox accountButtonsBox;
    @FXML private MenuItem deleteWalletBtn;
    @FXML private MenuItem viewSeedBtn;
    @FXML private MenuItem exportLabelsBtn;
    @FXML private MenuItem importLabelsBtn;
    @FXML private MenuItem sentinelPairBtn;
    @FXML private MenuItem lockWalletBtn;
    @FXML private MenuItem openWalletItem;
    @FXML private MenuItem createWalletItem;
    @FXML private MenuButton walletMenuBtn;
    @FXML private VBox noWalletBox;
    @FXML private Button openWalletBtn;
    @FXML private Button createWalletBtn;
    @FXML private Button toolsBtn;
    @FXML private Button settingsBtn;
    @FXML private Label crumbLabel;
    @FXML private Label swapConnector;
    @FXML private Label coordinatorLabel;
    @FXML private Label swapLightLabel;
    @FXML private StackPane walletAvatar;
    @FXML private Label walletFingerprint;
    @FXML private Hyperlink claimPayNymLink;

    private WalletIdentityAvatar walletIdentity;
    private PayNymClaimNudge claimNudge;

    /** What the top bar says and when it returns to Ready */
    private final StatusLine statusLine = new StatusLine(text -> statusLabel.setText(text), (seconds, task) -> {
        javafx.animation.PauseTransition wait = new javafx.animation.PauseTransition(javafx.util.Duration.seconds(seconds));
        wait.setOnFinished(event -> task.run());
        wait.play();
    });

    /**
     * The two lights at the top right. The coordinator one shows while the open wallet can mix; the swap one while swaps are
     * on. They read what Ashigaru already knows, so they cost no request; a timer re-reads them because "stuck for 90
     * seconds" is a state that arrives with no event.
     */
    private void refreshLights() {
        boolean canMix = currentWalletForm != null && WhirlpoolServices.canWalletMix(currentWalletForm.getWallet());
        WhirlpoolServices whirlpoolServices = AppServices.getWhirlpoolServices();
        if (canMix && whirlpoolServices != null) {
            CoordinatorStatus status = CoordinatorStatus.get();
            status.whirlpool(whirlpoolServices.anyStarted(), whirlpoolServices.anyStarting());
            CoordinatorStatus.State state = status.state();
            StatusLights.Light light = StatusLights.coordinator(state, status.detail());
            setLight(coordinatorLabel, light.text(), light.tooltip(), light.styleClass());
        } else {
            setLight(coordinatorLabel, null, null, null);
        }

        SwapService swapService = SwapService.get();
        SwapLight.State swapState = SwapLight.state(swapService.isEnabled(), swapService.runningProperty().get(), swapService.statusProperty().get(),
                swapService.unfinishedCount(), swapService.olderIdentityUnfinishedCount());
        StatusLights.Light swapLight = StatusLights.swap(swapState, swapService::unfinishedCount, swapService::olderIdentityUnfinishedCount,
                () -> swapService.statusProperty().get());
        if(swapLight != null) {
            setLight(swapLightLabel, swapLight.text(), swapLight.tooltip(), swapLight.styleClass());
        }
    }

    /** Shows a pill in one of the connection colours, or hides it when there is no text */
    private static void setLight(Label label, String text, String tooltip, String stateClass) {
        boolean show = text != null;
        if (label.isVisible() != show) {
            label.setVisible(show);
            label.setManaged(show);
        }
        if (!show) {
            label.getStyleClass().removeAll("connected", "connecting", "disconnected", "unreachable");
            return;
        }
        if (!text.equals(label.getText())) {
            label.setText(text);
        }
        boolean hasTarget = stateClass != null && label.getStyleClass().contains(stateClass);
        if (!hasTarget || label.getStyleClass().stream().anyMatch(c ->
                !c.equals(stateClass) && ("connected".equals(c) || "connecting".equals(c) || "disconnected".equals(c) || "unreachable".equals(c)))) {
            label.getStyleClass().removeAll("connected", "connecting", "disconnected", "unreachable");
            if (stateClass != null) {
                label.getStyleClass().add(stateClass);
            }
        }
        if (tooltip == null) {
            if (label.getTooltip() != null) {
                label.setTooltip(null);
            }
        } else {
            Tooltip existing = label.getTooltip();
            if (existing == null) {
                label.setTooltip(new Tooltip(tooltip));
            } else if (!tooltip.equals(existing.getText())) {
                existing.setText(tooltip);
            }
        }
    }

    @Subscribe
    public void coordinatorMixEvent(WhirlpoolMixEvent event) {
        Platform.runLater(() -> {
            CoordinatorStatus status = CoordinatorStatus.get();
            if (event.getMixProgress() != null && event.getMixProgress().getMixStep() == MixStep.CONNECTING) {
                status.connecting(event.getUtxo());
            } else if (event.getMixFailReason() != null) {
                status.failed(event.getUtxo());
            } else {
                status.progressed();
            }
            refreshLights();
        });
    }

    /**
     * Shows who the open wallet is beside its name: the master fingerprint, and a picture. The picture is the wallet's
     * PayNym robot, fetched from paynym.rs through Tor once the server connection is up, and drawn from the fingerprint
     * on this computer until then or if it cannot be fetched (see {@link WalletIdentityAvatar}).
     */
    private void showWalletIdentity(Wallet wallet) {
        boolean show = wallet != null && !wallet.getKeystores().isEmpty();
        walletAvatar.setVisible(show);
        walletAvatar.setManaged(show);
        walletFingerprint.setVisible(show);
        walletFingerprint.setManaged(show);
        if(walletIdentity == null) {
            walletIdentity = new WalletIdentityAvatar(walletAvatar);
        }
        walletIdentity.clear();
        if(!show) {
            claimNudge().show(null);
            return;
        }
        String fingerprint = wallet.getKeystores().get(0).getKeyDerivation().getMasterFingerprint();
        //A watch-only wallet imported from a bare key has no fingerprint to show
        boolean known = fingerprint != null && !fingerprint.isEmpty() && !fingerprint.equals("00000000");
        walletFingerprint.setText(known ? "Fingerprint " + fingerprint : "Watch-only");
        try {
            walletIdentity.show(fingerprint, wallet.hasPaymentCode() ? wallet.getPaymentCode() : null);
        } catch(Exception e) {
            log.debug("Could not show the wallet's picture", e);
        }
        claimNudge().show(wallet);
    }

    /** The wallet being viewed, or null on the welcome screen; Tools, PayNym starts on it */
    public Wallet getCurrentWallet() {
        return currentWalletForm == null ? null : currentWalletForm.getWallet();
    }

    private PayNymClaimNudge claimNudge() {
        if(claimNudge == null) {
            claimNudge = new PayNymClaimNudge(claimPayNymLink, wallet -> {
                PayNymController.choose(wallet);
                openTool(ToolsController.Tool.PAYNYM);
            });
        }
        return claimNudge;
    }

    @FXML private Label serverLabel;
    @FXML private ToggleGroup accountToggleGroup;
    @FXML private ToggleButton depositBtn;
    @FXML private ToggleButton premixBtn;
    @FXML private ToggleButton postmixBtn;
    @FXML private ToggleButton badbankBtn;

    private static final WalletListItem PLACEHOLDER = new WalletListItem(null, "Select a wallet\u2026", null);

    private final ObservableList<WalletListItem> walletItems = FXCollections.observableArrayList();
    private final LinkedHashSet<File> unloadedWalletFiles = new LinkedHashSet<>();
    private File pendingSelectFile;

    private AshigaruWalletController currentWalletController;
    private WalletForm currentWalletForm;

    // Track which account is selected for the current wallet
    private StandardAccount selectedAccount = StandardAccount.ACCOUNT_0;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        // Wallet selector setup
        walletSelector.setItems(walletItems);
        walletSelector.setCellFactory(lv -> new WalletListCell());
        walletSelector.setButtonCell(new WalletListCell());
        walletSelector.getSelectionModel().selectedItemProperty().addListener((obs, old, selected) -> {
            if (selected == null || selected.isPlaceholder()) {
                showWelcome();
            } else if (selected.isLoaded()) {
                selectWallet(selected.walletId());
            } else {
                // Locked wallet — prompt for passphrase
                unlockWallet(selected);
            }
        });

        // Account toggle group - prevent deselecting all
        accountToggleGroup.selectedToggleProperty().addListener((obs, old, neu) -> {
            if (neu == null && old != null) {
                old.setSelected(true);
            }
        });

        walletItems.add(PLACEHOLDER);
        walletSelector.getSelectionModel().select(PLACEHOLDER);
        showWelcome();
        EventManager.get().register(this);
        updateNetworkLabel();
        if(AppServices.isConnected()) {
            setConnState(ConnState.CONNECTED);
        } else if(AppServices.isConnecting() || (Config.get().getMode() == Mode.ONLINE && (Config.get().hasServer() || (Config.get().requiresInternalTor() && !AppServices.isTorRunning())))) {
            setConnState(ConnState.CONNECTING);
        } else {
            setConnState(ConnState.DISCONNECTED);
        }
        connectionLabel.setContextMenu(createTorMenu());
        //The server pill opens a small menu: rename the server, manage the saved ones, or go to Server settings, without disconnecting
        serverLabel.setCursor(javafx.scene.Cursor.HAND);
        serverLabel.setOnMouseClicked(event -> {
            if(event.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                showServerMenu();
            }
        });

        Icons.set(toolsBtn, FontAwesome5.Glyph.TH_LARGE);
        Icons.set(settingsBtn, FontAwesome5.Glyph.SLIDERS_H);
        Icons.set(createWalletBtn, FontAwesome5.Glyph.PLUS);
        walletMenuBtn.setGraphic(Icons.of(FontAwesome5.Glyph.ELLIPSIS_H));
        Icons.set(viewSeedBtn, FontAwesome5.Glyph.EYE);
        Icons.set(exportLabelsBtn, FontAwesome5.Glyph.FILE_EXPORT);
        Icons.set(importLabelsBtn, FontAwesome5.Glyph.FILE_IMPORT);
        Icons.set(sentinelPairBtn, FontAwesome5.Glyph.QRCODE);
        Icons.set(lockWalletBtn, FontAwesome5.Glyph.LOCK);
        Icons.set(deleteWalletBtn, FontAwesome5.Glyph.TRASH_ALT);
        Icons.set(openWalletItem, FontAwesome5.Glyph.FOLDER_OPEN);
        Icons.set(createWalletItem, FontAwesome5.Glyph.PLUS);
        buildPipeline();

        //The lights are re-read now and then, and when swaps start, stop or change what they say
        javafx.animation.Timeline lightsTick = new javafx.animation.Timeline(new javafx.animation.KeyFrame(javafx.util.Duration.seconds(5), event -> refreshLights()));
        lightsTick.setCycleCount(javafx.animation.Animation.INDEFINITE);
        lightsTick.play();
        SwapService.get().runningProperty().addListener((observable, old, running) -> Platform.runLater(this::refreshLights));
        SwapService.get().statusProperty().addListener((observable, old, text) -> Platform.runLater(this::refreshLights));
        refreshLights();
    }

    // -------------------------------------------------------------------------
    // Account pipeline
    // -------------------------------------------------------------------------

    /** The labels inside one account button: what the account is doing, and what it holds. */
    private record PipelineRow(Label state, Label balance) {}

    private final Map<StandardAccount, PipelineRow> pipelineRows = new EnumMap<>(StandardAccount.class);

    private void buildPipeline() {
        pipelineRows.put(StandardAccount.ACCOUNT_0, pipelineRow(depositBtn, "Deposit"));
        pipelineRows.put(StandardAccount.WHIRLPOOL_PREMIX, pipelineRow(premixBtn, "Premix"));
        pipelineRows.put(StandardAccount.WHIRLPOOL_POSTMIX, pipelineRow(postmixBtn, "Postmix"));
        pipelineRows.put(StandardAccount.WHIRLPOOL_BADBANK, pipelineRow(badbankBtn, "Badbank"));
    }

    private PipelineRow pipelineRow(ToggleButton button, String name) {
        Region node = new Region();
        node.getStyleClass().add("pipe-node");
        Label title = new Label(name);
        title.getStyleClass().add("pipe-name");
        Label state = new Label();
        state.getStyleClass().add("pipe-state");
        VBox text = new VBox(1, title, state);
        Label balance = new Label();
        balance.getStyleClass().add("pipe-balance");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox row = new HBox(11, node, text, spacer, balance);
        row.setAlignment(Pos.CENTER_LEFT);
        button.setText(null);
        button.setGraphic(row);
        button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        button.setAccessibleText(name);
        return new PipelineRow(state, balance);
    }

    /**
     * Refreshes every account's balance and state in the sidebar. Called whenever the open wallet's
     * history settles, and by the wallet panel when its lists change.
     */
    public void refreshPipeline() {
        if(currentWalletForm == null) {
            return;
        }
        WalletPrivacy privacy = WalletPrivacy.of(currentWalletForm);
        boolean swaps = SwapService.get().isEnabled();
        swapConnector.setVisible(swaps);
        swapConnector.setManaged(swaps);
        UnitFormat fmt = UnitFormat.DOT;
        Whirlpool whirlpool = AppServices.getWhirlpoolServices().getWhirlpool(currentWalletForm.getWallet());
        boolean mixing = whirlpool != null && whirlpool.isMixing();
        pipelineRows.forEach((account, row) -> {
            WalletPrivacy.Account totals = privacy.get(account);
            row.balance().setText(fmt.formatBtcValue(totals.sats()));
            String utxos = totals.utxos() == 0 ? "Empty" : totals.utxos() + (totals.utxos() == 1 ? " UTXO" : " UTXOs");
            if(account == StandardAccount.WHIRLPOOL_POSTMIX && privacy.postmixChange().utxos() > 0) {
                //Spend change sits in Postmix without being mixed; say how the account splits
                utxos = privacy.privateUtxos() + " mixed \u00b7 " + privacy.postmixChange().utxos() + " change";
            }
            boolean live = mixing && account == StandardAccount.WHIRLPOOL_PREMIX && totals.utxos() > 0;
            row.state().setText(live ? utxos + " \u00b7 mixing" : utxos);
            row.state().pseudoClassStateChanged(LIVE, live);
        });
        if(currentWalletController != null) {
            currentWalletController.showPrivacy(privacy);
        }
    }

    private static final PseudoClass LIVE = PseudoClass.getPseudoClass("live");

    private void updateCrumb(String detail) {
        String wallet = currentWalletForm == null ? "Ashigaru" : currentWalletForm.getWallet().getMasterName();
        crumbLabel.setText((detail == null ? wallet : wallet + "  /  " + detail).toUpperCase(Locale.ROOT));
    }

    private static String accountName(StandardAccount account) {
        if(account == StandardAccount.WHIRLPOOL_PREMIX) return "Premix";
        if(account == StandardAccount.WHIRLPOOL_POSTMIX) return "Postmix";
        if(account == StandardAccount.WHIRLPOOL_BADBANK) return "Badbank";
        return "Deposit";
    }

    // -------------------------------------------------------------------------
    // Navigation
    // -------------------------------------------------------------------------

    /** The Tools panel now in the centre, or the last one shown; Tools is open only while this is the centre */
    private Node toolsScreen;

    /**
     * Another screen replaced Tools (an account chosen in the sidebar, the welcome screen): Tools is no longer open. Without this the
     * content pane still named Tools, and Swap to XMR, finding "Tools on Swaps already", stayed where it was.
     */
    private void forgetLeftTools() {
        if (contentPane.getUserData() instanceof ToolsController) {
            contentPane.setUserData(null);
        }
    }

    private void maybeReconnectOnLeavingPrefs() {
        if (contentPane.getUserData() instanceof PreferencesController prefsController) {
            contentPane.setUserData(null);
            if (prefsController.isReconnectOnClosing() && !(AppServices.isConnecting() || AppServices.isConnected())) {
                EventManager.get().post(new RequestConnectEvent());
            }
        }
    }

    private void showWelcome() {
        if (currentWalletController != null) {
            EventManager.get().unregister(currentWalletController);
            currentWalletController.unbindWhirlpoolState();
            currentWalletController = null;
        }
        maybeReconnectOnLeavingPrefs();
        forgetLeftTools();
        contentPane.setCenter(welcomePane);
        walletMenuBtn.setVisible(false);
        walletMenuBtn.setManaged(false);
        showWalletIdentity(null);
        refreshLights();
        noWalletBox.setVisible(true);
        noWalletBox.setManaged(true);
        crumbLabel.setText("ASHIGARU");
        // walletSelector stays visible in the sidebar at all times
        accountButtonsBox.setVisible(false);
        accountButtonsBox.setManaged(false);
        lockWalletBtn.setVisible(false);
    }

    private void selectWallet(String walletId) {
        WalletForm walletForm = AshigaruGui.get().getWalletForms().get(walletId);
        if (walletForm == null) return;

        currentWalletForm = walletForm;
        selectedAccount = StandardAccount.ACCOUNT_0; // Default to Deposit

        // Show account section and delete button (wallet selector is always visible)
        accountButtonsBox.setVisible(true);
        accountButtonsBox.setManaged(true);
        walletMenuBtn.setVisible(true);
        walletMenuBtn.setManaged(true);
        showWalletIdentity(walletForm.getWallet());
        refreshLights();
        noWalletBox.setVisible(false);
        noWalletBox.setManaged(false);

        boolean encrypted = false;
        try { encrypted = walletForm.getStorage().isEncrypted(); } catch (IOException ignored) {}
        boolean needsPassphrase = walletForm.getWallet().getKeystores().stream()
                .anyMatch(ks -> ks.hasSeed() && ks.getSeed().needsPassphrase());
        boolean lockable = encrypted || needsPassphrase;
        lockWalletBtn.setVisible(lockable);

        // Select Deposit by default
        depositBtn.setSelected(true);

        showAccountView();
    }

    private void showAccountView() {
        if (currentWalletForm == null) return;

        maybeReconnectOnLeavingPrefs();
        forgetLeftTools();
        try {
            // Unregister previous controller
            if (currentWalletController != null) {
                EventManager.get().unregister(currentWalletController);
                currentWalletController.unbindWhirlpoolState();
                currentWalletController = null;
            }

            // Get the appropriate account form based on selected account
            WalletForm activeForm = getAccountForm(currentWalletForm, selectedAccount);

            FXMLLoader loader = new FXMLLoader(getClass().getResource("ashigaru-wallet.fxml"));
            Node walletPanel = loader.load();
            currentWalletController = loader.getController();
            currentWalletController.setWalletForm(activeForm, currentWalletForm);
            //Scroll sideways rather than clip when the window is narrower than the header and toggle
            //rows, whose buttons keep their full labels instead of shrinking to "…"
            ScrollPane walletScroll = new ScrollPane(walletPanel);
            walletScroll.setFitToWidth(true);
            walletScroll.setFitToHeight(true);
            walletScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            walletScroll.getStyleClass().add("content-scroll");
            contentPane.setCenter(walletScroll);
            updateCrumb(accountName(selectedAccount));
            refreshPipeline();
            // Kick off a fresh history fetch so UTXOs/transactions appear immediately.
            // For non-Deposit accounts, also refresh the child form — master history
            // service does not fetch Premix/Postmix/Badbank address history.
            WalletForm childForm = activeForm != currentWalletForm ? activeForm : null;
            Platform.runLater(() -> {
                currentWalletForm.refreshHistory(AppServices.getCurrentBlockHeight());
                if (childForm != null) {
                    childForm.refreshHistory(AppServices.getCurrentBlockHeight());
                }
            });

            // Continue the guided tour with the wallet-scoped steps once the first wallet appears.
            if (tourAwaitingWallet) {
                tourAwaitingWallet = false;
                runTour(GuidedTours.walletSteps(this), null, this::ensureWalletTourView, null);
            }
        } catch (Exception e) {
            log.error("Error loading wallet panel", e);
            showError("Wallet view didn't load", "Could not load the wallet view. See Tools → Logs for the details.");
        }
    }

    private WalletForm getAccountForm(WalletForm masterForm, StandardAccount account) {
        if (account == StandardAccount.ACCOUNT_0) {
            return masterForm;
        }
        for (WalletForm nested : masterForm.getNestedWalletForms()) {
            if (nested.getWallet().getStandardAccountType() == account) {
                return nested;
            }
        }
        return masterForm; // Fallback to master
    }

    @FXML
    private void onAccountSelected() {
        ToggleButton selected = (ToggleButton) accountToggleGroup.getSelectedToggle();
        if (selected == null) return;

        if (selected == depositBtn) {
            selectedAccount = StandardAccount.ACCOUNT_0;
        } else if (selected == premixBtn) {
            selectedAccount = StandardAccount.WHIRLPOOL_PREMIX;
        } else if (selected == postmixBtn) {
            selectedAccount = StandardAccount.WHIRLPOOL_POSTMIX;
        } else if (selected == badbankBtn) {
            selectedAccount = StandardAccount.WHIRLPOOL_BADBANK;
        }

        showAccountView();
    }

    // -------------------------------------------------------------------------
    // Header label helpers
    // -------------------------------------------------------------------------

    private void updateNetworkLabel() {
        Network network = Network.get();
        networkLabel.setText(network.getName().toUpperCase());
        networkLabel.getStyleClass().removeAll("mainnet", "testnet");
        networkLabel.getStyleClass().add(network == Network.MAINNET ? "mainnet" : "testnet");
    }

    enum ConnState { DISCONNECTED, CONNECTING, CONNECTED }

    private ConnState connState = ConnState.DISCONNECTED;

    private void setConnState(ConnState state) {
        connState = state;
        connectionLabel.getStyleClass().removeAll("connected", "disconnected", "connecting");
        boolean online = state == ConnState.CONNECTED && Config.get().hasServer();
        boolean needsServer = !Config.get().hasServer() && Config.get().getMode() == Mode.ONLINE;
        //The pill keeps to a short name (a personal onion server without a nickname would fill the bar); the tooltip has the full address
        Server server = online ? Config.get().getServer() : null;
        if (server != null) {
            serverLabel.setText(server.getShortDisplayName());
            serverLabel.setTooltip(new Tooltip(server.getAlias() == null ? server.getUrl() : server.getAlias() + "\n" + server.getUrl()));
            serverLabel.setVisible(true);
            serverLabel.setManaged(true);
        } else if (needsServer) {
            serverLabel.setText("Choose server\u2026");
            serverLabel.setTooltip(new Tooltip("Choose a BIP47-verified Dojo from Dojo Bay or enter your own Electrum server"));
            serverLabel.setVisible(true);
            serverLabel.setManaged(true);
        } else {
            serverLabel.setText("");
            serverLabel.setTooltip(null);
            serverLabel.setVisible(false);
            serverLabel.setManaged(false);
        }
        //The server and the block height it reports are green while connected, like Tor, the network, the coordinator and swaps beside
        //them: grey there read as "not connected". Offline, the last height stays, in grey.
        for(Label pill : new Label[] {serverLabel, blockHeightLabel}) {
            pill.getStyleClass().remove("connected");
            if(state == ConnState.CONNECTED) {
                pill.getStyleClass().add("connected");
            }
        }
        switch (state) {
            case CONNECTED -> {
                connectionLabel.setText(pillText(Config.get().getMode(), state));
                connectionLabel.getStyleClass().add("connected");
                connectionLabel.setTooltip(new Tooltip("Connection and Tor options"));
            }
            case CONNECTING -> {
                connectionLabel.setText("Connecting\u2026");
                connectionLabel.getStyleClass().add("connecting");
                connectionLabel.setTooltip(new Tooltip("Connection and Tor options"));
            }
            case DISCONNECTED -> {
                //"Offline" only when the user chose it: a failed connection in online mode is not offline, and Tor keeps running (AD-34)
                connectionLabel.setText(pillText(Config.get().getMode(), state));
                connectionLabel.getStyleClass().add("disconnected");
                connectionLabel.setTooltip(new Tooltip("Connection and Tor options"));
            }
        }
    }

    /**
     * Right-click menu on the connection status. Left-click stays the connect/disconnect toggle;
     * these are the recovery steps when the bundled Tor stops getting anywhere.
     */
    private ContextMenu createTorMenu() {
        MenuItem newIdentity = Icons.menuItem("New Tor Identity", FontAwesome5.Glyph.SYNC_ALT, event -> {
            TorUtils.changeIdentity(AppServices.getTorProxy());
            statusLine.message("Requested new Tor circuits", StatusEvent.DEFAULT_SHOW_DURATION_SECS);
        });
        MenuItem restartTor = Icons.menuItem("Restart Tor", FontAwesome5.Glyph.BULLSEYE, event -> restartTor());
        MenuItem toggle = Icons.menuItem("Disconnect", FontAwesome5.Glyph.POWER_OFF, event -> toggleConnection());
        MenuItem whoLearns = Icons.menuItem("Who learns what\u2026", FontAwesome5.Glyph.EYE, event -> ExposureDialogs.showWhoLearnsWhat());

        //Tor first, then the connection, then what it shows of you: the same grouping by lines as the wallet's menu
        ContextMenu menu = new ContextMenu(newIdentity, restartTor, new SeparatorMenuItem(), toggle, new SeparatorMenuItem(), whoLearns);
        menu.setOnShowing(event -> {
            //From the mode the user chose, not the connection: going offline is always offered while online, connecting or not (AD-34)
            boolean online = wantsOnline(Config.get().getMode());
            toggle.setText(toggleLabel(Config.get().getMode()));
            Icons.set(toggle, online ? FontAwesome5.Glyph.POWER_OFF : FontAwesome5.Glyph.PLUG);
            toggle.setDisable(false);
            boolean internalTor = Config.get().requiresInternalTor();
            newIdentity.setDisable(!AppServices.isTorRunning());
            restartTor.setDisable(!internalTor);
        });
        return menu;
    }

    void restartTor() {
        if(AppServices.get().restartTor()) {
            setConnState(ConnState.CONNECTING);
            statusLine.message("Restarting Tor…", StatusEvent.DEFAULT_SHOW_DURATION_SECS);
        }
    }

    /**
     * The connection pill opens its menu on any click, in every state. Tor recovery used to be a
     * right-click on the status text, which nobody finds. Connect and Restart Tor both have to be
     * reachable while offline, which is exactly when they are needed.
     */
    @FXML
    private void onConnectionLabelClicked(javafx.scene.input.MouseEvent event) {
        ContextMenu menu = connectionLabel.getContextMenu();
        if(menu.isShowing()) {
            menu.hide();
        } else {
            menu.show(connectionLabel, javafx.geometry.Side.BOTTOM, 0, 4);
        }
    }

    private void toggleConnection() {
        if(wantsOnline(Config.get().getMode())) {
            //Going offline works from any state: connected, still connecting, or after a failed connection with Tor still running
            Config.get().setMode(Mode.OFFLINE);
            EventManager.get().post(new RequestDisconnectEvent());
            setConnState(ConnState.DISCONNECTED);
        } else {
            //Remember the choice so future launches auto-connect, then request a connection
            Config.get().setMode(Mode.ONLINE);
            setConnState(ConnState.CONNECTING);
            EventManager.get().post(new RequestConnectEvent());
        }
    }

    /** Whether the user has Ashigaru online: the mode they chose, whatever the connection is doing */
    static boolean wantsOnline(Mode mode) {
        return mode == Mode.ONLINE;
    }

    /** The connection menu's item: the opposite of the mode the user chose */
    static String toggleLabel(Mode mode) {
        return wantsOnline(mode) ? "Go offline" : "Go online";
    }

    private void showServerMenu() {
        Server server = Config.get().getServer();
        ContextMenu menu = new ContextMenu();
        //Only a private Electrum server is one of the user's saved servers, with a name they choose
        if(server != null && Config.get().getServerType() == com.sparrowwallet.sparrow.net.ServerType.ELECTRUM_SERVER) {
            MenuItem rename = new MenuItem("Rename this server\u2026");
            rename.setOnAction(event -> renameServer(server));
            MenuItem manage = new MenuItem("Manage saved servers\u2026");
            manage.setOnAction(event -> {
                com.sparrowwallet.sparrow.preferences.ServerAliasDialog dialog =
                        new com.sparrowwallet.sparrow.preferences.ServerAliasDialog(com.sparrowwallet.sparrow.net.ServerType.ELECTRUM_SERVER, false);
                dialog.initOwner(serverLabel.getScene().getWindow());
                dialog.showAndWait();
                setConnState(connState);
            });
            menu.getItems().addAll(rename, manage, new SeparatorMenuItem());
        } else if(Config.get().getServerType() == com.sparrowwallet.sparrow.net.ServerType.PUBLIC_ELECTRUM_SERVER || server == null) {
            MenuItem browseDojo = new MenuItem("Browse Dojo Bay\u2026");
            browseDojo.setOnAction(event -> browseDojoBayFromMain());
            menu.getItems().addAll(browseDojo, new SeparatorMenuItem());
        }
        MenuItem settings = new MenuItem("Server settings\u2026");
        settings.setOnAction(event -> openPreferences(PreferenceGroup.SERVER));
        menu.getItems().add(settings);
        menu.show(serverLabel, javafx.geometry.Side.BOTTOM, 0, 4);
    }

    private void browseDojoBayFromMain() {
        String refusal = com.sparrowwallet.sparrow.net.TorOnly.refusal();
        if(refusal != null) {
            statusLine.message("Dojo Bay is only read through Tor: " + refusal + ".", 12);
            openPreferences(PreferenceGroup.SERVER);
            return;
        }
        java.util.Optional<com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Listing> chosen = DojoBayDialog.show(
                AshigaruGui.get().getMainStage(),
                () -> new Task<>() {
                    @Override
                    protected com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Result call() throws Exception {
                        return com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.fetch(AppServices.getHttpClientService());
                    }
                });
        if(chosen.isEmpty()) {
            return;
        }
        com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.Listing listing = chosen.get();
        boolean wasConnected = AppServices.isConnected() || AppServices.isConnecting();
        com.sparrowwallet.sparrow.preferences.ServerPreferencesController.applyDojoBayListing(listing);
        Config.get().setMode(Mode.ONLINE);
        if(wasConnected) {
            EventManager.get().post(new RequestDisconnectEvent());
        }
        setConnState(ConnState.CONNECTING);
        statusLine.message("Connecting to " + listing.displayName() + "\u2026", StatusEvent.DEFAULT_SHOW_DURATION_SECS);
        Platform.runLater(() -> EventManager.get().post(new RequestConnectEvent()));
    }

    /** Names the server in use, in the saved servers and on the connection itself, without reconnecting */
    private void renameServer(Server server) {
        Dialog<ButtonType> dlg = new Dialog<>();
        dlg.initOwner(serverLabel.getScene().getWindow());
        WalletCreationFlow.styleWizardDialog(dlg, "SERVER", "Rename this server", server.getUrl());
        TextField name = new TextField(server.getAlias() == null ? "" : server.getAlias());
        name.setPromptText("A name for this server");
        Label hint = new Label("Leave it empty to show the address instead.");
        hint.getStyleClass().addAll("ag-read", "faint");
        VBox content = new VBox(8, name, hint);
        content.setPadding(new Insets(20));
        ButtonType save = new ButtonType("Save", ButtonBar.ButtonData.OK_DONE);
        dlg.getDialogPane().setContent(content);
        dlg.getDialogPane().getButtonTypes().addAll(save, new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE));
        WalletCreationFlow.styleWizardButtons(dlg.getDialogPane());
        dlg.getDialogPane().setPrefWidth(480);
        javafx.application.Platform.runLater(name::requestFocus);
        if(dlg.showAndWait().filter(answer -> answer == save).isEmpty()) {
            return;
        }
        Server renamed = renamedServer(server, name.getText());
        if(!Config.get().getRecentElectrumServers().contains(renamed)) {
            Config.get().addRecentElectrumServer(renamed);
        }
        Config.get().setElectrumServerAlias(renamed);
        setConnState(connState);
    }

    /** The same server under a new name; a blank name means none, so the address is shown */
    static Server renamedServer(Server server, String name) {
        String alias = name == null || name.isBlank() ? null : name.strip();
        return new Server(server.getUrl(), alias);
    }

    /** The connection pill: connected, connecting, online but not connected, or offline because the user chose it */
    static String pillText(Mode mode, ConnState state) {
        return switch(state) {
            case CONNECTED -> "Tor";
            case CONNECTING -> "Connecting\u2026";
            case DISCONNECTED -> wantsOnline(mode) ? "Online \u00b7 not connected" : "Offline";
        };
    }

    // -------------------------------------------------------------------------
    // Wallet open / create actions
    // -------------------------------------------------------------------------

    @FXML
    private void onOpenWallet() {
        FileChooser fc = new FileChooser();
        fc.setTitle("Open Wallet");
        fc.setInitialDirectory(Storage.getSparrowHome());
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Wallet Files", "*.json", "*.p", "*.mv.db"),
                new FileChooser.ExtensionFilter("All Files", "*.*"));
        File file = fc.showOpenDialog(AshigaruGui.get().getMainStage());
        if (file != null && isWalletFileLoaded(file)) {
            // Opening it a second time would replace its form and leave the old one running
            pendingSelectFile = file;
            refreshWalletList();
        } else if (file != null) {
            openWalletFile(file);
        }
    }

    public void setPendingSelectFile(File file) {
        this.pendingSelectFile = file;
    }

    @FXML
    private void onCreateWallet() {
        new WalletCreationFlow(AshigaruGui.get().getMainStage(), this).start();
    }

    @FXML
    private void onDeleteWallet() {
        WalletListItem selected = walletSelector.getSelectionModel().getSelectedItem();
        if (selected != null) deleteWallet(selected);
    }

    void deleteWallet(String walletId) {
        WalletListItem item = walletItems.stream()
                .filter(i -> i.walletId().equals(walletId))
                .findFirst().orElse(null);
        if (item != null) deleteWallet(item);
    }

    void deleteWallet(WalletListItem item) {
        WalletForm form = AshigaruGui.get().getWalletForms().get(item.walletId());
        if (form == null) return;
        if (!WalletDeleteDialogs.confirmDeleteByName(item.displayName())) return;

        boolean encrypted = false;
        try { encrypted = form.getStorage().isEncrypted(); } catch (IOException ignored) {}

        if (encrypted && item.walletFile() != null) {
            Dialog<String> pwDialog = buildPasswordDialog(item.displayName());
            pwDialog.setHeaderText("Enter wallet password to confirm permanent deletion");
            Optional<String> pwResult = pwDialog.showAndWait();
            if (pwResult.isEmpty() || pwResult.get() == null) return;

            Storage verifyStor = new Storage(item.walletFile());
            Storage.LoadWalletService verifySvc = new Storage.LoadWalletService(verifyStor, new SecureString(pwResult.get()));
            verifySvc.setOnSucceeded(e -> { verifySvc.getValue().clear(); Platform.runLater(() -> doDelete(item, form)); });
            verifySvc.setOnFailed(e -> {
                Throwable ex = verifySvc.getException();
                if (ex instanceof InvalidPasswordException) {
                    showError("Password not verified", "Incorrect password. The wallet was not deleted.");
                } else {
                    log.error("Could not verify the wallet password", ex);
                    showError("Password not verified",
                            "Could not verify the password, so the wallet was not deleted. See Tools → Logs for the details.");
                }
            });
            verifySvc.start();
        } else {
            // Unencrypted wallet — verify BIP39 passphrase before deleting.
            Dialog<String> ppDialog = WalletDeleteDialogs.buildPassphraseDialog(item.displayName());
            Optional<String> ppResult = ppDialog.showAndWait();
            if (ppResult.isEmpty() || ppResult.get() == null) return;
            if (!WalletDeleteDialogs.verifyWalletPassphrase(form.getWallet(), ppResult.get())) {
                showError("Incorrect Passphrase", "The passphrase did not match. Wallet not deleted.");
                return;
            }
            doDelete(item, form);
        }
    }

    private void doDelete(WalletListItem item, WalletForm form) {
        Storage.DeleteWalletService svc = new Storage.DeleteWalletService(form.getStorage(), false);
        svc.setOnSucceeded(e -> {
            svc.cancel();
            AppServices.getWhirlpoolServices().closeWallet(item.walletId());
            AshigaruGui.removeWallet(item.walletId());
            refreshWalletList();
            showWelcome();
        });
        svc.setOnFailed(e -> {
            svc.cancel();
            showError("Delete Failed", svc.getException().getMessage());
        });
        svc.start();
    }

    @FXML
    private void onExportLabels() {
        if(currentWalletForm == null) return;
        FileChooser fc = new FileChooser();
        fc.setTitle("Export Labels");
        fc.setInitialFileName(currentWalletForm.getWallet().getDisplayName() + "-labels.jsonl");
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("BIP329 Labels (*.jsonl)", "*.jsonl"));
        File file = fc.showSaveDialog(AshigaruGui.get().getMainStage());
        if(file == null) return;

        WalletForm form = currentWalletForm;
        Task<Void> task = WalletLabelFiles.exportTask(form, file);
        task.setOnSucceeded(e -> showInfo("Labels Exported", "Labels saved to " + file.getName()));
        task.setOnFailed(e -> showError("Export Failed", task.getException().getMessage()));
        new Thread(task, "labels-export").start();
    }

    @FXML
    private void onImportLabels() {
        if(currentWalletForm == null) return;
        FileChooser fc = new FileChooser();
        fc.setTitle("Import Labels");
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("BIP329 Labels (*.jsonl)", "*.jsonl"),
                new FileChooser.ExtensionFilter("All Files", "*.*"));
        File file = fc.showOpenDialog(AshigaruGui.get().getMainStage());
        if(file == null) return;

        List<WalletForm> forms = new ArrayList<>();
        forms.add(currentWalletForm);
        forms.addAll(currentWalletForm.getNestedWalletForms());
        Task<Void> task = WalletLabelFiles.importTask(forms, file);
        task.setOnSucceeded(e -> showInfo("Labels Imported", "Labels imported from " + file.getName()));
        task.setOnFailed(e -> showError("Import Failed", task.getException().getMessage()));
        new Thread(task, "labels-import").start();
    }

    private void showInfo(String title, String message) {
        Platform.runLater(() -> {
            Alert alert = new Alert(Alert.AlertType.INFORMATION, message, ButtonType.OK);
            alert.setTitle(title);
            alert.setHeaderText(title);
            alert.initOwner(AshigaruGui.get().getMainStage());
            AppServices.addAshigaruStylesheets(alert.getDialogPane().getStylesheets());
            alert.show();
        });
    }

    @FXML
    private void onLockWallet() {
        if (currentWalletForm == null) return;
        //Lock used to act at once with no feedback. Say what it does, including that mixing stops.
        Dialog<ButtonType> confirm = new Dialog<>();
        confirm.setTitle("Lock wallet");
        confirm.initOwner(AshigaruGui.get().getMainStage());
        WalletCreationFlow.styleWizardDialog(confirm, currentWalletForm.getWallet().getMasterName().toUpperCase(Locale.ROOT),
                "Lock this wallet?", "It closes, and you need its password or passphrase to open it again.");
        Label note = new Label("Mixing for this wallet stops while it is locked.");
        note.getStyleClass().add("ag-read");
        note.setGraphic(Icons.of(FontAwesome5.Glyph.INFO_CIRCLE, 13));
        note.setGraphicTextGap(10);
        VBox noteBox = new VBox(note);
        noteBox.setPadding(new Insets(20));
        confirm.getDialogPane().setContent(noteBox);
        ButtonType lock = new ButtonType("Lock wallet", ButtonBar.ButtonData.OK_DONE);
        confirm.getDialogPane().getButtonTypes().addAll(lock, ButtonType.CANCEL);
        WalletCreationFlow.styleWizardButtons(confirm.getDialogPane());
        confirm.getDialogPane().setPrefWidth(460);
        AppServices.moveToActiveWindowScreen(confirm);
        if (confirm.showAndWait().filter(bt -> bt == lock).isEmpty()) return;
        File walletFile = currentWalletForm.getStorage().getWalletFile();
        unloadWalletForm(currentWalletForm);
        unloadedWalletFiles.add(walletFile);
        refreshWalletList();
        showWelcome();
    }

    /**
     * Unloads a wallet form (and its nested Premix/Postmix/Badbank forms) from the UI and registry,
     * returning to the locked state. Shared by the Lock button and the reopen-on-wrong-passphrase flow.
     */
    private void unloadWalletForm(WalletForm form) {
        // Remove nested wallet forms from the registry (master removal won't clean these)
        for (WalletForm nested : form.getNestedWalletForms()) {
            AshigaruGui.get().getWalletForms().remove(nested.getWalletId());
        }
        AshigaruGui.removeWallet(form.getWalletId());
        if (currentWalletForm == form) {
            currentWalletForm = null;
        }
    }

    @FXML
    private void onViewSeed() {
        if (currentWalletForm == null) return;
        Wallet wallet = currentWalletForm.getWallet();
        if (wallet.getKeystores().isEmpty() || !wallet.getKeystores().get(0).hasSeed()) {
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle("No Seed Available");
            alert.setHeaderText("No seed words available");
            alert.setContentText("This wallet does not have seed words stored (e.g. it may be a watch-only wallet).");
            alert.initOwner(AshigaruGui.get().getMainStage());
            AppServices.addAshigaruStylesheets(alert.getDialogPane().getStylesheets());
            alert.showAndWait();
            return;
        }
        Wallet copy = wallet.copy();
        if (copy.isEncrypted()) {
            Optional<SecureString> password = WalletPasswordPrompt.ask(AshigaruGui.get().getMainStage(), copy.getMasterName(), "VIEW SEED");
            if (password.isPresent()) {
                Storage.DecryptWalletService svc = new Storage.DecryptWalletService(copy, password.get());
                svc.setOnSucceeded(e -> {
                    //The decrypted copy holds the seed in memory: wipe it as soon as the window is closed
                    Wallet decrypted = svc.getValue();
                    try {
                        showSeedDialog(decrypted.getKeystores().get(0));
                    } finally {
                        decrypted.clearPrivate();
                    }
                });
                svc.setOnFailed(e -> WalletPasswordPrompt.showWrongPassword(copy.getMasterName()));
                svc.start();
            }
        } else {
            showSeedDialog(wallet.getKeystores().get(0));
        }
    }

    /**
     * Pair with Sentinel: shows this wallet's public keys as a QR, with three one-time words that open it. Only the
     * Deposit BIP44 and BIP49 keys need the seed, so an encrypted wallet asks for its password; the open copy is wiped
     * as soon as the keys are made.
     */
    @FXML
    private void onPairWithSentinel() {
        if (currentWalletForm == null) return;
        Wallet wallet = currentWalletForm.getWallet();
        if (wallet.getKeystores().isEmpty()) return;
        Keystore keystore = wallet.getKeystores().get(0);
        if (!keystore.hasSeed() && !keystore.hasMasterPrivateExtendedKey()) {
            //Watch-only: only the keys the wallet already holds
            showSentinelPairing(wallet, null, null);
            return;
        }

        Wallet copy = wallet.copy();
        if (copy.isEncrypted()) {
            Optional<SecureString> password = WalletPasswordPrompt.ask(AshigaruGui.get().getMainStage(), copy.getMasterName(), "PAIR WITH SENTINEL");
            if (password.isPresent()) {
                Storage.DecryptWalletService svc = new Storage.DecryptWalletService(copy, password.get());
                svc.setOnSucceeded(e -> showSentinelPairing(wallet, svc.getValue().getKeystores().get(0), copy));
                svc.setOnFailed(e -> WalletPasswordPrompt.showWrongPassword(copy.getMasterName()));
                svc.start();
            }
        } else {
            showSentinelPairing(wallet, copy.getKeystores().get(0), copy);
        }
    }

    private void showSentinelPairing(Wallet wallet, Keystore open, Wallet openCopy) {
        SentinelPairing.Slots slots;
        try {
            slots = SentinelPairing.slots(wallet, open);
        } finally {
            if (openCopy != null) {
                openCopy.clearPrivate();
            }
        }
        if (!slots.hasAnyKey()) {
            showInfo("Nothing to pair", "This wallet has no public keys Sentinel can watch.");
            return;
        }
        SentinelPairingDialog.show(AshigaruGui.get().getMainStage(), slots);
    }

    private void showSeedDialog(Keystore keystore) {
        SeedDisplayDialog dlg = new SeedDisplayDialog(keystore);
        dlg.initOwner(AshigaruGui.get().getMainStage());
        dlg.showAndWait();
    }

    // -------------------------------------------------------------------------
    // Guided tour
    // -------------------------------------------------------------------------

    /** Set true when the intro/shell tour has completed but no wallet was open yet, so the
     *  wallet-scoped steps should resume as soon as a wallet's account view appears. */
    private boolean tourAwaitingWallet;

    /**
     * Show the welcome tour on first launch only, then remember it has been shown.
     * Invoked from {@link AshigaruGui} after the main stage is displayed (the scene
     * must exist for the coach-mark popovers to anchor).
     */
    public void maybeShowFirstRunTour() {
        if (!Config.get().isTourShown()) {
            Config.get().setTourShown(true);
            startTour();
        }

        //After the tour, so a first-time user is not met with two dialogs at once
        maybeAskUpdateConsent();

        //If no Electrum server is configured (first run on mainnet, or migrated off a retired unsigned default),
        //let the user choose a BIP47-verified Dojo from Dojo Bay or configure their own Private Electrum server.
        maybePromptForServer();
    }

    private void maybePromptForServer() {
        String retired = com.sparrowwallet.sparrow.AshigaruTerminal.consumeRetiredLegacyServer();
        if (Config.get().hasServer() || Config.get().getMode() == Mode.OFFLINE) {
            return;
        }
        Dialog<ButtonType> dlg = new Dialog<>();
        dlg.setTitle("Choose a server");
        dlg.initOwner(AshigaruGui.get().getMainStage());
        String subtitle = retired != null
                ? "Unsigned default servers (" + retired + ") have been removed."
                : "Ashigaru does not connect to an unsigned default server.";
        WalletCreationFlow.styleWizardDialog(dlg, "SERVER", "Choose a verified server", subtitle);

        Label body = new Label("Pick a community Dojo from Dojo Bay whose Electrum endpoint is verified against the operator's BIP47-signed Dojo over Tor, or enter your own Private Electrum server.");
        body.getStyleClass().add("ag-read");
        body.setWrapText(true);
        body.setMinHeight(Region.USE_PREF_SIZE);
        VBox content = new VBox(10, body);
        content.setPadding(new Insets(20));

        //Neither server kind is the preferred choice, so no button is the default (red) one. The three sit together, centred, in
        //this order on every platform: the button order is set here rather than left to the platform's, which would split them up.
        //Every label is shown whole: no button is allowed to shrink to an ellipsis.
        ButtonType privateServer = new ButtonType("Private Electrum", ButtonBar.ButtonData.OTHER);
        ButtonType dojoBay = new ButtonType("Browse Dojo Bay", ButtonBar.ButtonData.OTHER);
        ButtonType later = new ButtonType("Later", ButtonBar.ButtonData.CANCEL_CLOSE);
        dlg.getDialogPane().setContent(content);
        dlg.getDialogPane().getButtonTypes().addAll(privateServer, dojoBay, later);
        if (dlg.getDialogPane().lookup(".button-bar") instanceof ButtonBar buttonBar) {
            //Centred: no "+" gap, so nothing pushes the group to either side, and the bar's own row of buttons centres it
            buttonBar.setButtonOrder("UC");
            Runnable centre = () -> buttonBar.getChildrenUnmodifiable().stream()
                    .filter(HBox.class::isInstance).forEach(row -> ((HBox)row).setAlignment(Pos.CENTER));
            if (buttonBar.getSkin() != null) {
                centre.run();
            } else {
                buttonBar.skinProperty().addListener((obs, oldSkin, newSkin) -> centre.run());
            }
        }
        WalletCreationFlow.styleWizardButtons(dlg.getDialogPane());
        for (ButtonType type : dlg.getDialogPane().getButtonTypes()) {
            if (dlg.getDialogPane().lookupButton(type) instanceof Button button) {
                button.setMinWidth(Region.USE_PREF_SIZE);
            }
        }
        dlg.getDialogPane().setPrefWidth(560);
        AppServices.moveToActiveWindowScreen(dlg);

        Optional<ButtonType> choice = dlg.showAndWait();
        if (choice.isPresent() && choice.get() == dojoBay) {
            browseDojoBayFromMain();
        } else if (choice.isPresent() && choice.get() == privateServer) {
            openPreferences(PreferenceGroup.SERVER);
        }
    }

    /**
     * Ask once whether Ashigaru may check for updates. Consent starts unset rather than defaulting
     * on, because the check is a network request that reveals this install is running - a choice
     * worth making deliberately in a wallet that otherwise stays off clearnet.
     */
    private void maybeAskUpdateConsent() {
        Config config = Config.get();
        if (config.isUpdateCheckAnswered()) {
            return;
        }

        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "Ashigaru can check GitHub once a day for new releases, and verify a download against the "
                        + "release signing key before you install it. This keeps you off search results, where "
                        + "forks of this project are easy to mistake for the real one.\n\n"
                        + "The check reveals only that someone asked for the version number, never anything "
                        + "about your wallets, and it goes through your proxy when one is configured.\n\n"
                        + "You can change this any time in Settings \u2192 Update.",
                ButtonType.NO, ButtonType.YES);
        alert.setTitle("Check for updates?");
        alert.setHeaderText("Check for updates?");
        alert.initOwner(AshigaruGui.get().getMainStage());
        AppServices.addAshigaruStylesheets(alert.getDialogPane().getStylesheets());

        Optional<ButtonType> answer = alert.showAndWait();
        //No answer means the dialog was dismissed; leave it unset so it is asked again rather than
        //treating a dismissal as consent
        if (answer.isEmpty()) {
            return;
        }

        boolean enabled = answer.get() == ButtonType.YES;
        config.setUpdateCheckConsent(enabled);
        EventManager.get().post(new VersionCheckStatusEvent(enabled));
    }

    @Subscribe
    public void updateAvailable(UpdateAvailableEvent event) {
        Platform.runLater(() -> {
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                    "Ashigaru " + event.getVersion() + " has been published. Ashigaru can download it and check "
                            + "it against the release signing key before you install it.",
                    ButtonType.CLOSE, ButtonType.OK);
            alert.setTitle("Update available");
            alert.setHeaderText("Ashigaru " + event.getVersion() + " is available");
            alert.initOwner(AshigaruGui.get().getMainStage());
            AppServices.addAshigaruStylesheets(alert.getDialogPane().getStylesheets());

            alert.showAndWait().filter(button -> button == ButtonType.OK)
                    .ifPresent(button -> ensureSettingsTourView(PreferenceGroup.UPDATE));
        });
    }

    /**
     * Launch the Getting started tour from the Tools view or the wallet's "New here?" link: leave Tools
     * first (restoring the wallet or welcome view) so the coach-mark anchors are present, then run it.
     */
    public void startGuidedTour() {
        closeTool();
        startTour();
    }

    /**
     * Run one topic from Tools → Guided Tour. Getting started keeps its welcome slides; every other topic
     * goes straight to its coach-marks and, when it ends, comes back to the list of topics.
     */
    public void startTopic(GuidedTours.Topic topic) {
        if (topic == GuidedTours.Topic.GETTING_STARTED) {
            startGuidedTour();
            return;
        }
        runTour(GuidedTours.steps(topic, this), null, () -> openTool(ToolsController.Tool.TOUR), topic.getTitle());
    }

    private void startTour() {
        AshigaruTourDialog dialog = new AshigaruTourDialog();
        Optional<Boolean> takeTour = dialog.showAndWait();
        if (takeTour.isEmpty() || !takeTour.get()) {
            return;
        }

        tourAwaitingWallet = false;
        if (hasWallet()) {
            // A wallet is already open — everything is on screen, so run it in one pass.
            runTour(GuidedTours.gettingStarted(this), null, this::ensureWalletTourView, null);
        } else {
            // No wallet yet — run the shell steps, then wait for the first wallet to continue.
            runTour(GuidedTours.gettingStarted(this), () -> tourAwaitingWallet = true, this::ensureWalletTourView, null);
        }
    }

    private void runTour(List<TourManager.TourStep> steps, Runnable onComplete, Runnable onExit, String topic) {
        Stage stage = AshigaruGui.get().getMainStage();
        TourManager manager = new TourManager(stage, steps, onComplete, onExit);
        manager.setTopic(topic);
        // Defer until the modal dialog has fully closed and layout has settled,
        // so the popovers anchor to correctly positioned nodes.
        Platform.runLater(manager::start);
    }

    /** Ensure the wallet/welcome view is showing (leave Settings if the tour opened it). Idempotent. */
    private void ensureWalletTourView() {
        if (contentPane.getUserData() instanceof PreferencesController) {
            closePreferences();
        }
    }

    /** Open the Settings screen (if not already there) and select the given group. */
    private void ensureSettingsTourView(PreferenceGroup group) {
        if (!(contentPane.getUserData() instanceof PreferencesController)) {
            onPreferences();
        }
        if (contentPane.getUserData() instanceof PreferencesController prefsController) {
            prefsController.selectGroup(group);
        }
    }

    // GuidedTours.Navigator: the screens a topic tour opens as it goes. Each is idempotent, so Back and
    // Next can enter a step any number of times.

    @Override
    public void showWallet() {
        if (contentPane.getUserData() instanceof PreferencesController) {
            closePreferences();
        } else if (contentPane.getUserData() instanceof ToolsController) {
            closeTool();
        }
    }

    @Override
    public void showSettings(PreferenceGroup group) {
        ensureSettingsTourView(group);
    }

    @Override
    public void showTool(ToolsController.Tool tool) {
        openTool(tool);
    }

    @Override
    public void showAccount(GuidedTours.Account account) {
        showWallet();
        ToggleButton button = switch (account) {
            case DEPOSIT -> depositBtn;
            case PREMIX -> premixBtn;
            case POSTMIX -> postmixBtn;
            case BADBANK -> badbankBtn;
        };
        if (button.isVisible() && button.isManaged() && !button.isSelected()) {
            button.fire();
        }
    }

    @Override
    public boolean hasWallet() {
        return !noWalletBox.isVisible();
    }

    @Override
    public void startWalletCreation(WizardGuide.Kind guide) {
        showWallet();
        new WalletCreationFlow(AshigaruGui.get().getMainStage(), this).start(guide);
    }

    @FXML
    private void onTools() {
        try {
            FXMLLoader loader = new FXMLLoader(AppServices.class.getResource("gui/tools.fxml"));
            Node toolsPanel = loader.load();
            crumbLabel.setText("TOOLS");

            Button backBtn = new Button("Back");
            backBtn.setOnAction(e -> closeTool());
            backBtn.getStyleClass().add("prefs-back-btn");

            Label pageTitle = new Label("Tools");
            pageTitle.getStyleClass().add("prefs-page-title");

            HBox pageHeader = new HBox(16, backBtn, pageTitle);
            pageHeader.setAlignment(Pos.CENTER_LEFT);
            pageHeader.getStyleClass().add("prefs-page-header");
            pageHeader.setPadding(new Insets(8, 16, 8, 16));

            VBox.setVgrow(toolsPanel, Priority.ALWAYS);
            VBox wrapper = new VBox(pageHeader, toolsPanel);

            contentPane.setCenter(wrapper);
            toolsScreen = wrapper;
            contentPane.setUserData(loader.getController());
        } catch(IOException e) {
            log.error("Could not open the tools panel", e);
            showError("Tools didn't open", "Could not open the tools panel. See Tools → Logs for the details.");
        }
    }

    /** Opens Tools on Swaps, after a Badbank coin was chosen to swap */
    public void openSwapTool() {
        openTool(ToolsController.Tool.SWAPS);
    }

    /** Opens Tools on the given tool, or switches to it when Tools is already showing */
    public void openTool(ToolsController.Tool tool) {
        //Open unless the Tools panel is the one on screen: what the content pane says about itself is not enough
        if(!(contentPane.getUserData() instanceof ToolsController) || toolsScreen == null || contentPane.getCenter() != toolsScreen) {
            maybeReconnectOnLeavingPrefs();
            onTools();
        }
        if(contentPane.getUserData() instanceof ToolsController tools && tools.selected() != tool) {
            tools.show(tool);
        }
    }

    /**
     * Leaves Tools for the open wallet's Badbank, where a coin is ticked to swap. With no wallet open there
     * is no Badbank to show, so it only leaves Tools.
     */
    public void openBadbank() {
        closeTool();
        if(badbankBtn.isVisible() && badbankBtn.isManaged() && !badbankBtn.isSelected()) {
            badbankBtn.fire();
        }
    }

    /** Shows the open wallet's Premix account, as its sidebar button does: where a Tx0's new coins arrive */
    public void openPremix() {
        if(premixBtn.isVisible() && premixBtn.isManaged() && !premixBtn.isSelected()) {
            premixBtn.fire();
        }
    }

    private void closeTool() {
        contentPane.setUserData(null);
        WalletListItem selected = walletSelector.getSelectionModel().getSelectedItem();
        if(selected != null && selected.isLoaded()) {
            selectWallet(selected.walletId());
        } else {
            showWelcome();
        }
    }

    @FXML
    private void onPreferences() {
        openPreferences(PreferenceGroup.GENERAL);
    }

    /** Opens Settings on the given tab */
    public void openPreferences(PreferenceGroup group) {
        //The sidebar stays as it is (the open wallet and its accounts), as it does for Tools
        try {
            FXMLLoader loader = new FXMLLoader(AppServices.class.getResource("preferences/preferences.fxml"));
            Node prefsPanel = loader.load();
            crumbLabel.setText("SETTINGS");
            PreferencesController prefsController = loader.getController();
            prefsController.initializeView(Config.get());
            prefsController.reconnectOnClosingProperty().set(AppServices.isConnecting() || AppServices.isConnected());
            prefsController.selectGroup(group);

            Button backBtn = new Button("Back");
            backBtn.setOnAction(e -> closePreferences());
            backBtn.getStyleClass().add("prefs-back-btn");

            Label pageTitle = new Label("Settings");
            pageTitle.getStyleClass().add("prefs-page-title");

            HBox pageHeader = new HBox(16, backBtn, pageTitle);
            pageHeader.setAlignment(Pos.CENTER_LEFT);
            pageHeader.getStyleClass().add("prefs-page-header");
            pageHeader.setPadding(new Insets(8, 16, 8, 16));

            VBox.setVgrow(prefsPanel, Priority.ALWAYS);
            VBox wrapper = new VBox(pageHeader, prefsPanel);

            contentPane.setCenter(wrapper);
            contentPane.setUserData(prefsController);
        } catch (IOException e) {
            log.error("Could not load the preferences panel", e);
            showError("Settings didn't open", "Could not open settings. See Tools → Logs for the details.");
        }
    }

    private void closePreferences() {
        maybeReconnectOnLeavingPrefs();
        if (pendingSelectFile != null) {
            // A wallet was created/restored while in prefs — refreshWalletList will consume
            // pendingSelectFile and auto-select the new wallet
            refreshWalletList();
        } else if (currentWalletForm != null) {
            // Return to whichever wallet was open before entering prefs
            String wid = currentWalletForm.getWalletId();
            refreshWalletList();
            walletItems.stream()
                    .filter(item -> item.isLoaded() && wid.equals(item.walletId()))
                    .findFirst()
                    .ifPresentOrElse(
                            item -> walletSelector.getSelectionModel().select(item),
                            this::showWelcome);
        } else {
            //The selection was left alone on the way in, so choosing it again would not repaint
            walletSelector.getSelectionModel().select(PLACEHOLDER);
            showWelcome();
        }
    }

    public void openWalletFile(File file) {
        Storage storage = new Storage(file);
        try {
            if (!storage.isEncrypted()) {
                Platform.runLater(() -> runLoadService(storage, null));
            } else {
                Dialog<String> pwDialog = buildPasswordDialog(storage.getWalletName(null));
                Optional<String> result = pwDialog.showAndWait();
                result.ifPresent(pw -> Platform.runLater(() -> runLoadService(storage, new SecureString(pw))));
            }
        } catch (IOException e) {
            log.error("Could not check if wallet is encrypted", e);
        }
    }

    /**
     * Called on startup for each known wallet file. Only lists the wallet in the dropdown as locked;
     * it does not load it or prompt for a password. Wallets that were open when Ashigaru last closed
     * are loaded afterwards by {@link #reopenWallets(List, Runnable)}.
     */
    public void addRecentWalletFile(File file) {
        unloadedWalletFiles.add(file);
        Platform.runLater(this::refreshWalletList);
    }

    /**
     * Called when the user selects a locked wallet from the dropdown.
     * Shows a passphrase dialog; on cancel resets selection to PLACEHOLDER.
     */
    private void unlockWallet(WalletListItem item) {
        Storage storage = new Storage(item.walletFile());
        try {
            if (!storage.isEncrypted()) {
                pendingSelectFile = item.walletFile();
                Platform.runLater(() -> runLoadService(storage, null));
                return;
            }
        } catch (IOException e) {
            log.warn("Could not check encryption status: " + item.walletFile(), e);
        }
        String walletName = item.displayName().replaceFirst("^\uD83D\uDD12\\s*", "");
        Dialog<String> pwDialog = buildPasswordDialog(walletName);
        Optional<String> result = pwDialog.showAndWait();
        if (result.isEmpty() || result.get() == null) {
            Platform.runLater(() -> walletSelector.getSelectionModel().select(PLACEHOLDER));
            return;
        }
        pendingSelectFile = item.walletFile();
        runLoadService(storage, new SecureString(result.get()));
    }

    private Dialog<String> buildPasswordDialog(String walletName) {
        return WalletPasswordPrompt.dialog(AshigaruGui.get().getMainStage(), walletName, "OPEN WALLET");
    }

    /**
     * Reopens, one at a time, the wallets that were open when Ashigaru last closed, so mixing resumes after a
     * restart. Unencrypted wallets open unattended; encrypted ones prompt for their password, and a cancelled
     * prompt leaves the wallet locked in the dropdown without holding up the others. The first wallet that
     * opens is selected. {@code onAllDone} runs once every wallet has opened, failed or been skipped.
     */
    public void reopenWallets(List<File> walletFiles, Runnable onAllDone) {
        if (walletFiles.isEmpty()) {
            onAllDone.run();
            return;
        }

        AppServices.setReopeningWalletFiles(walletFiles);
        reopenNext(new ArrayDeque<>(walletFiles), new boolean[]{false}, () -> {
            WhirlpoolServices whirlpoolServices = AppServices.getWhirlpoolServices();
            if (whirlpoolServices != null) {
                whirlpoolServices.showDeferredMixToWarnings();
            }
            onAllDone.run();
        });
    }

    private void reopenNext(Deque<File> queue, boolean[] selected, Runnable onAllDone) {
        File file = queue.poll();
        if (file == null) {
            onAllDone.run();
            return;
        }

        Runnable next = () -> Platform.runLater(() -> reopenNext(queue, selected, onAllDone));
        if (isWalletFileLoaded(file)) {
            //Already opened another way, e.g. from the command line
            AppServices.finishReopeningWalletFile(file, true);
            next.run();
            return;
        }

        Storage storage = new Storage(file);
        Runnable onDone = () -> {
            boolean opened = isWalletFileLoaded(file);
            AppServices.finishReopeningWalletFile(file, opened);
            if (opened) {
                selected[0] = true;
                log.info("Reopened wallet {}", file.getName());
            } else {
                if (file.equals(pendingSelectFile)) {
                    pendingSelectFile = null;
                }
                log.info("Wallet {} was not reopened and stays locked", file.getName());
            }
            next.run();
        };

        try {
            SecureString password = null;
            if (storage.isEncrypted()) {
                log.info("Asking for the password to reopen wallet {}", file.getName());
                Optional<String> result = buildPasswordDialog(storage.getWalletName(null)).showAndWait();
                if (result.isEmpty() || result.get() == null) {
                    onDone.run();
                    return;
                }
                password = new SecureString(result.get());
            } else {
                log.info("Reopening wallet {}", file.getName());
            }

            if (!selected[0]) {
                pendingSelectFile = file;
            }
            runLoadService(storage, password, onDone, true);
        } catch (Exception e) {
            log.error("Could not reopen wallet " + file.getName(), e);
            onDone.run();
        }
    }

    private boolean isWalletFileLoaded(File file) {
        return AshigaruGui.get().getWalletForms().values().stream()
                .anyMatch(form -> form.getWallet().isMasterWallet() && file.equals(form.getStorage().getWalletFile()));
    }

    private void runLoadService(Storage storage, SecureString password) {
        runLoadService(storage, password, () -> {}, false);
    }

    /**
     * Loads a wallet and adds it and its child wallets.
     *
     * @param onDone   runs once when this load has finished: opened, failed, or a retry prompt was cancelled
     * @param reopening true when reopening on launch, where a cancelled BIP39 passphrase prompt just leaves the
     *                  wallet locked instead of showing an error
     */
    private void runLoadService(Storage storage, SecureString password, Runnable onDone, boolean reopening) {
        Storage.LoadWalletService svc = password == null
                ? new Storage.LoadWalletService(storage)
                : new Storage.LoadWalletService(storage, password);

        svc.setOnSucceeded(e -> {
            WalletAndKey wak = svc.getValue();
            try {
                storage.restorePublicKeysFromSeed(wak.getWallet(), wak.getKey());
                if (!wak.getWallet().isValid()) {
                    // Distinguish "user cancelled the passphrase prompt" from "aux/child wallet opened standalone"
                    boolean passphraseCancelled = wak.getWallet().getKeystores().stream()
                            .anyMatch(ks -> ks.hasSeed() && ks.getSeed().getPassphrase() == null
                                    && ks.getSeed().needsPassphrase());
                    if (passphraseCancelled) {
                        log.info("Wallet not opened — BIP39 passphrase prompt was cancelled: {}",
                                storage.getWalletFile().getName());
                        if (!reopening) showWizardError("WALLET NOT OPENED", "Passphrase required",
                                "The BIP39 passphrase is required to open this wallet. "
                                        + "No passphrase was entered, so the wallet was not opened.");
                    } else {
                        log.warn("Wallet file is not valid (likely a child/aux wallet opened standalone): {}",
                                storage.getWalletFile().getName());
                        showWizardError("CANNOT OPEN", "Not a standalone wallet",
                                "This file is not a complete wallet on its own. "
                                        + "If it's a Premix, Postmix or Badbank file, open the parent wallet instead and use the tabs.");
                    }
                    if (!reopening) {
                        Platform.runLater(() -> walletSelector.getSelectionModel().select(PLACEHOLDER));
                    }
                    return;
                }
                AshigaruGui.addWallet(storage, wak.getWallet());
                for (Map.Entry<WalletAndKey, Storage> entry : wak.getChildWallets().entrySet()) {
                    Storage childStorage = entry.getValue();
                    WalletAndKey childWak = entry.getKey();
                    childStorage.restorePublicKeysFromSeed(childWak.getWallet(), childWak.getKey());
                    AshigaruGui.addWallet(childStorage, childWak.getWallet());
                }
            } catch (Exception ex) {
                log.error("Error opening wallet", ex);
                showError("Error Opening Wallet", ex.getMessage());
            } finally {
                wak.clear();
                // A wallet that loaded but did not open (passphrase prompt cancelled) would stay in memory, with its database, until exit
                if (!isWalletFileLoaded(storage.getWalletFile())) storage.close();
                onDone.run();
            }
        });
        svc.setOnFailed(e -> {
            Throwable ex = svc.getException();
            if (ex instanceof InvalidPasswordException) {
                Optional<ButtonType> retry = showError(
                        "Invalid Password", "The wallet password was incorrect. Try again?",
                        ButtonType.CANCEL, ButtonType.OK);
                if (retry.isPresent() && retry.get() == ButtonType.OK) {
                    Platform.runLater(() -> {
                        Dialog<String> d = buildPasswordDialog(storage.getWalletName(null));
                        Optional<String> pw = d.showAndWait();
                        if (pw.isPresent() && pw.get() != null) {
                            //The retried load reports completion itself
                            runLoadService(storage, new SecureString(pw.get()), onDone, reopening);
                        } else {
                            storage.close();
                            onDone.run();
                        }
                    });
                    return;
                }
            } else if (ex instanceof StorageException) {
                showError("Error Opening Wallet", ex.getMessage());
            } else {
                log.error("Error opening wallet " + storage.getWalletFile().getName(), ex);
            }
            storage.close();
            onDone.run();
        });
        svc.start();
    }

    // -------------------------------------------------------------------------
    // Event subscriptions
    // -------------------------------------------------------------------------

    @Subscribe
    public void childWalletsAdded(ChildWalletsAddedEvent event) {
        if (!event.getChildWallets().isEmpty()) {
            for (Wallet childWallet : event.getChildWallets()) {
                AshigaruGui.addWallet(event.getStorage(), childWallet);
            }
        }
    }

    @Subscribe
    public void connectionEvent(ConnectionEvent event) {
        Platform.runLater(() -> {
            setConnState(ConnState.CONNECTED);
            Integer height = AppServices.getCurrentBlockHeight();
            if (height != null) {
                blockHeightLabel.setText("Block " + height);
            }
            //A new wallet's PayNym is created through Tor, so one made before the connection gets its turn now
            com.sparrowwallet.sparrow.paynym.PayNymAutoCreate.attempt();
            //The PayNym robot is only asked for while connected, so a wallet opened before that gets its turn now
            if (currentWalletForm != null && walletIdentity != null && !walletIdentity.showsRobot()) {
                showWalletIdentity(currentWalletForm.getWallet());
            } else if (currentWalletForm != null && !claimNudge().isShowing()) {
                claimNudge().show(currentWalletForm.getWallet());
            }
        });
    }

    /** A PayNym just created or claimed in Tools: the open wallet's picture is fetched again if it is that wallet's */
    @Subscribe
    public void payNymChanged(PayNymChangedEvent event) {
        Platform.runLater(() -> {
            if(currentWalletForm == null || walletIdentity == null) {
                return;
            }
            Wallet wallet = currentWalletForm.getWallet();
            Wallet master = wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
            if(master.hasPaymentCode() && master.getPaymentCode().toString().equals(event.getPaymentCode().toString())) {
                showWalletIdentity(wallet);
            }
        });
    }

    @Subscribe
    public void disconnectionEvent(DisconnectionEvent event) {
        Platform.runLater(() -> {
            setConnState(ConnState.DISCONNECTED);
            //Syncs that were running will not report their end
            statusLine.connectionLost();
        });
    }

    @Subscribe
    public void connectionStartEvent(ConnectionStartEvent event) {
        Platform.runLater(() -> setConnState(ConnState.CONNECTING));
    }

    @Subscribe
    public void torBootStatusEvent(TorBootStatusEvent event) {
        Platform.runLater(() -> setConnState(ConnState.CONNECTING));
    }

    @Subscribe
    public void torReadyStatusEvent(TorReadyStatusEvent event) {
        Platform.runLater(() -> {
            if(!Config.get().hasServer() && !AppServices.isConnected()) {
                setConnState(ConnState.DISCONNECTED);
                statusLine.message("Tor is running — choose a server to connect", 15);
            } else {
                statusLine.message("Tor is running", StatusEvent.DEFAULT_SHOW_DURATION_SECS);
            }
        });
    }

    @Subscribe
    public void torFailedStatusEvent(TorFailedStatusEvent event) {
        Platform.runLater(() -> {
            setConnState(ConnState.DISCONNECTED);
            statusLine.message("Tor failed to start. Open the connection menu, top right, to restart it.", 120);
        });
    }

    @Subscribe
    public void connectionFailedEvent(ConnectionFailedEvent event) {
        Platform.runLater(() -> setConnState(ConnState.DISCONNECTED));
    }

    @Subscribe
    public void newBlock(NewBlockEvent event) {
        Platform.runLater(() -> blockHeightLabel.setText("Block " + event.getHeight()));
    }

    @Subscribe
    public void statusEvent(StatusEvent event) {
        Platform.runLater(() -> statusLine.message(event.getStatus(), event.getShowDuration()));
    }

    @Subscribe
    public void walletHistoryStarted(WalletHistoryStartedEvent event) {
        if (event.getWallet().isMasterWallet()) {
            Platform.runLater(() -> statusLine.syncStarted(event.getWallet().getDisplayName()));
        }
    }

    @Subscribe
    public void walletHistoryFinished(WalletHistoryFinishedEvent event) {
        if (event.getWallet().isMasterWallet()) {
            Platform.runLater(statusLine::syncFinished);
        }
        Platform.runLater(this::refreshPipeline);
    }

    @Subscribe
    public void walletHistoryFailed(WalletHistoryFailedEvent event) {
        walletHistoryFinished(new WalletHistoryFinishedEvent(event.getWallet()));
    }

    /**
     * Posted by WalletForm when an all-history change on a passphrase wallet suggests a mistyped
     * passphrase and the user chose "Reopen Wallet". Unload the (wrong-passphrase) wallet and reopen
     * it so the passphrase is prompted again — the same lock/unlock plumbing the Lock button uses.
     */
    @Subscribe
    public void requestWalletOpen(RequestWalletOpenEvent event) {
        File file = event.getFile();
        if (file == null) return;
        Platform.runLater(() -> {
            WalletForm form = AshigaruGui.get().getWalletForms().values().stream()
                    .filter(f -> f.getWallet().isMasterWallet() && file.equals(f.getStorage().getWalletFile()))
                    .findFirst().orElse(null);
            if (form != null) {
                unloadWalletForm(form);
            }
            unloadedWalletFiles.add(file);
            refreshWalletList();
            openWalletFile(file);
        });
    }

    @Subscribe
    public void walletOpened(WalletOpenedEvent event) {
        if (event.getWallet().isMasterWallet()) {
            Platform.runLater(() -> {
                unloadedWalletFiles.remove(event.getStorage().getWalletFile());
                if (contentPane.getUserData() instanceof PreferencesController && pendingSelectFile != null) {
                    // Wallet created/restored while in preferences — leave prefs and go to the new wallet
                    closePreferences();
                } else {
                    refreshWalletList();
                }
            });
        }
    }

    public void refreshWalletList() {
        if (contentPane.getUserData() instanceof PreferencesController) return;
        WalletListItem currentSelection = walletSelector.getSelectionModel().getSelectedItem();

        walletItems.clear();

        // PLACEHOLDER is always first
        walletItems.add(PLACEHOLDER);

        // Collect the files of all loaded wallets so we can skip them in the unloaded set
        Set<File> loadedFiles = new HashSet<>();
        for (WalletForm form : AshigaruGui.get().getWalletForms().values()) {
            if (form.getWallet().isMasterWallet()) {
                String name = form.getWallet().getFullDisplayName();
                int dash = name.lastIndexOf(" - ");
                if (dash > 0) name = name.substring(0, dash);
                walletItems.add(new WalletListItem(form.getWalletId(), name, form.getStorage().getWalletFile()));
                loadedFiles.add(form.getStorage().getWalletFile());
            }
        }

        // Locked (unloaded) wallets — show with a lock prefix so the user knows they need unlocking
        for (File f : unloadedWalletFiles) {
            if (!loadedFiles.contains(f)) {
                String displayName = "\uD83D\uDD12 " + deriveWalletName(f);
                walletItems.add(new WalletListItem(null, displayName, f));
            }
        }

        // After a successful unlock, auto-select the just-loaded wallet
        if (pendingSelectFile != null) {
            File toSelect = pendingSelectFile;
            pendingSelectFile = null;
            Optional<WalletListItem> autoSelect = walletItems.stream()
                    .filter(item -> item.isLoaded() && toSelect.equals(item.walletFile()))
                    .findFirst();
            if (autoSelect.isPresent()) {
                walletSelector.getSelectionModel().select(autoSelect.get());
                return;
            }
            // Wallet not loaded (unlock failed?) — fall through to normal selection restoration
        }

        // Restore prior selection by walletId, or fall back to PLACEHOLDER
        if (currentSelection != null && currentSelection.isLoaded()) {
            walletItems.stream()
                    .filter(item -> item.isLoaded() && item.walletId().equals(currentSelection.walletId()))
                    .findFirst()
                    .ifPresentOrElse(
                            item -> walletSelector.getSelectionModel().select(item),
                            () -> walletSelector.getSelectionModel().select(PLACEHOLDER));
        } else {
            walletSelector.getSelectionModel().select(PLACEHOLDER);
        }
    }

    private Optional<ButtonType> showError(String title, String message, ButtonType... buttons) {
        Alert alert = new Alert(Alert.AlertType.ERROR, message,
                buttons.length > 0 ? buttons : new ButtonType[]{ButtonType.OK});
        alert.setTitle(title);
        alert.setHeaderText(title);
        alert.initOwner(AshigaruGui.get().getMainStage());
        AppServices.addAshigaruStylesheets(alert.getDialogPane().getStylesheets());
        return alert.showAndWait();
    }

    private void showWizardError(String eyebrow, String title, String message) {
        Dialog<Void> dlg = new Dialog<>();
        dlg.setTitle(title);
        dlg.initOwner(AshigaruGui.get().getMainStage());
        WalletCreationFlow.styleWizardDialog(dlg, eyebrow, title, message);
        dlg.getDialogPane().getButtonTypes().add(ButtonType.OK);
        WalletCreationFlow.styleWizardButtons(dlg.getDialogPane());
        dlg.getDialogPane().setPrefWidth(460);
        AppServices.moveToActiveWindowScreen(dlg);
        dlg.setResultConverter(bt -> null);
        dlg.showAndWait();
    }

    private static String deriveWalletName(File file) {
        String name = file.getName();
        if (name.endsWith(".mv.db")) return name.substring(0, name.length() - 6);
        if (name.endsWith(".json"))  return name.substring(0, name.length() - 5);
        return name;
    }

    // -------------------------------------------------------------------------
    // Inner types
    // -------------------------------------------------------------------------

    record WalletListItem(String walletId, String displayName, File walletFile) {
        /** True when this item represents a fully-loaded wallet. */
        boolean isLoaded() { return walletId != null; }
        /** True for the "Select a wallet…" sentinel row. */
        boolean isPlaceholder() { return walletId == null && walletFile == null; }
        @Override
        public String toString() { return displayName; }
    }

    private static class WalletListCell extends ListCell<WalletListItem> {
        @Override
        protected void updateItem(WalletListItem item, boolean empty) {
            super.updateItem(item, empty);
            getStyleClass().remove("wallet-selector-placeholder");
            if (empty || item == null) {
                setText(null);
            } else {
                setText(item.displayName());
                if (item.isPlaceholder()) {
                    getStyleClass().add("wallet-selector-placeholder");
                }
            }
        }
    }
}
