package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.glyphfont.FontAwesome5;
import com.sparrowwallet.sparrow.preferences.PreferenceGroup;

import java.util.ArrayList;
import java.util.List;

/**
 * The guided tours, one per topic, as Tools → Guided Tour offers them. Each topic is a short run of
 * coach-marks for {@link TourManager}. A step that needs a particular screen opens it as it is entered,
 * so a topic can start from anywhere, and a step whose control is not there (no wallet open, swaps off)
 * is skipped by the manager. The wallet wizard's dialogs cannot be pointed into, so those topics explain
 * its steps on cards over the window and end on a button that opens it.
 */
public final class GuidedTours {
    private GuidedTours() {}

    public enum Group {
        WALLETS("Wallets"), PRIVACY("Privacy"), TOOLS("Tools and settings");

        private final String title;

        Group(String title) {
            this.title = title;
        }

        public String getTitle() {
            return title;
        }
    }

    public enum Topic {
        GETTING_STARTED("getting-started", "Getting started", "The welcome slides, then wallets, accounts, receiving and your connection.",
                FontAwesome5.Glyph.WALLET, Group.WALLETS, false),
        CREATE_WALLET("create-wallet", "Create a new wallet", "Seed words, the dice-rolled passphrase, and the accounts made for mixing.",
                FontAwesome5.Glyph.PLUS, Group.WALLETS, false),
        RESTORE_WALLET("restore-wallet", "Restore a wallet", "Bring a wallet back from its seed words and, if you used one, its passphrase.",
                FontAwesome5.Glyph.UNDO, Group.WALLETS, false),
        WATCH_ONLY("watch-only", "Set up a watch-only wallet", "Follow a wallet from its xpub or descriptor. It can't spend or mix.",
                FontAwesome5.Glyph.EYE, Group.WALLETS, false),
        MIXING("mixing", "Mixing", "Deposit to Tx0 to Premix to Postmix, Badbank, and where mixed coins go.",
                FontAwesome5.Glyph.RANDOM, Group.PRIVACY, true),
        SWAPS("swaps", "Swap BTC to XMR", "Turn swaps on, pick a Badbank coin, choose an offer, approve and keep it running.",
                FontAwesome5.Glyph.EXCHANGE_ALT, Group.PRIVACY, true),
        SIGN_VERIFY("sign-verify", "Sign and verify messages", "Prove you control a BIP47 payment code, and check someone else's message.",
                FontAwesome5.Glyph.PEN_FANCY, Group.TOOLS, false),
        SERVER("server", "Server and connection", "Your own node or a public server, Tor and proxies, testing the connection.",
                FontAwesome5.Glyph.SERVER, Group.TOOLS, false);

        private final String id;
        private final String title;
        private final String description;
        private final FontAwesome5.Glyph icon;
        private final Group group;
        private final boolean needsWallet;

        Topic(String id, String title, String description, FontAwesome5.Glyph icon, Group group, boolean needsWallet) {
            this.id = id;
            this.title = title;
            this.description = description;
            this.icon = icon;
            this.group = group;
            this.needsWallet = needsWallet;
        }

        public String getId() {
            return id;
        }

        public String getTitle() {
            return title;
        }

        public String getDescription() {
            return description;
        }

        public FontAwesome5.Glyph getIcon() {
            return icon;
        }

        public Group getGroup() {
            return group;
        }

        /** Most of its steps point at a wallet's controls, so it says to open one first */
        public boolean needsWallet() {
            return needsWallet;
        }
    }

    public enum Account {
        DEPOSIT, PREMIX, POSTMIX, BADBANK
    }

    /** The screens a tour opens as it goes */
    public interface Navigator {
        /** Leaves Settings or Tools for the open wallet, or the welcome screen when none is open */
        void showWallet();

        void showSettings(PreferenceGroup group);

        void showTool(ToolsController.Tool tool);

        /** Shows one of the open wallet's accounts; does nothing with no wallet open */
        void showAccount(Account account);

        boolean hasWallet();

        /** Opens the New / Restore wizard */
        void startWalletCreation();
    }

    private static final Runnable STAY = () -> {};

    public static List<TourManager.TourStep> steps(Topic topic, Navigator nav) {
        return switch(topic) {
            case GETTING_STARTED -> gettingStarted(nav);
            case CREATE_WALLET -> createWallet(nav);
            case RESTORE_WALLET -> restoreWallet(nav);
            case WATCH_ONLY -> watchOnly(nav);
            case MIXING -> mixing(nav);
            case SWAPS -> swaps(nav);
            case SIGN_VERIFY -> signVerify(nav);
            case SERVER -> server(nav);
        };
    }

    /** The first-run tour: the shell, then the wallet's steps when a wallet is open */
    static List<TourManager.TourStep> gettingStarted(Navigator nav) {
        List<TourManager.TourStep> steps = new ArrayList<>(shellSteps(nav));
        if(nav.hasWallet()) {
            steps.addAll(walletSteps(nav));
        }
        return steps;
    }

    /** Intro steps, always present, even with no wallet open (sidebar and status bar) */
    static List<TourManager.TourStep> shellSteps(Navigator nav) {
        List<TourManager.TourStep> steps = new ArrayList<>();
        steps.add(new TourManager.TourStep("walletSelector", "Current wallet",
                "Switch between your loaded wallets from this dropdown. It stays here at all times."));
        if(!nav.hasWallet()) {
            steps.add(new TourManager.TourStep("openWalletBtn", "Open a wallet",
                    "Load an existing wallet file from disk."));
            steps.add(new TourManager.TourStep("createWalletBtn", "New or restore",
                    "Create a brand-new wallet, or restore one from an existing seed phrase. The tour continues automatically once you open your first wallet."));
        } else {
            //With a wallet open, Open and New / Restore live in the wallet menu with the other actions
            steps.add(new TourManager.TourStep("walletMenuBtn", "Wallet actions",
                    "Everything you can do to a wallet is in this menu: view its seed words, export or import labels, lock it, open another wallet, create or restore one, or delete it."));
        }
        steps.add(new TourManager.TourStep("connectionLabel", "Connection & network",
                "Your connection status. Click it to connect or disconnect, request a new Tor identity, restart Tor, or see who learns what. The server, block height and network sit beside it."));
        return steps;
    }

    /**
     * Wallet-scoped steps, plus the Settings walk-through. Each wallet step re-establishes the wallet view
     * on entry, and the Settings steps open the Settings screen in place, so Back/Next navigation stays
     * correct across the Settings boundary.
     */
    static List<TourManager.TourStep> walletSteps(Navigator nav) {
        return List.of(
                new TourManager.TourStep("accountButtonsBox", "Wallet accounts",
                        "Your coins move down this line: Deposit, then Premix after a Tx0, then Postmix once mixed. Badbank holds Tx0 change, kept apart. Each account shows its balance; click one to open it.",
                        nav::showWallet),
                new TourManager.TourStep("balanceLabel", "Your balance",
                        "Your confirmed balance for the selected account, with its UTXO count and anything pending. The ring on the right shows how much of the whole wallet is private.",
                        nav::showWallet),
                new TourManager.TourStep("receiveBtn", "Receive funds",
                        "Generate a fresh receive address and QR code to fund your wallet.",
                        nav::showWallet),
                new TourManager.TourStep("mixSelectedBtn", "Mixing",
                        "Select coins and preview a Tx0, which splits them into equal outputs ready to mix. Start Mixing and Mix To, at the bottom, drive mixing from there.",
                        nav::showWallet),
                new TourManager.TourStep("generalPrefsBtn", "General settings",
                        "This is Settings. Under General you'll find the fee-rates source, block explorer and notification options.",
                        () -> nav.showSettings(PreferenceGroup.GENERAL)),
                new TourManager.TourStep("serverPrefsBtn", "Server settings",
                        "Under Server you choose how Ashigaru connects to Bitcoin — your own node or a public Electrum server, over Tor.",
                        () -> nav.showSettings(PreferenceGroup.SERVER)),
                new TourManager.TourStep("toolsBtn", "More tours",
                        "That's the basics. Tools → Guided Tour has more: creating, restoring and watch-only wallets, mixing, swaps, signing messages and your server.",
                        nav::showWallet)
        );
    }

    /** Where New / Restore is: its own button with no wallet open, else the wallet menu */
    private static TourManager.TourStep entry(Navigator nav, String title, String body) {
        return nav.hasWallet()
                ? new TourManager.TourStep("walletMenuBtn", title, body + " With a wallet open, New / Restore is in this menu.", nav::showWallet)
                : new TourManager.TourStep("createWalletBtn", title, body, nav::showWallet);
    }

    private static TourManager.TourStep startNow(Navigator nav, String body) {
        return entry(nav, "Ready when you are", body + " You can come back to any tour from Tools → Guided Tour.")
                .withAction("Start now", nav::startWalletCreation);
    }

    private static List<TourManager.TourStep> createWallet(Navigator nav) {
        return List.of(
                entry(nav, "New / Restore", "Every new wallet starts here. The same button restores a wallet or sets up a watch-only one."),
                TourManager.TourStep.card("Name it",
                        "Give the wallet a name you will recognise. It names the wallet file on this computer; nobody else sees it.", STAY),
                TourManager.TourStep.card("Choose Hot wallet",
                        "A hot wallet keeps its keys on this computer, so it can receive, mix and swap. Watch-only is for following a wallet you cannot spend from.", STAY),
                TourManager.TourStep.card("Your seed words",
                        "Choose 24 words, then Generate New. Write the words down in order, on paper, and keep them offline. Anyone with them can take your coins, and without them a lost computer means lost coins.", STAY),
                TourManager.TourStep.card("A passphrase, not a password",
                        "Ashigaru then helps you choose a passphrase of several words. With dice you roll each word yourself, the strongest way to pick one. Write it down with the seed words: restoring needs both.", STAY),
                TourManager.TourStep.card("Your accounts",
                        "The wallet opens with Deposit, Premix, Postmix and Badbank ready for mixing. Fund it from Receive in Deposit.", STAY),
                startNow(nav, "Start now opens the wizard. Have pen and paper ready for the seed words.")
        );
    }

    private static List<TourManager.TourStep> restoreWallet(Navigator nav) {
        return List.of(
                entry(nav, "New / Restore", "Restoring uses the same button as creating a wallet."),
                TourManager.TourStep.card("Name it, then Hot wallet",
                        "Give it any name, then choose Hot wallet: it covers restoring from seed words as well as making new ones.", STAY),
                TourManager.TourStep.card("Type your seed words",
                        "Pick the number of words your backup has, then type them into the numbered grid in order, or paste them all at once. Each word is checked against the BIP39 list, and the last one checks the whole phrase.", STAY),
                TourManager.TourStep.card("The passphrase, exactly",
                        "If you added a passphrase when you made the wallet, enter it exactly: a different passphrase opens a different, empty wallet. Leave it blank if there was none.", STAY),
                TourManager.TourStep.card("Your history comes back",
                        "Ashigaru sets up the mixing accounts and asks your server for the wallet's history over Tor. Mixed coins reappear in Postmix once it has synced.", STAY),
                startNow(nav, "Start now opens the wizard. Have your seed words and any passphrase to hand.")
        );
    }

    private static List<TourManager.TourStep> watchOnly(Navigator nav) {
        List<TourManager.TourStep> steps = new ArrayList<>(List.of(
                entry(nav, "New / Restore", "A watch-only wallet starts from the same button."),
                TourManager.TourStep.card("Choose Watch-only",
                        "After naming it, choose Watch-only. It holds no keys, so nothing on this computer can spend from it.", STAY),
                TourManager.TourStep.card("Paste an xpub or descriptor",
                        "Paste the xpub (zpub) or output descriptor of a BIP84 Native Segwit account, such as another wallet's Deposit or Postmix. Ashigaru checks it before importing.", STAY),
                TourManager.TourStep.card("What it can do",
                        "It shows balances, transactions and fresh receive addresses. With no keys it cannot sign, so it cannot send, mix or swap.", STAY)));
        if(nav.hasWallet()) {
            steps.add(new TourManager.TourStep("walletMenuBtn", "The other way round",
                    "To watch this wallet from Sentinel on your phone, use Pair with Sentinel in this menu.", nav::showWallet));
        }
        steps.add(startNow(nav, "Start now opens the wizard. Have the xpub or descriptor copied."));
        return steps;
    }

    private static List<TourManager.TourStep> mixing(Navigator nav) {
        return List.of(
                new TourManager.TourStep("accountButtonsBox", "Four accounts",
                        "Coins move down this line: Deposit, a Tx0 into Premix, mixes into Postmix. Badbank holds Tx0 change, kept apart from mixed coins.",
                        nav::showWallet),
                new TourManager.TourStep("mixSelectedBtn", "Start with a Tx0",
                        "In Deposit, tick the coins to mix and press Preview Tx0. It splits them into equal outputs for a pool and shows the fees before anything is sent.",
                        () -> nav.showAccount(Account.DEPOSIT)),
                new TourManager.TourStep("startMixBtn", "Start Mixing",
                        "Premix coins wait here for a mix. Start Mixing joins them to the coordinator. Keep Ashigaru open while they mix.",
                        () -> nav.showAccount(Account.PREMIX)),
                new TourManager.TourStep("mixToBtn", "Mix To",
                        "Mixed coins land in Postmix and keep remixing. Mix To sends them on to another wallet after the number of mixes you choose.",
                        () -> nav.showAccount(Account.POSTMIX)),
                new TourManager.TourStep("coordinatorLabel", "The coordinator light",
                        "Shows whether the coordinator can be reached while this wallet can mix. Hover over it for details.",
                        STAY),
                new TourManager.TourStep("badbankBtn", "Badbank",
                        "Tx0 change lands here, kept apart because it links back to the coins you deposited. Spend it with care, or swap it for XMR.",
                        () -> nav.showAccount(Account.BADBANK))
        );
    }

    private static List<TourManager.TourStep> swaps(Navigator nav) {
        return List.of(
                new TourManager.TourStep("swapsEnabled", "Turn swaps on",
                        "Swaps are off until you enable them here. That adds Swap to XMR to every Badbank, and Swaps to Tools. They run on mainnet with real funds, so start small.",
                        () -> nav.showSettings(PreferenceGroup.SWAPS)),
                new TourManager.TourStep("maxSwap", "Maximum swap",
                        "Ashigaru will not swap a coin larger than this.",
                        () -> nav.showSettings(PreferenceGroup.SWAPS)),
                new TourManager.TourStep("nodeCard", "Monero nodes",
                        "Your BTC is released only once these nodes see the maker's XMR locked. Check nodes tests them over Tor. Add your own node to trust only yours.",
                        () -> nav.showSettings(PreferenceGroup.SWAPS)),
                new TourManager.TourStep("swapBtn", "Swap to XMR",
                        "In Badbank, tick one coin and press Swap to XMR. A swap always takes the whole coin, with no change.",
                        () -> nav.showAccount(Account.BADBANK)),
                new TourManager.TourStep("offersBox", "Choose an offer",
                        "Enter the Monero address you are receiving to, then pick an offer. Review offer asks the maker for final terms over Tor, which takes a few minutes. Nothing is locked yet.",
                        () -> nav.showTool(ToolsController.Tool.SWAPS)),
                TourManager.TourStep.card("Review and approve",
                        "The review shows what you send and receive, the network fee and the maker's refund terms. Verify the address matches your receiving wallet address, then approve to publish your BTC lock.",
                        STAY),
                new TourManager.TourStep("swapsTable", "Your swaps",
                        "Every swap and where it stands. Keep Ashigaru running until a swap finishes: if the maker never completes, Ashigaru cancels it and refunds your BTC to Badbank.",
                        () -> nav.showTool(ToolsController.Tool.SWAPS)),
                new TourManager.TourStep("swapLightLabel", "The swap light",
                        "Shows whether the swap engine is running, and how many swaps are unfinished.",
                        STAY)
        );
    }

    private static List<TourManager.TourStep> signVerify(Navigator nav) {
        Runnable signer = () -> nav.showTool(ToolsController.Tool.SIGNER);
        Runnable verifier = () -> nav.showTool(ToolsController.Tool.VERIFIER);
        return List.of(
                new TourManager.TourStep("walletCombo", "Sign with a wallet",
                        "Choose which open wallet signs. Its BIP47 payment code, and the address a verifier recovers, are shown below.", signer),
                new TourManager.TourStep("messageArea", "Write the message",
                        "Type or paste what you want to sign. Leave “Add my payment code” ticked so whoever checks it knows which code to check it against.", signer),
                new TourManager.TourStep("signBtn", "Sign it",
                        "Signing happens on this computer and nothing is sent. Copy the signed message and send it: anyone can check it in Verifier.", signer),
                new TourManager.TourStep("paymentCodeField", "Whose payment code?",
                        "In Verifier, paste the signer's payment code, or look one up by its PayNym handle.", verifier),
                new TourManager.TourStep("signedBlockArea", "Paste what you received",
                        "Paste the whole signed message, from the BEGIN line to the end. You can also enter the message and signature separately.", verifier),
                new TourManager.TourStep("verifyBtn", "Verify",
                        "The result says whether the signature matches that payment code, and lists each check it made.", verifier)
        );
    }

    private static List<TourManager.TourStep> server(Navigator nav) {
        Runnable settings = () -> nav.showSettings(PreferenceGroup.SERVER);
        return List.of(
                new TourManager.TourStep("serverTypeSegmentedButton", "Public or private",
                        "Every connection goes through Tor. A public server, including community Dojos from Dojo Bay, can see the addresses your wallets look up. Your own Electrum server keeps that to you.", settings),
                new TourManager.TourStep("publicElectrumServer", "A public server",
                        "Pick a server here, or Browse Dojo Bay for a community Dojo you trust.", settings),
                new TourManager.TourStep("electrumHost", "Your own server",
                        "Enter your Electrum server's address, often a .onion. Turn on SSL and choose its certificate if it uses one.", settings),
                new TourManager.TourStep("testConnection", "Test Connection",
                        "Tries the server over Tor and shows what it said below. Restart Tor is beside it.", settings),
                new TourManager.TourStep("connectionLabel", "Your connection",
                        "Click it to connect or disconnect, ask Tor for a new identity, or see who learns what.", nav::showWallet),
                new TourManager.TourStep("serverLabel", "Server and block height",
                        "The server you are on and the latest block it reports, green while connected.", STAY)
        );
    }
}
