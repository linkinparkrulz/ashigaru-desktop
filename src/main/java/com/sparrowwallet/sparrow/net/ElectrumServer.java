package com.sparrowwallet.sparrow.net;

import com.google.common.eventbus.Subscribe;
import com.google.common.net.HostAndPort;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.bip47.InvalidPaymentCodeException;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.*;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Server;
import com.sparrowwallet.sparrow.net.cormorant.Cormorant;
import com.sparrowwallet.sparrow.net.cormorant.bitcoind.CormorantBitcoindException;
import com.sparrowwallet.sparrow.paynym.PayNym;
import com.sparrowwallet.sparrow.paynym.PayNymService;
import javafx.application.Platform;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.concurrent.ScheduledService;
import javafx.concurrent.Service;
import javafx.concurrent.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class ElectrumServer {
    private static final Logger log = LoggerFactory.getLogger(ElectrumServer.class);

    private static final String[] SUPPORTED_VERSIONS = new String[]{"1.3", "1.4.2"};

    private static final Version ELECTRS_MIN_BATCHING_VERSION = new Version("0.9.0");

    private static final Version FULCRUM_MIN_BATCHING_VERSION = new Version("1.6.0");

    public static final String CORE_ELECTRUM_HOST = "127.0.0.1";

    private static final int MINIMUM_BROADCASTS = 2;

    public static final BlockTransaction UNFETCHABLE_BLOCK_TRANSACTION = new BlockTransaction(Sha256Hash.ZERO_HASH, 0, null, null, null);

    private static CloseableTransport transport;

    private static final Map<String, List<String>> subscribedScriptHashes = Collections.synchronizedMap(new HashMap<>());

    /** How many recent statuses each subscribed script hash keeps: only the latest is read, and the rest only dedupe repeat notifications */
    static final int MAX_SUBSCRIBED_STATUSES = 16;

    /** Script hashes by output script (see ScriptHashCache) */
    static final int MAX_CACHED_SCRIPT_HASHES = ScriptHashCache.MAX_CACHED_SCRIPT_HASHES;

    private static Server previousServer;

    private static final int MAX_CACHED_TRANSACTIONS = 500;

    private static Map<Sha256Hash, BlockTransaction> retrievedTransactions = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Sha256Hash, BlockTransaction> eldest) {
                    return size() > MAX_CACHED_TRANSACTIONS;
                }
            });

    private static ElectrumServerRpc electrumServerRpc = new SimpleElectrumServerRpc();

    private static Cormorant cormorant;

    private static Server coreElectrumServer;

    /** The most addresses to look past the gap limit in one round (see nextLookAhead) */
    static final int MAX_LOOK_AHEAD = 1000;

    /** A gap limit for this instance's history fetch only, wider than the wallet's own; null to use the wallet's */
    private final Integer scanGapLimit;

    public ElectrumServer() {
        this(null);
    }

    public ElectrumServer(Integer scanGapLimit) {
        this.scanGapLimit = scanGapLimit;
    }

    /** The gap limit a fetch searches to: the wallet's own, or the scan's when that is wider, so a limit Whirlpool raised is never lowered */
    static int effectiveGapLimit(Wallet wallet, Integer scanGapLimit) {
        return scanGapLimit == null ? wallet.getGapLimit() : Math.max(wallet.getGapLimit(), scanGapLimit);
    }

    private static final Pattern RPC_WALLET_LOADING_PATTERN = Pattern.compile(".*\"(Wallet loading failed[:.][^\"]*)\".*");

    /**
     * Whether a server must be reached through the bundled Tor's proxy: one on the internet that is not an onion, while Ashigaru requires Tor.
     * Onions already go through Tor (TorTcpTransport), and servers on the user's own network are reached directly.
     */
    static boolean needsTor(HostAndPort server, boolean localNetworkAddress, boolean requiresTor) {
        return requiresTor && !localNetworkAddress && !Protocol.isOnionAddress(server);
    }

    private static synchronized CloseableTransport getTransport() throws ServerException {
        if(transport == null) {
            try {
                Server electrumServer = null;
                File electrumServerCert = null;
                String proxyServer = null;

                if(Config.get().getServerType() == ServerType.PUBLIC_ELECTRUM_SERVER) {
                    electrumServer = Config.get().getPublicElectrumServer();
                    proxyServer = Config.get().getProxyServer();
                } else if(Config.get().getServerType() == ServerType.BITCOIN_CORE) {
                    if(coreElectrumServer == null) {
                        throw new ServerConfigException("Could not connect to Bitcoin Core RPC");
                    }
                    electrumServer = coreElectrumServer;
                    if(previousServer != null && previousServer.getUrl().contains(CORE_ELECTRUM_HOST)) {
                        previousServer = coreElectrumServer;
                    }
                } else if(Config.get().getServerType() == ServerType.ELECTRUM_SERVER) {
                    electrumServer = Config.get().getElectrumServer();
                    electrumServerCert = Config.get().getElectrumServerCert();
                    proxyServer = Config.get().getProxyServer();
                }

                if(electrumServer == null) {
                    throw new ServerConfigException("Electrum server URL not specified");
                }

                if(electrumServerCert != null && !electrumServerCert.exists()) {
                    throw new ServerConfigException("Electrum server certificate file not found");
                }

                Protocol protocol = electrumServer.getProtocol();

                //If changing server, don't rely on previous transaction history
                if(previousServer != null && !electrumServer.equals(previousServer)) {
                    ScriptHashHistory.clearRetrieved();
                    retrievedTransactions.clear();
                    TransactionHistoryService.walletLocks.values().forEach(walletLock -> walletLock.initialized = false);
                }
                previousServer = electrumServer;

                HostAndPort hostAndPort = electrumServer.getHostAndPort();
                boolean localNetworkAddress = !Protocol.isOnionAddress(hostAndPort) && !PublicElectrumServer.isPublicServer(hostAndPort) && IpAddressMatcher.isLocalNetworkAddress(hostAndPort.getHost());

                if(!localNetworkAddress && Config.get().isUseProxy() && proxyServer != null && !proxyServer.isBlank()) {
                    HostAndPort proxy = HostAndPort.fromString(proxyServer);
                    if(electrumServerCert != null) {
                        transport = protocol.getTransport(hostAndPort, electrumServerCert, proxy);
                    } else {
                        transport = protocol.getTransport(hostAndPort, proxy);
                    }
                } else if(needsTor(hostAndPort, localNetworkAddress, Config.get().requiresTor())) {
                    //A server on the internet that is not an onion goes through the bundled Tor too, never directly (AD-32): only onions used to
                    HostAndPort torProxy = AppServices.isTorRunning() ? Tor.getDefault().findProxyHostAndPort() : null;
                    if(torProxy == null) {
                        throw new ServerConfigException("Tor is not running, and Ashigaru does not connect to " + hostAndPort.getHost() + " outside Tor");
                    }
                    if(electrumServerCert != null) {
                        transport = protocol.getTransport(hostAndPort, electrumServerCert, torProxy);
                    } else {
                        transport = protocol.getTransport(hostAndPort, torProxy);
                    }
                } else {
                    if(electrumServerCert != null) {
                        transport = protocol.getTransport(hostAndPort, electrumServerCert);
                    } else {
                        transport = protocol.getTransport(hostAndPort);
                    }
                }
            } catch (Exception e) {
                throw new ServerConfigException(e);
            }
        }

        return transport;
    }

    public void connect() throws ServerException {
        CloseableTransport closeableTransport = getTransport();
        closeableTransport.connect();
    }

    public void ping() throws ServerException {
        electrumServerRpc.ping(getTransport());
    }

    public List<String> getServerVersion() throws ServerException {
        return electrumServerRpc.getServerVersion(getTransport(), "Ashigaru", SUPPORTED_VERSIONS);
    }

    public String getServerBanner() throws ServerException {
        return electrumServerRpc.getServerBanner(getTransport());
    }

    public BlockHeaderTip subscribeBlockHeaders() throws ServerException {
        return electrumServerRpc.subscribeBlockHeaders(getTransport());
    }

    public static synchronized boolean isConnected() {
        if(transport != null) {
            TcpTransport tcpTransport = (TcpTransport)transport;
            return tcpTransport.isConnected();
        }

        return false;
    }

    public static synchronized void closeActiveConnection() throws ServerException {
        if(transport != null) {
            closeConnection(transport);
            transport = null;
        }
    }

    private static void closeConnection(Closeable closeableTransport) throws ServerException {
        try {
            closeableTransport.close();
        } catch (IOException e) {
            throw new ServerException(e);
        }
    }

    private static void addCalculatedScriptHashes(Wallet wallet) {
        ScriptHashHistory.addCalculated(wallet);
    }

    private static void addCalculatedScriptHashes(WalletNode walletNode) {
        ScriptHashHistory.addCalculated(walletNode);
    }

    private static Map<String, String> getCalculatedScriptHashes(Wallet wallet) {
        return ScriptHashHistory.calculated(wallet);
    }

    public static void clearRetrievedScriptHashes(Wallet wallet) {
        wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().map(ElectrumServer::getScriptHash).forEach(ElectrumServer::clearRetrievedScriptHash);
        wallet.getNode(KeyPurpose.CHANGE).getChildren().stream().map(ElectrumServer::getScriptHash).forEach(ElectrumServer::clearRetrievedScriptHash);
        TransactionHistoryService.walletLocks.computeIfAbsent(wallet.hashCode(), w -> new WalletLock()).initialized = false;
    }

    private static void clearRetrievedScriptHash(String scriptHash) {
        ScriptHashHistory.clear(scriptHash);
    }

    public Map<WalletNode, Set<BlockTransactionHash>> getHistory(Wallet wallet) throws ServerException {
        Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap = new TreeMap<>();
        getHistory(wallet, List.of(KeyPurpose.RECEIVE, KeyPurpose.CHANGE), nodeTransactionMap);
        return nodeTransactionMap;
    }

    public Map<WalletNode, Set<BlockTransactionHash>> getHistory(Wallet wallet, Collection<WalletNode> nodes) throws ServerException {
        Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap = new TreeMap<>();

        Set<WalletNode> historyNodes = new HashSet<>(nodes);
        //Add any nodes with mempool transactions in case these have been replaced
        Set<WalletNode> mempoolNodes = wallet.getWalletTxos().entrySet().stream()
                .filter(entry -> entry.getKey().getHeight() <= 0 || (entry.getKey().getSpentBy() != null && entry.getKey().getSpentBy().getHeight() <= 0))
                .map(Map.Entry::getValue)
                .collect(Collectors.toSet());
        historyNodes.addAll(mempoolNodes);

        subscribeWalletNodes(wallet, historyNodes, nodeTransactionMap, 0);
        getReferences(wallet, nodeTransactionMap.keySet(), nodeTransactionMap, 0);
        Set<BlockTransactionHash> newReferences = nodeTransactionMap.values().stream().flatMap(Collection::stream).filter(ref -> !wallet.getTransactions().containsKey(ref.getHash())).collect(Collectors.toSet());
        getReferencedTransactions(wallet, nodeTransactionMap);

        //Subscribe and retrieve transaction history from child nodes if necessary to maintain gap limit
        Set<KeyPurpose> keyPurposes = nodes.stream().map(WalletNode::getKeyPurpose).collect(Collectors.toUnmodifiableSet());
        getHistoryToGapLimit(wallet, nodeTransactionMap, keyPurposes.stream().map(wallet::getNode).toList());

        log.debug("Fetched nodes history for: " + nodeTransactionMap.keySet());

        if(!newReferences.isEmpty()) {
            //Look for additional nodes to fetch history for by considering the inputs and outputs of new transactions found
            log.debug(wallet.getFullName() + " found new transactions: " + newReferences);
            Set<WalletNode> additionalNodes = new HashSet<>();
            Map<String, WalletNode> walletScriptHashes = getAllScriptHashes(wallet);
            for(BlockTransactionHash reference : newReferences) {
                BlockTransaction blockTransaction = wallet.getTransactions().get(reference.getHash());
                for(TransactionOutput txOutput : blockTransaction.getTransaction().getOutputs()) {
                    WalletNode node = walletScriptHashes.get(getScriptHash(txOutput));
                    if(node != null && !historyNodes.contains(node)) {
                        additionalNodes.add(node);
                    }
                }

                for(TransactionInput txInput : blockTransaction.getTransaction().getInputs()) {
                    BlockTransaction inputBlockTransaction = wallet.getTransactions().get(txInput.getOutpoint().getHash());
                    if(inputBlockTransaction != null) {
                        TransactionOutput txOutput = inputBlockTransaction.getTransaction().getOutputs().get((int)txInput.getOutpoint().getIndex());
                        WalletNode node = walletScriptHashes.get(getScriptHash(txOutput));
                        if(node != null && !historyNodes.contains(node)) {
                            additionalNodes.add(node);
                        }
                    }
                }
            }

            if(!additionalNodes.isEmpty()) {
                log.debug("Found additional nodes: " + additionalNodes);
                subscribeWalletNodes(wallet, additionalNodes, nodeTransactionMap, 0);
                getReferences(wallet, additionalNodes, nodeTransactionMap, 0);
                getReferencedTransactions(wallet, nodeTransactionMap);
            }
        }

        return nodeTransactionMap;
    }

    /** Fetches the history of the receive and change addresses together, so that both are asked about in the same messages */
    private void getHistory(Wallet wallet, List<KeyPurpose> keyPurposes, Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap) throws ServerException {
        List<WalletNode> purposeNodes = keyPurposes.stream().map(wallet::getNode).toList();
        //Subscribe to all existing address WalletNodes and add them to nodeTransactionMap as keys to empty sets if they have history that needs to be fetched
        subscribeWalletNodes(wallet, purposeNodes.stream().flatMap(purposeNode -> getAddressNodes(wallet, purposeNode).stream()).toList(), nodeTransactionMap, 0);
        //All WalletNode keys in nodeTransactionMap need to have their history fetched (nodes without history will not be keys in the map yet)
        getReferences(wallet, nodeTransactionMap.keySet(), nodeTransactionMap, 0);
        //Fetch all referenced transaction to wallet transactions map. We do this now even though it is done again later to get it done before too many script hashes are subscribed
        getReferencedTransactions(wallet, nodeTransactionMap);
        //Increase child nodes if necessary to maintain gap limit, and ensure they are subscribed and history is fetched
        getHistoryToGapLimit(wallet, nodeTransactionMap, purposeNodes);

        log.debug("Fetched history for: " + nodeTransactionMap.keySet());

        //Set the remaining WalletNode keys in nodeTransactionMap to empty sets to indicate no history (if no script hash history has already been retrieved in a previous call)
        for(WalletNode purposeNode : purposeNodes) {
            getAddressNodes(wallet, purposeNode).stream().filter(node -> !nodeTransactionMap.containsKey(node) && ScriptHashHistory.retrieved(getScriptHash(node)) == null).forEach(node -> nodeTransactionMap.put(node, Collections.emptySet()));
        }
    }

    private void getHistoryToGapLimit(Wallet wallet, Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap, List<WalletNode> purposeNodes) throws ServerException {
        Map<KeyPurpose, Integer> lookAheads = new HashMap<>();
        while(true) {
            Set<WalletNode> addedNodes = new TreeSet<>();
            for(WalletNode purposeNode : purposeNodes) {
                //Because node children are added sequentially in WalletNode.fillToIndex, we can simply look at the number of children to determine the highest filled index
                int historySize = purposeNode.getChildren().size();
                //The gap limit size takes the highest used index in the retrieved history and adds the gap limit (plus one to be comparable to the number of children since index is zero based)
                int gapLimitSize = getGapLimitSize(wallet, nodeTransactionMap, purposeNode);
                if(historySize < gapLimitSize) {
                    int lookAhead = lookAheads.getOrDefault(purposeNode.getKeyPurpose(), 0);
                    purposeNode.fillToIndex(wallet, gapLimitSize + lookAhead - 1);
                    getAddressNodes(wallet, purposeNode).stream().filter(node -> node.getIndex() >= historySize).forEach(addedNodes::add);
                    lookAheads.put(purposeNode.getKeyPurpose(), electrumServerRpc instanceof BatchedElectrumServerRpc ? nextLookAhead(lookAhead, wallet.getGapLimit()) : 0);
                }
            }

            if(addedNodes.isEmpty()) {
                return;
            }

            subscribeWalletNodes(wallet, addedNodes, nodeTransactionMap, 0);
            getReferences(wallet, nodeTransactionMap.keySet().stream().filter(addedNodes::contains).toList(), nodeTransactionMap, 0);
            getReferencedTransactions(wallet, nodeTransactionMap);
        }
    }

    /**
     * How far past the gap limit to look in the next round, while each round keeps finding used addresses: a gap limit further, then twice as far each time.
     * A round costs several answers from the server however few addresses it asks about, so a restored wallet with a long history would otherwise spend its
     * first sync waiting, 20 addresses at a time. The first round never looks further, so receiving on the last address does not. Only for servers that take
     * many requests in one message: for the others, every address is a message of its own.
     */
    static int nextLookAhead(int lookAhead, int gapLimit) {
        return Math.min(Math.max(lookAhead * 2, gapLimit), MAX_LOOK_AHEAD);
    }

    private Set<WalletNode> getAddressNodes(Wallet wallet, WalletNode purposeNode) {
        Integer watchLast = wallet.getWatchLast();
        if(watchLast == null || watchLast < wallet.getGapLimit() || wallet.getStoredBlockHeight() == null || wallet.getStoredBlockHeight() == 0 || wallet.getTransactions().isEmpty()) {
            return purposeNode.getChildren();
        }

        int highestUsedIndex = purposeNode.getChildren().stream().filter(WalletNode::isUsed).mapToInt(WalletNode::getIndex).max().orElse(0);
        int startFromIndex = highestUsedIndex - watchLast;
        return purposeNode.getChildren().stream().filter(walletNode -> walletNode.getIndex() >= startFromIndex).collect(Collectors.toCollection(TreeSet::new));
    }

    private int getGapLimitSize(Wallet wallet, Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap, WalletNode purposeNode) {
        int highestIndex = nodeTransactionMap.keySet().stream().filter(node -> node.getDerivation().size() > 1 && purposeNode.getKeyPurpose() == node.getKeyPurpose())
                .map(WalletNode::getIndex).max(Comparator.comparing(Integer::valueOf)).orElse(-1);
        return highestIndex + effectiveGapLimit(wallet, scanGapLimit) + 1;
    }

    public void getReferences(Wallet wallet, Collection<WalletNode> nodes, Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap, int startIndex) throws ServerException {
        try {
            Map<String, String> pathScriptHashes = new LinkedHashMap<>(nodes.size());
            //Index the requested nodes by path once, rather than scanning every node for every result
            Map<String, WalletNode> pathNodes = new HashMap<>(nodes.size());
            for(WalletNode node : nodes) {
                if(node.getIndex() >= startIndex) {
                    pathScriptHashes.put(node.getDerivationPath(), getScriptHash(node));
                    pathNodes.putIfAbsent(node.getDerivationPath(), node);
                }
            }

            if(pathScriptHashes.isEmpty()) {
                return;
            }

            //Even if we have some successes, failure to retrieve all references will result in an incomplete wallet history. Don't proceed if that's the case.
            Map<String, ScriptHashTx[]> result = electrumServerRpc.getScriptHashHistory(getTransport(), wallet, pathScriptHashes, true);

            for(String path : result.keySet()) {
                ScriptHashTx[] txes = result.get(path);

                WalletNode node = pathNodes.get(path);
                if(node != null) {
                    Set<BlockTransactionHash> references = highestHeightReferences(txes);
                    Set<BlockTransactionHash> existingReferences = nodeTransactionMap.get(node);

                    if(existingReferences == null) {
                        nodeTransactionMap.put(node, references);
                    } else {
                        mergeReferences(existingReferences, references);
                    }
                }
            }
        } catch (ElectrumServerRpcException e) {
            throw new ServerException(e.getMessage(), e.getCause());
        } catch (Exception e) {
            throw new ServerException(e);
        }
    }

    /** Some servers can return the same tx as multiple ScriptHashTx entries with different heights. Take the highest height only (see ScriptHashHistory) */
    static Set<BlockTransactionHash> highestHeightReferences(ScriptHashTx[] txes) {
        return ScriptHashHistory.highestHeightReferences(txes);
    }

    /** Adds references to a node's existing set (see ScriptHashHistory) */
    static void mergeReferences(Set<BlockTransactionHash> existingReferences, Set<BlockTransactionHash> references) {
        ScriptHashHistory.mergeReferences(existingReferences, references);
    }

    public void subscribeWalletNodes(Wallet wallet, Collection<WalletNode> nodes, Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap, int startIndex) throws ServerException {
        try {
            Set<String> scriptHashes = new HashSet<>();
            Map<String, String> pathScriptHashes = new LinkedHashMap<>();
            Map<String, WalletNode> pathNodes = new HashMap<>();
            for(WalletNode node : nodes) {
                if(node == null) {
                    log.error("Null node for wallet " + wallet.getFullName() + " subscribing nodes " + nodes + " startIndex " + startIndex, new Throwable());
                }

                if(node != null && node.getIndex() >= startIndex) {
                    String scriptHash = getScriptHash(node);
                    String subscribedStatus = getSubscribedScriptHashStatus(scriptHash);
                    if(subscribedStatus != null) {
                        //Already subscribed, but still need to fetch history from a used node if not previously fetched or present
                        if(!subscribedStatus.equals(ScriptHashHistory.retrieved(scriptHash)) || !subscribedStatus.equals(ScriptHashHistory.status(scriptHash, node))) {
                            nodeTransactionMap.put(node, new TreeSet<>());
                        }
                    } else if(!subscribedScriptHashes.containsKey(scriptHash) && scriptHashes.add(scriptHash)) {
                        //Unique script hash we are not yet subscribed to
                        pathScriptHashes.put(node.getDerivationPath(), scriptHash);
                        pathNodes.put(node.getDerivationPath(), node);
                    }
                }
            }

            log.debug("Subscribe to:        " + pathScriptHashes.keySet());

            if(pathScriptHashes.isEmpty()) {
                return;
            }

            Map<String, String> result = electrumServerRpc.subscribeScriptHashes(getTransport(), wallet, pathScriptHashes);

            for(String path : result.keySet()) {
                String status = result.get(path);

                WalletNode node = pathNodes.computeIfAbsent(path, p -> nodes.stream().filter(n -> n.getDerivationPath().equals(p)).findFirst().orElse(null));
                if(node != null) {
                    String scriptHash = getScriptHash(node);

                    //Check if there is history for this script hash, and if the history has changed since last fetched
                    if(status != null && !status.equals(ScriptHashHistory.retrieved(scriptHash))) {
                        //Set the value for this node to be an empty set to mark it as requiring a get_history RPC call for this wallet
                        nodeTransactionMap.put(node, new TreeSet<>());
                    }

                    updateSubscribedScriptHashStatus(scriptHash, status);
                }
            }
        } catch (ElectrumServerRpcException e) {
            throw new ServerException(e.getMessage(), e.getCause());
        } catch (Exception e) {
            throw new ServerException(e);
        }
    }

    public List<Set<BlockTransactionHash>> getOutputTransactionReferences(Transaction transaction, int indexStart, int indexEnd, List<Set<BlockTransactionHash>> blockTransactionHashes) throws ServerException {
        try {
            Map<String, String> pathScriptHashes = new LinkedHashMap<>();
            for(int i = indexStart; i < transaction.getOutputs().size() && i < indexEnd; i++) {
                if(blockTransactionHashes.get(i) == null) {
                    TransactionOutput output = transaction.getOutputs().get(i);
                    pathScriptHashes.put(Integer.toString(i), getScriptHash(output));
                }
            }

            Map<String, ScriptHashTx[]> result = new HashMap<>();
            if(!pathScriptHashes.isEmpty()) {
                result = electrumServerRpc.getScriptHashHistory(getTransport(), null, pathScriptHashes, false);
            }

            for(String index : result.keySet()) {
                ScriptHashTx[] txes = result.get(index);

                int txBlockHeight = 0;
                Optional<BlockTransactionHash> optionalTxHash = Arrays.stream(txes)
                        .map(ScriptHashTx::getBlockchainTransactionHash)
                        .filter(ref -> ref.getHash().equals(transaction.getTxId()))
                        .findFirst();
                if(optionalTxHash.isPresent()) {
                    txBlockHeight = optionalTxHash.get().getHeight();
                }

                final int minBlockHeight = txBlockHeight;
                Set<BlockTransactionHash> references = Arrays.stream(txes)
                        .map(ScriptHashTx::getBlockchainTransactionHash)
                        .filter(ref -> !ref.getHash().equals(transaction.getTxId()) && ref.getHeight() >= minBlockHeight)
                        .collect(Collectors.toCollection(TreeSet::new));

                blockTransactionHashes.set(Integer.parseInt(index), references);
            }

            return blockTransactionHashes;
        } catch (IllegalStateException e) {
            throw new ServerException(e.getCause());
        } catch (ElectrumServerRpcException e) {
            throw new ServerException(e.getMessage(), e.getCause());
        } catch (Exception e) {
            throw new ServerException(e);
        }
    }

    public void getReferencedTransactions(Wallet wallet, Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap) throws ServerException {
        Set<BlockTransactionHash> references = new TreeSet<>();
        for(Set<BlockTransactionHash> nodeReferences : nodeTransactionMap.values()) {
            references.addAll(nodeReferences);
        }

        for(Iterator<BlockTransactionHash> iter = references.iterator(); iter.hasNext(); ) {
            BlockTransactionHash reference = iter.next();
            BlockTransaction blockTransaction = wallet.getTransactions().get(reference.getHash());
            if(blockTransaction != null && reference.getHeight() == blockTransaction.getHeight()) {
                iter.remove();
            }
        }

        Map<Sha256Hash, BlockTransaction> transactionMap = new HashMap<>();
        if(!references.isEmpty()) {
            //Neither needs the other's answer to be asked for, which saves a wait on a slow connection
            FutureTask<Map<Integer, BlockHeader>> blockHeaders = new FutureTask<>(() -> getBlockHeaders(wallet, references));
            Thread.ofVirtual().start(blockHeaders);
            try {
                transactionMap = getTransactions(wallet, references, blockHeaders);
            } finally {
                blockHeaders.cancel(true);
            }
        }

        if(!transactionMap.equals(wallet.getTransactions())) {
            wallet.updateTransactions(transactionMap);
        }
    }

    public Map<Integer, BlockHeader> getBlockHeaders(Wallet wallet, Set<BlockTransactionHash> references) throws ServerException {
        try {
            Set<Integer> blockHeights = new TreeSet<>();
            for(BlockTransactionHash reference : references) {
                if(reference.getHeight() > 0) {
                    blockHeights.add(reference.getHeight());
                }
            }

            if(blockHeights.isEmpty()) {
                return Collections.emptyMap();
            }

            Map<Integer, String> result = electrumServerRpc.getBlockHeaders(getTransport(), wallet, blockHeights);

            Map<Integer, BlockHeader> blockHeaderMap = new TreeMap<>();
            for(Integer height : result.keySet()) {
                byte[] blockHeaderBytes = Utils.hexToBytes(result.get(height));
                BlockHeader blockHeader = new BlockHeader(blockHeaderBytes);
                blockHeaderMap.put(height, blockHeader);
                blockHeights.remove(height);
            }

            if(!blockHeights.isEmpty()) {
                log.warn("Could not retrieve " + blockHeights.size() + " blocks");
            }

            return blockHeaderMap;
        } catch (IllegalStateException e) {
            throw new ServerException(e.getCause());
        } catch (ElectrumServerRpcException e) {
            throw new ServerException(e.getMessage(), e.getCause());
        } catch (Exception e) {
            throw new ServerException(e);
        }
    }

    public Map<Sha256Hash, BlockTransaction> getTransactions(Wallet wallet, Set<BlockTransactionHash> references, Map<Integer, BlockHeader> blockHeaderMap) throws ServerException {
        return getTransactions(wallet, references, CompletableFuture.completedFuture(blockHeaderMap));
    }

    private Map<Sha256Hash, BlockTransaction> getTransactions(Wallet wallet, Set<BlockTransactionHash> references, Future<Map<Integer, BlockHeader>> blockHeaders) throws ServerException {
        try {
            Set<BlockTransactionHash> checkReferences = new TreeSet<>(references);

            Set<String> txids = new LinkedHashSet<>(references.size());
            //Index the references by hash once, rather than scanning them all for every returned transaction
            Map<Sha256Hash, BlockTransactionHash> referencesByHash = new HashMap<>(references.size() * 2);
            for(BlockTransactionHash reference : references) {
                txids.add(reference.getHashAsString());
                referencesByHash.putIfAbsent(reference.getHash(), reference);
            }

            Map<String, String> result = electrumServerRpc.getTransactions(getTransport(), wallet, txids);
            Map<Integer, BlockHeader> blockHeaderMap = getResult(blockHeaders);

            String strErrorTx = Sha256Hash.ZERO_HASH.toString();
            Map<Sha256Hash, BlockTransaction> transactionMap = new HashMap<>();
            for(String txid : result.keySet()) {
                Sha256Hash hash = Sha256Hash.wrap(txid);
                String strRawTx = result.get(txid);

                if(strRawTx.equals(strErrorTx)) {
                    transactionMap.put(hash, UNFETCHABLE_BLOCK_TRANSACTION);
                    checkReferences.removeIf(ref -> ref.getHash().equals(hash));
                    continue;
                }

                byte[] rawtx = Utils.hexToBytes(strRawTx);
                Transaction transaction;

                try {
                    transaction = new Transaction(rawtx);
                } catch(ProtocolException e) {
                    log.error("Could not parse tx: " + strRawTx);
                    continue;
                }

                BlockTransactionHash reference = referencesByHash.get(hash);
                if(reference == null) {
                    throw new IllegalStateException("Returned transaction " + hash.toString() + " that was not requested");
                }

                Date blockDate = null;
                if(reference.getHeight() > 0) {
                    BlockHeader blockHeader = blockHeaderMap.get(reference.getHeight());
                    if(blockHeader == null) {
                        transactionMap.put(hash, UNFETCHABLE_BLOCK_TRANSACTION);
                        checkReferences.removeIf(ref -> ref.getHash().equals(hash));
                        continue;
                    }
                    blockDate = blockHeader.getTimeAsDate();
                }

                BlockTransaction blockchainTransaction = new BlockTransaction(reference.getHash(), reference.getHeight(), blockDate, reference.getFee(), transaction);

                transactionMap.put(hash, blockchainTransaction);
                checkReferences.remove(reference);
            }

            if(!checkReferences.isEmpty()) {
                throw new IllegalStateException("Could not retrieve transactions " + checkReferences);
            }

            return transactionMap;
        } catch (ServerException e) {
            throw e;
        } catch (IllegalStateException e) {
            throw new ServerException(e.getCause());
        } catch (ElectrumServerRpcException e) {
            throw new ServerException(e.getMessage(), e.getCause());
        } catch (Exception e) {
            throw new ServerException(e);
        }
    }

    private static <T> T getResult(Future<T> future) throws Exception {
        try {
            return future.get();
        } catch(ExecutionException e) {
            throw e.getCause() instanceof Exception exception ? exception : e;
        }
    }

    public void calculateNodeHistory(Wallet wallet, Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap) {
        //Coins in the order their addresses are worked out, so a label still passes along a chain of mixes in that order
        List<BlockTransactionHashIndex> changedOutputs = new ArrayList<>();
        try {
            for(WalletNode node : nodeTransactionMap.keySet()) {
                changedOutputs.addAll(calculateNodeHistory(wallet, nodeTransactionMap, node));
            }
        } finally {
            //Once for all the addresses, as both look through every coin of an account. Also when an address failed, as the ones before it are not looked at again
            copyPostmixLabels(wallet, changedOutputs);
            copyBadbankLabels(wallet, changedOutputs);
        }
    }

    /** Updates a node's coins from its history, and returns them if they changed */
    private Set<BlockTransactionHashIndex> calculateNodeHistory(Wallet wallet, Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap, WalletNode node) {
        Set<BlockTransactionHashIndex> transactionOutputs = ScriptHashHistory.nodeTransactionOutputs(wallet, nodeTransactionMap.get(node), node);

        if(!transactionOutputs.equals(node.getTransactionOutputs())) {
            node.updateTransactionOutputs(wallet, transactionOutputs);
            return transactionOutputs;
        }

        return Collections.emptySet();
    }

    public void copyPostmixLabels(Wallet wallet, Collection<BlockTransactionHashIndex> newTransactionOutputs) {
        if(wallet.getStandardAccountType() == StandardAccount.WHIRLPOOL_POSTMIX && wallet.getMasterWallet() != null && !newTransactionOutputs.isEmpty()) {
            //The wallet's spent, mixed TXOs by spending tx, built once rather than per new output (the first in iteration order, as the old scan found)
            Map<Sha256Hash, BlockTransactionHashIndex> mixedTxosBySpendingTx = new HashMap<>();
            for(BlockTransactionHashIndex txo : wallet.getWalletTxos().keySet()) {
                if(txo.isSpent() && wallet.getMasterWallet().getUtxoMixData(txo) != null) {
                    mixedTxosBySpendingTx.putIfAbsent(txo.getSpentBy().getHash(), txo);
                }
            }

            for(BlockTransactionHashIndex newRef : newTransactionOutputs) {
                BlockTransactionHashIndex prevRef = mixedTxosBySpendingTx.get(newRef.getHash());
                if(prevRef != null && wallet.getMasterWallet().getUtxoMixData(newRef) != null) {
                    if(newRef.getLabel() == null && prevRef.getLabel() != null) {
                        newRef.setLabel(prevRef.getLabel());
                    }
                }
            }
        }
    }

    public void copyBadbankLabels(Wallet wallet, Collection<BlockTransactionHashIndex> newTransactionOutputs) {
        if(wallet.getStandardAccountType() == StandardAccount.WHIRLPOOL_BADBANK && wallet.getMasterWallet() != null && !newTransactionOutputs.isEmpty()) {
            //The Deposit wallet's spent, labelled TXOs by spending tx, built once rather than per new output (the first in iteration order, as the old scan found)
            Map<Sha256Hash, BlockTransactionHashIndex> labelledTxosBySpendingTx = new HashMap<>();
            for(BlockTransactionHashIndex txo : wallet.getMasterWallet().getWalletTxos().keySet()) {
                if(txo.isSpent() && txo.getLabel() != null) {
                    labelledTxosBySpendingTx.putIfAbsent(txo.getSpentBy().getHash(), txo);
                }
            }

            for(BlockTransactionHashIndex newRef : newTransactionOutputs) {
                BlockTransactionHashIndex prevRef = labelledTxosBySpendingTx.get(newRef.getHash());
                if(prevRef != null) {
                    if(newRef.getLabel() == null && prevRef.getLabel() != null) {
                        newRef.setLabel("From " + prevRef.getLabel());
                    }
                }
            }
        }
    }

    public Map<Sha256Hash, BlockTransaction> getReferencedTransactions(Set<Sha256Hash> references, String scriptHash) throws ServerException {
        Set<String> txids = new LinkedHashSet<>(references.size());
        for(Sha256Hash reference : references) {
            txids.add(reference.toString());
        }

        Map<String, VerboseTransaction> result = electrumServerRpc.getVerboseTransactions(getTransport(), txids, scriptHash);

        Map<Sha256Hash, BlockTransaction> transactionMap = new HashMap<>();
        for(String txid : result.keySet()) {
            Sha256Hash hash = Sha256Hash.wrap(txid);
            BlockTransaction blockTransaction = result.get(txid).getBlockTransaction();
            transactionMap.put(hash, blockTransaction);
        }

        return transactionMap;
    }

    public Map<Integer, Double> getFeeEstimates(List<Integer> targetBlocks) throws ServerException {
        Map<Integer, Double> targetBlocksFeeRatesSats = getDefaultFeeEstimates(targetBlocks);

        if(Network.get().equals(Network.MAINNET)) {
            targetBlocksFeeRatesSats.putAll(getFeeRatesSource().getBlockTargetFeeRates(targetBlocksFeeRatesSats));
        }

        return targetBlocksFeeRatesSats;
    }

    private static FeeRatesSource getFeeRatesSource() {
        FeeRatesSource feeRatesSource = Config.get().getFeeRatesSource();
        return feeRatesSource == null ? FeeRatesSource.MEMPOOL_SPACE : feeRatesSource;
    }

    /** No rate below the least the server relays */
    private static void raiseToMinimum(Map<Integer, Double> blockTargetFeeRates, Double minimumRelayFeeRate) {
        blockTargetFeeRates.replaceAll((blocks, feeRate) -> feeRate < minimumRelayFeeRate ? minimumRelayFeeRate : feeRate);
    }

    public Map<Integer, Double> getDefaultFeeEstimates(List<Integer> targetBlocks) throws ServerException {
        try {
            Map<Integer, Double> targetBlocksFeeRatesBtcKb = electrumServerRpc.getFeeEstimates(getTransport(), targetBlocks);

            Map<Integer, Double> targetBlocksFeeRatesSats = new TreeMap<>();
            for(Integer target : targetBlocksFeeRatesBtcKb.keySet()) {
                long minFeeRateSatsKb = (long)(targetBlocksFeeRatesBtcKb.get(target) * Transaction.SATOSHIS_PER_BITCOIN);
                if(minFeeRateSatsKb < 0) {
                    minFeeRateSatsKb = 1000;
                }
                targetBlocksFeeRatesSats.put(target, minFeeRateSatsKb / 1000d);
            }

            return targetBlocksFeeRatesSats;
        } catch(ElectrumServerRpcException e) {
            log.warn(e.getMessage());
            return targetBlocks.stream().collect(Collectors.toMap(java.util.function.Function.identity(), v -> AppServices.getFallbackFeeRate(),
                    (u, v) -> { throw new IllegalStateException("Duplicate target blocks"); },
                    LinkedHashMap::new));
        }
    }

    public Set<MempoolRateSize> getMempoolRateSizes() throws ServerException {
        Map<Double, Long> feeRateHistogram = electrumServerRpc.getFeeRateHistogram(getTransport());
        Set<MempoolRateSize> mempoolRateSizes = new TreeSet<>();
        for(Double fee : feeRateHistogram.keySet()) {
            mempoolRateSizes.add(new MempoolRateSize(fee, feeRateHistogram.get(fee)));
        }

        return mempoolRateSizes;
    }

    public Double getMinimumRelayFee() throws ServerException {
        Double minFeeRateBtcKb = electrumServerRpc.getMinimumRelayFee(getTransport());
        if(minFeeRateBtcKb != null) {
            long minFeeRateSatsKb = (long)(minFeeRateBtcKb * Transaction.SATOSHIS_PER_BITCOIN);
            return minFeeRateSatsKb / 1000d;
        }

        return Transaction.DEFAULT_MIN_RELAY_FEE;
    }

    public Sha256Hash broadcastTransactionPrivately(Transaction transaction) throws ServerException {
        //If Tor proxy is configured, try all external broadcast sources in random order before falling back to connected Electrum server
        if(AppServices.isUsingProxy()) {
            List<BroadcastSource> broadcastSources = Arrays.stream(BroadcastSource.values()).filter(src -> src.getSupportedNetworks().contains(Network.get())).collect(Collectors.toList());
            Sha256Hash txid = null;
            for(int i = 1; !broadcastSources.isEmpty(); i++) {
                try {
                    BroadcastSource broadcastSource = broadcastSources.remove(new Random().nextInt(broadcastSources.size()));
                    txid = broadcastSource.broadcastTransaction(transaction);
                    if(Network.get() != Network.MAINNET || i >= MINIMUM_BROADCASTS || broadcastSources.isEmpty()) {
                        return txid;
                    }
                } catch(BroadcastSource.BroadcastException e) {
                    //ignore, already logged
                }
            }

            if(txid != null) {
                return txid;
            }
        }

        return broadcastTransaction(transaction);
    }

    public Sha256Hash broadcastTransaction(Transaction transaction) throws ServerException {
        byte[] rawtxBytes = transaction.bitcoinSerialize();
        String rawtxHex = Utils.bytesToHex(rawtxBytes);

        try {
            String strTxHash = electrumServerRpc.broadcastTransaction(getTransport(), rawtxHex);
            Sha256Hash receivedTxid = Sha256Hash.wrap(strTxHash);
            if(!receivedTxid.equals(transaction.getTxId())) {
                throw new ServerException("Received txid was different (" + receivedTxid + ")");
            }

            return receivedTxid;
        } catch(ElectrumServerRpcException | IllegalStateException e) {
            throw new ServerException(e.getMessage(), e);
        }
    }

    public Set<String> getMempoolScriptHashes(Wallet wallet, Sha256Hash txId, Set<WalletNode> transactionNodes) throws ServerException {
        Map<String, String> pathScriptHashes = new LinkedHashMap<>(transactionNodes.size());
        for(WalletNode node : transactionNodes) {
            pathScriptHashes.put(node.getDerivationPath(), getScriptHash(node));
        }

        Set<String> mempoolScriptHashes = new LinkedHashSet<>();
        Map<String, ScriptHashTx[]> result = electrumServerRpc.getScriptHashHistory(getTransport(), wallet, pathScriptHashes, true);
        for(String path : result.keySet()) {
            ScriptHashTx[] txes = result.get(path);
            if(Arrays.stream(txes).map(ScriptHashTx::getBlockchainTransactionHash).anyMatch(ref -> txId.equals(ref.getHash()) && ref.getHeight() <= 0)) {
                mempoolScriptHashes.add(pathScriptHashes.get(path));
            }
        }

        return mempoolScriptHashes;
    }

    public List<TransactionOutput> getUtxos(Address address) throws ServerException {
        Wallet wallet = new Wallet(address.toString());
        Map<String, String> pathScriptHashes = new HashMap<>();
        pathScriptHashes.put("m/0", getScriptHash(address));
        Map<String, ScriptHashTx[]> historyResult = electrumServerRpc.getScriptHashHistory(getTransport(), wallet, pathScriptHashes, true);
        Set<String> txids = Arrays.stream(historyResult.get("m/0")).map(scriptHashTx -> scriptHashTx.tx_hash).collect(Collectors.toSet());

        Map<String, String> transactionsResult = electrumServerRpc.getTransactions(getTransport(), wallet, txids);
        List<TransactionOutput> transactionOutputs = new ArrayList<>();
        Script outputScript = address.getOutputScript();
        String strErrorTx = Sha256Hash.ZERO_HASH.toString();
        List<Transaction> transactions = new ArrayList<>();
        for(String txid : transactionsResult.keySet()) {
            String strRawTx = transactionsResult.get(txid);

            if(strRawTx.equals(strErrorTx)) {
                continue;
            }

            try {
                Transaction transaction = new Transaction(Utils.hexToBytes(strRawTx));
                for(TransactionOutput txOutput : transaction.getOutputs()) {
                    if(txOutput.getScript().equals(outputScript)) {
                        transactionOutputs.add(txOutput);
                    }
                }
                transactions.add(transaction);
            } catch(ProtocolException e) {
                log.error("Could not parse tx: " + strRawTx);
            }
        }

        for(Transaction transaction : transactions) {
            for(TransactionInput txInput : transaction.getInputs()) {
                transactionOutputs.removeIf(txOutput -> txOutput.getHash().equals(txInput.getOutpoint().getHash()) && txOutput.getIndex() == txInput.getOutpoint().getIndex());
            }
        }

        return transactionOutputs;
    }

    public static Map<String, WalletNode> getAllScriptHashes(Wallet wallet) {
        Map<String, WalletNode> scriptHashes = new HashMap<>();
        for(KeyPurpose keyPurpose : KeyPurpose.DEFAULT_PURPOSES) {
            for(WalletNode childNode : wallet.getNode(keyPurpose).getChildren()) {
                scriptHashes.put(getScriptHash(childNode), childNode);
            }
        }

        return scriptHashes;
    }

    public static String getScriptHash(WalletNode node) {
        return getScriptHash(node.getOutputScript().getProgram());
    }

    public static String getScriptHash(TransactionOutput output) {
        return getScriptHash(output.getScript().getProgram());
    }

    public static String getScriptHash(Address address) {
        return getScriptHash(address.getOutputScript().getProgram());
    }

    /** The Electrum script hash of an output script: keyed on the script bytes alone, so the same script always gives the same hash */
    static String getScriptHash(byte[] program) {
        return ScriptHashCache.scriptHash(program);
    }

    public static Map<String, List<String>> getSubscribedScriptHashes() {
        return subscribedScriptHashes;
    }

    public static String getSubscribedScriptHashStatus(String scriptHash) {
        List<String> existingStatuses = subscribedScriptHashes.get(scriptHash);
        if(existingStatuses != null) {
            synchronized(existingStatuses) {
                if(!existingStatuses.isEmpty()) {
                    return existingStatuses.get(existingStatuses.size() - 1);
                }
            }
        }

        return null;
    }

    /** Records a script hash's latest status, keeping only the last MAX_SUBSCRIBED_STATUSES so a busy address's list stops growing */
    public static void updateSubscribedScriptHashStatus(String scriptHash, String status) {
        List<String> existingStatuses = subscribedScriptHashes.computeIfAbsent(scriptHash, k -> new ArrayList<>());
        synchronized(existingStatuses) {
            existingStatuses.add(status);
            if(existingStatuses.size() > MAX_SUBSCRIBED_STATUSES) {
                existingStatuses.subList(0, existingStatuses.size() - MAX_SUBSCRIBED_STATUSES).clear();
            }
        }
    }

    public static boolean supportsBatching(List<String> serverVersion) {
        if(serverVersion.size() > 0) {
            String server = serverVersion.get(0).toLowerCase(Locale.ROOT);
            if(server.contains("electrumx")) {
                return true;
            }

            if(server.startsWith("cormorant")) {
                return true;
            }

            if(server.startsWith("electrs/")) {
                String electrsVersion = server.substring("electrs/".length());
                int dashIndex = electrsVersion.indexOf('-');
                if(dashIndex > -1) {
                    electrsVersion = electrsVersion.substring(0, dashIndex);
                }
                try {
                    Version version = new Version(electrsVersion);
                    if(version.compareTo(ELECTRS_MIN_BATCHING_VERSION) >= 0) {
                        return true;
                    }
                } catch(Exception e) {
                    //ignore
                }
            }

            if(server.startsWith("fulcrum")) {
                String fulcrumVersion = server.substring("fulcrum".length()).trim();
                int dashIndex = fulcrumVersion.indexOf('-');
                if(dashIndex > -1) {
                    fulcrumVersion = fulcrumVersion.substring(0, dashIndex);
                }
                try {
                    Version version = new Version(fulcrumVersion);
                    if(version.compareTo(FULCRUM_MIN_BATCHING_VERSION) >= 0) {
                        return true;
                    }
                } catch(Exception e) {
                    //ignore
                }
            }
        }

        return false;
    }

    public static class ServerVersionService extends Service<List<String>> {
        @Override
        protected Task<List<String>> createTask() {
            return new Task<List<String>>() {
                protected List<String> call() throws ServerException {
                    ElectrumServer electrumServer = new ElectrumServer();
                    return electrumServer.getServerVersion();
                }
            };
        }
    }

    public static class ServerBannerService extends Service<String> {
        @Override
        protected Task<String> createTask() {
            return new Task<>() {
                protected String call() throws ServerException {
                    ElectrumServer electrumServer = new ElectrumServer();
                    return electrumServer.getServerBanner();
                }
            };
        }
    }

    public static class ConnectionService extends ScheduledService<FeeRatesUpdatedEvent> implements Thread.UncaughtExceptionHandler {
        private static final int FEE_RATES_PERIOD = 30 * 1000;

        private final boolean subscribe;
        private volatile boolean firstCall = true;
        private Thread reader;
        private long feeRatesRetrievedAt;
        private volatile boolean shutdown;

        public ConnectionService() {
            this(true);
        }

        public ConnectionService(boolean subscribe) {
            this.subscribe = subscribe;
        }

        @Override
        protected Task<FeeRatesUpdatedEvent> createTask() {
            return new Task<>() {
                protected FeeRatesUpdatedEvent call() throws ServerException {
                    ElectrumServer electrumServer = new ElectrumServer();

                    if(Config.get().getServerType() == ServerType.BITCOIN_CORE) {
                        try {
                            if(ElectrumServer.cormorant == null) {
                                ElectrumServer.cormorant = new Cormorant(subscribe);
                                ElectrumServer.coreElectrumServer = cormorant.start();
                            }
                        } catch(CormorantBitcoindException e) {
                            ElectrumServer.cormorant = null;
                            throw new ServerException("Could not connect to Bitcoin Core: " + e.getMessage(), e);
                        }
                    }

                    if(firstCall) {
                        electrumServer.connect();

                        reader = new Thread(() -> {
                            new ReadRunnable().run();
                            readerFinished();
                        }, "ElectrumServerReadThread");
                        reader.setDaemon(true);
                        reader.setUncaughtExceptionHandler(ConnectionService.this);
                        reader.start();

                        //Start with simple RPC for maximum compatibility
                        electrumServerRpc = new SimpleElectrumServerRpc();

                        List<String> serverVersion = electrumServer.getServerVersion();
                        firstCall = false;

                        //If electrumx is detected, we can upgrade to batched RPC. Electrs/EPS do not support batching.
                        if(supportsBatching(serverVersion)) {
                            log.debug("Upgrading to batched JSON-RPC");
                            electrumServerRpc = new BatchedElectrumServerRpc(electrumServerRpc.getIdCounterValue());
                            if(getTransport() instanceof TcpTransport tcpTransport) {
                                tcpTransport.allowRequestsInFlight();
                            }
                        }

                        BlockHeaderTip tip;
                        if(subscribe) {
                            tip = electrumServer.subscribeBlockHeaders();
                            subscribedScriptHashes.clear();
                        } else {
                            tip = new BlockHeaderTip();
                        }

                        String banner = electrumServer.getServerBanner();

                        //Nothing syncs until this returns, so a third party that may never answer (30 s until it is given up on) is asked afterwards
                        boolean askThirdParty = Network.get() == Network.MAINNET && getFeeRatesSource().isThirdParty();
                        Map<Integer, Double> blockTargetFeeRates = askThirdParty ? electrumServer.getDefaultFeeEstimates(AppServices.TARGET_BLOCKS_RANGE) :
                                electrumServer.getFeeEstimates(AppServices.TARGET_BLOCKS_RANGE);
                        Set<MempoolRateSize> mempoolRateSizes = electrumServer.getMempoolRateSizes();
                        feeRatesRetrievedAt = System.currentTimeMillis();

                        Double minimumRelayFeeRate = electrumServer.getMinimumRelayFee();
                        thirdPartyFeeRates = askThirdParty ? new ThirdPartyFeeRatesService(new TreeMap<>(blockTargetFeeRates), mempoolRateSizes, minimumRelayFeeRate) : null;
                        raiseToMinimum(blockTargetFeeRates, minimumRelayFeeRate);

                        connectedAt = System.nanoTime();
                        return new ConnectionEvent(serverVersion, banner, tip.height, tip.getBlockHeader(), blockTargetFeeRates, mempoolRateSizes, minimumRelayFeeRate);
                    } else {
                        if(reader.isAlive()) {
                            electrumServer.ping();

                            long elapsed = System.currentTimeMillis() - feeRatesRetrievedAt;
                            if(elapsed > FEE_RATES_PERIOD) {
                                Map<Integer, Double> blockTargetFeeRates = electrumServer.getFeeEstimates(AppServices.TARGET_BLOCKS_RANGE);
                                Set<MempoolRateSize> mempoolRateSizes = electrumServer.getMempoolRateSizes();
                                feeRatesRetrievedAt = System.currentTimeMillis();
                                return new FeeRatesUpdatedEvent(blockTargetFeeRates, mempoolRateSizes);
                            }
                        } else {
                            closeConnection();
                        }
                    }

                    return null;
                }
            };
        }

        //When the connection was fully made (System.nanoTime), or 0 while there is none
        private volatile long connectedAt;
        private Consumer<Duration> onConnectionLost;

        /**
         * @param onConnectionLost called on the JavaFX thread with how long the connection had lasted, when the server or the network ends one. Not when
         *                         it is closed here, nor before it is fully made, which fails the task instead.
         */
        public void setOnConnectionLost(Consumer<Duration> onConnectionLost) {
            this.onConnectionLost = onConnectionLost;
        }

        private void readerFinished() {
            Thread finished = Thread.currentThread();
            Platform.runLater(() -> {
                if(finished == reader && connectedAt != 0 && onConnectionLost != null) {
                    onConnectionLost.accept(Duration.ofNanos(System.nanoTime() - connectedAt));
                }
            });
        }

        public void closeConnection() {
            try {
                closeActiveConnection();
                shutdown();
                firstCall = true;
            } catch (ServerException e) {
                log.error("Error closing connection", e);
            }
        }

        private volatile ThirdPartyFeeRatesService thirdPartyFeeRates;

        /** The fee rates still to be asked of a third party for the connection just made, once; null when there are none to ask */
        public ThirdPartyFeeRatesService takeThirdPartyFeeRates() {
            ThirdPartyFeeRatesService service = thirdPartyFeeRates;
            thirdPartyFeeRates = null;
            return service;
        }

        public boolean isConnecting() {
            return isRunning() && firstCall && !shutdown && (Config.get().getServerType() != ServerType.BITCOIN_CORE || (cormorant != null && !cormorant.isRunning()));
        }

        public boolean isConnectionRunning() {
            return isRunning() && (Config.get().getServerType() != ServerType.BITCOIN_CORE || (cormorant != null && cormorant.isRunning()));
        }

        public boolean isConnected() {
            return isRunning() && !firstCall && (Config.get().getServerType() != ServerType.BITCOIN_CORE || (cormorant != null && cormorant.isRunning()));
        }

        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean cancel() {
            try {
                closeActiveConnection();
                shutdown();
            } catch (ServerException e) {
                log.error("Error closing connection", e);
            }

            return super.cancel();
        }

        private void shutdown() {
            shutdown = true;
            connectedAt = 0;
            if(reader != null && reader.isAlive()) {
                reader.interrupt();
            }

            if(ElectrumServer.cormorant != null) {
                ElectrumServer.cormorant.stop();
                ElectrumServer.cormorant = null;
                ElectrumServer.coreElectrumServer = null;
            }

            if(subscribe) {
                Platform.runLater(() -> EventManager.get().post(new DisconnectionEvent()));
            }
        }

        @Override
        public void reset() {
            super.reset();
            firstCall = true;
            shutdown = false;
        }

        @Override
        public void uncaughtException(Thread t, Throwable e) {
            log.error("Uncaught error in ConnectionService", e);
        }

        @Subscribe
        public void mempoolEntriesInitialized(MempoolEntriesInitializedEvent event) throws ServerException {
            ElectrumServer electrumServer = new ElectrumServer();
            Set<MempoolRateSize> mempoolRateSizes = electrumServer.getMempoolRateSizes();
            EventManager.get().post(new MempoolRateSizesUpdatedEvent(mempoolRateSizes));
        }
    }

    public static class ReadRunnable implements Runnable {
        @Override
        public void run() {
            try {
                TcpTransport tcpTransport = (TcpTransport)getTransport();
                tcpTransport.readInputLoop();
            } catch(ServerException e) {
                //Only debug logging here as the exception has been passed on to the ConnectionService thread via TcpTransport
                log.debug("Read thread terminated", e);
            }
        }
    }

    private static class WalletLock {
        public boolean initialized;
    }

    public static class TransactionHistoryService extends Service<Boolean> {
        private final Wallet mainWallet;
        private final List<Wallet> filterToWallets;
        private final Set<WalletNode> filterToNodes;
        private final Integer scanGapLimit;
        private final static Map<Integer, WalletLock> walletLocks = Collections.synchronizedMap(new HashMap<>());

        public TransactionHistoryService(Wallet wallet) {
            this(wallet, null, null, null);
        }

        public TransactionHistoryService(Wallet mainWallet, List<Wallet> filterToWallets, Set<WalletNode> filterToNodes) {
            this(mainWallet, filterToWallets, filterToNodes, null);
        }

        /** @param scanGapLimit searches the main wallet this far past its last used address, for this fetch only; null for its own gap limit */
        public TransactionHistoryService(Wallet mainWallet, List<Wallet> filterToWallets, Set<WalletNode> filterToNodes, Integer scanGapLimit) {
            this.mainWallet = mainWallet;
            this.filterToWallets = filterToWallets;
            this.filterToNodes = filterToNodes;
            this.scanGapLimit = scanGapLimit;
        }

        @Override
        protected Task<Boolean> createTask() {
            return new Task<>() {
                protected Boolean call() throws ServerException {
                    if(ElectrumServer.cormorant != null) {
                        if(!ElectrumServer.cormorant.checkWalletImport(mainWallet)) {
                            return true;
                        }
                    }

                    boolean historyFetched = getTransactionHistory(mainWallet);
                    for(Wallet childWallet : new ArrayList<>(mainWallet.getChildWallets())) {
                        if(childWallet.isNested()) {
                            historyFetched |= getTransactionHistory(childWallet);
                        }
                    }

                    return historyFetched;
                }
            };
        }

        private boolean getTransactionHistory(Wallet wallet) throws ServerException {
            if(filterToWallets != null && !filterToWallets.contains(wallet)) {
                return false;
            }

            Set<WalletNode> nodes = (filterToNodes == null ? null : filterToNodes.stream().filter(node -> node.getWallet().equals(wallet)).collect(Collectors.toSet()));
            if(filterToNodes != null && nodes.isEmpty()) {
                return false;
            }

            WalletLock walletLock = walletLocks.computeIfAbsent(wallet.hashCode(), w -> new WalletLock());
            synchronized(walletLock) {
                if(!walletLock.initialized) {
                    addCalculatedScriptHashes(wallet);
                    walletLock.initialized = true;
                }

                if(isConnected()) {
                    //Nested BIP47 wallets keep their own gap limit: the wider scan is for the account that asked for it
                    ElectrumServer electrumServer = new ElectrumServer(wallet == mainWallet ? scanGapLimit : null);

                    Map<String, String> previousScriptHashes = getCalculatedScriptHashes(wallet);
                    Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap = (nodes == null ? electrumServer.getHistory(wallet) : electrumServer.getHistory(wallet, nodes));
                    electrumServer.getReferencedTransactions(wallet, nodeTransactionMap);
                    electrumServer.calculateNodeHistory(wallet, nodeTransactionMap);

                    //Add all of the script hashes we have now fetched the history for so we don't need to fetch again until the script hash status changes
                    Map<WalletNode, Set<BlockTransactionHashIndex>> walletNodes = wallet.getWalletNodes();
                    Set<WalletNode> updatedNodes = ScriptHashHistory.recordRetrieved(nodes == null ? walletNodes.keySet() : nodes, ElectrumServer::getSubscribedScriptHashStatus);

                    //If wallet was not empty, check if all used updated nodes have changed history
                    if(nodes == null && previousScriptHashes.values().stream().anyMatch(Objects::nonNull)) {
                        if(ScriptHashHistory.allUsedNodesChanged(updatedNodes, walletNodes)) {
                            //All used nodes on a non-empty wallet have changed history. Abort and trigger a full refresh.
                            log.info("All used nodes on a non-empty wallet have changed history. Triggering a full wallet refresh.");
                            throw new AllHistoryChangedException();
                        }
                    }

                    //Clear transaction outputs for nodes that have no history - this is useful when a transaction is replaced in the mempool
                    if(nodes != null) {
                        for(WalletNode node : nodes) {
                            String scriptHash = getScriptHash(node);
                            if(ScriptHashHistory.retrieved(scriptHash) == null && !node.getTransactionOutputs().isEmpty()) {
                                log.debug("Clearing transaction history for " + node);
                                node.updateTransactionOutputs(wallet, Collections.emptySet());
                            }
                        }
                    }

                    return true;
                }

                return false;
            }
        }
    }

    public static class TransactionMempoolService extends ScheduledService<Set<String>> {
        private final Wallet wallet;
        private final Sha256Hash txId;
        private final Set<WalletNode> nodes;
        private final IntegerProperty iterationCount = new SimpleIntegerProperty(0);

        public TransactionMempoolService(Wallet wallet, Sha256Hash txId, Set<WalletNode> nodes) {
            this.wallet = wallet;
            this.txId = txId;
            this.nodes = nodes;
        }

        public int getIterationCount() {
            return iterationCount.get();
        }

        public IntegerProperty iterationCountProperty() {
            return iterationCount;
        }

        @Override
        protected Task<Set<String>> createTask() {
            return new Task<>() {
                protected Set<String> call() throws ServerException {
                    if(ElectrumServer.cormorant != null) {
                        if(!ElectrumServer.cormorant.checkWalletImport(wallet)) {
                            return Collections.emptySet();
                        }
                    }

                    iterationCount.set(iterationCount.get() + 1);
                    ElectrumServer electrumServer = new ElectrumServer();
                    return electrumServer.getMempoolScriptHashes(wallet, txId, nodes);
                }
            };
        }
    }

    public static class TransactionReferenceService extends Service<Map<Sha256Hash, BlockTransaction>> {
        private final Set<Sha256Hash> references;
        private String scriptHash;

        public TransactionReferenceService(Transaction transaction) {
            references = new HashSet<>();
            references.add(transaction.getTxId());
            for(TransactionInput input : transaction.getInputs()) {
                references.add(input.getOutpoint().getHash());
            }
        }

        public TransactionReferenceService(Set<Sha256Hash> references, String scriptHash) {
            this(references);
            this.scriptHash = scriptHash;
        }

        public TransactionReferenceService(Set<Sha256Hash> references) {
            this.references = references;
        }

        @Override
        protected Task<Map<Sha256Hash, BlockTransaction>> createTask() {
            return new Task<>() {
                protected Map<Sha256Hash, BlockTransaction> call() throws ServerException {
                    Map<Sha256Hash, BlockTransaction> transactionMap = new HashMap<>();
                    for(Sha256Hash ref : references) {
                        if(retrievedTransactions.get(ref) != null) {
                            transactionMap.put(ref, retrievedTransactions.get(ref));
                        }
                    }

                    Set<Sha256Hash> fetchReferences = new HashSet<>(references);
                    fetchReferences.removeAll(transactionMap.keySet());

                    if(!fetchReferences.isEmpty()) {
                        ElectrumServer electrumServer = new ElectrumServer();
                        Map<Sha256Hash, BlockTransaction> fetchedTransactions = electrumServer.getReferencedTransactions(fetchReferences, scriptHash);
                        transactionMap.putAll(fetchedTransactions);

                        for(Map.Entry<Sha256Hash, BlockTransaction> fetchedEntry : fetchedTransactions.entrySet()) {
                            if(fetchedEntry.getValue() != null && !Sha256Hash.ZERO_HASH.equals(fetchedEntry.getValue().getBlockHash()) &&
                                    AppServices.getCurrentBlockHeight() != null && fetchedEntry.getValue().getConfirmations(AppServices.getCurrentBlockHeight()) >= BlockTransactionHash.BLOCKS_TO_CONFIRM) {
                                retrievedTransactions.put(fetchedEntry.getKey(), fetchedEntry.getValue());
                            }
                        }
                    }

                    return transactionMap;
                }
            };
        }
    }

    public static class TransactionOutputsReferenceService extends Service<List<BlockTransaction>> {
        private final Transaction transaction;
        private final int indexStart;
        private final int indexEnd;
        private final List<Set<BlockTransactionHash>> blockTransactionHashes;
        private final Map<Sha256Hash, BlockTransaction> transactionMap;

        public TransactionOutputsReferenceService(Transaction transaction, int indexStart, int indexEnd) {
            this.transaction = transaction;
            this.indexStart = Math.min(transaction.getOutputs().size(), indexStart);
            this.indexEnd = Math.min(transaction.getOutputs().size(), indexEnd);
            this.blockTransactionHashes = new ArrayList<>(transaction.getOutputs().size());
            for(int i = 0; i < transaction.getOutputs().size(); i++) {
                blockTransactionHashes.add(null);
            }
            this.transactionMap = new HashMap<>();
        }

        public TransactionOutputsReferenceService(Transaction transaction, int indexStart, int indexEnd, List<Set<BlockTransactionHash>> blockTransactionHashes, Map<Sha256Hash, BlockTransaction> transactionMap) {
            this.transaction = transaction;
            this.indexStart = Math.min(transaction.getOutputs().size(), indexStart);
            this.indexEnd = Math.min(transaction.getOutputs().size(), indexEnd);
            this.blockTransactionHashes = blockTransactionHashes;
            this.transactionMap = transactionMap;
        }

        @Override
        protected Task<List<BlockTransaction>> createTask() {
            return new Task<>() {
                protected List<BlockTransaction> call() throws ServerException {
                    ElectrumServer electrumServer = new ElectrumServer();
                    List<Set<BlockTransactionHash>> outputTransactionReferences = electrumServer.getOutputTransactionReferences(transaction, indexStart, indexEnd, blockTransactionHashes);

                    Set<BlockTransactionHash> setReferences = new HashSet<>();
                    for(Set<BlockTransactionHash> outputReferences : outputTransactionReferences) {
                        if(outputReferences != null) {
                            setReferences.addAll(outputReferences);
                        }
                    }
                    setReferences.remove(null);
                    setReferences.remove(UNFETCHABLE_BLOCK_TRANSACTION);
                    setReferences.removeIf(ref -> transactionMap.get(ref.getHash()) != null);

                    List<BlockTransaction> blockTransactions = new ArrayList<>(transaction.getOutputs().size());
                    for(int i = 0; i < transaction.getOutputs().size(); i++) {
                        blockTransactions.add(null);
                    }

                    if(!setReferences.isEmpty()) {
                        Map<Integer, BlockHeader> blockHeaderMap = electrumServer.getBlockHeaders(null, setReferences);
                        transactionMap.putAll(electrumServer.getTransactions(null, setReferences, blockHeaderMap));
                    }

                    for(int i = 0; i < outputTransactionReferences.size(); i++) {
                        Set<BlockTransactionHash> outputReferences = outputTransactionReferences.get(i);
                        if(outputReferences != null) {
                            for(BlockTransactionHash reference : outputReferences) {
                                if(reference == UNFETCHABLE_BLOCK_TRANSACTION) {
                                    if(blockTransactions.get(i) == null) {
                                        blockTransactions.set(i, UNFETCHABLE_BLOCK_TRANSACTION);
                                    }
                                } else {
                                    BlockTransaction blockTransaction = transactionMap.get(reference.getHash());
                                    if(blockTransaction.equals(UNFETCHABLE_BLOCK_TRANSACTION)) {
                                        if(blockTransactions.get(i) == null) {
                                            blockTransactions.set(i, UNFETCHABLE_BLOCK_TRANSACTION);
                                        }
                                    } else {
                                        for(TransactionInput input : blockTransaction.getTransaction().getInputs()) {
                                            if(input.getOutpoint().getHash().equals(transaction.getTxId()) && input.getOutpoint().getIndex() == i) {
                                                BlockTransaction previousTx = blockTransactions.set(i, blockTransaction);
                                                if(previousTx != null && !previousTx.equals(UNFETCHABLE_BLOCK_TRANSACTION)) {
                                                    throw new IllegalStateException("Double spend detected for output #" + i + " on hash " + reference.getHash());
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    return blockTransactions;
                }
            };
        }
    }

    public static class BroadcastTransactionService extends Service<Sha256Hash> {
        private final Transaction transaction;

        public BroadcastTransactionService(Transaction transaction) {
            this.transaction = transaction;
        }

        @Override
        protected Task<Sha256Hash> createTask() {
            return new Task<>() {
                protected Sha256Hash call() throws ServerException {
                    ElectrumServer electrumServer = new ElectrumServer();
                    return electrumServer.broadcastTransactionPrivately(transaction);
                }
            };
        }
    }

    public static class FeeRatesService extends Service<FeeRatesUpdatedEvent> {
        @Override
        protected Task<FeeRatesUpdatedEvent> createTask() {
            return new Task<>() {
                protected FeeRatesUpdatedEvent call() throws ServerException {
                    ElectrumServer electrumServer = new ElectrumServer();
                    Map<Integer, Double> blockTargetFeeRates = electrumServer.getFeeEstimates(AppServices.TARGET_BLOCKS_RANGE);
                    Set<MempoolRateSize> mempoolRateSizes = electrumServer.getMempoolRateSizes();
                    return new FeeRatesUpdatedEvent(blockTargetFeeRates, mempoolRateSizes);
                }
            };
        }
    }

    /** Completes the server's own estimates with the chosen third party's rates. The value is null when it gave none, and the server's stand. */
    public static class ThirdPartyFeeRatesService extends Service<FeeRatesUpdatedEvent> {
        private final Map<Integer, Double> serverFeeRates;
        private final Set<MempoolRateSize> mempoolRateSizes;
        private final Double minimumRelayFeeRate;

        ThirdPartyFeeRatesService(Map<Integer, Double> serverFeeRates, Set<MempoolRateSize> mempoolRateSizes, Double minimumRelayFeeRate) {
            this.serverFeeRates = serverFeeRates;
            this.mempoolRateSizes = mempoolRateSizes;
            this.minimumRelayFeeRate = minimumRelayFeeRate;
        }

        @Override
        protected Task<FeeRatesUpdatedEvent> createTask() {
            return new Task<>() {
                protected FeeRatesUpdatedEvent call() {
                    Map<Integer, Double> thirdPartyFeeRates = getFeeRatesSource().getBlockTargetFeeRates(serverFeeRates);
                    if(thirdPartyFeeRates.isEmpty()) {
                        return null;
                    }

                    Map<Integer, Double> blockTargetFeeRates = new TreeMap<>(serverFeeRates);
                    blockTargetFeeRates.putAll(thirdPartyFeeRates);
                    raiseToMinimum(blockTargetFeeRates, minimumRelayFeeRate);
                    return new FeeRatesUpdatedEvent(blockTargetFeeRates, mempoolRateSizes);
                }
            };
        }
    }

    public static class WalletDiscoveryService extends Service<Optional<Wallet>> {
        private final List<Wallet> wallets;

        public WalletDiscoveryService(List<Wallet> wallets) {
            this.wallets = wallets;
        }

        @Override
        protected Task<Optional<Wallet>> createTask() {
            return new Task<>() {
                protected Optional<Wallet> call() throws ServerException {
                    ElectrumServer electrumServer = new ElectrumServer();

                    for(int i = 0; i < wallets.size(); i++) {
                        Wallet wallet = wallets.get(i);
                        updateMessage("Checking " + wallet.getScriptType().getName() + "…");
                        updateProgress(i, wallets.size() + StandardAccount.DISCOVERY_ACCOUNTS.size());
                        Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap = new TreeMap<>();
                        electrumServer.getReferences(wallet, wallet.getNode(KeyPurpose.RECEIVE).getChildren(), nodeTransactionMap, 0);
                        if(nodeTransactionMap.values().stream().anyMatch(blockTransactionHashes -> !blockTransactionHashes.isEmpty())) {
                            Wallet masterWalletCopy = wallet.copy();
                            List<StandardAccount> searchAccounts = getStandardAccounts(wallet);
                            Set<StandardAccount> foundAccounts = new LinkedHashSet<>();
                            for(int j = 0; j < searchAccounts.size(); j++) {
                                StandardAccount standardAccount = searchAccounts.get(j);
                                updateMessage("Checking " + standardAccount.getName() + "…");
                                Wallet childWallet = masterWalletCopy.addChildWallet(standardAccount);
                                Map<WalletNode, Set<BlockTransactionHash>> childTransactionMap = new TreeMap<>();
                                electrumServer.getReferences(childWallet, childWallet.getNode(KeyPurpose.RECEIVE).getChildren(), childTransactionMap, 0);
                                if(childTransactionMap.values().stream().anyMatch(blockTransactionHashes -> !blockTransactionHashes.isEmpty())) {
                                    if(StandardAccount.isWhirlpoolAccount(standardAccount)) {
                                        foundAccounts.addAll(StandardAccount.WHIRLPOOL_ACCOUNTS);
                                    } else {
                                        foundAccounts.add(standardAccount);
                                    }
                                }
                                updateProgress(i + j, wallets.size() + StandardAccount.DISCOVERY_ACCOUNTS.size());
                            }

                            for(StandardAccount standardAccount : foundAccounts) {
                                wallet.addChildWallet(standardAccount);
                            }

                            return Optional.of(wallet);
                        }
                    }

                    updateMessage("No existing accounts found.");
                    return Optional.empty();
                }
            };
        }

        private List<StandardAccount> getStandardAccounts(Wallet wallet) {
            if(!wallet.getKeystores().stream().allMatch(Keystore::hasMasterPrivateKey)) {
                return Collections.emptyList();
            }

            List<StandardAccount> accounts = new ArrayList<>();
            for(StandardAccount account : StandardAccount.DISCOVERY_ACCOUNTS) {
                if(account != StandardAccount.ACCOUNT_0 && (!StandardAccount.isWhirlpoolAccount(account) || wallet.getScriptType() == ScriptType.P2WPKH)) {
                    accounts.add(account);
                }
            }

            return accounts;
        }
    }

    public static class AccountDiscoveryService extends Service<List<StandardAccount>> {
        private final Wallet masterWalletCopy;
        private final List<StandardAccount> standardAccounts;
        private final Map<StandardAccount, Keystore> importedKeystores;

        public AccountDiscoveryService(Wallet masterWallet, List<StandardAccount> standardAccounts) {
            this.masterWalletCopy = masterWallet.copy();
            this.standardAccounts = standardAccounts;
            this.importedKeystores = new HashMap<>();
        }

        public AccountDiscoveryService(Wallet masterWallet, Map<StandardAccount, Keystore> importedKeystores) {
            this.masterWalletCopy = masterWallet.copy();
            this.standardAccounts = new ArrayList<>(importedKeystores.keySet());
            this.importedKeystores = importedKeystores;
        }

        @Override
        protected Task<List<StandardAccount>> createTask() {
            return new Task<>() {
                protected List<StandardAccount> call() throws ServerException {
                    ElectrumServer electrumServer = new ElectrumServer();
                    List<StandardAccount> discoveredAccounts = new ArrayList<>();

                    for(StandardAccount standardAccount : standardAccounts) {
                        Wallet wallet = masterWalletCopy.addChildWallet(standardAccount);
                        if(importedKeystores.containsKey(standardAccount)) {
                            wallet.getKeystores().clear();
                            wallet.getKeystores().add(importedKeystores.get(standardAccount));
                        }

                        Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap = new TreeMap<>();
                        electrumServer.getReferences(wallet, wallet.getNode(KeyPurpose.RECEIVE).getChildren(), nodeTransactionMap, 0);
                        if(nodeTransactionMap.values().stream().anyMatch(blockTransactionHashes -> !blockTransactionHashes.isEmpty())) {
                            discoveredAccounts.add(standardAccount);
                        }
                    }

                    return discoveredAccounts;
                }
            };
        }
    }

    public static class AddressUtxosService extends Service<List<TransactionOutput>> {
        private final Address address;
        private final Date since;

        public AddressUtxosService(Address address, Date since) {
            this.address = address;
            this.since = since;
        }

        @Override
        protected Task<List<TransactionOutput>> createTask() {
            return new Task<>() {
                protected List<TransactionOutput> call() throws ServerException {
                    if(ElectrumServer.cormorant != null) {
                        updateProgress(-1, 0);
                        ElectrumServer.cormorant.checkAddressImport(address, since);
                    }

                    ElectrumServer electrumServer = new ElectrumServer();
                    return electrumServer.getUtxos(address);
                }
            };
        }
    }

    public static class PaymentCodesService extends Service<List<Wallet>> {
        private final String walletId;
        private final Wallet wallet;

        public PaymentCodesService(String walletId, Wallet wallet) {
            this.walletId = walletId;
            this.wallet = wallet;
        }

        @Override
        protected Task<List<Wallet>> createTask() {
            return new Task<>() {
                protected List<Wallet> call() throws ServerException {
                    if(ElectrumServer.cormorant != null) {
                        if(!ElectrumServer.cormorant.checkWalletImport(wallet)) {
                            return Collections.emptyList();
                        }
                    }

                    Wallet notificationWallet = wallet.getNotificationWallet();
                    WalletNode notificationNode = notificationWallet.getNode(KeyPurpose.NOTIFICATION);

                    for(Wallet childWallet : wallet.getChildWallets()) {
                        if(childWallet.isBip47()) {
                            WalletNode savedNotificationNode = childWallet.getNode(KeyPurpose.NOTIFICATION);
                            notificationNode.getTransactionOutputs().addAll(savedNotificationNode.getTransactionOutputs());
                            notificationWallet.updateTransactions(childWallet.getTransactions());
                        }
                    }

                    addCalculatedScriptHashes(notificationNode);

                    ElectrumServer electrumServer = new ElectrumServer();
                    Map<WalletNode, Set<BlockTransactionHash>> nodeTransactionMap = electrumServer.getHistory(notificationWallet, List.of(notificationNode));
                    electrumServer.getReferencedTransactions(notificationWallet, nodeTransactionMap);
                    electrumServer.calculateNodeHistory(notificationWallet, nodeTransactionMap);

                    List<Wallet> addedWallets = new ArrayList<>();
                    if(!nodeTransactionMap.isEmpty()) {
                        Set<PaymentCode> paymentCodes = new LinkedHashSet<>();
                        for(BlockTransactionHashIndex output : notificationNode.getTransactionOutputs()) {
                            BlockTransaction blkTx = notificationWallet.getTransactions().get(output.getHash());
                            try {
                                PaymentCode paymentCode = PaymentCode.getPaymentCode(blkTx.getTransaction(), notificationWallet.getKeystores().get(0));
                                if(paymentCodes.add(paymentCode)) {
                                    if(getExistingChildWallet(paymentCode) == null) {
                                        PayNym payNym = Config.get().isUsePayNym() ? getPayNym(paymentCode) : null;
                                        List<ScriptType> scriptTypes = payNym == null || wallet.getScriptType() != ScriptType.P2PKH ? PayNym.getSegwitScriptTypes() : payNym.getScriptTypes();
                                        for(ScriptType childScriptType : scriptTypes) {
                                            String label = (payNym == null ? paymentCode.toAbbreviatedString() : payNym.nymName()) + " " + childScriptType.getName();
                                            Wallet addedWallet = wallet.addChildWallet(paymentCode, childScriptType, output, blkTx, label);
                                            //Check this is a valid payment code, will throw IllegalArgumentException if not
                                            try {
                                                WalletNode receiveNode = new WalletNode(addedWallet, KeyPurpose.RECEIVE, 0);
                                                receiveNode.getPubKey();
                                            } catch(IllegalArgumentException e) {
                                                wallet.getChildWallets().remove(addedWallet);
                                                throw e;
                                            }

                                            addedWallets.add(addedWallet);
                                        }
                                    }
                                }
                            } catch(InvalidPaymentCodeException e) {
                                log.info("Could not determine payment code for notification transaction", e);
                            } catch(IllegalArgumentException e) {
                                log.info("Invalid notification transaction creates illegal payment code", e);
                            }
                        }
                    }

                    return addedWallets;
                }
            };
        }

        private PayNym getPayNym(PaymentCode paymentCode) {
            try {
                return PayNymService.getPayNym(paymentCode.toString()).blockingFirst();
            } catch(Exception e) {
                //ignore
            }

            return null;
        }

        private Wallet getExistingChildWallet(PaymentCode paymentCode) {
            for(Wallet childWallet : wallet.getChildWallets()) {
                if(childWallet.isBip47() && paymentCode.equals(childWallet.getKeystores().get(0).getExternalPaymentCode())) {
                    return childWallet;
                }
            }

            return null;
        }
    }
}
