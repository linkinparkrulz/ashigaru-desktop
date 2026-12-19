package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.control.PayNymAvatar;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.shape.Rectangle;
import java.io.ByteArrayInputStream;
import com.sparrowwallet.sparrow.event.OpenWalletsEvent;
import com.sparrowwallet.sparrow.event.PayNymChangedEvent;
import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.net.TorOnly;
import com.sparrowwallet.sparrow.paynym.Bip47Signing;
import com.sparrowwallet.sparrow.paynym.PayNymClaim;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Tools > PayNym: shows whether an open wallet's payment code has a PayNym, and claims one for it (see {@link PayNymClaim}).
 * Looking a code up tells the directory the code, as the wallet's picture already does once the server connects, so it is
 * only done through Tor. The wallet list follows wallets as they open and close while the screen is showing.
 */
public class PayNymController {
    private static final Logger log = LoggerFactory.getLogger(PayNymController.class);

    private static final String IDLE = "verifier-result-idle";
    private static final String SUCCESS = "verifier-result-success";
    private static final String ERROR = "verifier-result-error";
    private static final double AVATAR_SIZE = 160;

    /** Where the wallets with a payment code come from. Replaced by tests, which have no running Ashigaru. */
    static Supplier<List<Wallet>> walletSource = PayNymController::openWallets;
    /** The directory. Replaced by tests, which have no Tor. */
    static Supplier<PayNymClaim> claimSource = PayNymClaim::new;
    /** Why the directory cannot be reached now, or null. Replaced by tests. */
    static Supplier<String> torRefusal = TorOnly::refusal;
    /** The wallet being viewed when Tools was opened, which the screen starts on. Replaced by tests, which have no running Ashigaru. */
    static Supplier<Wallet> viewedWallet = PayNymController::walletInView;
    /** Where requests run: off the FX thread. Replaced by tests, which run them in place. */
    static Executor background = runnable -> {
        Thread thread = new Thread(runnable, "paynym-directory");
        thread.setDaemon(true);
        thread.start();
    };

    /** The wallet to choose when the screen next lists wallets, as asked by the sidebar's "Claim your PayNym" link */
    private static Wallet requested;
    /** The screen on show, if any, so a request made while it is showing reaches it */
    private static java.lang.ref.WeakReference<PayNymController> onScreen = new java.lang.ref.WeakReference<>(null);

    @FXML private VBox root;
    @FXML private ComboBox<Wallet> walletCombo;
    @FXML private Label noWalletLabel;
    @FXML private VBox identityBox;
    @FXML private TextArea paymentCodeField;
    @FXML private Button copyCodeBtn;
    @FXML private Button claimBtn;
    @FXML private VBox resultBox;
    @FXML private Label resultIcon;
    @FXML private Label resultTitleLabel;
    @FXML private Label resultDetailLabel;
    @FXML private StackPane avatarBox;
    @FXML private ImageView avatarView;
    @FXML private Button copyHandleBtn;
    @FXML private Button refreshBtn;

    /** The wallet a running request is for: an answer for any other wallet is dropped */
    private Wallet asked;
    /** Whether the directory has this wallet's PayNym yet: the button creates it until it does, then claims it */
    private boolean listed;
    /** Set while the wallet list is replaced, so keeping the chosen wallet does not look it up again */
    private boolean reloading;
    private boolean loaded;
    private String handle;

    private static Wallet walletInView() {
        AshigaruGui gui = AshigaruGui.get();
        return gui == null || gui.getMainController() == null ? null : gui.getMainController().getCurrentWallet();
    }

    private static List<Wallet> openWallets() {
        AshigaruGui gui = AshigaruGui.get();
        if(gui == null) {
            return List.of();
        }
        return gui.getWalletForms().values().stream().map(form -> form.getWallet()).filter(Bip47Signing::canSign).distinct().toList();
    }

    @FXML
    public void initialize() {
        walletCombo.setConverter(new StringConverter<>() {
            @Override
            public String toString(Wallet wallet) {
                if(wallet == null) {
                    return "";
                }
                String name = wallet.getMasterName();
                return name == null || name.isBlank() ? wallet.getDisplayName() : name;
            }

            @Override
            public Wallet fromString(String string) {
                return null;
            }
        });
        //Rounded corners rather than a circle: a circle cuts off the top of the picture
        Rectangle corners = new Rectangle(AVATAR_SIZE, AVATAR_SIZE);
        corners.setArcWidth(28);
        corners.setArcHeight(28);
        avatarView.setClip(corners);
        //The code is shown whole: the box grows to the lines it wraps to, so a narrow window does not hide its end behind a scrollbar
        paymentCodeField.widthProperty().addListener((observable, old, width) -> fitCodeRows());
        paymentCodeField.textProperty().addListener((observable, old, text) -> fitCodeRows());

        walletCombo.valueProperty().addListener((observable, old, wallet) -> {
            if(!reloading) {
                showWallet(wallet);
            }
        });
        //Registered only while on screen, so a screen that was left is not kept alive by the event bus
        root.sceneProperty().addListener((observable, old, scene) -> {
            if(scene != null && old == null) {
                EventManager.get().register(this);
                onScreen = new java.lang.ref.WeakReference<>(this);
                showWallets();
                chooseRequested();
            } else if(scene == null && old != null) {
                EventManager.get().unregister(this);
                if(onScreen.get() == this) {
                    onScreen.clear();
                }
            }
        });
        showWallets();
    }

    /**
     * Chooses the wallet whose PayNym is to be claimed, on the screen now showing or the next one to load. Matched by payment
     * code, so any account of a wallet chooses the wallet. Called on the FX thread.
     */
    static void choose(Wallet wallet) {
        requested = wallet == null ? null : (wallet.isMasterWallet() ? wallet : wallet.getMasterWallet());
        PayNymController screen = onScreen.get();
        if(screen != null) {
            screen.chooseRequested();
        }
    }

    /** Chooses the requested wallet if it is listed. On screen the request is used up either way, so it cannot surprise a later visit. */
    /** Chooses the wallet being viewed, matched by payment code so any of its accounts counts, if it is listed */
    private boolean chooseViewed() {
        Wallet viewed = viewedWallet.get();
        if(viewed == null) {
            return false;
        }
        Wallet master = viewed.isMasterWallet() ? viewed : viewed.getMasterWallet();
        if(master == null || !master.hasPaymentCode()) {
            return false;
        }
        String code = master.getPaymentCode().toString();
        for(Wallet wallet : walletCombo.getItems()) {
            if(wallet.getPaymentCode().toString().equals(code)) {
                walletCombo.setValue(wallet);
                return true;
            }
        }
        return false;
    }

    private boolean chooseRequested() {
        Wallet wanted = requested;
        if(onScreen.get() == this) {
            requested = null;
        }
        if(wanted == null || !wanted.hasPaymentCode()) {
            return false;
        }
        String code = wanted.getPaymentCode().toString();
        for(Wallet wallet : walletCombo.getItems()) {
            if(wallet.getPaymentCode().toString().equals(code)) {
                requested = null;
                if(walletCombo.getValue() != wallet) {
                    walletCombo.setValue(wallet);
                }
                return true;
            }
        }
        return false;
    }

    /** A wallet was opened, closed, locked or deleted: the list is read again */
    @Subscribe
    public void openWallets(OpenWalletsEvent event) {
        Platform.runLater(this::showWallets);
    }

    /**
     * Lists the open wallets with a payment code. The chosen wallet stays chosen, and is not looked up again, if it is still
     * open; otherwise the first is chosen.
     */
    private void showWallets() {
        List<Wallet> wallets = walletSource.get();
        if(loaded && wallets.equals(walletCombo.getItems())) {
            return;
        }
        loaded = true;
        Wallet chosen = walletCombo.getValue();
        reloading = true;
        try {
            walletCombo.getItems().setAll(wallets);
            if(chosen != null && wallets.contains(chosen)) {
                walletCombo.setValue(chosen);
            } else {
                walletCombo.setValue(null);
            }
        } finally {
            reloading = false;
        }

        boolean any = !wallets.isEmpty();
        show(identityBox, any);
        show(walletCombo, any);
        show(noWalletLabel, !any);
        if(!any) {
            noWalletLabel.setText("No open wallet has a payment code. A PayNym belongs to a wallet that has its seed and is open; "
                    + "watch-only wallets and hardware wallets do not hold one. Open or create a wallet first.");
            claimBtn.setDisable(true);
            asked = null;
            showWallet(null);
            setResult(IDLE, FontAwesome5.Glyph.USER, "No wallet to show", null);
            return;
        }
        if(walletCombo.getValue() == null && !chooseRequested() && !chooseViewed()) {
            walletCombo.getSelectionModel().selectFirst();
        }
    }

    /** Sets the payment code box's rows to the lines its text wraps to at the box's width, and never fewer than two */
    private void fitCodeRows() {
        String text = paymentCodeField.getText();
        double width = paymentCodeField.getWidth();
        int rows = 2;
        if(text != null && !text.isEmpty() && width > 0) {
            javafx.scene.text.Text measure = new javafx.scene.text.Text(text);
            measure.setFont(paymentCodeField.getFont());
            //Room for the box's padding and border, and the content's own inset
            double usable = Math.max(1, width - paymentCodeField.snappedLeftInset() - paymentCodeField.snappedRightInset() - 24);
            rows = Math.max(rows, (int)Math.ceil(measure.getLayoutBounds().getWidth() / usable));
        }
        if(paymentCodeField.getPrefRowCount() != rows) {
            paymentCodeField.setPrefRowCount(rows);
        }
    }

    private static void show(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private void showWallet(Wallet wallet) {
        handle = null;
        listed = false;
        show(claimBtn, true);
        hideAvatar();
        if(wallet == null) {
            paymentCodeField.clear();
            claimBtn.setDisable(true);
            return;
        }
        paymentCodeField.setText(wallet.getPaymentCode().toString());
        lookUp(wallet);
    }

    private void lookUp(Wallet wallet) {
        String refusal = torRefusal.get();
        if(refusal != null) {
            claimBtn.setDisable(true);
            setResult(IDLE, FontAwesome5.Glyph.LOCK, "PayNyms need Tor",
                    "The PayNym directory is only reached through Tor. " + refusal + ". Check again once Ashigaru is online with Tor running.");
            show(refreshBtn, true);
            return;
        }

        asked = wallet;
        claimBtn.setDisable(true);
        setResult(IDLE, FontAwesome5.Glyph.HOURGLASS_HALF, "Checking the PayNym directory…", "Asking paynym.rs about this payment code through Tor.");
        PayNymClaim claim = claimSource.get();
        background.execute(() -> {
            try {
                PayNymClaim.Status status = claim.lookup(wallet);
                Platform.runLater(() -> showStatus(wallet, status));
            } catch(Exception e) {
                log.info("Could not look up the PayNym", e);
                Platform.runLater(() -> showFailure(wallet, "Could not check the PayNym directory", e));
            }
        });
    }

    private void showStatus(Wallet wallet, PayNymClaim.Status status) {
        if(wallet != asked) {
            return;
        }
        listed = status != null;
        if(status == null) {
            show(claimBtn, true);
            claimBtn.setDisable(false);
            claimBtn.setText("Create PayNym");
            setResult(IDLE, FontAwesome5.Glyph.USER_PLUS, "No PayNym yet",
                    "Create a PayNym to get a public name and picture, then claim it for this wallet.");
            show(refreshBtn, true);
            return;
        }
        if(!status.claimed()) {
            //Created but not claimed: the name and picture are already there, and claiming takes them as they are
            show(claimBtn, true);
            claimBtn.setDisable(false);
            claimBtn.setText("Claim PayNym");
            handle = status.handle();
            setResult(IDLE, FontAwesome5.Glyph.USER_PLUS, handle == null ? "PayNym not claimed yet" : handle,
                    "This PayNym is unclaimed. To claim it, Ashigaru signs with your payment code’s key.");
            show(copyHandleBtn, handle != null);
            showAvatar(status.avatar());
            show(refreshBtn, true);
            return;
        }

        //Nothing more to do here: the button goes rather than staying on screen disabled
        show(claimBtn, false);
        handle = status.handle();
        setResult(SUCCESS, FontAwesome5.Glyph.CHECK_CIRCLE, handle == null ? "PayNym claimed" : handle,
                (handle == null ? "This wallet has claimed its PayNym." : "Share this name so others can find your payment code.")
                        + (status.segwitAdded() ? "" : " Senders will pay it at legacy addresses: it has no segwit payment code yet."));
        show(copyHandleBtn, handle != null);
        showAvatar(status.avatar());
    }

    private void showFailure(Wallet wallet, String title, Exception e) {
        if(wallet != asked) {
            return;
        }
        claimBtn.setDisable(false);
        String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        setResult(ERROR, FontAwesome5.Glyph.EXCLAMATION_TRIANGLE, title, reason + " See Tools, Logs for the details.");
        show(refreshBtn, true);
    }

    @FXML
    private void onRefresh() {
        Wallet wallet = walletCombo.getValue();
        if(wallet != null) {
            showWallet(wallet);
        }
    }

    @FXML
    private void onClaim() {
        Wallet wallet = walletCombo.getValue();
        if(wallet == null || claimBtn.isDisabled()) {
            return;
        }
        String refusal = torRefusal.get();
        if(refusal != null) {
            lookUp(wallet);
            return;
        }
        //A wallet made before PayNyms were created with new wallets has none yet: the button creates it, and then claims it
        boolean creating = !listed;

        asked = wallet;
        claimBtn.setDisable(true);
        if(creating) {
            setResult(IDLE, FontAwesome5.Glyph.HOURGLASS_HALF, "Creating your PayNym…", "Registering this payment code with paynym.rs through Tor.");
        } else {
            setResult(IDLE, FontAwesome5.Glyph.HOURGLASS_HALF, "Claiming your PayNym…", "Signing for this payment code and sending it to paynym.rs through Tor. This can take a minute.");
        }
        PayNymClaim claim = claimSource.get();
        background.execute(() -> {
            try {
                PayNymClaim.Status status = creating ? claim.create(wallet) : claim.claim(wallet);
                Platform.runLater(() -> {
                    PayNymAvatar.forget(wallet.getPaymentCode());
                    showStatus(wallet, status);
                    EventManager.get().post(new PayNymChangedEvent(wallet.getPaymentCode()));
                });
            } catch(Exception e) {
                log.warn("Could not " + (creating ? "create" : "claim") + " the PayNym", e);
                Platform.runLater(() -> showFailure(wallet, "Could not " + (creating ? "create" : "claim") + " the PayNym", e));
            }
        });
    }

    @FXML
    private void onCopyCode() {
        copyToClipboard(paymentCodeField.getText());
    }

    @FXML
    private void onCopyHandle() {
        if(handle != null) {
            copyToClipboard(handle);
            copyHandleBtn.setText("Copied");
        }
    }

    private static void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    /** The picture paynym.rs drew for the code, or nothing when there is none or it does not decode */
    private void showAvatar(byte[] png) {
        Image image = png == null ? null : new Image(new ByteArrayInputStream(png), AVATAR_SIZE * 2, AVATAR_SIZE * 2, true, true);
        if(image == null || image.isError()) {
            hideAvatar();
            return;
        }
        avatarView.setImage(image);
        show(avatarBox, true);
    }

    private void hideAvatar() {
        avatarView.setImage(null);
        show(avatarBox, false);
    }

    private void setResult(String state, FontAwesome5.Glyph icon, String title, String detail) {
        resultBox.getStyleClass().removeAll(IDLE, SUCCESS, ERROR);
        resultBox.getStyleClass().add(state);
        resultIcon.setGraphic(Icons.of(icon, 22));
        resultTitleLabel.setText(title);
        resultDetailLabel.setText(detail == null ? "" : detail);
        show(resultDetailLabel, detail != null);
        show(copyHandleBtn, false);
        copyHandleBtn.setText("Copy PayNym name");
        show(refreshBtn, false);
    }
}
