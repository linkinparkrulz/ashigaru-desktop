package com.sparrowwallet.sparrow.gui;

import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.Locale;

/**
 * The guided mode of the New / Restore wizard, for the Create, Restore and Watch-only tours. The wizard's screens are dialogs of their
 * own, which a tour's box cannot point into, so those tours described them on cards over the window, pointing at nothing. Now the tour
 * opens the real wizard, and each of its screens carries the tour's note for that screen, under its title. Nothing else changes: the
 * user still fills it in and presses Continue. With no tour running the screens are as they always were.
 */
public final class WizardGuide {
    /** Which tour opened the wizard */
    public enum Kind {
        CREATE("Create a new wallet"), RESTORE("Restore a wallet"), WATCH_ONLY("Set up a watch-only wallet");

        private final String title;

        Kind(String title) {
            this.title = title;
        }

        public String getTitle() {
            return title;
        }
    }

    //The wizard is modal and one runs at a time, and WalletCreationFlow.start() lasts for the whole run, so a field is enough
    private static Kind active;

    private WizardGuide() {}

    public static void begin(Kind kind) {
        active = kind;
    }

    public static void end() {
        active = null;
    }

    public static Kind active() {
        return active;
    }

    /** The note for a wizard screen, by its title, or null when the tour has nothing to add there */
    public static String noteFor(Kind kind, String screen) {
        if(kind == null || screen == null) {
            return null;
        }
        if(screen.startsWith("Word ")) {
            screen = "Word";
        }
        return switch(screen) {
            case "Name your wallet" -> "Any name you will recognise. It names the wallet file on this computer; nobody else sees it.";
            case "Choose wallet type" -> switch(kind) {
                case CREATE -> "Choose Hot wallet: its keys are kept on this computer, so it can receive, mix and swap.";
                case RESTORE -> "Choose Hot wallet: it covers restoring from seed words as well as making new ones.";
                case WATCH_ONLY -> "Choose Watch-only: it holds no keys, so nothing on this computer can spend from it.";
            };
            case "Seed length" -> kind == Kind.RESTORE ? "Choose the number of words your backup has."
                    : "Choose 24 words for a new wallet.";
            case "Seed words" -> kind == Kind.RESTORE
                    ? "Type your words into the grid in order, or paste them all at once. Each word is checked against the BIP39 list, and the last "
                            + "one checks the whole phrase."
                    : "Press Generate New, then write the words down in order, on paper, and keep them offline. Anyone with them can take your "
                            + "coins, and without them a lost computer means lost coins.";
            case "A passphrase, not a password" -> "Next comes a passphrase of several words. With dice you roll each word yourself, the strongest "
                    + "way to choose one.";
            case "No dice?" -> "Dice give the strongest passphrase. You can wait and come back with some, or type one instead.";
            case "Word" -> "Roll the dice and enter what they show. Each roll picks one word of your passphrase.";
            case "Your passphrase" -> "Write the passphrase down with your seed words: restoring the wallet needs both, exactly.";
            case "BIP39 passphrase" -> kind == Kind.RESTORE
                    ? "Enter the passphrase exactly as it was made: a different one opens a different, empty wallet. Leave it blank if there was none."
                    : "This passphrase becomes part of the wallet. Write it down with your seed words: restoring needs both, exactly.";
            case "Watch-only wallet" -> "Paste the xpub (zpub) or output descriptor of a BIP84 Native Segwit account, such as another wallet's "
                    + "Deposit or Postmix. It shows balances and addresses, but cannot send, mix or swap.";
            case "Discovering accounts" -> kind == Kind.RESTORE
                    ? "Ashigaru looks up the wallet's accounts and history through your server, over Tor. Mixed coins reappear in Postmix once it "
                            + "has synced."
                    : null;
            default -> null;
        };
    }

    /** Adds the running tour's note for this screen under a wizard header; does nothing with no tour running or no note */
    static void decorate(Pane header, String screen) {
        Region note = note(active, screen);
        if(note != null) {
            VBox.setMargin(note, new javafx.geometry.Insets(10, 0, 0, 0));
            header.getChildren().add(note);
        }
    }

    /** For a wizard screen without a wizard header (the seed words grid): the note becomes its header */
    static void decorate(DialogPane pane, String screen) {
        Region note = note(active, screen);
        if(note != null) {
            VBox header = new VBox(note);
            header.getStyleClass().add("wizard-header");
            header.setPadding(new javafx.geometry.Insets(16, 20, 16, 20));
            pane.setHeaderText(null);
            pane.setHeader(header);
        }
    }

    /** The note as drawn: which tour is speaking, then what to do on this screen */
    static Region note(Kind kind, String screen) {
        String text = noteFor(kind, screen);
        if(text == null) {
            return null;
        }
        Label eyebrow = new Label("GUIDED TOUR · " + kind.getTitle().toUpperCase(Locale.ROOT));
        eyebrow.getStyleClass().add("wizard-guide-eyebrow");
        Label body = new Label(text);
        body.getStyleClass().add("wizard-guide-body");
        body.setWrapText(true);
        //As the wizard's own wrapped labels: a width to wrap to, and room for every line
        body.setPrefWidth(390);
        body.setMaxWidth(390);
        body.setMinHeight(Region.USE_PREF_SIZE);
        VBox box = new VBox(4, eyebrow, body);
        box.getStyleClass().add("wizard-guide");
        box.setId("wizardGuide");
        return box;
    }
}
