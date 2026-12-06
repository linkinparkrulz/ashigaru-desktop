package com.sparrowwallet.sparrow;

import com.beust.jcommander.JCommander;
import com.sparrowwallet.drongo.Drongo;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.log.ConsoleEnabledFilter;
import com.sparrowwallet.sparrow.event.RequestConnectEvent;
import com.sparrowwallet.sparrow.instance.InstanceException;
import com.sparrowwallet.sparrow.instance.InstanceList;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.net.PublicElectrumServer;
import com.sparrowwallet.sparrow.net.ServerType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;
import org.slf4j.event.Level;

import java.io.File;
import java.util.List;
import java.util.Locale;

public class AshigaruTerminal {
    //Names the single-instance lock. It was Sparrow Wallet's own id, so a running Sparrow (or anything else holding
    //that lock) made Ashigaru believe it was already open and exit a second after launch, with no window and no message.
    public static final String APP_ID = "org.ashigaru.desktop";
    public static final String APP_NAME = "Ashigaru";
    public static final String APP_VERSION = "1.5.1";
    public static final String APP_VERSION_SUFFIX = "";
    public static final String APP_HOME_PROPERTY = "sparrow.home";
    public static final String NETWORK_ENV_PROPERTY = "SPARROW_NETWORK";

    private static Instance instance;
    private static volatile String retiredLegacyServer;

    public static void main(String[] argv) {
        //On some Linux graphics drivers JavaFX's partial repaints leave changed controls as black boxes (a pressed or hovered button, a
        //label whose text was updated). Repainting the whole window each frame avoids it at little cost on the graphics card. Read when the
        //toolkit starts, so it must be set before then; -Dprism.dirtyopts=true on the command line restores the default.
        //Linux draws with the graphics card, JavaFX's default. Forcing its software renderer (so the round splash could be see-through)
        //cost a full CPU core on the wallet view, with its shadows and spinning mix badges, and was undone. -Dprism.order=sw still
        //chooses it; partial repaints stay on for it, as whole-window ones would cost it the most.
        if(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux") && System.getProperty("prism.dirtyopts") == null
                && !"sw".equals(System.getProperty("prism.order"))) {
            System.setProperty("prism.dirtyopts", "false");
        }

        Args args = new Args();
        JCommander jCommander = JCommander.newBuilder().addObject(args).programName(APP_NAME.toLowerCase(Locale.ROOT)).acceptUnknownOptions(true).build();
        jCommander.parse(argv);
        if(args.help) {
            jCommander.usage();
            System.exit(0);
        }

        if(args.version) {
            System.out.println("Ashigaru Desktop " + APP_VERSION);
            System.exit(0);
        }

        if(args.level != null) {
            Drongo.setRootLogLevel(args.level);
            //The same gate as -Dashigaru.log.console=true; FILE logging already follows the level
            if(args.level == Level.DEBUG || args.level == Level.TRACE) {
                System.setProperty(ConsoleEnabledFilter.PROPERTY, "true");
            }
        }

        if(args.dir != null) {
            System.setProperty(APP_HOME_PROPERTY, args.dir);
            getLogger().info("Using configured Ashigaru home folder of " + args.dir);
        }

        if(args.network != null) {
            if (args.network == Network.RESTART)
                Network.set(Network.TESTNET4);
            else
                Network.set(args.network);
        } else {
            String envNetwork = System.getenv(NETWORK_ENV_PROPERTY);
            if(envNetwork != null) {
                try {
                    Network.set(Network.valueOf(envNetwork.toUpperCase(Locale.ROOT)));
                } catch(Exception e) {
                    getLogger().warn("Invalid " + NETWORK_ENV_PROPERTY + " property: " + envNetwork);
                }
            }
        }

        File testnetFlag = new File(Storage.getSparrowHome(), "network-" + Network.TESTNET.getName());
        if(testnetFlag.exists()) {
            Network.set(Network.TESTNET);
        }


        File testnet4Flag = new File(Storage.getSparrowHome(), "network-" + Network.TESTNET4.getName());
        if(testnet4Flag.exists()) {
            Network.set(Network.TESTNET4);
        }

        File signetFlag = new File(Storage.getSparrowHome(), "network-" + Network.SIGNET.getName());
        if(signetFlag.exists()) {
            Network.set(Network.SIGNET);
        }

        if(Network.get() != Network.MAINNET) {
            getLogger().info("Using " + Network.get() + " configuration");
        }

        if (Config.get().isFirstRun()) {
            setDefaultServer();
        }
        migrateRetiredPublicServer();

        List<String> fileUriArguments = jCommander.getUnknownOptions();

        try {
            instance = new Instance(fileUriArguments);
            instance.acquireLock(); //Exits this process if another instance holds the lock, after handing it any fileUriArguments
        } catch(InstanceException e) {
            getLogger().error("Could not access application lock", e);
        }

        if(!fileUriArguments.isEmpty()) {
            AppServices.parseFileUriArguments(fileUriArguments);
        }

        SLF4JBridgeHandler.removeHandlersForRootLogger();
        SLF4JBridgeHandler.install();

        Interface.set(Interface.DESKTOP);

        try {
            com.sun.javafx.application.LauncherImpl.launchApplication(com.sparrowwallet.sparrow.gui.AshigaruGui.class, SparrowWalletPreloader.class, argv);
        } catch(UnsupportedOperationException e) {
            Drongo.removeRootLogAppender("STDOUT");
            getLogger().error("Unable to launch application", e);
            System.out.println("No display detected. This application has not been built to run on a headless (no display) system.");

            try {
                if(instance != null) {
                    instance.freeLock();
                }
            } catch(InstanceException instanceException) {
                getLogger().error("Unable to free instance lock", e);
            }
        }
    }

    /**
     * What the first run sets up: on mainnet no unsigned default Electrum server is chosen (Tor boots unless the user
     * chose offline, and the user picks a BIP47-verified Dojo from Dojo Bay or enters a private Electrum server); on
     * testnet4 the onion default is configured for development and testing. A mode of OFFLINE is kept as it is and
     * nothing connects, so nothing (not even Tor) reaches the network until the user turns Ashigaru online.
     *
     * @param mode    the mode to set: ONLINE, or OFFLINE when the user had already chosen it
     * @param connect whether to ask for a server connection immediately
     */
    record FirstRunDefaults(Mode mode, ServerType serverType, PublicElectrumServer server, boolean connect) {}

    /** The first run's defaults for this network and the mode already set; null when this network has none */
    static FirstRunDefaults firstRunDefaults(Network network, Mode currentMode) {
        boolean offline = currentMode == Mode.OFFLINE;
        if(network == Network.MAINNET) {
            return new FirstRunDefaults(offline ? Mode.OFFLINE : Mode.ONLINE, ServerType.PUBLIC_ELECTRUM_SERVER, null, false);
        }
        if(network == Network.TESTNET4) {
            //Onion default on testnet4 (AD-32)
            return new FirstRunDefaults(offline ? Mode.OFFLINE : Mode.ONLINE, ServerType.PUBLIC_ELECTRUM_SERVER, PublicElectrumServer.TESTNET4_MEMPOOL_ONION, !offline);
        }
        return null;
    }

    private static void setDefaultServer() {
        FirstRunDefaults defaults = firstRunDefaults(Network.get(), Config.get().getMode());
        if(defaults == null) {
            return;
        }
        if(defaults.mode() != Config.get().getMode()) {
            Config.get().setMode(defaults.mode());
        }
        Config.get().setServerType(defaults.serverType());
        if(defaults.server() != null) {
            Config.get().setPublicElectrumServer(defaults.server().getServer());
        }
        if(defaults.connect()) {
            EventManager.get().post(new RequestConnectEvent());
        } else if(defaults.mode() == Mode.OFFLINE) {
            getLogger().info("First run in offline mode: no server is connected and Tor is not started");
        } else {
            getLogger().info("First run on mainnet: Tor will start without a default server until a verified Dojo or private Electrum server is chosen");
        }
        Config.get().setFirstRun(false);
    }

    /** Whether a saved configuration still points at one of the retired unsigned mainnet default servers */
    static boolean isRetiredMainnetPublicConfig(Network network, ServerType serverType, com.sparrowwallet.sparrow.io.Server publicServer) {
        return network == Network.MAINNET
                && serverType == ServerType.PUBLIC_ELECTRUM_SERVER
                && PublicElectrumServer.isRetiredMainnetServer(publicServer);
    }

    /** Clears a retired unsigned mainnet default server from an existing user's config so they can pick a verified Dojo */
    private static void migrateRetiredPublicServer() {
        Config config = Config.get();
        if(isRetiredMainnetPublicConfig(Network.get(), config.getServerType(), config.getPublicElectrumServer())) {
            String previous = config.getPublicElectrumServer().getDisplayName();
            config.setPublicElectrumServer(null);
            retiredLegacyServer = previous;
            getLogger().info("Retired unsigned default server (" + previous + ") cleared; choose a verified Dojo from Dojo Bay or a private Electrum server");
        }
    }

    /** Returns and clears the name of a retired mainnet default server migrated on this launch, or null */
    public static String consumeRetiredLegacyServer() {
        String previous = retiredLegacyServer;
        retiredLegacyServer = null;
        return previous;
    }

    public static Instance getSparrowInstance() {
        return instance;
    }

    private static Logger getLogger() {
        return LoggerFactory.getLogger(AshigaruTerminal.class);
    }

    public static class Instance extends InstanceList {
        private final List<String> fileUriArguments;

        public Instance(List<String> fileUriArguments) {
            //Always exit a second launch. Two processes share one Tor data directory and one config
            //file: Tor refuses to start against a directory already in use, and the config is written
            //by truncating it in place, so concurrent writers leave it half written and unparseable.
            super(AshigaruTerminal.APP_ID + "." + Network.get(), true);
            this.fileUriArguments = fileUriArguments;
        }

        @Override
        protected void receiveMessageList(List<String> messageList) {
            if(messageList != null && !messageList.isEmpty()) {
                AppServices.parseFileUriArguments(messageList);
                AppServices.openFileUriArguments(null);
            } else {
                //A plain second launch with nothing to open - surface the window already running
                AppServices.raiseActiveWindow();
            }
        }

        @Override
        protected List<String> sendMessageList() {
            return fileUriArguments;
        }

        @Override
        protected void beforeExit() {
            if(fileUriArguments.isEmpty()) {
                getLogger().info("Ashigaru is already running, exiting...");
            } else {
                getLogger().info("Opening files/URIs in already running instance, exiting...");
            }
        }
    }
}
