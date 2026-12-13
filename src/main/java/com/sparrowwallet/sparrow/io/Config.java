package com.sparrowwallet.sparrow.io;

import com.google.gson.*;
import com.sparrowwallet.drongo.BitcoinUnit;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.Mode;
import com.sparrowwallet.sparrow.Theme;
import com.sparrowwallet.sparrow.control.QRDensity;
import com.sparrowwallet.sparrow.net.*;
import com.sparrowwallet.sparrow.wallet.FeeRatesSelection;
import com.sparrowwallet.sparrow.wallet.OptimizationStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.lang.reflect.Type;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static com.sparrowwallet.sparrow.net.PagedBatchRequestBuilder.DEFAULT_PAGE_SIZE;
import static com.sparrowwallet.sparrow.net.TcpTransport.DEFAULT_MAX_TIMEOUT;
import static com.sparrowwallet.sparrow.wallet.WalletUtxosEntry.DUST_ATTACK_THRESHOLD_SATS;

public class Config {
    private static final Logger log = LoggerFactory.getLogger(Config.class);

    public static final String CONFIG_FILENAME = "config";
    private static final String CONFIG_TEMP_FILENAME = CONFIG_FILENAME + ".tmp";

    private Mode mode;
    private BitcoinUnit bitcoinUnit;
    private UnitFormat unitFormat;
    private Server blockExplorer;
    private Server amIExposed;
    private FeeRatesSource feeRatesSource;
    private FeeRatesSelection feeRatesSelection;
    private OptimizationStrategy sendOptimizationStrategy;
    private Currency fiatCurrency;
    private ExchangeSource exchangeSource;
    private boolean loadRecentWallets = true;
    private boolean validateDerivationPaths = true;
    private boolean groupByAddress = true;
    private boolean includeMempoolOutputs = true;
    private boolean notifyNewTransactions = true;
    //Deliberately a new field rather than a reuse of the old checkNewVersions flag: that one was
    //never wired to anything but Gson has been persisting it as true, so reusing it would treat
    //every existing install as having consented to a check it was never asked about.
    //null means not yet asked.
    private Boolean updateCheckConsent;
    private Theme theme;
    private boolean openWalletsInNewWindows = false;
    private boolean hideEmptyUsedAddresses = false;
    private boolean showTransactionHex = true;
    private boolean showLoadingLog = true;
    private boolean showAddressTransactionCount = false;
    private boolean showDeprecatedImportExport = false;
    private boolean signBsmsExports = false;
    private boolean preventSleep = false;
    private boolean tourShown = false;
    //Badbank to XMR swaps through the embedded swap engine, only in builds that include it
    private boolean swapsEnabled = false;
    //Edit nodes turns swaps off. Kept until they are turned back on, so Settings still says so after the page is closed.
    //Volatile: the settings screen writes it and the config flush thread reads it when it writes the file.
    private volatile boolean swapNodesEditing = false;
    //The Tools list shows icons only, leaving the tool the room; null until the user chooses
    private Boolean toolsMenuCollapsed;
    //Developer override: a swap engine library to load instead of the bundled one
    private File swapEngineLibrary;
    //Largest swap the experimental engine will start, in sats, while it is being proven on mainnet
    private long swapMaxSats = 1_000_000L;
    //Monero nodes (onion host:port) ticked for swaps, and the ones the user added themselves
    private List<String> swapMoneroNodes;
    private List<String> swapCustomMoneroNodes;
    private List<File> recentWalletFiles;
    private Integer keyDerivationPeriod;
    private long dustAttackThreshold = DUST_ATTACK_THRESHOLD_SATS;
    private QRDensity qrDensity;
    //Removed with the hardware-wallet and webcam code: hwi, enumerateHwPeriod, hdCapture, mirrorCapture, useZbar, webcamDevice,
    //webcamDeviceId. Gson skips JSON keys that have no field, so an existing config file with them still loads (ConfigLegacyKeysTest);
    //they are left out of the file on the next write.
    private ServerType serverType;
    private Server publicElectrumServer;
    private List<Server> discoveredServers;
    private List<Server> discoveredExplorers;
    private Server coreServer;
    private List<Server> recentCoreServers;
    private CoreAuthType coreAuthType;
    private File coreDataDir;
    private String coreAuth;
    private boolean useLegacyCoreWallet;
    private Server electrumServer;
    private List<Server> recentElectrumServers;
    private File electrumServerCert;
    private boolean useProxy;
    private String proxyServer;
    //The user says the proxy above is a Tor SocksPort: only then may swaps and the XMR price use it (TorRoute)
    private boolean proxyIsTor;
    private boolean autoSwitchProxy = true;
    private int maxServerTimeout = DEFAULT_MAX_TIMEOUT;
    private int maxPageSize = DEFAULT_PAGE_SIZE;
    private boolean isFirstRun = true;
    private boolean usePayNym;
    private boolean sameAppMixing;
    private boolean mempoolFullRbf;
    //The main window's place and size when it was last closed (its size while not maximized), and whether it was maximized
    private Double appX;
    private Double appY;
    private Double appWidth;
    private Double appHeight;
    //Set on the JavaFX thread, read when the config is written on the flush thread
    private volatile boolean appMaximized;

    private static Config INSTANCE;

    //One Gson: adapters are stateless, and building it on every load or flush was wasted work
    private static final Gson GSON = createGson();
    private static final long FLUSH_DELAY_MS = 100;
    //Transient: these are runtime flags, not settings. If they are written to the file, a saved
    //flushScheduled=true stops scheduleFlush from ever arming another write.
    private transient AtomicBoolean configDirty = new AtomicBoolean();
    private transient AtomicBoolean flushScheduled = new AtomicBoolean();
    private static final ScheduledExecutorService CONFIG_FLUSH_EXECUTOR = Executors.newSingleThreadScheduledExecutor(thread -> {
        Thread flushThread = new Thread(thread, "config-flush");
        flushThread.setDaemon(true);
        return flushThread;
    });

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Config config = INSTANCE;
            if(config != null) {
                config.writeRemainingConfig();
            }
        }, "config-flush-shutdown"));
    }

    private static Gson createGson() {
        GsonBuilder gsonBuilder = new GsonBuilder();
        gsonBuilder.registerTypeAdapter(File.class, new FileSerializer());
        gsonBuilder.registerTypeAdapter(File.class, new FileDeserializer());
        gsonBuilder.registerTypeAdapter(Server.class, new ServerSerializer());
        gsonBuilder.registerTypeAdapter(Server.class, new ServerDeserializer());
        return gsonBuilder.setPrettyPrinting().disableHtmlEscaping().create();
    }

    private static File getConfigFile() {
        File sparrowDir = Storage.getSparrowDir();
        return new File(sparrowDir, CONFIG_FILENAME);
    }

    private static Config load() {
        File configFile = getConfigFile();
        if(!configFile.exists()) {
            return new Config();
        }

        try {
            byte[] bytes = Files.readAllBytes(configFile.toPath());
            try {
                Config config = GSON.fromJson(decodeStrict(bytes, StandardCharsets.UTF_8), Config.class);
                if(config != null) {
                    config.resetFlushState();
                    return config;
                }
            } catch(CharacterCodingException e) {
                Config config = GSON.fromJson(decodeStrict(bytes, legacyCharset()), Config.class);
                if(config != null) {
                    //A legacy encoding: rewrite as UTF-8 on the next flush, including the one we schedule now
                    config.resetFlushState();
                    config.configDirty.set(true);
                    config.scheduleFlush();
                    return config;
                }
            }
            //Keep the unreadable file rather than letting the next flush overwrite it - it is the
            //only copy of the user's settings, and a truncated one can still be read by hand
            log.error("Error opening " + configFile.getAbsolutePath() + ": could not parse");
            preserveCorruptConfig(configFile);
        } catch(Exception e) {
            log.error("Error opening " + configFile.getAbsolutePath(), e);
            preserveCorruptConfig(configFile);
        }

        return new Config();
    }

    /** Strict decode: malformed or unmappable input fails, it is not replaced */
    static String decodeStrict(byte[] bytes, Charset charset) throws CharacterCodingException {
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        return decoder.decode(ByteBuffer.wrap(bytes)).toString();
    }

    /**
     * The charset a pre-UTF-8 config was written in: windows-1252 on Windows, otherwise the platform
     * default, except when that default is already UTF-8, in which case windows-1252 (an older Windows
     * config is what a strict UTF-8 decode would have just rejected).
     */
    static Charset legacyCharset() {
        if(System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            return Charset.forName("windows-1252");
        }
        Charset platform = Charset.defaultCharset();
        return platform.equals(StandardCharsets.UTF_8) ? Charset.forName("windows-1252") : platform;
    }

    /** For tests that need to load a fresh config from a temp home */
    static synchronized void resetInstance() {
        INSTANCE = null;
    }

    /**
     * Drop any deserialized flush flags (including from a file written before these fields were
     * transient) and start from a clean, unscheduled state. Called after every successful load;
     * do not rely only on Gson skipping transient fields.
     */
    void resetFlushState() {
        configDirty = new AtomicBoolean(false);
        flushScheduled = new AtomicBoolean(false);
    }

    private static void preserveCorruptConfig(File configFile) {
        String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now());
        File corruptFile = new File(configFile.getParentFile(), CONFIG_FILENAME + ".corrupt-" + stamp);
        if(configFile.renameTo(corruptFile)) {
            log.error("Moved unreadable config to " + corruptFile.getAbsolutePath() + ", starting from defaults");
        } else {
            log.error("Could not move unreadable config aside, starting from defaults");
        }
    }

    public static synchronized Config get() {
        if(INSTANCE == null) {
            INSTANCE = load();
        }

        return INSTANCE;
    }

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        this.mode = mode;
        flush();
    }

    public boolean isFirstRun() {
        return isFirstRun;
    }

    public void setFirstRun(boolean isFirstRun) {
        this.isFirstRun = isFirstRun;
    }

    public boolean isTourShown() {
        return tourShown;
    }

    public void setTourShown(boolean tourShown) {
        this.tourShown = tourShown;
        flush();
    }

    public boolean isToolsMenuCollapsed() {
        return toolsMenuCollapsed == null || toolsMenuCollapsed;
    }

    public void setToolsMenuCollapsed(boolean toolsMenuCollapsed) {
        this.toolsMenuCollapsed = toolsMenuCollapsed;
        flush();
    }

    public boolean isSwapsEnabled() {
        return swapsEnabled;
    }

    public void setSwapsEnabled(boolean swapsEnabled) {
        this.swapsEnabled = swapsEnabled;
        flush();
    }

    /** True after Edit nodes turned swaps off, until the Enable swaps switch is turned back on */
    public boolean isSwapNodesEditing() {
        return swapNodesEditing;
    }

    public void setSwapNodesEditing(boolean swapNodesEditing) {
        this.swapNodesEditing = swapNodesEditing;
        flush();
    }

    public File getSwapEngineLibrary() {
        return swapEngineLibrary;
    }

    public long getSwapMaxSats() {
        return swapMaxSats;
    }

    public void setSwapMaxSats(long swapMaxSats) {
        this.swapMaxSats = swapMaxSats;
        flush();
    }

    /** The ticked nodes, or null when the user has not chosen yet and the defaults apply */
    public List<String> getSwapMoneroNodes() {
        return swapMoneroNodes;
    }

    public void setSwapMoneroNodes(List<String> swapMoneroNodes) {
        this.swapMoneroNodes = swapMoneroNodes;
        flush();
    }

    public List<String> getSwapCustomMoneroNodes() {
        return swapCustomMoneroNodes == null ? List.of() : swapCustomMoneroNodes;
    }

    public void setSwapCustomMoneroNodes(List<String> swapCustomMoneroNodes) {
        this.swapCustomMoneroNodes = swapCustomMoneroNodes;
        flush();
    }

    public BitcoinUnit getBitcoinUnit() {
        return bitcoinUnit;
    }

    public void setBitcoinUnit(BitcoinUnit bitcoinUnit) {
        this.bitcoinUnit = bitcoinUnit;
        flush();
    }

    public UnitFormat getUnitFormat() {
        return unitFormat;
    }

    public void setUnitFormat(UnitFormat unitFormat) {
        this.unitFormat = unitFormat;
        flush();
    }

    public boolean isBlockExplorerDisabled() {
        return BlockExplorer.NONE.getServer().equals(blockExplorer);
    }

    public Server getBlockExplorer() {
        return blockExplorer;
    }

    public void setBlockExplorer(Server blockExplorer) {
        this.blockExplorer = blockExplorer;
        flush();
    }

    public boolean isAmIExposedDisabled() {
        return AmIExposed.NONE.getServer().equals(amIExposed);
    }

    public Server getAmIExposed() {
        return amIExposed;
    }

    public void setAmIExposed(Server amIExposed) {
        this.amIExposed = amIExposed;
        flush();
    }

    public FeeRatesSource getFeeRatesSource() {
        return feeRatesSource;
    }

    public void setFeeRatesSource(FeeRatesSource feeRatesSource) {
        this.feeRatesSource = feeRatesSource;
        flush();
    }

    public FeeRatesSelection getFeeRatesSelection() {
        return feeRatesSelection;
    }

    public void setFeeRatesSelection(FeeRatesSelection feeRatesSelection) {
        this.feeRatesSelection = feeRatesSelection;
        flush();
    }

    public OptimizationStrategy getSendOptimizationStrategy() {
        return sendOptimizationStrategy;
    }

    public void setSendOptimizationStrategy(OptimizationStrategy sendOptimizationStrategy) {
        this.sendOptimizationStrategy = sendOptimizationStrategy;
        flush();
    }

    public Currency getFiatCurrency() {
        return fiatCurrency;
    }

    public void setFiatCurrency(Currency fiatCurrency) {
        this.fiatCurrency = fiatCurrency;
        flush();
    }

    public boolean isFetchRates() {
        return getExchangeSource() != ExchangeSource.NONE;
    }

    public ExchangeSource getExchangeSource() {
        return exchangeSource;
    }

    public void setExchangeSource(ExchangeSource exchangeSource) {
        this.exchangeSource = exchangeSource;
        flush();
    }

    public boolean isLoadRecentWallets() {
        return loadRecentWallets;
    }

    public void setLoadRecentWallets(boolean loadRecentWallets) {
        this.loadRecentWallets = loadRecentWallets;
        flush();
    }

    public boolean isValidateDerivationPaths() {
        return validateDerivationPaths;
    }

    public void setValidateDerivationPaths(boolean validateDerivationPaths) {
        this.validateDerivationPaths = validateDerivationPaths;
        flush();
    }

    public boolean isGroupByAddress() {
        return groupByAddress;
    }

    public void setGroupByAddress(boolean groupByAddress) {
        this.groupByAddress = groupByAddress;
        flush();
    }

    public boolean isIncludeMempoolOutputs() {
        return includeMempoolOutputs;
    }

    public void setIncludeMempoolOutputs(boolean includeMempoolOutputs) {
        this.includeMempoolOutputs = includeMempoolOutputs;
        flush();
    }

    public boolean isNotifyNewTransactions() {
        return notifyNewTransactions;
    }

    public void setNotifyNewTransactions(boolean notifyNewTransactions) {
        this.notifyNewTransactions = notifyNewTransactions;
        flush();
    }

    /** True only once the user has actively agreed to the check. */
    public boolean isUpdateCheckEnabled() {
        return Boolean.TRUE.equals(updateCheckConsent);
    }

    /** False until the user has answered either way, which is what triggers the first-run prompt. */
    public boolean isUpdateCheckAnswered() {
        return updateCheckConsent != null;
    }

    public void setUpdateCheckConsent(Boolean updateCheckConsent) {
        this.updateCheckConsent = updateCheckConsent;
        flush();
    }

    public Theme getTheme() {
        return theme;
    }

    public void setTheme(Theme theme) {
        this.theme = theme;
        flush();
    }

    public boolean isOpenWalletsInNewWindows() {
        return openWalletsInNewWindows;
    }

    public void setOpenWalletsInNewWindows(boolean openWalletsInNewWindows) {
        this.openWalletsInNewWindows = openWalletsInNewWindows;
        flush();
    }

    public boolean isHideEmptyUsedAddresses() {
        return hideEmptyUsedAddresses;
    }

    public void setHideEmptyUsedAddresses(boolean hideEmptyUsedAddresses) {
        this.hideEmptyUsedAddresses = hideEmptyUsedAddresses;
        flush();
    }

    public boolean isShowTransactionHex() {
        return showTransactionHex;
    }

    public void setShowTransactionHex(boolean showTransactionHex) {
        this.showTransactionHex = showTransactionHex;
        flush();
    }

    public boolean isShowLoadingLog() {
        return showLoadingLog;
    }

    public void setShowLoadingLog(boolean showLoadingLog) {
        this.showLoadingLog = showLoadingLog;
        flush();
    }

    public boolean isShowAddressTransactionCount() {
        return showAddressTransactionCount;
    }

    public void setShowAddressTransactionCount(boolean showAddressTransactionCount) {
        this.showAddressTransactionCount = showAddressTransactionCount;
        flush();
    }

    public boolean isShowDeprecatedImportExport() {
        return showDeprecatedImportExport;
    }

    public void setShowDeprecatedImportExport(boolean showDeprecatedImportExport) {
        this.showDeprecatedImportExport = showDeprecatedImportExport;
        flush();
    }

    public boolean isSignBsmsExports() {
        return signBsmsExports;
    }

    public void setSignBsmsExports(boolean signBsmsExports) {
        this.signBsmsExports = signBsmsExports;
        flush();
    }

    public boolean isPreventSleep() {
        return preventSleep;
    }

    public void setPreventSleep(boolean preventSleep) {
        this.preventSleep = preventSleep;
    }

    public List<File> getRecentWalletFiles() {
        return recentWalletFiles;
    }

    public void setRecentWalletFiles(List<File> recentWalletFiles) {
        this.recentWalletFiles = recentWalletFiles;
        flush();
    }

    public Integer getKeyDerivationPeriod() {
        return keyDerivationPeriod;
    }

    public void setKeyDerivationPeriod(Integer keyDerivationPeriod) {
        this.keyDerivationPeriod = keyDerivationPeriod;
        flush();
    }

    public long getDustAttackThreshold() {
        return dustAttackThreshold;
    }

    public QRDensity getQrDensity() {
        return qrDensity == null ? QRDensity.NORMAL : qrDensity;
    }

    public void setQrDensity(QRDensity qrDensity) {
        this.qrDensity = qrDensity;
        flush();
    }

    public ServerType getServerType() {
        return serverType;
    }

    public void setServerType(ServerType serverType) {
        this.serverType = serverType;
        flush();
    }

    public boolean hasServer() {
        return getServer() != null;
    }

    public Server getServer() {
        return getServerType() == ServerType.BITCOIN_CORE ? getCoreServer() : (getServerType() == ServerType.PUBLIC_ELECTRUM_SERVER ? getPublicElectrumServer() : getElectrumServer());
    }

    public String getServerDisplayName() {
        return getServer() == null ? "server" : getServer().getDisplayName();
    }

    public boolean requiresInternalTor() {
        if(isUseProxy()) {
            return false;
        }

        return requiresTor();
    }

    public boolean requiresTor() {
        return true;
    }

    public Server getPublicElectrumServer() {
        return publicElectrumServer;
    }

    public void setPublicElectrumServer(Server publicElectrumServer) {
        this.publicElectrumServer = publicElectrumServer;
        flush();
    }

    public List<Server> getDiscoveredServers() {
        return discoveredServers == null ? new ArrayList<>() : discoveredServers;
    }

    public boolean addDiscoveredServer(Server discoveredServer) {
        if(discoveredServers == null) {
            discoveredServers = new ArrayList<>();
        }

        if(!discoveredServers.contains(discoveredServer)) {
            discoveredServers.add(discoveredServer);
            flush();
            return true;
        }

        return false;
    }

    /**
     * Clears all discovered Dojo Electrum servers and block explorers. Discovered listings are
     * ephemeral — wiped on shutdown (and on startup) so the list is always freshly re-verified by
     * discovery and stale/removed dojos never linger.
     */
    public void clearDiscoveredServers() {
        discoveredServers = null;
        discoveredExplorers = null;
        flush();
    }

    public List<Server> getDiscoveredExplorers() {
        return discoveredExplorers == null ? new ArrayList<>() : discoveredExplorers;
    }

    public boolean addDiscoveredExplorer(Server discoveredExplorer) {
        if(discoveredExplorers == null) {
            discoveredExplorers = new ArrayList<>();
        }

        if(!discoveredExplorers.contains(discoveredExplorer)) {
            discoveredExplorers.add(discoveredExplorer);
            flush();
            return true;
        }

        return false;
    }

    public Server getCoreServer() {
        return coreServer;
    }

    public void setCoreServer(Server coreServer) {
        this.coreServer = coreServer;
        flush();
    }

    public List<Server> getRecentCoreServers() {
        return recentCoreServers == null ? new ArrayList<>() : recentCoreServers;
    }

    public boolean addRecentCoreServer(Server coreServer) {
        if(recentCoreServers == null) {
            recentCoreServers = new ArrayList<>();
        }

        int index = getRecentCoreServers().indexOf(coreServer);
        if(index < 0) {
            recentCoreServers.removeIf(server -> server.getHost().equals(coreServer.getHost()) && server.getAlias() == null);
            recentCoreServers.add(coreServer);
            flush();
            return true;
        }

        return false;
    }

    public void removeRecentCoreServer(Server server) {
        int index = getRecentCoreServers().indexOf(server);
        if(index >= 0) {
            recentCoreServers.remove(index);
            flush();
        }
    }

    public void setCoreServerAlias(Server server) {
        int index = getRecentCoreServers().indexOf(server);
        if(index >= 0) {
            recentCoreServers.set(index, server);
            flush();
        }
    }

    public CoreAuthType getCoreAuthType() {
        return coreAuthType;
    }

    public void setCoreAuthType(CoreAuthType coreAuthType) {
        this.coreAuthType = coreAuthType;
        flush();
    }

    public File getCoreDataDir() {
        return coreDataDir;
    }

    public void setCoreDataDir(File coreDataDir) {
        this.coreDataDir = coreDataDir;
        flush();
    }

    public String getCoreAuth() {
        return coreAuth;
    }

    public void setCoreAuth(String coreAuth) {
        this.coreAuth = coreAuth;
        flush();
    }

    public boolean isUseLegacyCoreWallet() {
        return useLegacyCoreWallet;
    }

    public void setUseLegacyCoreWallet(boolean useLegacyCoreWallet) {
        this.useLegacyCoreWallet = useLegacyCoreWallet;
        flush();
    }

    public Server getElectrumServer() {
        return electrumServer;
    }

    public void setElectrumServer(Server electrumServer) {
        this.electrumServer = electrumServer;
        flush();
    }

    public List<Server> getRecentElectrumServers() {
        return recentElectrumServers == null ? new ArrayList<>() : recentElectrumServers;
    }

    public boolean addRecentServer() {
        if(serverType == ServerType.BITCOIN_CORE && coreServer != null) {
            return addRecentCoreServer(coreServer);
        } else if(serverType == ServerType.ELECTRUM_SERVER && electrumServer != null) {
            return addRecentElectrumServer(electrumServer);
        }

        return false;
    }

    public boolean addRecentElectrumServer(Server electrumServer) {
        if(recentElectrumServers == null) {
            recentElectrumServers = new ArrayList<>();
        }

        int index = getRecentElectrumServers().indexOf(electrumServer);
        if(index < 0) {
            recentElectrumServers.removeIf(server -> server.getHost().equals(electrumServer.getHost()) && server.getAlias() == null);
            recentElectrumServers.add(electrumServer);
            flush();

            return true;
        }

        return false;
    }

    public void removeRecentElectrumServer(Server server) {
        int index = getRecentElectrumServers().indexOf(server);
        if(index >= 0) {
            recentElectrumServers.remove(index);
            flush();
        }
    }

    /**
     * Renames a saved Electrum server (servers are matched by url). The server in use takes the new name too when it is the same
     * one, so the name shown for the connection changes at once, without reconnecting.
     */
    public void setElectrumServerAlias(Server server) {
        boolean changed = false;
        int index = getRecentElectrumServers().indexOf(server);
        if(index >= 0) {
            recentElectrumServers.set(index, server);
            changed = true;
        }
        if(electrumServer != null && electrumServer.equals(server)) {
            electrumServer = server;
            changed = true;
        }
        if(changed) {
            flush();
        }
    }

    public File getElectrumServerCert() {
        return electrumServerCert;
    }

    public void setElectrumServerCert(File electrumServerCert) {
        this.electrumServerCert = electrumServerCert;
        flush();
    }

    public boolean isUseProxy() {
        return useProxy;
    }

    public void setUseProxy(boolean useProxy) {
        this.useProxy = useProxy;
        flush();
    }

    public String getProxyServer() {
        return proxyServer;
    }

    public boolean isProxyIsTor() {
        return proxyIsTor;
    }

    public void setProxyIsTor(boolean proxyIsTor) {
        this.proxyIsTor = proxyIsTor;
        flush();
    }

    public void setProxyServer(String proxyServer) {
        this.proxyServer = proxyServer;
        flush();
    }

    public boolean isAutoSwitchProxy() {
        return autoSwitchProxy;
    }

    public void setAutoSwitchProxy(boolean autoSwitchProxy) {
        this.autoSwitchProxy = autoSwitchProxy;
        flush();
    }

    public int getMaxServerTimeout() {
        return maxServerTimeout;
    }

    public int getMaxPageSize() {
        return maxPageSize;
    }

    public boolean isUsePayNym() {
        return usePayNym;
    }

    public void setUsePayNym(boolean usePayNym) {
        this.usePayNym = usePayNym;
        flush();
    }

    public boolean isSameAppMixing() {
        return sameAppMixing;
    }

    public void setSameAppMixing(boolean sameAppMixing) {
        this.sameAppMixing = sameAppMixing;
        flush();
    }

    public boolean isMempoolFullRbf() {
        return mempoolFullRbf;
    }

    public void setMempoolFullRbf(boolean mempoolFullRbf) {
        this.mempoolFullRbf = mempoolFullRbf;
        flush();
    }

    public Double getAppWidth() {
        return appWidth;
    }

    public void setAppWidth(Double appWidth) {
        this.appWidth = appWidth;
        flush();
    }

    public Double getAppHeight() {
        return appHeight;
    }

    public void setAppHeight(Double appHeight) {
        this.appHeight = appHeight;
        flush();
    }

    public Double getAppX() {
        return appX;
    }

    public Double getAppY() {
        return appY;
    }

    /**
     * The main window's place and size, set together so they are written as one. A window that was never shown reports
     * NaN for all four, and JSON has no NaN: such bounds are ignored, keeping the last real ones.
     */
    public void setAppBounds(double x, double y, double width, double height) {
        if(!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(width) || !Double.isFinite(height)) {
            return;
        }
        this.appX = x;
        this.appY = y;
        this.appWidth = width;
        this.appHeight = height;
        flush();
    }

    public boolean isAppMaximized() {
        return appMaximized;
    }

    public void setAppMaximized(boolean appMaximized) {
        this.appMaximized = appMaximized;
        flush();
    }

    /** Marks the in-memory config dirty and coalesces a write onto a short delay, so a burst of setters is one file write */
    private void flush() {
        configDirty.set(true);
        scheduleFlush();
    }

    private void scheduleFlush() {
        if(flushScheduled.compareAndSet(false, true)) {
            CONFIG_FLUSH_EXECUTOR.schedule(this::writeConfigIfDirty, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    private synchronized void writeConfigIfDirty() {
        flushScheduled.set(false);
        if(!configDirty.getAndSet(false)) {
            return;
        }
        try {
            writeConfig();
        } finally {
            if(configDirty.get()) {
                scheduleFlush();
            }
        }
    }

    /** On exit, keep writing until a write starts with no further setters, so a delayed flush is not lost */
    synchronized void writeRemainingConfig() {
        flushScheduled.set(false);
        while(configDirty.getAndSet(false)) {
            writeConfig();
        }
    }

    /**
     * Writes the config by building it alongside the real file and moving it into place, so that a
     * crash or a second process writing at the same time leaves either the whole previous file or
     * the whole new one. Writing directly truncates the file before the first byte is written, which
     * is how a half-written config that no longer parses comes about.
     */
    private void writeConfig() {
        File configFile = getConfigFile();
        File tempFile = new File(configFile.getParentFile(), CONFIG_TEMP_FILENAME);
        try {
            //createOwnerOnlyFile fails if the path already exists, so clear anything a previous run left
            Files.deleteIfExists(tempFile.toPath());
            Storage.createOwnerOnlyFile(tempFile);

            try(Writer writer = new OutputStreamWriter(new FileOutputStream(tempFile), StandardCharsets.UTF_8)) {
                GSON.toJson(this, writer);
                writer.flush();
            }

            try {
                Files.move(tempFile.toPath(), configFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch(AtomicMoveNotSupportedException e) {
                //Not every filesystem can do this; a plain replace is still better than truncating in place
                Files.move(tempFile.toPath(), configFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch(IOException e) {
            log.error("Error writing " + configFile.getAbsolutePath(), e);
        } catch(RuntimeException e) {
            //A value Gson cannot write (such as NaN). The previous file is untouched; drop the partial temp file and
            //keep going, so neither the flush thread nor the shutdown hook dies on it
            log.error("Error writing " + configFile.getAbsolutePath(), e);
            try {
                Files.deleteIfExists(tempFile.toPath());
            } catch(IOException ignored) {
                //Cleared before the next write anyway
            }
        }
    }

    private static class FileSerializer implements JsonSerializer<File> {
        @Override
        public JsonElement serialize(File src, Type typeOfSrc, JsonSerializationContext context) {
            return new JsonPrimitive(src.getAbsolutePath());
        }
    }

    private static class FileDeserializer implements JsonDeserializer<File> {
        @Override
        public File deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            return new File(json.getAsJsonPrimitive().getAsString());
        }
    }

    private static class ServerSerializer implements JsonSerializer<Server> {
        @Override
        public JsonElement serialize(Server src, Type typeOfSrc, JsonSerializationContext context) {
            return new JsonPrimitive(src.toString());
        }
    }

    private static class ServerDeserializer implements JsonDeserializer<Server> {
        @Override
        public Server deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            return Server.fromString(json.getAsJsonPrimitive().getAsString());
        }
    }
}
