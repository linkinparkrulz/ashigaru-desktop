package com.sparrowwallet.sparrow.net;

import com.github.arteam.simplejsonrpc.client.Transport;
import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** How a first sync searches for used addresses: every one within the gap limit is found, in few rounds on a long history */
class LookAheadTest {
    private final Map<String, Transaction> usedScriptHashes = new HashMap<>();
    private final Set<String> asked = new LinkedHashSet<>();
    private int rounds;
    private Object previousRpc;
    private Object previousTransport;

    @BeforeEach
    void connectToNothing() throws Exception {
        previousRpc = field("electrumServerRpc").get(null);
        previousTransport = field("transport").get(null);
        field("transport").set(null, new NoTransport());
    }

    @AfterEach
    void restore() throws Exception {
        field("electrumServerRpc").set(null, previousRpc);
        field("transport").set(null, previousTransport);
        asked.forEach(scriptHash -> {
            ElectrumServer.getSubscribedScriptHashes().remove(scriptHash);
            ScriptHashHistory.clear(scriptHash);
        });
    }

    @Test
    void lookAheadStartsAtTheGapLimitAndDoublesToItsLimit() {
        List<Integer> steps = new ArrayList<>();
        for(int i = 0, ahead = 0; i < 8; i++) {
            steps.add(ahead = ElectrumServer.nextLookAhead(ahead, 20));
        }
        assertEquals(List.of(20, 40, 80, 160, 320, 640, 1000, 1000), steps);
    }

    @Test
    void aLongHistoryIsFoundInFewRounds() throws Exception {
        assertEquals(500, sync(new BatchedRpc(), range(500)));
        assertTrue(rounds <= 8, rounds + " rounds");
        assertTrue(asked.size() <= 1040, asked.size() + " addresses asked about");
    }

    @Test
    void everyAddressWithinTheGapLimitIsFound() throws Exception {
        //Used addresses with the widest gaps the limit allows, so each depends on the one before being found
        List<Integer> used = new ArrayList<>();
        for(int i = 19; i < 1500; i += 20) {
            used.add(i);
        }
        assertEquals(used.size(), sync(new BatchedRpc(), used));
    }

    @Test
    void receiveAndChangeAddressesAreSearchedInTheSameRounds() throws Exception {
        pay(KeyPurpose.RECEIVE, range(300));
        pay(KeyPurpose.CHANGE, range(200));
        assertEquals(500, sync(new BatchedRpc()));
        assertTrue(rounds <= 7, rounds + " rounds");
    }

    @Test
    void receivingOnTheLastAddressLooksNoFurtherThanTheGapLimit() throws Exception {
        sync(new BatchedRpc(), List.of(19));
        assertEquals(60, asked.size(), "receive addresses 0 to 39 and change addresses 0 to 19");
    }

    @Test
    void aServerWithoutBatchingIsNotAskedForMore() throws Exception {
        assertEquals(100, sync(new SimpleRpc(), range(100)));
        assertEquals(140, asked.size());
    }

    /** Syncs an empty wallet whose receive addresses at these indexes were each paid once, and returns how many were found */
    private int sync(ElectrumServerRpc rpc, List<Integer> used) throws Exception {
        pay(KeyPurpose.RECEIVE, used);
        return sync(rpc);
    }

    private void pay(KeyPurpose keyPurpose, List<Integer> used) throws Exception {
        Wallet payee = SampleWallets.whirlpoolWallet("lookahead");
        WalletNode payeeNode = payee.getNode(keyPurpose);
        payeeNode.fillToIndex(payee, Collections.max(used));
        for(WalletNode node : payeeNode.getChildren()) {
            if(used.contains(node.getIndex())) {
                Transaction tx = new Transaction();
                tx.addInput(Sha256Hash.of(new byte[] {(byte)keyPurpose.getPathIndex().num(), (byte)node.getIndex(), (byte)(node.getIndex() >> 8)}), 0, new Script(new byte[0]));
                tx.addOutput(10_000, node.getAddress());
                usedScriptHashes.put(ElectrumServer.getScriptHash(node), tx);
            }
        }
    }

    private int sync(ElectrumServerRpc rpc) throws Exception {
        field("electrumServerRpc").set(null, rpc);
        Wallet wallet = SampleWallets.whirlpoolWallet("lookahead");
        Map<WalletNode, Set<BlockTransactionHash>> history = new ElectrumServer().getHistory(wallet);
        return (int)history.values().stream().filter(references -> !references.isEmpty()).count();
    }

    private static List<Integer> range(int count) {
        List<Integer> range = new ArrayList<>();
        for(int i = 0; i < count; i++) {
            range.add(i);
        }
        return range;
    }

    private Map<String, String> subscribe(Map<String, String> pathScriptHashes) {
        rounds++;
        Map<String, String> statuses = new LinkedHashMap<>();
        pathScriptHashes.forEach((path, scriptHash) -> {
            asked.add(scriptHash);
            statuses.put(path, usedScriptHashes.containsKey(scriptHash) ? "status-" + scriptHash : null);
        });
        return statuses;
    }

    private Map<String, ScriptHashTx[]> history(Map<String, String> pathScriptHashes) {
        Map<String, ScriptHashTx[]> histories = new LinkedHashMap<>();
        pathScriptHashes.forEach((path, scriptHash) -> {
            ScriptHashTx tx = new ScriptHashTx();
            tx.tx_hash = usedScriptHashes.get(scriptHash).getTxId().toString();
            tx.height = 100;
            histories.put(path, new ScriptHashTx[] {tx});
        });
        return histories;
    }

    private Map<Integer, String> headers(Set<Integer> heights) {
        Map<Integer, String> headers = new HashMap<>();
        for(Integer height : heights) {
            headers.put(height, com.sparrowwallet.drongo.Utils.bytesToHex(new BlockHeader(1, Sha256Hash.ZERO_HASH, Sha256Hash.ZERO_HASH, null, 1_300_000_000L, 0x1d00ffffL, height).bitcoinSerialize()));
        }
        return headers;
    }

    private Map<String, String> transactions(Set<String> txids) {
        Map<String, String> transactions = new HashMap<>();
        for(Transaction tx : usedScriptHashes.values()) {
            if(txids.contains(tx.getTxId().toString())) {
                transactions.put(tx.getTxId().toString(), com.sparrowwallet.drongo.Utils.bytesToHex(tx.bitcoinSerialize()));
            }
        }
        return transactions;
    }

    private class BatchedRpc extends BatchedElectrumServerRpc {
        @Override
        public Map<String, String> subscribeScriptHashes(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes) {
            return subscribe(pathScriptHashes);
        }

        @Override
        public Map<String, ScriptHashTx[]> getScriptHashHistory(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes, boolean failOnError) {
            return history(pathScriptHashes);
        }

        @Override
        public Map<Integer, String> getBlockHeaders(Transport transport, Wallet wallet, Set<Integer> blockHeights) {
            return headers(blockHeights);
        }

        @Override
        public Map<String, String> getTransactions(Transport transport, Wallet wallet, Set<String> txids) {
            return transactions(txids);
        }
    }

    private class SimpleRpc extends SimpleElectrumServerRpc {
        @Override
        public Map<String, String> subscribeScriptHashes(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes) {
            return subscribe(pathScriptHashes);
        }

        @Override
        public Map<String, ScriptHashTx[]> getScriptHashHistory(Transport transport, Wallet wallet, Map<String, String> pathScriptHashes, boolean failOnError) {
            return history(pathScriptHashes);
        }

        @Override
        public Map<Integer, String> getBlockHeaders(Transport transport, Wallet wallet, Set<Integer> blockHeights) {
            return headers(blockHeights);
        }

        @Override
        public Map<String, String> getTransactions(Transport transport, Wallet wallet, Set<String> txids) {
            return transactions(txids);
        }
    }

    private static class NoTransport implements CloseableTransport {
        @Override
        public String pass(String request) throws IOException {
            throw new IOException("Not connected to anything");
        }

        @Override
        public void connect() {}

        @Override
        public boolean isConnected() {
            return true;
        }

        @Override
        public boolean isClosed() {
            return false;
        }

        @Override
        public void close() {}
    }

    private static Field field(String name) throws Exception {
        Field field = ElectrumServer.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
