package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.control.ViewPasswordField;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;

import java.util.Arrays;

/**
 * The checks before a wallet is deleted, moved out of AshigaruMainController unchanged: typing the wallet's name, the BIP39 passphrase
 * prompt for a wallet without a password, and checking that passphrase against the wallet's keys. The controller still runs the flow
 * (AshigaruMainController.deleteWallet) and the deletion itself.
 */
final class WalletDeleteDialogs {
    private WalletDeleteDialogs() {}

    /**
     * First gate on deletion: the user types the wallet's name. A wallet with no password and no
     * passphrase used to be one empty field and a click away from being deleted.
     */
    static boolean confirmDeleteByName(String walletName) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Delete Wallet");
        dialog.initOwner(AshigaruGui.get().getMainStage());
        WalletCreationFlow.styleWizardDialog(dialog, "DELETE WALLET", "Delete this wallet?",
                "This permanently deletes \"" + walletName + "\" from this computer. Your coins are not affected, but you need your seed words and passphrase to restore it.");
        ButtonType next = new ButtonType("Continue", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(next, ButtonType.CANCEL);
        WalletCreationFlow.styleWizardButtons(dialog.getDialogPane());
        Node nextNode = dialog.getDialogPane().lookupButton(next);
        nextNode.getStyleClass().remove("primary-btn");
        nextNode.getStyleClass().add("action-btn");

        Label hint = new Label("Type the wallet name to confirm");
        hint.getStyleClass().add("field-label");
        TextField name = new TextField();
        name.setPromptText(walletName);
        VBox box = new VBox(8, hint, name);
        box.setPadding(new Insets(20));
        dialog.getDialogPane().setContent(box);
        dialog.getDialogPane().setPrefWidth(480);
        nextNode.disableProperty().bind(name.textProperty().map(t -> !t.trim().equals(walletName.trim())).orElse(true));
        AppServices.moveToActiveWindowScreen(dialog);
        Platform.runLater(name::requestFocus);
        return dialog.showAndWait().filter(bt -> bt == next).isPresent();
    }

    static Dialog<String> buildPassphraseDialog(String walletName) {
        Dialog<String> dialog = new Dialog<>();
        dialog.setTitle("Delete Wallet");
        dialog.initOwner(AshigaruGui.get().getMainStage());
        WalletCreationFlow.styleWizardDialog(dialog, "DELETE WALLET", "Confirm deletion",
                "Enter your BIP39 passphrase to permanently delete \"" + walletName + "\".");

        ButtonType deleteBtn = new ButtonType("Delete wallet", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(deleteBtn, ButtonType.CANCEL);
        WalletCreationFlow.styleWizardButtons(dialog.getDialogPane());
        //Destructive actions stay quiet: outlined, never the filled red that means "the next step"
        Node deleteNode = dialog.getDialogPane().lookupButton(deleteBtn);
        deleteNode.getStyleClass().remove("primary-btn");
        deleteNode.getStyleClass().add("action-btn");

        Label hint = new Label("Enter your BIP39 passphrase (leave empty if none):");
        ViewPasswordField pf = new ViewPasswordField();
        pf.setPromptText("Passphrase");
        VBox vbox = new VBox(6, hint, pf);
        dialog.getDialogPane().setContent(vbox);
        Platform.runLater(pf::requestFocus);
        dialog.setResultConverter(btn -> btn == deleteBtn ? pf.getText() : null);
        return dialog;
    }

    /**
     * Re-derives the account extended key from the stored mnemonic + entered passphrase,
     * then compares the resulting public key against the keystore's stored xpub.
     * Returns true if they match (or if the wallet has no verifiable seed, e.g. hardware wallet).
     */
    static boolean verifyWalletPassphrase(Wallet wallet, String enteredPassphrase) {
        for (Keystore keystore : wallet.getKeystores()) {
            DeterministicSeed seed = keystore.getSeed();
            if (seed == null || seed.isEncrypted() || seed.getMnemonicCode() == null) {
                continue; // hardware wallet / watch-only — skip
            }
            SecureString savedPassphrase = seed.getPassphrase();
            try {
                seed.setPassphrase(enteredPassphrase);
                ExtendedKey derivedXprv = keystore.getExtendedPrivateKey();
                byte[] derivedPub = derivedXprv.getKey().dropPrivateBytes().getPubKey();
                byte[] storedPub  = keystore.getExtendedPublicKey().getKey().getPubKey();
                if (!Arrays.equals(derivedPub, storedPub)) {
                    return false;
                }
            } catch (Exception e) {
                return false;
            } finally {
                seed.setPassphrase(savedPassphrase);
            }
        }
        return true;
    }
}
