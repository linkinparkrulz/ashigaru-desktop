package com.sparrowwallet.sparrow.net;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Labels passed from coin to coin during a sync, while the accounts of a wallet sync at the same time */
class SyncLabelsTest {
    @Test
    void badbankIsReadWhileDepositIsStillSyncing() throws Exception {
        Wallet deposit = SampleWallets.whirlpoolWallet("race");
        Wallet badbank = deposit.getChildWallet(StandardAccount.WHIRLPOOL_BADBANK);
        WalletNode receive = deposit.getNode(KeyPurpose.RECEIVE);
        WalletNode first = receive.getChildren().iterator().next();
        BlockTransactionHashIndex change = coin("change", 0);

        AtomicBoolean done = new AtomicBoolean();
        AtomicReference<Throwable> depositFailure = new AtomicReference<>();
        Thread depositSync = new Thread(() -> {
            try {
                for(int i = 0; !done.get(); i++) {
                    first.updateTransactionOutputs(deposit, new TreeSet<>(Set.of(coin("a" + i, 0), coin("b" + i, 1), coin("c" + i, 2))));
                    if(receive.getChildren().size() < 3000) {
                        receive.fillToIndex(deposit, receive.getChildren().size());
                    }
                }
            } catch(Throwable t) {
                depositFailure.set(t);
            }
        });
        depositSync.start();
        try {
            ElectrumServer electrumServer = new ElectrumServer();
            long end = System.nanoTime() + 1_000_000_000L;
            while(System.nanoTime() < end) {
                electrumServer.copyBadbankLabels(badbank, new TreeSet<>(Set.of(change)));
            }
        } finally {
            done.set(true);
            depositSync.join();
        }
        assertNull(depositFailure.get());
    }

    @Test
    void aLabelPassesAlongRemixesWhateverOrderTheirAddressesAreIn() throws Exception {
        Wallet master = SampleWallets.whirlpoolWallet("chain");
        Wallet postmix = master.getChildWallet(StandardAccount.WHIRLPOOL_POSTMIX);
        List<WalletNode> nodes = new ArrayList<>(postmix.getNode(KeyPurpose.RECEIVE).getChildren());
        Map<WalletNode, Set<BlockTransactionHash>> history = new TreeMap<>();

        //Three mixes of one coin, each paying the next address
        Transaction mix1 = tx(null, nodes.get(0));
        Transaction mix2 = tx(mix1, nodes.get(1));
        Transaction mix3 = tx(mix2, nodes.get(2));
        int height = 100;
        for(Transaction mix : List.of(mix1, mix2, mix3)) {
            postmix.updateTransactions(Map.of(mix.getTxId(), new BlockTransaction(mix.getTxId(), height++, new Date(), 0L, mix)));
            master.getUtxoMixes().put(Sha256Hash.of((mix.getTxId() + ":0").getBytes(StandardCharsets.UTF_8)), new UtxoMixData(1, null));
        }
        history.put(nodes.get(0), refs(postmix, mix1, mix2));
        history.put(nodes.get(1), refs(postmix, mix2, mix3));
        history.put(nodes.get(2), refs(postmix, mix3));

        BlockTransactionHashIndex labelled = new BlockTransactionHashIndex(mix1.getTxId(), 100, new Date(), 0L, 0, 5_000);
        labelled.setLabel("Savings");
        nodes.get(0).updateTransactionOutputs(postmix, new TreeSet<>(Set.of(labelled)));

        new ElectrumServer().calculateNodeHistory(postmix, history);

        for(int i = 0; i < 3; i++) {
            assertEquals("Savings", nodes.get(i).getTransactionOutputs().iterator().next().getLabel(), "address " + i);
        }
    }

    @Test
    void coinsAreGatheredOncePerSyncNotOncePerAddress() throws Exception {
        AtomicBoolean counting = new AtomicBoolean();
        int[] gathered = new int[1];
        Wallet master = SampleWallets.whirlpoolWallet("once");
        Wallet sample = master.getChildWallet(StandardAccount.WHIRLPOOL_POSTMIX);
        Wallet postmix = new Wallet(sample.getName()) {
            @Override
            public Map<BlockTransactionHashIndex, WalletNode> getWalletTxos() {
                if(counting.get()) {
                    gathered[0]++;
                }
                return super.getWalletTxos();
            }
        };
        postmix.setPolicyType(sample.getPolicyType());
        postmix.setScriptType(sample.getScriptType());
        postmix.getKeystores().addAll(sample.getKeystores());
        postmix.setDefaultPolicy(sample.getDefaultPolicy());
        postmix.setMasterWallet(master);

        List<WalletNode> nodes = new ArrayList<>(postmix.getNode(KeyPurpose.RECEIVE).getChildren());
        Map<WalletNode, Set<BlockTransactionHash>> history = new TreeMap<>();
        for(int i = 0; i < 10; i++) {
            Transaction mix = tx(null, nodes.get(i));
            postmix.updateTransactions(Map.of(mix.getTxId(), new BlockTransaction(mix.getTxId(), 100 + i, new Date(), 0L, mix)));
            history.put(nodes.get(i), refs(postmix, mix));
        }

        assertEquals(StandardAccount.WHIRLPOOL_POSTMIX, postmix.getStandardAccountType());
        counting.set(true);
        new ElectrumServer().calculateNodeHistory(postmix, history);
        assertEquals(1, gathered[0]);
        assertTrue(nodes.subList(0, 10).stream().allMatch(WalletNode::isUsed));
    }

    private static Transaction tx(Transaction spent, WalletNode to) {
        Transaction tx = new Transaction();
        tx.addInput(spent == null ? Sha256Hash.of(to.toString().getBytes(StandardCharsets.UTF_8)) : spent.getTxId(), 0, new Script(new byte[0]));
        tx.addOutput(5_000, to.getAddress());
        tx.addOutput(1_000, new ECKey());
        return tx;
    }

    private static Set<BlockTransactionHash> refs(Wallet wallet, Transaction... txes) {
        Set<BlockTransactionHash> refs = new TreeSet<>();
        for(Transaction tx : txes) {
            refs.add(new BlockTransactionHashIndex(tx.getTxId(), wallet.getTransactions().get(tx.getTxId()).getHeight(), null, 0L, 0, 0));
        }
        return refs;
    }

    private static BlockTransactionHashIndex coin(String name, int index) {
        return new BlockTransactionHashIndex(Sha256Hash.of(name.getBytes(StandardCharsets.UTF_8)), 100, new Date(), 0L, index, 1_000);
    }
}
