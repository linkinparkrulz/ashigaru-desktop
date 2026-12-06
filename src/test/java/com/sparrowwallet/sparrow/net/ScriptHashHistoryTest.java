package com.sparrowwallet.sparrow.net;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.protocol.*;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** T10c: the script-hash statuses and history diffing moved out of ElectrumServer give the answers the inline code did */
class ScriptHashHistoryTest {
    private static final Date DATE = new Date(1_700_000_000_000L);

    /** A wallet with coins received, spent with change, and two coins to one address at one height */
    private static Wallet busyWallet(String name) throws Exception {
        Wallet wallet = SampleWallets.whirlpoolWallet(name);
        wallet.setStoredBlockHeight(800_500);
        BlockTransactionHashIndex first = SampleWallets.fund(wallet, 0, 100_000L, 800_000, DATE, "first");
        SampleWallets.fund(wallet, 1, 200_000L, 800_010, DATE, null);
        SampleWallets.fund(wallet, 2, 300_000L, 0, null, "unconfirmed");
        SampleWallets.spendWithChange(wallet, first, 40_000L, 59_000L, 0, 800_020, DATE);
        //Two receipts to index 3 at one height: their order within the block is not known
        BlockTransactionHashIndex a = SampleWallets.fund(wallet, 3, 10_000L, 800_030, DATE, null);
        WalletNode node3 = wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(n -> n.getIndex() == 3).findFirst().orElseThrow();
        Set<BlockTransactionHashIndex> before = new TreeSet<>(node3.getTransactionOutputs());
        BlockTransactionHashIndex b = SampleWallets.fund(wallet, 3, 20_000L, 800_030, DATE, null);
        before.add(b);
        node3.updateTransactionOutputs(wallet, before);
        assertEquals(2, node3.getTransactionOutputs().size(), "both coins at index 3: " + a + ", " + b);
        return wallet;
    }

    private static List<WalletNode> nodes(Wallet wallet) {
        List<WalletNode> nodes = new ArrayList<>(wallet.getNode(KeyPurpose.RECEIVE).getChildren());
        nodes.addAll(wallet.getNode(KeyPurpose.CHANGE).getChildren());
        return nodes;
    }

    @Test
    void statusesAreTheSameAsTheInlineCodeGave() throws Exception {
        Wallet wallet = busyWallet("status");
        int withHistory = 0;
        for(WalletNode node : nodes(wallet)) {
            String scriptHash = ElectrumServer.getScriptHash(node);
            Set<String> sameHeightBefore = new HashSet<>();
            String expected = statusAsBefore(scriptHash, node, sameHeightBefore);
            assertEquals(expected, ScriptHashHistory.status(scriptHash, node), node.toString());
            assertEquals(sameHeightBefore.contains(scriptHash), ScriptHashHistory.sameHeight(scriptHash), node.toString());
            if(expected != null) withHistory++;
            ScriptHashHistory.clear(scriptHash);
        }
        assertEquals(5, withHistory, "four receive addresses and one change address have history");
    }

    @Test
    void aNodeWithoutHistoryHasNoStatusAndTheStatusIsTheHashOfItsTransactions() throws Exception {
        Wallet wallet = SampleWallets.whirlpoolWallet("plain");
        wallet.getNode(KeyPurpose.RECEIVE).fillToIndex(wallet, 1);
        WalletNode empty = wallet.getNode(KeyPurpose.RECEIVE).getChildren().iterator().next();
        assertNull(ScriptHashHistory.status(ElectrumServer.getScriptHash(empty), empty));

        BlockTransactionHashIndex coin = SampleWallets.fund(wallet, 1, 5_000L, 800_001, DATE, null);
        WalletNode node = wallet.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(n -> n.getIndex() == 1).findFirst().orElseThrow();
        String expected = Utils.bytesToHex(Sha256Hash.hash((coin.getHash() + ":800001:").getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected, ScriptHashHistory.status(ElectrumServer.getScriptHash(node), node));
    }

    @Test
    void retrievedStatusesAreRecordedAndOnlyChangesReported() throws Exception {
        Wallet wallet = busyWallet("retrieved");
        List<WalletNode> nodes = nodes(wallet);
        Map<String, String> statuses = new HashMap<>();
        for(WalletNode node : nodes) {
            statuses.put(ElectrumServer.getScriptHash(node), node.getTransactionOutputs().isEmpty() ? null : "s-" + node.getDerivationPath());
        }
        try {
            Set<WalletNode> changed = ScriptHashHistory.recordRetrieved(nodes, statuses::get);
            Set<WalletNode> used = nodes.stream().filter(n -> !n.getTransactionOutputs().isEmpty()).collect(Collectors.toSet());
            assertEquals(used, changed, "only nodes whose status differs from the null they had are new");
            for(WalletNode node : nodes) {
                assertEquals(statuses.get(ElectrumServer.getScriptHash(node)), ScriptHashHistory.retrieved(ElectrumServer.getScriptHash(node)));
            }
            assertTrue(ScriptHashHistory.recordRetrieved(nodes, statuses::get).isEmpty(), "the same statuses again are no change");

            WalletNode one = used.iterator().next();
            statuses.put(ElectrumServer.getScriptHash(one), "moved");
            assertEquals(Set.of(one), ScriptHashHistory.recordRetrieved(nodes, statuses::get));
        } finally {
            nodes.forEach(n -> ScriptHashHistory.clear(ElectrumServer.getScriptHash(n)));
        }
    }

    @Test
    void calculatedStatusesOnlyFillGaps() throws Exception {
        Wallet wallet = busyWallet("calculated");
        WalletNode used = nodes(wallet).stream().filter(n -> !n.getTransactionOutputs().isEmpty()).findFirst().orElseThrow();
        String scriptHash = ElectrumServer.getScriptHash(used);
        try {
            ScriptHashHistory.recordRetrieved(List.of(used), sh -> "from-server");
            ScriptHashHistory.addCalculated(wallet);
            assertEquals("from-server", ScriptHashHistory.retrieved(scriptHash), "a retrieved status is kept");

            Map<String, String> calculated = ScriptHashHistory.calculated(wallet);
            assertEquals(nodes(wallet).size(), calculated.size());
            for(WalletNode node : nodes(wallet)) {
                String hash = ElectrumServer.getScriptHash(node);
                assertEquals(ScriptHashHistory.status(hash, node), calculated.get(hash));
                if(node != used) {
                    assertEquals(calculated.get(hash), ScriptHashHistory.retrieved(hash));
                }
            }
        } finally {
            nodes(wallet).forEach(n -> ScriptHashHistory.clear(ElectrumServer.getScriptHash(n)));
        }
    }

    @Test
    void allUsedNodesChangedNeedsEveryUsedNodeAndNotOnlySameHeightOnes() throws Exception {
        Wallet wallet = busyWallet("allchanged");
        try {
            Map<WalletNode, Set<BlockTransactionHashIndex>> walletNodes = wallet.getWalletNodes();
            Set<WalletNode> used = walletNodes.entrySet().stream().filter(e -> !e.getValue().isEmpty()).map(Map.Entry::getKey).collect(Collectors.toSet());
            //Work out the statuses so the same-height address is recorded
            nodes(wallet).forEach(n -> ScriptHashHistory.status(ElectrumServer.getScriptHash(n), n));
            WalletNode sameHeight = used.stream().filter(n -> ScriptHashHistory.sameHeight(ElectrumServer.getScriptHash(n))).findFirst().orElseThrow();

            assertTrue(ScriptHashHistory.allUsedNodesChanged(used, walletNodes));
            assertFalse(ScriptHashHistory.allUsedNodesChanged(Set.of(), walletNodes));
            Set<WalletNode> allButOne = new HashSet<>(used);
            allButOne.remove(used.iterator().next());
            assertFalse(ScriptHashHistory.allUsedNodesChanged(allButOne, walletNodes));
            //Where every changed node is one whose worked-out status may be wrong, it is no reason for a full refresh
            Map<WalletNode, Set<BlockTransactionHashIndex>> onlySameHeightUsed = new HashMap<>();
            walletNodes.forEach((node, txos) -> onlySameHeightUsed.put(node, node == sameHeight ? txos : Set.of()));
            assertFalse(ScriptHashHistory.allUsedNodesChanged(Set.of(sameHeight), onlySameHeightUsed));
        } finally {
            nodes(wallet).forEach(n -> ScriptHashHistory.clear(ElectrumServer.getScriptHash(n)));
        }
    }

    @Test
    void clearForgetsTheRetrievedStatusAndTheSameHeightMark() throws Exception {
        Wallet wallet = busyWallet("clear");
        WalletNode sameHeight = null;
        for(WalletNode node : nodes(wallet)) {
            String hash = ElectrumServer.getScriptHash(node);
            ScriptHashHistory.status(hash, node);
            if(ScriptHashHistory.sameHeight(hash)) sameHeight = node;
        }
        assertNotNull(sameHeight);
        String hash = ElectrumServer.getScriptHash(sameHeight);
        ScriptHashHistory.recordRetrieved(List.of(sameHeight), sh -> "x");
        ScriptHashHistory.clear(hash);
        assertNull(ScriptHashHistory.retrieved(hash));
        assertFalse(ScriptHashHistory.sameHeight(hash));
    }

    @Test
    void nodeCoinsAreTheSameAsTheInlineCodeGave() throws Exception {
        Wallet wallet = busyWallet("coins");
        Set<BlockTransactionHash> history = new TreeSet<>(wallet.getTransactions().values());
        int withCoins = 0;
        for(WalletNode node : nodes(wallet)) {
            Set<BlockTransactionHashIndex> expected = nodeOutputsAsBefore(wallet, history, node);
            Set<BlockTransactionHashIndex> actual = ScriptHashHistory.nodeTransactionOutputs(wallet, history, node);
            assertEquals(describe(expected), describe(actual), node.toString());
            if(!actual.isEmpty()) withCoins++;
        }
        assertEquals(5, withCoins);
        //The spent coin is marked spent by the spending transaction
        assertTrue(nodes(wallet).stream().flatMap(n -> ScriptHashHistory.nodeTransactionOutputs(wallet, history, n).stream()).anyMatch(BlockTransactionHashIndex::isSpent));
    }

    @Test
    void aTransactionThatWasNotFetchedStopsTheCalculationAsBefore() throws Exception {
        Wallet wallet = busyWallet("missing");
        WalletNode node = nodes(wallet).get(0);
        BlockTransactionHash notFetched = new BlockTransactionHash(Sha256Hash.of("not fetched".getBytes(StandardCharsets.UTF_8)), 1, DATE, 0L, null) {};
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> ScriptHashHistory.nodeTransactionOutputs(wallet, Set.of(notFetched), node));
        assertTrue(e.getMessage().startsWith("Did not retrieve transaction for hash "), e.getMessage());

    }

    @Test
    void theScriptHashCacheMatchesAFreshHashAndStaysBounded() {
        Random random = new Random(10);
        for(int i = 0; i < ScriptHashCache.MAX_CACHED_SCRIPT_HASHES + 100; i++) {
            byte[] program = new byte[22];
            random.nextBytes(program);
            String expected = Utils.bytesToHex(Utils.reverseBytes(Sha256Hash.hash(program)));
            if(i % 997 == 0) {
                assertEquals(expected, ScriptHashCache.scriptHash(program));
                assertEquals(expected, ElectrumServer.getScriptHash(program));
            } else {
                ScriptHashCache.scriptHash(program);
            }
        }
        assertTrue(ScriptHashCache.size() <= ScriptHashCache.MAX_CACHED_SCRIPT_HASHES);
        assertEquals(ScriptHashCache.MAX_CACHED_SCRIPT_HASHES, ElectrumServer.MAX_CACHED_SCRIPT_HASHES);
    }

    private static List<String> describe(Set<BlockTransactionHashIndex> txos) {
        return txos.stream().map(t -> t.toString() + "|" + t.getHeight() + "|" + t.getValue() + "|" + t.getFee() + "|" + t.getDate()
                + "|" + (t.isSpent() ? t.getSpentBy().toString() + "@" + t.getSpentBy().getHeight() : "unspent")).toList();
    }

    /** ElectrumServer.getScriptHashStatus at 99771be, writing its same-height marks to the given set */
    private static String statusAsBefore(String scriptHash, WalletNode walletNode, Set<String> sameHeightTxioScriptHashes) {
        List<BlockTransactionHashIndex> txos  = new ArrayList<>(walletNode.getTransactionOutputs());
        txos.addAll(walletNode.getTransactionOutputs().stream().filter(BlockTransactionHashIndex::isSpent).map(BlockTransactionHashIndex::getSpentBy).collect(Collectors.toList()));
        Set<Sha256Hash> unique = new HashSet<>(txos.size());
        txos.removeIf(ref -> !unique.add(ref.getHash()));
        txos.sort((txo1, txo2) -> {
            if(txo1.getHeight() != txo2.getHeight()) {
                return txo1.getComparisonHeight() - txo2.getComparisonHeight();
            }
            if(txo1.isSpent() && txo1.getSpentBy().equals(txo2)) {
                return -1;
            }
            if(txo2.isSpent() && txo2.getSpentBy().equals(txo1)) {
                return 1;
            }
            sameHeightTxioScriptHashes.add(scriptHash);
            return 0;
        });
        if(!txos.isEmpty()) {
            StringBuilder scriptHashStatus = new StringBuilder();
            for(BlockTransactionHashIndex txo : txos) {
                scriptHashStatus.append(txo.getHash().toString()).append(":").append(txo.getHeight()).append(":");
            }
            return Utils.bytesToHex(Sha256Hash.hash(scriptHashStatus.toString().getBytes(StandardCharsets.UTF_8)));
        } else {
            return null;
        }
    }

    /** The coin-finding half of ElectrumServer.calculateNodeHistory at 99771be */
    private static Set<BlockTransactionHashIndex> nodeOutputsAsBefore(Wallet wallet, Set<BlockTransactionHash> history, WalletNode node) {
        Set<BlockTransactionHashIndex> transactionOutputs = new TreeSet<>();
        Script nodeScript = node.getOutputScript();
        Map<Sha256Hash, BlockTransactionHash> txHashHistory = new HashMap<>();
        for(BlockTransactionHash reference : history) {
            txHashHistory.put(reference.getHash(), reference);
            BlockTransaction blockTransaction = wallet.getTransactions().get(reference.getHash());
            Transaction transaction = blockTransaction.getTransaction();
            for(int outputIndex = 0; outputIndex < transaction.getOutputs().size(); outputIndex++) {
                TransactionOutput output = transaction.getOutputs().get(outputIndex);
                if (output.getScript().equals(nodeScript)) {
                    transactionOutputs.add(new BlockTransactionHashIndex(reference.getHash(), reference.getHeight(), blockTransaction.getDate(), reference.getFee(), output.getIndex(), output.getValue()));
                }
            }
        }
        for(BlockTransactionHash reference : history) {
            BlockTransaction blockTransaction = wallet.getTransactions().get(reference.getHash());
            Transaction transaction = blockTransaction.getTransaction();
            for(int inputIndex = 0; inputIndex < transaction.getInputs().size(); inputIndex++) {
                TransactionInput input = transaction.getInputs().get(inputIndex);
                Sha256Hash previousHash = input.getOutpoint().getHash();
                BlockTransaction previousTransaction = wallet.getTransactions().get(previousHash);
                if(previousTransaction == null) continue;
                BlockTransactionHash spentTxHash = txHashHistory.get(previousHash);
                if(spentTxHash == null) continue;
                TransactionOutput spentOutput = previousTransaction.getTransaction().getOutputs().get((int)input.getOutpoint().getIndex());
                if(spentOutput.getScript().equals(nodeScript)) {
                    BlockTransactionHashIndex spendingTXI = new BlockTransactionHashIndex(reference.getHash(), reference.getHeight(), blockTransaction.getDate(), reference.getFee(), inputIndex, spentOutput.getValue());
                    BlockTransactionHashIndex spentTXO = new BlockTransactionHashIndex(spentTxHash.getHash(), spentTxHash.getHeight(), previousTransaction.getDate(), spentTxHash.getFee(), spentOutput.getIndex(), spentOutput.getValue(), spendingTXI);
                    transactionOutputs.stream().filter(r -> r.getHash().equals(spentTXO.getHash()) && r.getIndex() == spentTXO.getIndex()).findFirst().orElseThrow().setSpentBy(spendingTXI);
                }
            }
        }
        return transactionOutputs;
    }
}
