package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.wallet.MixConfig;
import com.google.common.eventbus.Subscribe;
import com.samourai.whirlpool.client.mix.listener.MixFailReason;
import com.samourai.whirlpool.client.mix.listener.MixStep;
import com.samourai.whirlpool.client.wallet.beans.MixProgress;
import com.samourai.whirlpool.client.whirlpool.beans.Pool;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.swap.SwapProgress;
import com.sparrowwallet.sparrow.swap.SwapService;
import com.sparrowwallet.sparrow.wallet.*;
import com.sparrowwallet.sparrow.whirlpool.Whirlpool;
import com.sparrowwallet.sparrow.whirlpool.WhirlpoolException;
import com.sparrowwallet.sparrow.whirlpool.WhirlpoolServices;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ChangeListener;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.geometry.Insets;
import javafx.scene.layout.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URL;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.stream.Collectors;

public class AshigaruWalletController implements Initializable {
    private static final Logger log = LoggerFactory.getLogger(AshigaruWalletController.class);

    @FXML private Label accountNameLabel;
    @FXML private Button refreshBtn;
    @FXML private Button receiveBtn;
    @FXML private Button swapBtn;
    @FXML private HBox swapBanner;
    @FXML private Label swapBannerLabel;
    @FXML private Button receiveCta;
    @FXML private TabPane accountTabs;
    @FXML private Label balanceLabel;
    @FXML private Label mempoolLabel;
    @FXML private Label utxoCountLabel;
    @FXML private HBox badbankInfoBar;
    @FXML private Label badbankInfoLabel;
    @FXML private HBox coordinatorWarningBar;
    @FXML private HBox syncingBar;
    @FXML private ToggleButton utxoViewBtn;
    @FXML private ToggleButton txnViewBtn;
    @FXML private ListView<UtxoRow> utxoTable;
    @FXML private ListView<TxnRow> txnTable;
    @FXML private HBox mixButtonBox;
    @FXML private Label accountSubLabel;
    @FXML private Label selectionLabel;
    @FXML private Button tx0SelectedBtn;
    @FXML private ToggleButton whirlpoolViewBtn;
    @FXML private WhirlpoolView whirlpoolView;
    @FXML private Label heroEyebrow;
    /** What the ring's "private" counts, for its tooltips */
    static final String PRIVATE_MEANS = "Private: mixed coins in Postmix. Change left over from spending mixed coins is linked to that spend, "
            + "so it counts as unmixed, and Private can be less than Postmix's balance.";
    @FXML private Label privacyTotalLabel;
    @FXML private Label privacyPercentLabel;
    @FXML private StackPane donutPane;
    @FXML private GridPane privacyLegend;
    @FXML private Label badbankIcon;
    @FXML private Label coordinatorIcon;
    @FXML private Label emptyAccountLabel;
    @FXML private VBox firstRunBox;

    private final PrivacyDonut donut = new PrivacyDonut();
    private final Label[] legendValues = new Label[4];
    @FXML private Button startMixBtn;
    @FXML private Button mixToBtn;
    @FXML private Button selectAllUtxosBtn;
    @FXML private Button mixSelectedBtn;

    private WalletForm currentWalletForm;   // master wallet form
    private WalletForm activeAccountForm;   // currently shown account form
    private boolean activeAccountSyncing;
    //A Refresh empties the wallet's history before fetching it again. Until the fetch ends, the view keeps what it showed rather than
    //drawing the empty wallet: zero balances and the first-run cards for a few seconds read as coins gone.
    private boolean refreshPending;   // true while the active account's history is refreshing

    private final ObservableList<UtxoRow> utxoRows = FXCollections.observableArrayList();
    private final ObservableList<TxnRow> txnRows   = FXCollections.observableArrayList();

    // Whether the active account is a Whirlpool mix wallet (drives mix-status display in cells)
    private final SimpleBooleanProperty showMixInfo = new SimpleBooleanProperty(false);

    // Tracks when each UTXO first entered the CONNECTING mix step, to detect a coordinator
    // that has gone unreachable (the client loops re-emitting CONNECTING while it's down).
    private final Map<BlockTransactionHashIndex, Long> connectingSince = new HashMap<>();
    private static final long COORDINATOR_WARN_MS = com.sparrowwallet.sparrow.whirlpool.CoordinatorStatus.STUCK_MS;

    @Override
    public void initialize(URL location, ResourceBundle resources) {
        //Follows the running swap while this view is shown, and lets go of the service once it is replaced
        Runnable swapListener = this::updateSwapBanner;
        SwapService.get().addSwapListener(swapListener);
        swapBanner.sceneProperty().addListener((observable, oldScene, scene) -> {
            if(oldScene != null && scene == null) {
                SwapService.get().removeSwapListener(swapListener);
            }
        });
        updateSwapBanner();

        // UTXO list — responsive card view (one card per UTXO, never scrolls sideways)
        utxoTable.setItems(utxoRows);
        utxoTable.setCellFactory(lv -> new AshigaruUtxoCell(showMixInfo));

        // Transaction list — responsive card view
        txnTable.setItems(txnRows);
        txnTable.setCellFactory(lv -> new AshigaruTxnCell());

        // View toggle group
        ToggleGroup viewGroup = new ToggleGroup();
        utxoViewBtn.setToggleGroup(viewGroup);
        txnViewBtn.setToggleGroup(viewGroup);
        whirlpoolViewBtn.setToggleGroup(viewGroup);
        // Prevent deselecting both
        viewGroup.selectedToggleProperty().addListener((obs, old, neu) -> {
            if (neu == null) old.setSelected(true);
        });

        donutPane.getChildren().add(0, donut);
        String[] names = {"PRIVATE", "MIXING", "UNMIXED", "BADBANK"};
        javafx.scene.paint.Color[] colors = {PrivacyDonut.PRIVATE, PrivacyDonut.MIXING, PrivacyDonut.UNMIXED, PrivacyDonut.BADBANK};
        for(int i = 0; i < names.length; i++) {
            Region swatch = new Region();
            swatch.getStyleClass().add("legend-swatch");
            swatch.setBackground(new Background(new BackgroundFill(colors[i], new CornerRadii(2), Insets.EMPTY)));
            Label name = new Label(names[i]);
            name.getStyleClass().add("legend-name");
            legendValues[i] = new Label("0.00000000");
            legendValues[i].getStyleClass().add("legend-value");
            GridPane.setHgrow(name, Priority.ALWAYS);
            privacyLegend.addRow(i, swatch, name, legendValues[i]);
            if(i == 0) {
                Tooltip.install(name, new Tooltip(PRIVATE_MEANS));
            }
        }
        //"Private" matched no balance a tester could see: it is mixed coins only, so say so where it is shown
        Tooltip.install(donutPane, new Tooltip(PRIVATE_MEANS));
        Icons.set(receiveBtn, FontAwesome5.Glyph.ARROW_DOWN);
        Icons.set(swapBtn, FontAwesome5.Glyph.EXCHANGE_ALT);
        Icons.set(refreshBtn, FontAwesome5.Glyph.SYNC_ALT);
        refreshBtn.setTooltip(new Tooltip("Downloads this account's history again, and Deposit's, searching " + String.format(java.util.Locale.ROOT, "%,d", REFRESH_GAP_LIMIT)
                + " unused addresses past the last one used. Over Tor this can take a few minutes."));
        badbankIcon.setGraphic(Icons.of(FontAwesome5.Glyph.EXCLAMATION_TRIANGLE, 13));
        coordinatorIcon.setGraphic(Icons.of(FontAwesome5.Glyph.EXCLAMATION_TRIANGLE, 13));

        EventManager.get().register(this);
    }

    /** Fills the hero's privacy panel. The main controller calls this whenever account totals change. */
    public void showPrivacy(WalletPrivacy privacy) {
        UnitFormat fmt = UnitFormat.DOT;
        donut.show(privacy);
        privacyPercentLabel.setText(Math.round(privacy.privateShare() * 100) + "%");
        privacyTotalLabel.setText(fmt.formatBtcValue(privacy.total()) + " BTC");
        legendValues[0].setText(fmt.formatBtcValue(privacy.privateSats()));
        legendValues[1].setText(fmt.formatBtcValue(privacy.premix().sats()));
        legendValues[2].setText(fmt.formatBtcValue(privacy.unmixedSats()));
        legendValues[3].setText(fmt.formatBtcValue(privacy.badbank().sats()));
    }

    @FXML
    private void onTakeTour() {
        AshigaruGui.get().getMainController().startGuidedTour();
    }

    private ChangeListener<Tab> tabSelectionListener;

    // Tracks whichever Whirlpool engine's start/stop/mixing state the mix button currently
    // reflects, so its listener can be moved when the active wallet/account changes instead of
    // leaving the button's text wired to a stale or no-longer-active engine.
    private Whirlpool boundWhirlpool;
    private final ChangeListener<Boolean> whirlpoolStateListener = (obs, old, neu) -> {
        if (activeAccountForm != null) {
            configureMixButtons(activeAccountForm.getWallet());
        }
    };

    // -------------------------------------------------------------------------
    // Public API: called by AshigaruMainController after FXML load
    // -------------------------------------------------------------------------

    public void setWalletForm(WalletForm form) {
        setWalletForm(form, form);
    }

    public void setWalletForm(WalletForm activeForm, WalletForm masterForm) {
        this.currentWalletForm = masterForm;
        this.activeAccountForm = activeForm;
        // Wallet name label removed from UI - account is now shown in sidebar

        refreshAccountView();
    }

    // -------------------------------------------------------------------------
    // Tab building
    // -------------------------------------------------------------------------

    private void buildAccountTabs(WalletForm masterForm) {
        if (accountTabs == null) return; // account switching is handled by the main sidebar
        // Remember which tab was active
        Tab previouslySelected = accountTabs.getSelectionModel().getSelectedItem();
        String previousTabText = previouslySelected != null ? previouslySelected.getText() : null;

        // Remove old tab selection listener before clearing
        if (tabSelectionListener != null) {
            accountTabs.getSelectionModel().selectedItemProperty().removeListener(tabSelectionListener);
        }
        accountTabs.getTabs().clear();

        // Master wallet = Deposit account
        Tab depositTab = buildAccountTab("Deposit", masterForm);
        accountTabs.getTabs().add(depositTab);

        // Child wallets (Premix, Postmix, Badbank only — skip payment codes and other accounts)
        for (WalletForm nestedForm : masterForm.getNestedWalletForms()) {
            Wallet wallet = nestedForm.getWallet();
            StandardAccount accountType = wallet.getStandardAccountType();
            if (accountType == null) continue;
            String tabName = switch (accountType) {
                case WHIRLPOOL_PREMIX  -> "Premix";
                case WHIRLPOOL_POSTMIX -> "Postmix";
                case WHIRLPOOL_BADBANK -> "Badbank";
                default -> null;  // skip all other child accounts (payment codes, etc.)
            };
            if (tabName == null) continue;
            accountTabs.getTabs().add(buildAccountTab(tabName, nestedForm));
        }

        // Restore previously selected tab, or default to first
        Tab toSelect = accountTabs.getTabs().stream()
                .filter(t -> t.getText().equals(previousTabText))
                .findFirst()
                .orElse(accountTabs.getTabs().isEmpty() ? null : accountTabs.getTabs().get(0));
        if (toSelect != null) {
            accountTabs.getSelectionModel().select(toSelect);
            if (toSelect.getUserData() instanceof WalletForm form) {
                activateAccountForm(form);
            }
        }

        tabSelectionListener = (obs, old, tab) -> {
            if (tab != null && tab.getUserData() instanceof WalletForm form) {
                activateAccountForm(form);
            }
        };
        accountTabs.getSelectionModel().selectedItemProperty().addListener(tabSelectionListener);
    }

    private Tab buildAccountTab(String name, WalletForm form) {
        Tab tab = new Tab(name);
        tab.setClosable(false);
        tab.setUserData(form);
        return tab;
    }

    private void activateAccountForm(WalletForm form) {
        activeAccountForm = form;
        // Reset coordinator-reachability tracking when switching accounts; the next mix
        // event for the newly active account repopulates it if mixing is still stuck.
        clearCoordinatorWarning();
        // A freshly selected account has no in-flight sync of its own; hide the banner until
        // a WalletHistoryStartedEvent for this account arrives.
        activeAccountSyncing = false;
        setSyncingBarVisible(false);
        refreshAccountView();
    }

    // -------------------------------------------------------------------------
    // Account view refresh
    // -------------------------------------------------------------------------

    private void refreshAccountView() {
        if (activeAccountForm == null) return;
        Wallet wallet = activeAccountForm.getWallet();
        WalletUtxosEntry utxosEntry = activeAccountForm.getWalletUtxosEntry();

        // Balances
        UnitFormat fmt = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();
        balanceLabel.setText(fmt.formatBtcValue(utxosEntry.getBalance()) + " BTC");
        long pending = utxosEntry.getMempoolBalance();
        mempoolLabel.setText(pending == 0 ? "0 pending" : fmt.formatBtcValue(pending) + " BTC pending");
        int utxoCount = utxosEntry.getChildren() != null ? utxosEntry.getChildren().size() : 0;
        utxoCountLabel.setText(utxoCount + (utxoCount == 1 ? " UTXO" : " UTXOs"));

        // UTXO table
        refreshUtxoTable(utxosEntry, wallet.isWhirlpoolMixWallet());

        // Transaction table (only refresh if visible)
        if (txnTable.isVisible()) {
            refreshTransactionTable();
        }

        // Account name label
        StandardAccount acctType = wallet.getStandardAccountType();
        String acctName = (acctType == null || wallet.isMasterWallet()) ? "Deposit"
                : switch (acctType) {
                    case WHIRLPOOL_PREMIX  -> "Premix";
                    case WHIRLPOOL_POSTMIX -> "Postmix";
                    case WHIRLPOOL_BADBANK -> "Badbank";
                    default -> wallet.getFullDisplayName();
                };
        accountNameLabel.setText(acctName);
        heroEyebrow.setText(acctName.toUpperCase(Locale.ROOT) + " \u00b7 CONFIRMED");
        accountSubLabel.setText(switch(acctName) {
            case "Premix" -> "Coins waiting for their first mix.";
            case "Postmix" -> "Mixed coins. They keep remixing for free while they stay here.";
            case "Badbank" -> "Change from Tx0, kept apart from your mixed coins.";
            default -> "Where coins arrive before they are mixed.";
        });

        // Receive button and empty-state CTA — only for Deposit (master wallet).
        // Premix/Postmix/Badbank wallets have no extendedPublicKey and will NPE if receive is attempted.
        boolean isDeposit = wallet.isMasterWallet() || wallet.getStandardAccountType() == null
                || wallet.getStandardAccountType() == StandardAccount.ACCOUNT_0;
        receiveBtn.setVisible(isDeposit);
        receiveBtn.setManaged(isDeposit);
        firstRunBox.setVisible(isDeposit);
        firstRunBox.setManaged(isDeposit);
        emptyAccountLabel.setVisible(!isDeposit);
        emptyAccountLabel.setManaged(!isDeposit);
        emptyAccountLabel.setText("No coins in " + acctName + " yet");
        selectAllUtxosBtn.setVisible(isDeposit && utxoTable.isVisible());
        selectAllUtxosBtn.setManaged(isDeposit && utxoTable.isVisible());

        // Badbank info bar
        boolean isBadbank = wallet.getStandardAccountType() == StandardAccount.WHIRLPOOL_BADBANK;
        badbankInfoBar.setVisible(isBadbank);
        badbankInfoBar.setManaged(isBadbank);
        boolean isPostmix = wallet.getStandardAccountType() == StandardAccount.WHIRLPOOL_POSTMIX;
        boolean canSwap = isBadbank && SwapService.get().isEnabled();
        //Postmix change can be swapped too, one whole coin at a time; mixed coins never
        boolean showSwap = (isBadbank || isPostmix) && SwapService.get().isEnabled();
        swapBtn.setVisible(showSwap);
        swapBtn.setManaged(showSwap);
        //With swaps on, the bar points at the way out of Badbank that is on this screen
        badbankInfoLabel.setText("This is change from your Tx0. It is not private: it is tied to the coins you deposited, so it is kept apart from Postmix. "
                + "Never spend it together with other coins, least of all mixed ones: that ties them back to you. "
                + (canSwap ? "Tick one coin and choose Swap to XMR, or mix it in a smaller pool, before you spend it."
                           : "Mix it in a smaller pool, or swap it to XMR, before you spend it."));
        updateSwapButton();

        // Buttons
        bindWhirlpoolState(wallet);
        configureMixButtons(wallet);
        AshigaruGui.get().getMainController().refreshPipeline();

        //...and it belongs to the two accounts whose coins it draws, Premix and Postmix
        boolean hasWhirlpool = wallet.isWhirlpoolMixWallet();
        whirlpoolViewBtn.setVisible(hasWhirlpool);
        whirlpoolViewBtn.setManaged(hasWhirlpool);
        if (!hasWhirlpool && whirlpoolViewBtn.isSelected()) {
            utxoViewBtn.setSelected(true);
            onViewToggle();
        } else if (whirlpoolView.isVisible()) {
            refreshWhirlpoolView();
        }
    }

    // Rebinds the mix button's start/stop/mixing listener to the given wallet's Whirlpool
    // engine, so button text recovers on its own after a start/stop transition (including one
    // that produces no eligible-to-mix UTXOs, or a failed start) instead of staying stuck on
    // "Starting…"/"Stopping…" until some unrelated event happens to call configureMixButtons.
    private void bindWhirlpoolState(Wallet wallet) {
        rebindWhirlpoolState(AppServices.getWhirlpoolServices().getWhirlpool(wallet));
    }

    private void rebindWhirlpoolState(Whirlpool wp) {
        if (wp == boundWhirlpool) {
            return;
        }
        if (boundWhirlpool != null) {
            boundWhirlpool.startingProperty().removeListener(whirlpoolStateListener);
            boundWhirlpool.stoppingProperty().removeListener(whirlpoolStateListener);
            boundWhirlpool.mixingProperty().removeListener(whirlpoolStateListener);
        }
        boundWhirlpool = wp;
        if (boundWhirlpool != null) {
            boundWhirlpool.startingProperty().addListener(whirlpoolStateListener);
            boundWhirlpool.stoppingProperty().addListener(whirlpoolStateListener);
            boundWhirlpool.mixingProperty().addListener(whirlpoolStateListener);
        }
    }

    /**
     * Detaches from whichever Whirlpool engine's state this controller is currently listening
     * to. The engine itself is deliberately left running (locking/switching away from a wallet
     * doesn't stop background remixing) — this only prevents the listener from keeping this
     * discarded controller instance reachable. Call when the controller is being torn down
     * (e.g. AshigaruMainController.showWelcome() on Lock/Delete).
     */
    public void unbindWhirlpoolState() {
        rebindWhirlpoolState(null);
    }

    private void refreshUtxoTable(WalletUtxosEntry utxosEntry, boolean isMixWallet) {
        showMixInfo.set(isMixWallet);

        utxoRows.clear();
        if (utxosEntry.getChildren() == null) return;

        List<Entry> sorted = new ArrayList<>(utxosEntry.getChildren());
        sorted.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));

        DateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        UnitFormat fmt = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();

        for (Entry entry : sorted) {
            if (!(entry instanceof UtxoEntry utxoEntry)) continue;
            BlockTransactionHashIndex hashIndex = utxoEntry.getHashIndex();

            String date    = hashIndex.getDate() != null ? df.format(hashIndex.getDate()) : "Unconfirmed";
            String output  = hashIndex.getHash().toString() + ":" + hashIndex.getIndex();
            String address;
            try {
                Address addr = utxoEntry.getAddress();
                address = addr != null ? addr.toString() : "";
            } catch(Exception e) {
                address = "";
            }
            String label   = utxoEntry.getLabel() != null ? utxoEntry.getLabel() : "";
            String value   = fmt.formatBtcValue(hashIndex.getValue()) + " BTC";

            UtxoRow row = new UtxoRow(date, output, address, label, value, utxoEntry);
            row.selected.addListener((obs, o, n) -> updateActionButtons());
            utxoRows.add(row);
        }
    }

    private void refreshTransactionTable() {
        if (activeAccountForm == null) return;
        txnRows.clear();

        WalletTransactionsEntry txnEntry = activeAccountForm.getWalletTransactionsEntry();
        if (txnEntry == null) return;
        txnEntry.updateTransactions();
        if (txnEntry.getChildren() == null) return;

        DateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        UnitFormat fmt = Config.get().getUnitFormat() == null ? UnitFormat.DOT : Config.get().getUnitFormat();

        // Map each BIP47 child wallet's label-base -> sender payment code, so we can
        // resolve the full payment code behind a "From <abbrev/PayNym>" transaction label.
        Map<String, PaymentCode> senderCodes = buildSenderPaymentCodes(activeAccountForm.getWallet());

        List<Entry> entries = new ArrayList<>(txnEntry.getChildren());
        // Most recent first
        Collections.reverse(entries);

        for (Entry entry : entries) {
            if (!(entry instanceof TransactionEntry txEntry)) continue;
            BlockTransaction blockTx = txEntry.getBlockTransaction();

            String date = blockTx.getDate() != null ? df.format(blockTx.getDate()) : "Unconfirmed";
            String txid = blockTx.getHashAsString();
            String label = blockTx.getLabel() != null ? blockTx.getLabel() : "";
            long net = txEntry.getValue();
            String amount = (net >= 0 ? "+" : "") + fmt.formatBtcValue(net) + " BTC";

            PaymentCode paymentCode = null;
            if (label.startsWith("From ")) {
                paymentCode = senderCodes.get(label.substring("From ".length()).trim());
            }

            txnRows.add(new TxnRow(date, txid, label, amount, txEntry, paymentCode));
        }
    }

    /**
     * Builds a lookup from each BIP47 child wallet's label-base to its sender payment code.
     * The label-base mirrors how the "From ..." transaction label is generated in
     * {@code WalletNode}: the child wallet label minus its trailing " &lt;ScriptType&gt;" suffix.
     */
    private Map<String, PaymentCode> buildSenderPaymentCodes(Wallet wallet) {
        Map<String, PaymentCode> codes = new HashMap<>();
        Wallet master = wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
        if (master == null) return codes;
        for (Wallet child : master.getChildWallets()) {
            if (!child.isBip47() || child.getLabel() == null || child.getKeystores().isEmpty()) continue;
            PaymentCode externalCode = child.getKeystores().get(0).getExternalPaymentCode();
            if (externalCode == null) continue;
            String suffix = " " + child.getScriptType().getName();
            String base = child.getLabel().endsWith(suffix)
                    ? child.getLabel().substring(0, child.getLabel().length() - suffix.length())
                    : child.getLabel();
            codes.put(base, externalCode);
        }
        return codes;
    }

    private void configureMixButtons(Wallet wallet) {
        // Hide all by default
        startMixBtn.setVisible(false);
        mixToBtn.setVisible(false);
        mixSelectedBtn.setVisible(false);
        mixSelectedBtn.setManaged(false);
        tx0SelectedBtn.setVisible(false);
        tx0SelectedBtn.setManaged(false);
        mixButtonBox.setVisible(false);

        if (wallet.isWhirlpoolMixWallet()) {
            // Premix / Postmix — show Start/Stop Mixing
            mixButtonBox.setVisible(true);
            startMixBtn.setVisible(true);

            boolean isMixing = isMixing(wallet);
            startMixBtn.setText(isMixing ? "Stop Mixing" : "Start Mixing");
            updateStartMixButton(wallet, isMixing);

            // Postmix also shows Mix To and Mix Selected
            if (wallet.getStandardAccountType() == StandardAccount.WHIRLPOOL_POSTMIX) {
                mixToBtn.setVisible(true);
                mixSelectedBtn.setVisible(true);
                mixSelectedBtn.setManaged(true);
                mixSelectedBtn.setText("Remix selected");
                mixSelectedBtn.setDisable(true);
                //Postmix offers both things a selection can mean: send mixed coins round again, or
                //start a new mix from whatever is ticked (spend change, or a move to another pool)
                tx0SelectedBtn.setVisible(true);
                tx0SelectedBtn.setManaged(true);
                updateMixToButton();
            }
        } else if (WhirlpoolServices.canWalletMix(wallet)) {
            // Deposit / Badbank — show Mix Selected to initiate Tx0
            mixSelectedBtn.setVisible(true);
            mixSelectedBtn.setManaged(true);
            mixSelectedBtn.setText("Preview Tx0");
            mixSelectedBtn.setDisable(true);
        }
        updateActionButtons();
    }

    /**
     * Start/Stop Mixing needs coins in this account to mix: any coin in Premix, a mixed coin in Postmix. No selection is needed, as the
     * engine mixes the whole account. With nothing to mix the button is off either way, and its tooltip says whether Whirlpool is on.
     */
    private void updateStartMixButton(Wallet wallet, boolean isMixing) {
        boolean postmix = wallet.getStandardAccountType() == StandardAccount.WHIRLPOOL_POSTMIX;
        boolean hasCoins = postmix
                ? utxoRows.stream().anyMatch(r -> WalletPrivacy.isMixedCoin(wallet, r.utxoEntry.getNode()))
                : !utxoRows.isEmpty();
        startMixBtn.setDisable(startMixDisabled(AppServices.onlineProperty().get(), activeAccountSyncing, isMixing, hasCoins));
        String why = startMixDisabledReason(AppServices.onlineProperty().get(), activeAccountSyncing, isMixing, hasCoins, postmix);
        startMixBtn.setTooltip(why == null ? null : new javafx.scene.control.Tooltip(why));
    }

    static boolean startMixDisabled(boolean online, boolean syncing, boolean mixing, boolean hasCoins) {
        return startMixDisabledReason(online, syncing, mixing, hasCoins, false) != null;
    }

    static String startMixDisabledReason(boolean online, boolean syncing, boolean mixing, boolean hasCoins, boolean postmix) {
        if(!online) {
            return "Connect to start mixing.";
        }
        if(syncing) {
            return "Wait for the wallet to finish syncing.";
        }
        if(!hasCoins) {
            //Whirlpool may already be running (it starts on its own once connected): with nothing here to mix, there is nothing to
            //start or stop from this account, so say what it is doing instead
            if(mixing) {
                return postmix ? "Whirlpool is on and will remix mixed coins as they arrive in Postmix." : "Whirlpool is on and will mix coins as they arrive in Premix.";
            }
            return postmix ? "No mixed coins in Postmix yet." : "No coins in Premix to mix yet.";
        }
        return null;
    }

    private boolean isMixing(Wallet wallet) {
        Whirlpool wp = AppServices.getWhirlpoolServices().getWhirlpool(wallet);
        return wp != null && wp.isMixing();
    }

    private void updateMixToButton() {
        if (activeAccountForm == null) return;
        MixConfig mixConfig = activeAccountForm.getWallet().getMasterMixConfig();
        if (mixConfig != null && mixConfig.getMixToWalletName() != null) {
            try {
                String mixToId = AppServices.getWhirlpoolServices()
                        .getWhirlpoolMixToWalletId(mixConfig);
                String name = AppServices.get().getWallet(mixToId).getFullDisplayName();
                mixToBtn.setText("Mixing to " + name);
            } catch (NoSuchElementException e) {
                mixToBtn.setText("⚠ Mix-to wallet not open");
            }
        } else {
            mixToBtn.setText("Mix To…");
        }
    }

    //Style class that turns Preview Tx0's text green while a Deposit coin is ticked
    static final String READY_STYLE = "ready";

    private void updateMixSelectedButton() {
        List<UtxoRow> selected = utxoRows.stream().filter(r -> r.selected.get()).toList();
        boolean none = selected.isEmpty();
        boolean postmix = activeAccountForm != null
                && activeAccountForm.getWallet().getStandardAccountType() == StandardAccount.WHIRLPOOL_POSTMIX;
        if (!postmix) {
            mixSelectedBtn.setDisable(none);
            mixSelectedBtn.setTooltip(null);
            return;
        }
        //Only mixed coins can go round again. Change left from a spend needs a new Tx0 instead.
        boolean allMixed = selected.stream().allMatch(r -> r.utxoEntry != null
                && WalletPrivacy.isMixedCoin(activeAccountForm.getWallet(), r.utxoEntry.getNode()));
        mixSelectedBtn.setDisable(none || !allMixed);
        mixSelectedBtn.setTooltip(new Tooltip(none ? "Tick mixed coins to queue them for another mix."
                : allMixed ? "Queue the ticked coins for another mix. Remixing is free."
                : "The selection includes change, which cannot be remixed. Use New Tx0 for it."));
        tx0SelectedBtn.setDisable(none);
        tx0SelectedBtn.setTooltip(new Tooltip("Start a new mix from the ticked coins: a Tx0 splits them into fresh premix outputs."));
    }

    /** The Deposit account: the wallet itself, before any Whirlpool account */
    private boolean isDepositAccount() {
        if (activeAccountForm == null) return false;
        Wallet wallet = activeAccountForm.getWallet();
        return wallet.isMasterWallet() || wallet.getStandardAccountType() == null
                || wallet.getStandardAccountType() == StandardAccount.ACCOUNT_0;
    }

    private void updateSelectAllButton() {
        if (activeAccountForm == null || selectAllUtxosBtn == null) return;

        boolean isDeposit = isDepositAccount();
        boolean show = isDeposit && utxoTable.isVisible();
        selectAllUtxosBtn.setVisible(show);
        selectAllUtxosBtn.setManaged(show);
        boolean anySelected = utxoRows.stream().anyMatch(r -> r.selected.get());
        selectAllUtxosBtn.setDisable(utxoRows.isEmpty());
        selectAllUtxosBtn.setText(anySelected ? "Clear selection" : "Select all");
    }

    private void updateActionButtons() {
        boolean utxosVisible = utxoTable.isVisible();

        if (!utxosVisible) {
            mixSelectedBtn.setVisible(false);
        } else if (mixSelectedBtn.isManaged()) {
            mixSelectedBtn.setVisible(true);
            updateMixSelectedButton();
        }
        updateSelectAllButton();

        //Preview Tx0 reads green once a Deposit coin is ticked, so the eye is led to the next step. Not on Postmix,
        //where the same button is "Remix selected".
        boolean ready = utxosVisible && mixSelectedBtn.isManaged() && isDepositAccount()
                && utxoRows.stream().anyMatch(r -> r.selected.get());
        mixSelectedBtn.getStyleClass().remove(READY_STYLE);
        if (ready) {
            mixSelectedBtn.getStyleClass().add(READY_STYLE);
        }

        //Selection summary: how many coins and how much, beside Preview Tx0
        long count = utxoRows.stream().filter(r -> r.selected.get()).count();
        boolean show = utxosVisible && count > 0 && mixSelectedBtn.isManaged();
        //One filled red button at a time: with coins ticked the next step is the mix, not Receive
        receiveBtn.getStyleClass().removeAll("primary-btn", "action-btn");
        receiveBtn.getStyleClass().add(show ? "action-btn" : "primary-btn");
        selectionLabel.setVisible(show);
        selectionLabel.setManaged(show);
        if (show) {
            long sats = utxoRows.stream().filter(r -> r.selected.get() && r.utxoEntry != null)
                    .mapToLong(r -> r.utxoEntry.getValue()).sum();
            selectionLabel.setText(count + " selected  \u00b7  " + UnitFormat.DOT.formatBtcValue(sats) + " BTC");
        }
        updateSwapButton();
    }

    //Swap to XMR takes exactly one coin: the whole coin is swapped, with no change. From Postmix only change qualifies.
    private void updateSwapButton() {
        List<UtxoRow> selected = utxoRows.stream().filter(r -> r.selected.get()).toList();
        String refusal = selected.size() == 1 ? swapRefusal(selected.get(0)) : null;
        swapBtn.setDisable(selected.size() != 1 || refusal != null);
        String tooltip;
        if(selected.size() != 1) {
            tooltip = isPostmixView() ? "Tick one Postmix change coin to swap it for XMR. The whole coin is swapped, with no change."
                    : "Tick one coin to swap it for XMR. The whole coin is swapped, with no change.";
        } else if(refusal != null) {
            tooltip = refusal;
        } else {
            tooltip = isPostmixView() ? com.sparrowwallet.sparrow.swap.SwapCopy.POSTMIX_CHANGE_COIN : "Swap this whole coin for XMR";
        }
        swapBtn.setTooltip(new Tooltip(tooltip));
    }

    private boolean isPostmixView() {
        return activeAccountForm != null && activeAccountForm.getWallet().getStandardAccountType() == StandardAccount.WHIRLPOOL_POSTMIX;
    }

    /** Why this coin can't be swapped, or null when it can: in Postmix, only change from the user's own spend */
    private String swapRefusal(UtxoRow row) {
        if(!isPostmixView() || row.utxoEntry == null) {
            return null;
        }
        com.sparrowwallet.sparrow.swap.PostmixChangeRule.Refusal refusal = com.sparrowwallet.sparrow.swap.PostmixChangeRule.check(
                activeAccountForm.getWallet(), row.utxoEntry.getHashIndex(), row.utxoEntry.getNode());
        return refusal == null ? null : refusal.getMessage();
    }

    // -------------------------------------------------------------------------
    // Button actions
    // -------------------------------------------------------------------------

    @FXML
    private void onReceiveCta() {
        onReceive();
    }

    private void updateSwapBanner() {
        SwapService service = SwapService.get();
        SwapProgress.Status status = service.getProgress(service.getCurrentSwapId());
        boolean show = service.isSwapActive() && status != null && !status.finished();
        swapBanner.setVisible(show);
        swapBanner.setManaged(show);
        if(show) {
            //A named stage, not "step 3 of 10": a count reads as nearly finished however long the waits ahead are
            String milestone = com.sparrowwallet.sparrow.swap.SwapDashboard.milestone(status.step());
            com.sparrowwallet.sparrow.swap.SwapDetails details = service.getDetails(service.getCurrentSwapId());
            String title = com.sparrowwallet.sparrow.swap.SwapCopy.forSource(status.step().getTitle(),
                    details == null ? com.sparrowwallet.sparrow.swap.SwapSource.BADBANK : details.source());
            swapBannerLabel.setText("Swap to XMR in progress: " + (milestone != null ? milestone + ", " : "") + title.toLowerCase(java.util.Locale.ROOT) + ".");
        }
    }

    @FXML
    private void onViewSwap() {
        AshigaruGui.get().getMainController().openSwapTool();
    }

    @FXML
    private void onSwap() {
        List<UtxoRow> selected = utxoRows.stream().filter(r -> r.selected.get()).toList();
        if(currentWalletForm == null || activeAccountForm == null || selected.size() != 1) {
            return;
        }
        try {
            SwapService.get().chooseCoin(currentWalletForm.getWallet().getMasterName(), activeAccountForm.getWallet(),
                    selected.get(0).utxoEntry.getHashIndex());
        } catch(IllegalArgumentException e) {
            AppServices.showAlertDialog("This coin can't be swapped", e.getMessage(), Alert.AlertType.INFORMATION);
            return;
        }
        AshigaruGui.get().getMainController().openSwapTool();
    }

    @FXML
    private void onReceive() {
        if (activeAccountForm == null) return;
        try {
            AshigaruReceiveController.show(activeAccountForm);
        } catch (Exception e) {
            log.error("Error opening Receive dialog", e);
        }
    }

    @FXML
    private void onViewToggle() {
        boolean showUtxos = utxoViewBtn.isSelected();
        boolean showRings = whirlpoolViewBtn.isSelected();
        boolean showTxns = !showUtxos && !showRings;
        utxoTable.setVisible(showUtxos);
        utxoTable.setManaged(showUtxos);
        txnTable.setVisible(showTxns);
        txnTable.setManaged(showTxns);
        whirlpoolView.setVisible(showRings);
        whirlpoolView.setManaged(showRings);
        if (showTxns) {
            refreshTransactionTable();
        }
        if (showRings) {
            refreshWhirlpoolView();
        }
        updateActionButtons();
    }

    /** Gathers every Premix and Postmix coin of the open wallet with its mix count for the rings. */
    private void refreshWhirlpoolView() {
        if (currentWalletForm == null) return;
        List<WhirlpoolView.Coin> coins = new ArrayList<>();
        for (WalletForm nested : currentWalletForm.getNestedWalletForms()) {
            StandardAccount type = nested.getWallet().getStandardAccountType();
            if (type != StandardAccount.WHIRLPOOL_PREMIX && type != StandardAccount.WHIRLPOOL_POSTMIX) continue;
            WalletUtxosEntry entry = nested.getWalletUtxosEntry();
            if (entry.getChildren() == null) continue;
            for (Entry child : entry.getChildren()) {
                if (!(child instanceof UtxoEntry utxo)) continue;
                //Only coins that can be registered for a mix orbit: Premix outputs and mixed Postmix
                //coins. Change left in Postmix after a spend is not one of them.
                if (type == StandardAccount.WHIRLPOOL_POSTMIX && !WalletPrivacy.isMixedCoin(nested.getWallet(), utxo.getNode())) continue;
                UtxoEntry.MixStatus status = utxo.getMixStatus();
                int mixes = status == null || type == StandardAccount.WHIRLPOOL_PREMIX ? 0 : status.getMixesDone();
                boolean active = status != null && status.getMixProgress() != null;
                coins.add(new WhirlpoolView.Coin(mixes, active));
            }
        }
        int minMixes = Whirlpool.DEFAULT_MIXTO_MIN_MIXES;
        MixConfig mixConfig = currentWalletForm.getWallet().getMixConfig();
        if (mixConfig != null && mixConfig.getMinMixes() != null) {
            minMixes = mixConfig.getMinMixes();
        }
        whirlpoolView.show(coins, minMixes);
    }

    @FXML
    private void onSelectAllUtxos() {
        boolean selectAll = utxoRows.stream().noneMatch(r -> r.selected.get());
        utxoRows.forEach(r -> r.selected.set(selectAll));
        utxoTable.refresh();
        updateActionButtons();
    }

    @FXML
    private void onStartMix() {
        if (activeAccountForm == null) return;
        Wallet wallet = activeAccountForm.getWallet();
        if (isMixing(wallet)) {
            stopMixing(wallet);
        } else {
            startMixing(wallet);
        }
    }

    private void startMixing(Wallet wallet) {
        startMixBtn.setDisable(true);
        startMixBtn.setText("Starting…");
        Platform.runLater(() -> {
            wallet.getMasterMixConfig().setMixOnStartup(Boolean.TRUE);
            EventManager.get().post(new WalletMasterMixConfigChangedEvent(wallet));

            Whirlpool wp = AppServices.getWhirlpoolServices().getWhirlpool(wallet);
            if (wp != null && !wp.isStarted() && AppServices.isConnected()) {
                AppServices.getWhirlpoolServices().startWhirlpool(wallet, wp, true);
            } else if (activeAccountForm != null) {
                //Nothing was started, so no engine state will change to put the button right: do it here, not leave it on "Starting…"
                configureMixButtons(activeAccountForm.getWallet());
            }
        });
    }

    private void stopMixing(Wallet wallet) {
        startMixBtn.setText("Stopping…");
        Platform.runLater(() -> {
            wallet.getMasterMixConfig().setMixOnStartup(Boolean.FALSE);
            EventManager.get().post(new WalletMasterMixConfigChangedEvent(wallet));

            Whirlpool wp = AppServices.getWhirlpoolServices().getWhirlpool(wallet);
            if (wp != null) {
                if (wp.isStarted()) {
                    AppServices.getWhirlpoolServices().stopWhirlpool(wp, true);
                } else {
                    wp.shutdown();
                }
            }
        });
    }

    @FXML
    private void onMixTo() {
        if (activeAccountForm == null) return;
        try {
            AshigaruMixToController.show(activeAccountForm);
        } catch (Exception e) {
            log.error("Error opening Mix To dialog", e);
        }
    }

    @FXML
    private void onMixSelected() {
        mixSelected(false);
    }

    /** Postmix only: a new Tx0 from the ticked coins, where Remix selected sends them round again. */
    @FXML
    private void onTx0Selected() {
        mixSelected(true);
    }

    private void mixSelected(boolean forceTx0) {
        if (activeAccountForm == null) return;
        List<UtxoEntry> selectedEntries = utxoRows.stream()
                .filter(r -> r.selected.get())
                .map(r -> r.utxoEntry)
                .collect(Collectors.toList());
        if (selectedEntries.isEmpty()) return;

        // Don't let a click silently no-op while the wallet/Whirlpool isn't ready yet.
        if (!AppServices.isConnected()) {
            AppServices.showAlertDialog("Not connected yet",
                    "Ashigaru isn't connected to a server yet. Mixing will be available once the "
                            + "connection is established. Try again in a moment.",
                    Alert.AlertType.INFORMATION);
            return;
        }
        if (activeAccountSyncing) {
            AppServices.showAlertDialog("Still syncing",
                    "Your wallet is still syncing to the latest block. Wait until syncing "
                            + "finishes, then try mixing again.",
                    Alert.AlertType.INFORMATION);
            return;
        }

        Wallet activeWallet = activeAccountForm.getWallet();
        //A swap refund came back from a failed swap: Whirlpool never takes it, neither by Tx0 nor by remix
        if (selectedEntries.stream().anyMatch(entry -> com.sparrowwallet.sparrow.swap.SwapRefunds.isRefundNode(entry.getNode()))) {
            AppServices.showAlertDialog("A swap refund can't be mixed",
                    "One of the ticked coins came back from a swap that did not complete. Swap refunds are never mixed. Untick it and try again.",
                    Alert.AlertType.INFORMATION);
            return;
        }
        if (!forceTx0 && activeWallet.getStandardAccountType() == StandardAccount.WHIRLPOOL_POSTMIX) {
            Whirlpool wp = AppServices.getWhirlpoolServices().getWhirlpool(activeAccountForm.getMasterWalletId());
            if (wp == null) {
                AppServices.showErrorDialog("Mixing unavailable", "The mixing service is not available for this wallet.");
                return;
            }
            if (!wp.isStarted()) {
                AppServices.showAlertDialog("Mixing is starting up",
                        "The mixing service is still starting up for this wallet. Try again "
                                + "in a moment.",
                        Alert.AlertType.INFORMATION);
                return;
            }
            int queued = 0;
            for (UtxoEntry entry : selectedEntries) {
                try {
                    wp.mix(entry.getHashIndex());
                    queued++;
                } catch (WhirlpoolException e) {
                    log.error("Could not queue remix for " + entry.getHashIndex(), e);
                }
            }
            log.info("Queued " + queued + " of " + selectedEntries.size() + " Postmix UTXO(s) for remix");
            if (queued == 0) {
                AppServices.showErrorDialog("Remix not queued",
                        "None of the selected UTXOs could be queued for remixing. See Tools → Logs "
                                + "for the details.");
            } else {
                AppServices.showSuccessDialog("Remix queued",
                        "Queued " + queued + " UTXO" + (queued == 1 ? "" : "s") + " for remix. They'll "
                                + "mix as coordinator rounds become available.");
            }
            return;
        }

        try {
            // The Tx0 dialog now signs + broadcasts (with its in-dialog animation) and
            // ensures the Premix account first; on success it returns the Tx0 txid.
            Sha256Hash txid = AshigaruTx0Controller.show(
                    activeAccountForm.getMasterWalletId(), activeAccountForm, selectedEntries);
            if (txid != null) {
                //The Tx0's coins are in Premix: go there, as the sidebar does
                AshigaruGui.get().getMainController().openPremix();
            }
        } catch (Exception e) {
            log.error("Error in Mix Selected", e);
            AppServices.showErrorDialog("Error", e.getMessage());
        }
    }

    @FXML
    private void onDelete() {
        if (currentWalletForm == null) return;
        AshigaruGui.get().getMainController().deleteWallet(currentWalletForm.getWalletId());
    }

    @FXML
    private void onRefresh() {
        //Offline, history would be wiped and never fetched again
        if (!AppServices.isConnected()) return;
        //Set before the history is cleared: the cleared event is delivered as it is posted
        refreshPending = activeAccountForm != null;
        refreshForm(currentWalletForm);
        if (activeAccountForm != null && activeAccountForm != currentWalletForm) {
            refreshForm(activeAccountForm);
        }
    }

    /**
     * How far past the last used address Refresh searches, on each chain of each account it refreshes. Only that
     * fetch searches this far: the wallet's saved gap limit, and every other sync, are left as they are.
     */
    static final int REFRESH_GAP_LIMIT = 1000;

    private void refreshForm(WalletForm walletForm) {
        if (walletForm == null) return;
        Wallet wallet = walletForm.getWallet();
        Wallet pastWallet = wallet.copy();
        wallet.clearHistory();
        AppServices.clearTransactionHistoryCache(wallet);
        EventManager.get().post(new WalletHistoryClearedEvent(wallet, pastWallet, walletForm.getWalletId(), REFRESH_GAP_LIMIT));
    }

    // -------------------------------------------------------------------------
    // Event subscriptions
    // -------------------------------------------------------------------------

    @Subscribe
    public void walletNodesChanged(WalletNodesChangedEvent event) {
        if (refreshPending) return;
        if (activeAccountForm != null && event.getWallet().equals(activeAccountForm.getWallet())) {
            Platform.runLater(this::refreshAccountView);
        }
    }

    @Subscribe
    public void walletHistoryChanged(WalletHistoryChangedEvent event) {
        if (refreshPending) return;
        if (activeAccountForm != null && event.getWallet().equals(activeAccountForm.getWallet())) {
            Platform.runLater(() -> {
                activeAccountForm.getWalletUtxosEntry().updateUtxos();
                activeAccountForm.getWalletTransactionsEntry().updateTransactions();
                refreshAccountView();
            });
        }
    }

    @Subscribe
    public void walletHistoryStarted(WalletHistoryStartedEvent event) {
        if (activeAccountForm != null && event.getWallet().equals(activeAccountForm.getWallet())) {
            activeAccountSyncing = true;
            Platform.runLater(() -> {
                refreshBtn.setDisable(true);
                refreshBtn.setText("Syncing\u2026");
                setSyncingBarVisible(true);
                // Disable mixing while syncing so a click can't be silently swallowed.
                mixSelectedBtn.setDisable(true);
                startMixBtn.setDisable(true);
            });
        }
    }

    @Subscribe
    public void walletHistoryFinished(WalletHistoryFinishedEvent event) {
        if (activeAccountForm != null && event.getWallet().equals(activeAccountForm.getWallet())) {
            activeAccountSyncing = false;
            //The fetch has filled the wallet again (or failed): from here the view follows it as usual
            refreshPending = false;
            Platform.runLater(() -> {
                refreshBtn.setDisable(false);
                refreshBtn.setText("Refresh");
                setSyncingBarVisible(false);
                // Re-enable Mix Selected based on the current selection.
                mixSelectedBtn.setDisable(utxoRows.stream().noneMatch(r -> r.selected.get()));
                // Always refresh the view when a sync finishes — ensures UTXOs are shown
                // even when the history was already current (no WalletHistoryChangedEvent fired).
                activeAccountForm.getWalletUtxosEntry().updateUtxos();
                refreshAccountView();
            });
        }
    }

    private void setSyncingBarVisible(boolean visible) {
        if (syncingBar == null) return;
        syncingBar.setVisible(visible);
        syncingBar.setManaged(visible);
    }

    @Subscribe
    public void walletHistoryFailed(WalletHistoryFailedEvent event) {
        walletHistoryFinished(new WalletHistoryFinishedEvent(event.getWallet()));
    }

    @Subscribe
    public void whirlpoolMix(WhirlpoolMixEvent event) {
        if (activeAccountForm != null && event.getWallet().equals(activeAccountForm.getWallet())) {
            Platform.runLater(() -> {
                utxoRows.stream()
                        .filter(row -> row.utxoEntry.getHashIndex().equals(event.getUtxo()))
                        .findFirst()
                        .ifPresent(row -> {
                            if(event.getNextUtxo() != null) {
                                row.utxoEntry.setNextMixUtxo(event.getNextUtxo());
                            } else if(event.getMixFailReason() != null
                                    && event.getMixFailReason() != MixFailReason.CANCEL
                                    && event.getMixFailReason() != MixFailReason.STOP) {
                                row.utxoEntry.setMixFailReason(event.getMixFailReason(), event.getMixError());
                            } else {
                                row.utxoEntry.setMixProgress(event.getMixProgress());
                            }
                            utxoTable.refresh();
                        });
                trackCoordinatorReachability(event);
            });
        }
    }

    @Subscribe
    public void mixingChanged(WhirlpoolMixEvent event) {
        if (activeAccountForm != null && event.getWallet().equals(activeAccountForm.getWallet())) {
            Platform.runLater(() -> configureMixButtons(activeAccountForm.getWallet()));
        }
    }

    /**
     * Detects when mixing can no longer reach the Whirlpool coordinator. While the coordinator
     * is down the client loops re-emitting the CONNECTING step, so a UTXO that stays in
     * CONNECTING beyond {@link #COORDINATOR_WARN_MS} is treated as unreachable and the warning
     * bar is shown. Because coordinator reachability is global (a single connection), any forward
     * progress or completed round clears tracking for ALL UTXOs so the bar drops as soon as the
     * coordinator is reachable again; a failure only clears the UTXO that failed.
     * Runs on the FX thread (called from within {@code whirlpoolMix}'s Platform.runLater).
     */
    private void trackCoordinatorReachability(WhirlpoolMixEvent event) {
        BlockTransactionHashIndex utxo = event.getUtxo();
        MixProgress mixProgress = event.getMixProgress();
        if (mixProgress != null && mixProgress.getMixStep() == MixStep.CONNECTING) {
            // Still trying to reach the coordinator for this UTXO; track how long it's been stuck.
            connectingSince.putIfAbsent(utxo, System.currentTimeMillis());
        } else if (event.getMixFailReason() != null) {
            // A failure doesn't prove the coordinator is reachable; just stop tracking this UTXO.
            connectingSince.remove(utxo);
        } else {
            // Any forward progress (CONNECTED, REGISTERED_INPUT, ...) or a completed round (nextUtxo)
            // proves the coordinator is reachable again — clear ALL stuck-tracking so the banner drops
            // immediately, including UTXOs that went idle while it was down.
            connectingSince.clear();
        }
        refreshCoordinatorWarning();
    }

    private void refreshCoordinatorWarning() {
        long now = System.currentTimeMillis();
        boolean unreachable = connectingSince.values().stream()
                .anyMatch(since -> now - since > COORDINATOR_WARN_MS);
        coordinatorWarningBar.setVisible(unreachable);
        coordinatorWarningBar.setManaged(unreachable);
    }

    private void clearCoordinatorWarning() {
        connectingSince.clear();
        coordinatorWarningBar.setVisible(false);
        coordinatorWarningBar.setManaged(false);
    }

    @Subscribe
    public void openWallets(OpenWalletsEvent event) {
        Platform.runLater(this::updateMixToButton);
    }

    @Subscribe
    public void walletOpened(WalletOpenedEvent event) {
        Wallet opened = event.getWallet();
        // Rebuild tabs when a nested wallet (BIP47 or Whirlpool child) is opened for the
        // currently displayed master wallet
        if (!opened.isNested() && !opened.isWhirlpoolChildWallet()) return;
        if (currentWalletForm == null) return;
        if (!opened.getMasterWallet().equals(currentWalletForm.getWallet())) return;
        Platform.runLater(() -> buildAccountTabs(currentWalletForm));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    static CopyButton makeCopyButton(String textToCopy, String tooltipText) {
        CopyButton btn = new CopyButton();
        btn.setTooltipText(tooltipText);
        btn.setOnAction(e -> btn.copy(textToCopy));
        return btn;
    }

    static String getMixStage(UtxoEntry.MixStatus mixStatus) {
        if (mixStatus == null) {
            return "";
        }

        MixProgress mixProgress = mixStatus.getMixProgress();
        if (mixProgress != null && mixProgress.getMixStep() != null) {
            MixStep step = mixProgress.getMixStep();
            return formatMixStep(step) + " (" + step.getProgressPercent() + "%)";
        }

        MixFailReason failReason = mixStatus.getMixFailReason();
        if (failReason != null && failReason != MixFailReason.CANCEL && failReason != MixFailReason.STOP) {
            return "Failed - " + failReason.getMessage();
        }

        if (mixStatus.getNextMixUtxo() != null) {
            return "Queued for next mix";
        }

        return "";
    }

    private static String formatMixStep(MixStep step) {
        return Arrays.stream(step.name().split("_"))
                .map(part -> part.substring(0, 1) + part.substring(1).toLowerCase(Locale.ROOT))
                .collect(Collectors.joining(" "));
    }

    // -------------------------------------------------------------------------
    // Inner types
    // -------------------------------------------------------------------------

    public static class UtxoRow {
        final String date, output, address, label, value;
        public final UtxoEntry utxoEntry;
        final BooleanProperty selected = new SimpleBooleanProperty(false);
        UtxoRow(String date, String output, String address,
                String label, String value, UtxoEntry utxoEntry) {
            this.date = date; this.output = output; this.address = address;
            this.label = label; this.value = value;
            this.utxoEntry = utxoEntry;
        }
    }
    record TxnRow(String date, String txid, String label, String amount, TransactionEntry txnEntry, PaymentCode paymentCode) {}
}
