package com.sparrowwallet.sparrow.whirlpool.dataSource;

import com.google.common.eventbus.Subscribe;
import com.samourai.wallet.api.backend.MinerFeeTarget;
import com.samourai.wallet.api.backend.beans.UnspentOutput;
import com.samourai.wallet.api.backend.beans.WalletResponse;
import com.samourai.wallet.hd.HD_Wallet;
import com.samourai.whirlpool.client.tx0.Tx0ParamService;
import com.samourai.whirlpool.client.wallet.WhirlpoolWallet;
import com.samourai.whirlpool.client.wallet.beans.WhirlpoolUtxo;
import com.samourai.whirlpool.client.wallet.data.chain.ChainSupplier;
import com.samourai.whirlpool.client.wallet.data.dataPersister.DataPersister;
import com.samourai.whirlpool.client.wallet.data.dataSource.WalletResponseDataSource;
import com.samourai.whirlpool.client.wallet.data.minerFee.MinerFeeSupplier;
import com.samourai.whirlpool.client.wallet.data.pool.PoolSupplier;
import com.samourai.whirlpool.client.wallet.data.utxo.BasicUtxoSupplier;
import com.samourai.whirlpool.client.wallet.data.utxo.UtxoData;
import com.samourai.whirlpool.client.wallet.data.utxoConfig.UtxoConfigSupplier;
import com.samourai.whirlpool.client.wallet.data.wallet.WalletSupplier;
import com.sparrowwallet.drongo.ExtendedKey;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.protocol.TransactionInput;
import com.sparrowwallet.drongo.protocol.TransactionOutput;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.NewBlockEvent;
import com.sparrowwallet.sparrow.event.WalletAddressesChangedEvent;
import com.sparrowwallet.sparrow.event.WalletHistoryChangedEvent;
import com.sparrowwallet.sparrow.net.ElectrumServer;
import com.sparrowwallet.sparrow.whirlpool.Whirlpool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

public class SparrowDataSource extends WalletResponseDataSource {
    private static final Logger log = LoggerFactory.getLogger(SparrowDataSource.class);

    //zpub -> open wallet, so a refresh does not re-serialize every open wallet's xpub for every zpub. Keyed by network too;
    //an entry is only trusted while its wallet is still open, and is dropped when it is not or when this data source closes
    private static final Map<String, Wallet> WALLETS_BY_ZPUB = new ConcurrentHashMap<>();

    private final String walletIdentifierPrefix;

    //Refreshes asked for by events run here, never on the FX thread that posts them; a burst of events while one is queued runs it once
    private final ThreadPoolExecutor refreshExecutor;
    private final AtomicBoolean refreshQueued = new AtomicBoolean(false);
    private final AtomicBoolean refreshAfterStarting = new AtomicBoolean(false);

    public SparrowDataSource(
            WhirlpoolWallet whirlpoolWallet,
            HD_Wallet bip44w,
            DataPersister dataPersister)
            throws Exception {
        super(whirlpoolWallet, bip44w, dataPersister);

        // prefix matching <prefix>:master, :Premix, :Postmix
        this.walletIdentifierPrefix = getWhirlpoolWallet().getWalletIdentifier().replace(":master", "");

        this.refreshExecutor = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), runnable -> {
            Thread thread = new Thread(runnable, "Whirlpool-Refresh");
            thread.setDaemon(true);
            return thread;
        });
        this.refreshExecutor.allowCoreThreadTimeOut(true);
    }

    @Override
    public void open() throws Exception {
        super.open();
        EventManager.get().register(this);
    }

    @Override
    public void close() throws Exception {
        EventManager.get().unregister(this);
        refreshExecutor.shutdown();
        try {
            for(String zpub : getWalletSupplier().getPubs(true)) {
                WALLETS_BY_ZPUB.remove(walletCacheKey(zpub));
            }
        } catch(Exception e) {
            log.debug("Error clearing wallet cache", e);
        }
        super.close();
    }

    @Override
    protected WalletResponse fetchWalletResponse() throws Exception {
        WalletResponse walletResponse = new WalletResponse();
        walletResponse.wallet = new WalletResponse.Wallet();

        Map<Sha256Hash, BlockTransaction> allTransactions = new HashMap<>();
        Map<Sha256Hash, String> allTransactionsZpubs = new HashMap<>();
        List<WalletResponse.Address> addresses = new ArrayList<>();
        List<WalletResponse.Tx> txes = new ArrayList<>();
        List<UnspentOutput> unspentOutputs = new ArrayList<>();
        int storedBlockHeight = 0;

        String[] zpubs = getWalletSupplier().getPubs(true);
        for(String zpub : zpubs) {
            Wallet wallet = getWallet(zpub);
            if(wallet == null) {
                log.debug("No wallet for " + zpub + " found");
                continue;
            }

            Map<Sha256Hash, BlockTransaction> walletTransactions = wallet.getWalletTransactions();
            allTransactions.putAll(walletTransactions);
            walletTransactions.keySet().forEach(txid -> allTransactionsZpubs.put(txid, zpub));
            if(wallet.getStoredBlockHeight() != null) {
                storedBlockHeight = Math.max(storedBlockHeight, wallet.getStoredBlockHeight());
            }

            WalletResponse.Address address = new WalletResponse.Address();
            List<ExtendedKey.Header> headers = ExtendedKey.Header.getHeaders(Network.get());
            ExtendedKey.Header header = headers.stream().filter(head -> head.getDefaultScriptType().equals(wallet.getScriptType()) && !head.isPrivateKey()).findFirst().orElse(ExtendedKey.Header.xpub);
            address.address = wallet.getKeystores().get(0).getExtendedPublicKey().toString(header);
            int receiveIndex = wallet.getNode(KeyPurpose.RECEIVE).getHighestUsedIndex() == null ? 0 : wallet.getNode(KeyPurpose.RECEIVE).getHighestUsedIndex() + 1;
            address.account_index = wallet.getMixConfig() != null ? Math.max(receiveIndex, wallet.getMixConfig().getReceiveIndex()) : receiveIndex;
            int changeIndex = wallet.getNode(KeyPurpose.CHANGE).getHighestUsedIndex() == null ? 0 : wallet.getNode(KeyPurpose.CHANGE).getHighestUsedIndex() + 1;
            address.change_index = wallet.getMixConfig() != null ? Math.max(changeIndex, wallet.getMixConfig().getChangeIndex()) : changeIndex;
            address.n_tx = walletTransactions.size();
            addresses.add(address);

            for(Map.Entry<BlockTransactionHashIndex, WalletNode> utxo : wallet.getSpendableUtxos().entrySet()) {
                //A swap refund came back to Postmix change from a failed swap: it is never offered to Whirlpool
                if(!eligibleForWhirlpool(utxo.getValue())) {
                    continue;
                }
                BlockTransaction blockTransaction = wallet.getWalletTransaction(utxo.getKey().getHash());
                if(blockTransaction != null) {
                    unspentOutputs.add(Whirlpool.getUnspentOutput(utxo.getValue(), blockTransaction, (int)utxo.getKey().getIndex()));
                }
            }
        }

        for(BlockTransaction blockTransaction : allTransactions.values()) {
            WalletResponse.Tx tx = new WalletResponse.Tx();
            tx.block_height = blockTransaction.getHeight();
            tx.hash = blockTransaction.getHashAsString();
            tx.locktime = blockTransaction.getTransaction().getLocktime();
            tx.version = (int)blockTransaction.getTransaction().getVersion();

            tx.inputs = new WalletResponse.TxInput[blockTransaction.getTransaction().getInputs().size()];
            for(int i = 0; i < blockTransaction.getTransaction().getInputs().size(); i++) {
                TransactionInput txInput = blockTransaction.getTransaction().getInputs().get(i);
                tx.inputs[i] = new WalletResponse.TxInput();
                tx.inputs[i].vin = txInput.getIndex();
                tx.inputs[i].sequence = txInput.getSequenceNumber();
                if(allTransactionsZpubs.containsKey(txInput.getOutpoint().getHash())) {
                    tx.inputs[i].prev_out = new WalletResponse.TxOut();
                    tx.inputs[i].prev_out.txid = txInput.getOutpoint().getHash().toString();
                    tx.inputs[i].prev_out.vout = (int)txInput.getOutpoint().getIndex();

                    BlockTransaction spentTransaction = allTransactions.get(txInput.getOutpoint().getHash());
                    if(spentTransaction != null) {
                        TransactionOutput spentOutput = spentTransaction.getTransaction().getOutputs().get((int)txInput.getOutpoint().getIndex());
                        tx.inputs[i].prev_out.value = spentOutput.getValue();
                    }

                    tx.inputs[i].prev_out.xpub = new UnspentOutput.Xpub();
                    tx.inputs[i].prev_out.xpub.m = allTransactionsZpubs.get(txInput.getOutpoint().getHash());
                }
            }

            tx.out = new WalletResponse.TxOutput[blockTransaction.getTransaction().getOutputs().size()];
            for(int i = 0; i < blockTransaction.getTransaction().getOutputs().size(); i++) {
                TransactionOutput txOutput = blockTransaction.getTransaction().getOutputs().get(i);
                tx.out[i] = new WalletResponse.TxOutput();
                tx.out[i].n = txOutput.getIndex();
                tx.out[i].value = txOutput.getValue();
                tx.out[i].xpub = new UnspentOutput.Xpub();
                tx.out[i].xpub.m = allTransactionsZpubs.get(blockTransaction.getHash());
            }

            txes.add(tx);
        }

        walletResponse.addresses = addresses.toArray(new WalletResponse.Address[0]);
        walletResponse.txs = txes.toArray(new WalletResponse.Tx[0]);
        walletResponse.unspent_outputs = unspentOutputs.toArray(new UnspentOutput[0]);

        walletResponse.info = new WalletResponse.Info();
        walletResponse.info.latest_block = new WalletResponse.InfoBlock();
        walletResponse.info.latest_block.height = AppServices.getCurrentBlockHeight() == null ? storedBlockHeight : AppServices.getCurrentBlockHeight();
        walletResponse.info.latest_block.hash = Sha256Hash.ZERO_HASH.toString();
        walletResponse.info.latest_block.time = AppServices.getLatestBlockHeader() == null ? 1 : AppServices.getLatestBlockHeader().getTime();

        walletResponse.info.fees = new LinkedHashMap<>();
        for(MinerFeeTarget target : MinerFeeTarget.values()) {
            walletResponse.info.fees.put(target.getValue(), getMinerFeeSupplier().getFee(target));
        }

        return walletResponse;
    }

    @Override
    protected BasicUtxoSupplier computeUtxoSupplier(WhirlpoolWallet whirlpoolWallet, WalletSupplier walletSupplier, UtxoConfigSupplier utxoConfigSupplier, ChainSupplier chainSupplier, PoolSupplier poolSupplier, Tx0ParamService tx0ParamService) throws Exception {
        return new BasicUtxoSupplier(
                walletSupplier,
                utxoConfigSupplier,
                chainSupplier,
                poolSupplier,
                tx0ParamService) {
            @Override
            public void refresh() throws Exception {
                SparrowDataSource.this.refresh();
            }

            @Override
            protected void onUtxoChanges(UtxoData utxoData) {
                super.onUtxoChanges(utxoData);
                whirlpoolWallet.onUtxoChanges(utxoData);
            }

            @Override
            protected byte[] _getPrivKeyBytes(WhirlpoolUtxo whirlpoolUtxo) {
                UnspentOutput utxo = whirlpoolUtxo.getUtxo();
                Wallet wallet = getWallet(utxo.xpub.m);
                Map<BlockTransactionHashIndex, WalletNode> walletUtxos = wallet.getWalletUtxos();
                WalletNode node = walletUtxos.entrySet().stream()
                        .filter(entry -> entry.getKey().getHash().equals(Sha256Hash.wrap(utxo.tx_hash)) && entry.getKey().getIndex() == utxo.tx_output_n)
                        .map(Map.Entry::getValue)
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("Cannot find UTXO " + utxo));

                if(node.getWallet().isBip47()) {
                    try {
                        Keystore keystore = node.getWallet().getKeystores().get(0);
                        return keystore.getKey(node).getPrivKeyBytes();
                    } catch(Exception e) {
                        log.error("Error getting private key", e);
                    }
                }

                return null;
            }
        };
    }

    @Override
    public void pushTx(String txHex) throws Exception {
        Transaction transaction = new Transaction(Utils.hexToBytes(txHex));
        ElectrumServer electrumServer = new ElectrumServer();
        electrumServer.broadcastTransactionPrivately(transaction);
    }

    @Override
    public MinerFeeSupplier getMinerFeeSupplier() {
        return SparrowMinerFeeSupplier.getInstance();
    }

    static Wallet getWallet(String zpub) {
        Set<Wallet> openWallets = AppServices.get().getOpenWallets().keySet();
        String key = walletCacheKey(zpub);
        Wallet cached = WALLETS_BY_ZPUB.get(key);
        if(cached != null) {
            if(openWallets.contains(cached)) {
                return cached;
            }
            WALLETS_BY_ZPUB.remove(key, cached);
        }

        Wallet wallet = findWallet(openWallets, zpub);
        if(wallet != null) {
            WALLETS_BY_ZPUB.put(key, wallet);
        }
        return wallet;
    }

    private static String walletCacheKey(String zpub) {
        return Network.get().getName() + ":" + zpub;
    }

    static Wallet findWallet(Collection<Wallet> openWallets, String zpub) {
        return openWallets.stream()
                .filter(wallet -> {
                    try {
                        List<ExtendedKey.Header> headers = ExtendedKey.Header.getHeaders(Network.get());
                        ExtendedKey.Header header = headers.stream().filter(head -> head.getDefaultScriptType().equals(wallet.getScriptType()) && !head.isPrivateKey()).findFirst().orElse(ExtendedKey.Header.xpub);
                        ExtendedKey extPubKey = wallet.getKeystores().get(0).getExtendedPublicKey();
                        return extPubKey.toString(header).equals(zpub);
                    } catch(Exception e) {
                        return false;
                    }
                })
                .findFirst()
                .orElse(null);
    }

    @Subscribe
    public void walletHistoryChanged(WalletHistoryChangedEvent event) {
        refreshWallet(event.getWalletId(), event.getWallet());
    }

    @Subscribe
    public void walletAddressesChanged(WalletAddressesChangedEvent event) {
        refreshWallet(event.getWalletId(), event.getWallet());
    }

    @Subscribe
    public void newBlock(NewBlockEvent event) {
        requestRefresh();
    }

    private void refreshWallet(String walletId, Wallet wallet) {
        try {
            // match <prefix>:master, :Premix, :Postmix
            if(walletId.startsWith(walletIdentifierPrefix) && (wallet.isWhirlpoolMasterWallet() || wallet.isWhirlpoolChildWallet())) {
                //Avoid refreshing the wallet after it has been opened, but before it has been started: wait for the start to finish
                Whirlpool whirlpool = AppServices.getWhirlpoolServices().getWhirlpool(wallet);
                if(whirlpool == null) {
                    requestRefresh();
                } else if(refreshAfterStarting.compareAndSet(false, true)) {
                    whirlpool.runWhenNotStarting(() -> {
                        refreshAfterStarting.set(false);
                        requestRefresh();
                    });
                }
            }
        } catch (Exception e) {
            log.error("Error refreshing wallet", e);
        }
    }

    /** Queues a refresh on the refresh thread, unless one is already queued that has not started yet */
    void requestRefresh() {
        if(!refreshQueued.compareAndSet(false, true)) {
            return;
        }

        try {
            refreshExecutor.execute(() -> {
                refreshQueued.set(false);
                if(refreshExecutor.isShutdown()) {
                    //close() was called while this was queued: do not read wallets or push to a closed Whirlpool wallet
                    return;
                }
                try {
                    refresh();
                } catch(Exception e) {
                    log.error("Error refreshing wallet", e);
                }
            });
        } catch(RejectedExecutionException e) {
            //Closed
            refreshQueued.set(false);
        }
    }

    /** Whether a coin may be handed to Whirlpool at all: never a swap refund, whatever its amount */
    public static boolean eligibleForWhirlpool(WalletNode node) {
        return !com.sparrowwallet.sparrow.swap.SwapRefunds.isRefundNode(node);
    }
}
