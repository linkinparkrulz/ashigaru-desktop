package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.control.PayNymAvatar;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.shape.Rectangle;
import java.io.ByteArrayInputStream;
import com.sparrowwallet.sparrow.event.PayNymClaimedEvent;
import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.net.TorOnly;
import com.sparrowwallet.sparrow.paynym.Bip47Signing;
import com.sparrowwallet.sparrow.paynym.PayNymClaim;
import javafx.application.Platform;
import javafx.fxml.FXML;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Tools > PayNym: shows whether an open wallet's payment code has a PayNym, and claims one for it (see {@link PayNymClaim}).
 * Looking a code up tells the directory the code, as the wallet's picture already does once the server connects, so it is
 * only done through Tor; claiming publishes the code under a name, so it is asked for and confirmed first.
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
    /** Where requests run: off the FX thread. Replaced by tests, which run them in place. */
    static Executor background = runnable -> {
        Thread thread = new Thread(runnable, "paynym-directory");
        thread.setDaemon(true);
        thread.start();
    };
    /** Whether claiming goes ahead once the person has read what it shares. Replaced by tests, which cannot click a dialog. */
    static BooleanSupplier confirmClaim = PayNymController::askToClaim;

    @FXML private VBox root;
    @FXML private ComboBox<Wallet> walletCombo;
    @FXML private Label noWalletLabel;
    @FXML private VBox identityBox;
    @FXML private TextField paymentCodeField;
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
    private String handle;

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

        List<Wallet> wallets = walletSource.get();
        walletCombo.getItems().setAll(wallets);
        walletCombo.valueProperty().addListener((observable, old, wallet) -> showWallet(wallet));

        boolean any = !wallets.isEmpty();
        show(identityBox, any);
        show(walletCombo, any);
        show(noWalletLabel, !any);
        if(!any) {
            noWalletLabel.setText("No open wallet has a payment code. A PayNym belongs to a wallet that has its seed and is open; "
                    + "watch-only wallets and hardware wallets do not hold one. Open or create a wallet first.");
            claimBtn.setDisable(true);
            setResult(IDLE, FontAwesome5.Glyph.USER, "No wallet to show", null);
            return;
        }
        walletCombo.getSelectionModel().selectFirst();
    }

    private static void show(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private void showWallet(Wallet wallet) {
        handle = null;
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
        if(status == null || !status.claimed()) {
            show(claimBtn, true);
            claimBtn.setDisable(false);
            //A code the directory has but nobody claimed already has its picture: this is the PayNym claiming would take
            showAvatar(status == null ? null : status.avatar());
            String name = status == null ? null : status.handle();
            setResult(IDLE, FontAwesome5.Glyph.USER_PLUS, "No PayNym claimed yet",
                    (name == null ? "This payment code has no PayNym." : "The directory has the name " + name + " ready for this payment code, but it has not been claimed.")
                            + " Claim it to get a name and picture that others can pay.");
            show(refreshBtn, true);
            return;
        }

        //Nothing more to do here: the button goes rather than staying on screen disabled
        show(claimBtn, false);
        handle = status.handle();
        setResult(SUCCESS, FontAwesome5.Glyph.CHECK_CIRCLE, handle == null ? "PayNym claimed" : handle,
                "This wallet's PayNym. Share the name so others can find your payment code."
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
        if(!confirmClaim.getAsBoolean()) {
            return;
        }

        asked = wallet;
        claimBtn.setDisable(true);
        setResult(IDLE, FontAwesome5.Glyph.HOURGLASS_HALF, "Claiming your PayNym…", "Registering this payment code with paynym.rs through Tor. This can take a minute.");
        PayNymClaim claim = claimSource.get();
        background.execute(() -> {
            try {
                PayNymClaim.Status status = claim.claim(wallet);
                Platform.runLater(() -> {
                    PayNymAvatar.forget(wallet.getPaymentCode());
                    showStatus(wallet, status);
                    EventManager.get().post(new PayNymClaimedEvent(wallet.getPaymentCode()));
                });
            } catch(Exception e) {
                log.warn("Could not claim the PayNym", e);
                Platform.runLater(() -> showFailure(wallet, "Could not claim the PayNym", e));
            }
        });
    }

    private static boolean askToClaim() {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "This registers the wallet's payment code at paynym.rs under a public name. Anyone who knows the name can see the "
                        + "payment code, and who it follows. Your balance, addresses and transactions are not shared.",
                ButtonType.CANCEL, ButtonType.OK);
        alert.setTitle("Claim PayNym");
        alert.setHeaderText("Make this payment code public?");
        AshigaruGui gui = AshigaruGui.get();
        if(gui != null) {
            alert.initOwner(gui.getMainStage());
        }
        AppServices.addAshigaruStylesheets(alert.getDialogPane().getStylesheets());
        ((Button)alert.getDialogPane().lookupButton(ButtonType.OK)).setText("Claim PayNym");
        return alert.showAndWait().filter(button -> button == ButtonType.OK).isPresent();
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
