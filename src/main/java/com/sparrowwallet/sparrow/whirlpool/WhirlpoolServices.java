package com.sparrowwallet.sparrow.whirlpool;

import com.google.common.eventbus.Subscribe;
import com.google.common.net.HostAndPort;
import com.samourai.whirlpool.client.wallet.WhirlpoolEventService;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.MixConfig;
import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.WalletTabData;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.Storage;
import javafx.application.Platform;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.stage.Window;
import javafx.util.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import static com.sparrowwallet.sparrow.AppServices.getTorProxy;

public class WhirlpoolServices {
    private static final Logger log = LoggerFactory.getLogger(WhirlpoolServices.class);

    private final Map<String, Whirlpool> whirlpoolMap = new HashMap<>();

    //Wallets whose mix to wallet was still being reopened on launch when they started, so the warning waits until then
    private final Set<String> deferredMixToWarnings = new LinkedHashSet<>();

    public Whirlpool getWhirlpool(Wallet wallet) {
        Wallet masterWallet = wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
        for (Map.Entry<Wallet, Storage> entry : AppServices.get().getOpenWallets().entrySet()) {
            if (entry.getKey() == masterWallet) {
                return whirlpoolMap.get(entry.getValue().getWalletId(entry.getKey()));
            }
        }

        return null;
    }

    public Whirlpool getWhirlpool(String walletId) {
        Whirlpool whirlpool = whirlpoolMap.get(walletId);
        if (whirlpool == null) {
            HostAndPort torProxy = getTorProxy();
            whirlpool = new Whirlpool(Network.get(), torProxy);
            whirlpoolMap.put(walletId, whirlpool);
        } else if (!whirlpool.isStarted()) {
            HostAndPort torProxy = getTorProxy();
            if (!Objects.equals(whirlpool.getTorProxy(), torProxy)) {
                whirlpool.setTorProxy(getTorProxy());
            }
        }

        return whirlpool;
    }

    private void bindDebugAccelerator() {
        List<Window> windows = whirlpoolMap.keySet().stream().map(walletId -> AppServices.get().getWindowForWallet(walletId)).filter(Objects::nonNull).distinct().collect(Collectors.toList());
        for (Window window : windows) {
            KeyCombination keyCombination = new KeyCodeCombination(KeyCode.W, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN, KeyCombination.ALT_DOWN);
            if (window.getScene() != null && !window.getScene().getAccelerators().containsKey(keyCombination)) {
                window.getScene().getAccelerators().put(keyCombination, () -> {
                    for (Whirlpool whirlpool : whirlpoolMap.values()) {
                        whirlpool.logDebug();
                    }
                });
            }
        }
    }

    private void startAllWhirlpool() {
        for (Map.Entry<String, Whirlpool> entry : whirlpoolMap.entrySet().stream().filter(entry -> entry.getValue().hasWallet() && !entry.getValue().isStarted()).collect(Collectors.toList())) {
            Wallet wallet = AppServices.get().getWallet(entry.getKey());
            if (wallet == null) {
                // Wallet is still loading (not yet registered) - it will be started on the next
                // connection event once it is fully open.
                continue;
            }
            Whirlpool whirlpool = entry.getValue();
            startWhirlpool(wallet, whirlpool, false);
        }
    }

    public void startWhirlpool(Wallet wallet, Whirlpool whirlpool, boolean notifyIfMixToMissing) {
        if (wallet == null) {
            return;
        }
        if (wallet.getMasterMixConfig().getMixOnStartup() != Boolean.FALSE) {
            HostAndPort torProxy = getTorProxy();
            if (torProxy == null) {
                //Whirlpool is only reached at its onion address: no Tor, no start (and never the clearnet coordinator). A later connection event retries.
                log.warn("Whirlpool not started: " + Whirlpool.TorRequiredHttpClientService.NO_TOR);
                EventManager.get().post(new StatusEvent("Whirlpool not started: Tor is not running"));
                return;
            }
            if (!Objects.equals(whirlpool.getTorProxy(), torProxy)) {
                whirlpool.setTorProxy(getTorProxy());
            }

            try {
                String mixToWalletId = getWhirlpoolMixToWalletId(wallet.getMasterMixConfig());
                whirlpool.setMixToWallet(mixToWalletId, wallet.getMasterMixConfig().getMinMixes());
            } catch (NoSuchElementException e) {
                if (notifyIfMixToMissing) {
                    AppServices.showWarningDialog("Mix to wallet not open", wallet.getMasterName() + " is configured to mix to " + wallet.getMasterMixConfig().getMixToWalletName() + ", but this wallet is not open. Mix to wallets are required to be open to avoid address reuse.");
                }
            }

            if (wallet.getMasterMixConfig() != null) {
                whirlpool.setPostmixIndexRange(wallet.getMasterMixConfig().getIndexRange());
            }

            Whirlpool.StartupService startupService = whirlpool.createStartupService();
            if (whirlpool.getStartupServiceDelay() != null) {
                startupService.setDelay(whirlpool.getStartupServiceDelay());
                whirlpool.setStartupServiceDelay(null);
            }

            startupService.setPeriod(Duration.minutes(2));
            startupService.setOnSucceeded(workerStateEvent -> {
                CoordinatorStatus.get().startupSucceeded();
                startupService.cancel();
            });
            startupService.setOnFailed(workerStateEvent -> {
                CoordinatorStatus.get().startupFailed();
                Throwable exception = workerStateEvent.getSource().getException();
                while (exception.getCause() != null) {
                    exception = exception.getCause();
                }
                if (exception instanceof TimeoutException || exception instanceof SocketTimeoutException) {
                    EventManager.get().post(new StatusEvent("Could not connect to the Whirlpool server, will retry soon\u2026"));
                    if (torProxy != null) {
                        whirlpool.refreshTorCircuits();
                    }
                    log.error("Error connecting to Whirlpool server: " + exception.getMessage());
                } else {
                    log.error("Failed to start Whirlpool", workerStateEvent.getSource().getException());
                }
            });
            startupService.start();
        }
    }

    /** Whether any open wallet has Whirlpool started, for the top bar's coordinator light */
    public boolean anyStarted() {
        return whirlpoolMap.values().stream().anyMatch(Whirlpool::isStarted);
    }

    public boolean anyStarting() {
        return whirlpoolMap.values().stream().anyMatch(Whirlpool::isStarting);
    }

    private void stopAllWhirlpool() {
        for (Whirlpool whirlpool : whirlpoolMap.values().stream().filter(Whirlpool::isStarted).collect(Collectors.toList())) {
            stopWhirlpool(whirlpool, false);
        }
    }

    public void stopWhirlpool(Whirlpool whirlpool, boolean notifyOnFailure) {
        Whirlpool.ShutdownService shutdownService = new Whirlpool.ShutdownService(whirlpool);
        shutdownService.setOnFailed(workerStateEvent -> {
            log.error("Failed to stop whirlpool", workerStateEvent.getSource().getException());
            if (notifyOnFailure) {
                AppServices.showErrorDialog("Failed to stop whirlpool", workerStateEvent.getSource().getException().getMessage());
            }
        });
        shutdownService.start();
    }

    /**
     * Once wallets have been reopened on launch, warns about any whose mix to wallet still did not open.
     */
    public void showDeferredMixToWarnings() {
        Platform.runLater(() -> {
            List<String> walletIds = new ArrayList<>(deferredMixToWarnings);
            deferredMixToWarnings.clear();
            for (String walletId : walletIds) {
                Wallet wallet = AppServices.get().getWallet(walletId);
                if (wallet == null || wallet.getMasterMixConfig() == null || wallet.getMasterMixConfig().getMixOnStartup() == Boolean.FALSE) {
                    continue;
                }

                try {
                    getWhirlpoolMixToWalletId(wallet.getMasterMixConfig());
                } catch (NoSuchElementException e) {
                    AppServices.showWarningDialog("Mix to wallet not open", wallet.getMasterName() + " is configured to mix to " + wallet.getMasterMixConfig().getMixToWalletName() + ", but this wallet is not open. Mix to wallets are required to be open to avoid address reuse.");
                }
            }
        });
    }

    public String getWhirlpoolMixToWalletId(MixConfig mixConfig) {
        if (mixConfig == null || mixConfig.getMixToWalletFile() == null || mixConfig.getMixToWalletName() == null) {
            return null;
        }

        return AppServices.get().getOpenWallets().entrySet().stream()
                .filter(entry -> entry.getValue().getWalletFile().equals(mixConfig.getMixToWalletFile()) && entry.getKey().getName().equals(mixConfig.getMixToWalletName()))
                .map(entry -> entry.getValue().getWalletId(entry.getKey()))
                .findFirst().orElseThrow();
    }

    public Whirlpool getWhirlpoolForMixToWallet(String walletId) {
        return whirlpoolMap.values().stream().filter(whirlpool -> walletId.equals(whirlpool.getMixToWalletId())).findFirst().orElse(null);
    }

    public static boolean canWalletMix(Wallet wallet) {
        return Whirlpool.WHIRLPOOL_NETWORKS.contains(Network.get())
                && wallet.getScriptType() != ScriptType.P2TR    //Taproot not yet supported
                && wallet.getKeystores().size() == 1
                && wallet.getKeystores().get(0).hasSeed()
                && wallet.getKeystores().get(0).getSeed().getType() == DeterministicSeed.Type.BIP39
                && wallet.getStandardAccountType() != null
                && StandardAccount.isMixableAccount(wallet.getStandardAccountType());
    }

    public static boolean canWatchPostmix(Wallet wallet) {
        return Whirlpool.WHIRLPOOL_NETWORKS.contains(Network.get())
                && wallet.getScriptType() != ScriptType.P2TR    //Taproot not yet supported
                && wallet.getKeystores().size() == 1;
    }

    public static List<Wallet> prepareWhirlpoolWallet(Wallet decryptedWallet, String walletId, Storage storage) {
        Whirlpool whirlpool = AppServices.getWhirlpoolServices().getWhirlpool(walletId);
        whirlpool.setScode(decryptedWallet.getMasterMixConfig().getScode());
        whirlpool.setHDWallet(walletId, decryptedWallet);
        whirlpool.setResyncMixesDone(true);

        List<Wallet> childWallets = new ArrayList<>();
        for (StandardAccount whirlpoolAccount : StandardAccount.WHIRLPOOL_ACCOUNTS) {
            if (decryptedWallet.getChildWallet(whirlpoolAccount) == null) {
                Wallet childWallet = decryptedWallet.addChildWallet(whirlpoolAccount);
                childWallets.add(childWallet);
                EventManager.get().post(new ChildWalletsAddedEvent(storage, decryptedWallet, childWallet));
            }
        }

        return childWallets;
    }

    @Subscribe
    public void newConnection(ConnectionEvent event) {
        Platform.runLater(() -> {
            startAllWhirlpool();
            bindDebugAccelerator();
        });
    }

    @Subscribe
    public void disconnection(DisconnectionEvent event) {
        Platform.runLater(() -> {
            //Cancel any scheduled attempts to try reconnect
            whirlpoolMap.values().stream().filter(whirlpool -> whirlpool.getStartupService() != null).forEach(whirlpool -> whirlpool.getStartupService().cancel());
            stopAllWhirlpool();
        });
    }

    @Subscribe
    public void newBlock(NewBlockEvent event) {
        Platform.runLater(() -> {
            for (Whirlpool whirlpool : whirlpoolMap.values()) {
                whirlpool.checkIfMixing();
            }
        });
    }

    @Subscribe
    public void walletOpened(WalletOpenedEvent event) {
        Platform.runLater(() -> {
            String walletId = event.getStorage().getWalletId(event.getWallet());
            Whirlpool whirlpool = whirlpoolMap.get(walletId);
            if (whirlpool != null && !whirlpool.isStarted() && AppServices.isConnected()) {
                //When reopening on launch the mix to wallet may simply not have opened yet, and is wired up when it does
                MixConfig mixConfig = event.getWallet().getMasterMixConfig();
                boolean mixToReopening = mixConfig != null && AppServices.isReopeningWalletFile(mixConfig.getMixToWalletFile());
                if (mixToReopening) {
                    deferredMixToWarnings.add(walletId);
                }
                startWhirlpool(event.getWallet(), whirlpool, !mixToReopening);
            }

            Whirlpool mixFromWhirlpool = whirlpoolMap.entrySet().stream()
                    .filter(entry -> {
                        Wallet w = AppServices.get().getWallet(entry.getKey());
                        if (w == null) return false;
                        MixConfig mixConfig = w.getMasterMixConfig();
                        return event.getStorage().getWalletFile().equals(mixConfig.getMixToWalletFile()) && event.getWallet().getName().equals(mixConfig.getMixToWalletName());
                    })
                    .map(Map.Entry::getValue).findFirst().orElse(null);

            if (mixFromWhirlpool != null) {
                Wallet mixFromWallet = AppServices.get().getWallet(mixFromWhirlpool.getWalletId());
                mixFromWhirlpool.setMixToWallet(walletId, mixFromWallet != null ? mixFromWallet.getMasterMixConfig().getMinMixes() : 0);
                if (mixFromWhirlpool.isStarted()) {
                    //Will automatically restart
                    stopWhirlpool(mixFromWhirlpool, false);
                }
            }
        });
    }

    /**
     * Stops and removes the Whirlpool engine for a wallet that has been permanently deleted,
     * and unlinks it from any wallet configured to mix into it. Ashigaru's single-window UI
     * doesn't post WalletTabsClosedEvent (that's only wired up by the legacy tabbed AppController
     * UI), so wallet deletion needs to call this directly instead of relying on walletTabsClosed.
     */
    public void closeWallet(String walletId) {
        Platform.runLater(() -> {
            Whirlpool whirlpool = whirlpoolMap.remove(walletId);
            if (whirlpool != null) {
                if (whirlpool.isStarted()) {
                    Whirlpool.ShutdownService shutdownService = new Whirlpool.ShutdownService(whirlpool);
                    shutdownService.setOnSucceeded(workerStateEvent -> {
                        WhirlpoolEventService.getInstance().unregister(whirlpool);
                        //The wallet is closed: its seed has no reason to stay in memory
                        whirlpool.clearHDWallet();
                    });
                    shutdownService.setOnFailed(workerStateEvent -> {
                        log.error("Failed to shutdown whirlpool", workerStateEvent.getSource().getException());
                        WhirlpoolEventService.getInstance().unregister(whirlpool);
                        //The wallet is closed: its seed has no reason to stay in memory
                        whirlpool.clearHDWallet();
                    });
                    shutdownService.start();
                } else {
                    //Ensure http clients are shutdown
                    whirlpool.shutdown();
                    WhirlpoolEventService.getInstance().unregister(whirlpool);
                    //The wallet is closed: its seed has no reason to stay in memory
                    whirlpool.clearHDWallet();
                }
            }

            Whirlpool mixToWhirlpool = getWhirlpoolForMixToWallet(walletId);
            if (mixToWhirlpool != null && !walletId.equals(mixToWhirlpool.getWalletId())) {
                mixToWhirlpool.setMixToWallet(null, null);
                if (mixToWhirlpool.isStarted()) {
                    //Will automatically restart
                    stopWhirlpool(mixToWhirlpool, false);
                }
            }
        });
    }

    @Subscribe
    public void walletTabsClosed(WalletTabsClosedEvent event) {
        Platform.runLater(() -> {
            for (WalletTabData walletTabData : event.getClosedWalletTabData()) {
                String walletId = walletTabData.getStorage().getWalletId(walletTabData.getWallet());
                Whirlpool whirlpool = whirlpoolMap.remove(walletId);
                if (whirlpool != null) {
                    if (whirlpool.isStarted()) {
                        Whirlpool.ShutdownService shutdownService = new Whirlpool.ShutdownService(whirlpool);
                        shutdownService.setOnSucceeded(workerStateEvent -> {
                            WhirlpoolEventService.getInstance().unregister(whirlpool);
                            //The wallet is closed: its seed has no reason to stay in memory
                            whirlpool.clearHDWallet();
                        });
                        shutdownService.setOnFailed(workerStateEvent -> {
                            log.error("Failed to shutdown whirlpool", workerStateEvent.getSource().getException());
                            WhirlpoolEventService.getInstance().unregister(whirlpool);
                            //The wallet is closed: its seed has no reason to stay in memory
                            whirlpool.clearHDWallet();
                        });
                        shutdownService.start();
                    } else {
                        //Ensure http clients are shutdown
                        whirlpool.shutdown();
                        WhirlpoolEventService.getInstance().unregister(whirlpool);
                        //The wallet is closed: its seed has no reason to stay in memory
                        whirlpool.clearHDWallet();
                    }
                }

                Whirlpool mixToWhirlpool = getWhirlpoolForMixToWallet(walletId);
                if (mixToWhirlpool != null && event.getClosedWalletTabData().stream().noneMatch(walletTabData1 -> walletTabData1.getWalletForm().getWalletId().equals(mixToWhirlpool.getWalletId()))) {
                    mixToWhirlpool.setMixToWallet(null, null);
                    if (mixToWhirlpool.isStarted()) {
                        //Will automatically restart
                        stopWhirlpool(mixToWhirlpool, false);
                    }
                }
            }
        });
    }

    //No WalletHistoryChangedEvent handler here: SparrowDataSource already refreshes the Whirlpool wallet for its own accounts,
    //off the FX thread; refreshing here as well ran the same fetchWalletResponse() a second time, on the FX thread

    @Subscribe
    public void whirlpoolIndexHighFrequency(WhirlpoolIndexHighFrequencyEvent event) {
        Platform.runLater(() -> {
            Whirlpool whirlpool = getWhirlpool(event.getWallet());
            if (whirlpool != null && whirlpool.isStarted() && !whirlpool.isStopping()) {
                log.warn("Rapidly increasing address index detected, temporarily disconnecting " + event.getWallet().getMasterName() + " from Whirlpool");
                Platform.runLater(() -> {
                    EventManager.get().post(new StatusEvent("Could not reach the Whirlpool server, will retry soon\u2026"));
                    whirlpool.setStartupServiceDelay(Duration.minutes(5));
                    stopWhirlpool(whirlpool, false);
                });
            }
        });

    }
}
