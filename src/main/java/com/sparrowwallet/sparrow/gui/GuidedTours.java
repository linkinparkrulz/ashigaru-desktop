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

        /** Opens the New / Restore wizard, guided by this tour's notes on each screen */
        void startWalletCreation(WizardGuide.Kind guide);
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
                "Switch between your loaded wallets from this dropdown, at the top of the sidebar."));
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
                "Your connection status. Click it to connect or disconnect, request a new Tor identity, restart Tor, or see who learns what. The server, the coordinator (while a wallet can mix), the block height and the network sit beside it."));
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
                        "Your confirmed balance for the selected account, with its UTXO count and anything pending. The ring on the right shows how much of the whole wallet is private: mixed coins in Postmix, not counting the change left over from "
                                + "spending them, which is linked to that spend.",
                        nav::showWallet),
                new TourManager.TourStep("receiveBtn", "Receive funds",
                        "Generate a fresh receive address and QR code to fund your wallet.",
                        nav::showWallet),
                new TourManager.TourStep("mixSelectedBtn", "Mixing",
                        "Select coins and preview a Tx0, which splits them into equal outputs ready to mix. They then wait in Premix, where Start Mixing sends them "
                                + "to mix. The Mixing tour in Tools → Guided Tour walks through it.",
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
                ? new TourManager.TourStep("walletMenuBtn", title, body, nav::showWallet)
                : new TourManager.TourStep("createWalletBtn", title, body, nav::showWallet);
    }

    /**
     * The one step of a wallet tour: New / Restore, and a button that opens the real wizard with this tour's notes on each of its screens.
     * The wizard's screens are dialogs a box cannot point into, so they explain themselves instead of cards floating over the window.
     */
    private static TourManager.TourStep openWizard(Navigator nav, WizardGuide.Kind kind, String body) {
        return entry(nav, "New / Restore", body + " Open the wizard: each of its screens explains what to do, as you go.")
                .withAction("Open the wizard", () -> nav.startWalletCreation(kind));
    }

    private static List<TourManager.TourStep> createWallet(Navigator nav) {
        return List.of(openWizard(nav, WizardGuide.Kind.CREATE,
                "Every new wallet starts here. Have pen and paper ready for the seed words."));
    }

    private static List<TourManager.TourStep> restoreWallet(Navigator nav) {
        return List.of(openWizard(nav, WizardGuide.Kind.RESTORE,
                "Restoring uses the same button as creating a wallet. Have your seed words and any passphrase on hand."));
    }

    private static List<TourManager.TourStep> watchOnly(Navigator nav) {
        List<TourManager.TourStep> steps = new ArrayList<>();
        if(nav.hasWallet()) {
            steps.add(new TourManager.TourStep("walletMenuBtn", "The other way round",
                    "To watch this wallet from Sentinel on your phone, use Pair with Sentinel in this menu.", nav::showWallet));
        }
        steps.add(openWizard(nav, WizardGuide.Kind.WATCH_ONLY,
                "A watch-only wallet starts from the same button. Have the xpub or descriptor copied."));
        return steps;
    }

    private static List<TourManager.TourStep> mixing(Navigator nav) {
        return List.of(
                new TourManager.TourStep("walletSelector", "Choose the wallet",
                        "Mixing starts from a wallet's Deposit account. Pick the wallet you want to mix here: it needs confirmed coins in Deposit.",
                        nav::showWallet),
                new TourManager.TourStep("accountButtonsBox", "Four accounts",
                        "Coins move down this line: Deposit, a Tx0 into Premix, mixes into Postmix. Badbank holds Tx0 change, kept apart from mixed coins.",
                        nav::showWallet),
                new TourManager.TourStep("mixSelectedBtn", "Start with a Tx0",
                        "In Deposit, tick the coins to mix and press Preview Tx0. It splits them into equal outputs for a pool and shows the fees before anything is sent.",
                        () -> nav.showAccount(Account.DEPOSIT)),
                new TourManager.TourStep("mixSelectedBtn", "Mix safely",
                        "A Tx0 links every coin you tick, so tick only coins you don't mind being linked, such as coins from one source. Badbank is "
                                + "Tx0 change and traceable: never spend it with other coins. Never spend mixed coins together with unmixed ones, and "
                                + "spend as few mixed coins together as you can.",
                        () -> nav.showAccount(Account.DEPOSIT)),
                new TourManager.TourStep("startMixBtn", "Start Mixing",
                        "Premix coins wait here for a mix. Start Mixing joins them to the coordinator. Your coins never leave your wallet: "
                                + "Whirlpool is non-custodial, each mix is a transaction your wallet signs for its own coins, and the coordinator "
                                + "cannot take or move them. Keep Ashigaru open while they mix.",
                        () -> nav.showAccount(Account.PREMIX)),
                new TourManager.TourStep("mixToBtn", "Free remixes, then Mix To",
                        "Mixed coins land in Postmix. Leave them there with Ashigaru running and they keep remixing for free: every remix adds to "
                                + "your privacy, and to everyone else's in Whirlpool. Don't send them back to Deposit after one mix. Mix To sends them "
                                + "on to another wallet once they have had the number of mixes you choose.",
                        () -> nav.showAccount(Account.POSTMIX)),
                new TourManager.TourStep("coordinatorLabel", "The coordinator light",
                        "Shows whether the coordinator can be reached while this wallet can mix. Hover over it for details.",
                        STAY),
                new TourManager.TourStep("badbankBtn", "Badbank",
                        "Badbank is the change left over from your Tx0. It is not private: anyone can trace it back to the coins you deposited. "
                                + "Never spend it together with other coins, least of all mixed ones: that ties them back to you and undoes the mix. "
                                + "Swap it to XMR, mix it in a smaller pool, or spend it on its own.",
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
                        "Your BTC is released only once these nodes see the maker's XMR locked. “Check nodes” tests that these nodes are online over Tor. Add your own node to trust only yours.",
                        () -> nav.showSettings(PreferenceGroup.SWAPS)),
                new TourManager.TourStep("swapBtn", "Swap to XMR",
                        "In Badbank, tick one coin and press Swap to XMR. A swap always takes the whole coin, with no change.",
                        () -> nav.showAccount(Account.BADBANK)),
                new TourManager.TourStep("xmrAddressField", "Your Monero address",
                        "Enter the Monero address you are receiving to. It stays here until you quit Ashigaru, and it is shown again for checking before you approve.",
                        () -> nav.showTool(ToolsController.Tool.SWAPS)),
                new TourManager.TourStep("offersTable", "Choose an offer",
                        "Pick an offer. Review offer asks the maker for final terms over Tor, which takes a few minutes. Nothing is locked yet.",
                        () -> nav.showTool(ToolsController.Tool.SWAPS)),
                new TourManager.TourStep("offersBox", "Review and approve",
                        "The review shows what you send and receive, the network fee and the maker's refund terms. Verify the address matches your receiving wallet address, then approve to publish your BTC lock.",
                        () -> nav.showTool(ToolsController.Tool.SWAPS)),
                new TourManager.TourStep("swapsTable", "Your swaps",
                        "Every swap and where it stands. Keep Ashigaru running until a swap finishes: if the maker never completes, Ashigaru cancels it and refunds your BTC to Badbank.",
                        () -> nav.showTool(ToolsController.Tool.SWAPS)),
                new TourManager.TourStep("swapLightLabel", "The swap light",
                        "Green while the swap engine runs. If a swap is unfinished while the engine is off, the light says how many and turns red. Hover over it for details.",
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
                        "Every connection goes through Tor. A public server from Dojo Bay can see the addresses your wallets look up. Your own Electrum server keeps that to yourself.", settings),
                new TourManager.TourStep("publicElectrumServer", "A verified Dojo",
                        "Browse Dojo Bay for a community Dojo you trust. Its Electrum address is checked directly against the operator's BIP47-signed Dojo over Tor before connecting.", settings),
                new TourManager.TourStep("electrumHost", "Your own server",
                        "Enter your Electrum server's address, often a .onion. Turn on SSL and choose its certificate if it uses one.", settings),
                new TourManager.TourStep("testConnection", "Test Connection",
                        "Tries the server over Tor and shows what it said below. Restart Tor is beside it.", settings),
                new TourManager.TourStep("connectionLabel", "Your connection",
                        "Click it to connect or disconnect, ask Tor for a new identity, or see who learns what.", nav::showWallet),
                new TourManager.TourStep("serverLabel", "Your server",
                        "The server you are on, green while connected.", STAY),
                new TourManager.TourStep("blockHeightLabel", "Block height",
                        "The latest block your server reports. It goes up about every ten minutes; if it stops, the server may be stuck.", STAY)
        );
    }
}
