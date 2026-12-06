package com.sparrowwallet.sparrow.net;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.protocol.TransactionInput;
import com.sparrowwallet.drongo.protocol.TransactionOutput;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHash;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What ElectrumServer remembers about each script hash's history, and how it tells new history from old. Moved out of ElectrumServer
 * unchanged: the status last retrieved for each script hash, the statuses worked out from the wallet's own transactions, the script hashes
 * whose worked-out status may be wrong (two transactions at one height), the merging of a server's history into what a node already has, and
 * the "all used addresses changed at once" check that sends a wallet for a full refresh, and a node's coins worked out from its history. Fetching, subscribing and the connection stay in
 * ElectrumServer.
 */
final class ScriptHashHistory {
    private ScriptHashHistory() {}

    private static final Map<String, String> retrievedScriptHashes = Collections.synchronizedMap(new HashMap<>());

    private static final Set<String> sameHeightTxioScriptHashes = Collections.synchronizedSet(new HashSet<>());

    /** The status last retrieved for a script hash, or null when none was (or it has no history) */
    static String retrieved(String scriptHash) {
        return retrievedScriptHashes.get(scriptHash);
    }

    /** Forgets every retrieved status, as when the server changes */
    static void clearRetrieved() {
        retrievedScriptHashes.clear();
    }

    /** Whether a script hash's worked-out status may be wrong because two of its transactions share a height */
    static boolean sameHeight(String scriptHash) {
        return sameHeightTxioScriptHashes.contains(scriptHash);
    }

    /** Seeds the retrieved statuses with ones worked out from what the wallet already holds, where none was retrieved yet */
    static void addCalculated(Wallet wallet) {
        calculated(wallet).forEach(retrievedScriptHashes::putIfAbsent);
    }

    static void addCalculated(WalletNode walletNode) {
        Map<String, String> calculatedScriptHashStatuses = new HashMap<>();
        addScriptHashStatus(calculatedScriptHashStatuses, walletNode);
        calculatedScriptHashStatuses.forEach(retrievedScriptHashes::putIfAbsent);
    }

    /** The status of every receive and change script hash, worked out from the wallet's own transactions */
    static Map<String, String> calculated(Wallet wallet) {
        Map<String, String> storedScriptHashStatuses = new HashMap<>();
        storedScriptHashStatuses.putAll(calculateScriptHashes(wallet, KeyPurpose.RECEIVE));
        storedScriptHashStatuses.putAll(calculateScriptHashes(wallet, KeyPurpose.CHANGE));
        return storedScriptHashStatuses;
    }

    private static Map<String, String> calculateScriptHashes(Wallet wallet, KeyPurpose keyPurpose) {
        Map<String, String> calculatedScriptHashes = new LinkedHashMap<>();
        for(WalletNode walletNode : wallet.getNode(keyPurpose).getChildren()) {
            addScriptHashStatus(calculatedScriptHashes, walletNode);
        }

        return calculatedScriptHashes;
    }

    private static void addScriptHashStatus(Map<String, String> calculatedScriptHashes, WalletNode walletNode) {
        String scriptHash = ElectrumServer.getScriptHash(walletNode);
        String scriptHashStatus = status(scriptHash, walletNode);
        calculatedScriptHashes.put(scriptHash, scriptHashStatus);
    }

    /**
     * The Electrum status of a script hash worked out from the node's transactions: the hash of "txid:height:" for each, in height order. Where
     * two transactions share a height and neither spends the other, the order (and so the status) may not be the server's; the script hash is
     * recorded so that a mismatch there does not count as changed history.
     */
    static String status(String scriptHash, WalletNode walletNode) {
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

            //We cannot further sort by order within a block, so sometimes multiple txos to an address will mean an incorrect status
            //Save a record of these to avoid triggering an AllHistoryChangedEvent based on potentially incorrect calculated statuses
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

    /** Forgets what was retrieved for a script hash, so its history is fetched again */
    static void clear(String scriptHash) {
        retrievedScriptHashes.remove(scriptHash);
        sameHeightTxioScriptHashes.remove(scriptHash);
    }

    /**
     * After a fetch, records each node's subscribed status as retrieved, and returns the nodes whose status changed since the last fetch.
     * Each node is looked at once, in the order given.
     */
    static Set<WalletNode> recordRetrieved(Collection<WalletNode> nodes, Function<String, String> subscribedStatus) {
        Set<WalletNode> updatedNodes = new HashSet<>();
        for(WalletNode node : nodes) {
            String scriptHash = ElectrumServer.getScriptHash(node);
            String status = subscribedStatus.apply(scriptHash);
            if(!Objects.equals(status, retrievedScriptHashes.get(scriptHash))) {
                updatedNodes.add(node);
            }
            retrievedScriptHashes.put(scriptHash, status);
        }
        return updatedNodes;
    }

    /**
     * Whether every used node of the wallet changed history at once, and not only where the worked-out statuses may be wrong (two
     * transactions at one height). On a wallet that had history, ElectrumServer then asks for a full refresh.
     */
    static boolean allUsedNodesChanged(Set<WalletNode> updatedNodes, Map<WalletNode, Set<BlockTransactionHashIndex>> walletNodes) {
        return !updatedNodes.isEmpty()
                && updatedNodes.equals(walletNodes.entrySet().stream().filter(entry -> !entry.getValue().isEmpty()).map(Map.Entry::getKey).collect(Collectors.toSet()))
                && !sameHeightTxioScriptHashes.containsAll(updatedNodes.stream().map(ElectrumServer::getScriptHash).collect(Collectors.toSet()));
    }

    /**
     * A node's coins worked out from its history: every output of those transactions that pays to the node, each marked spent where one of
     * them spends it. Throws as before when a transaction in the history was not fetched, or a spend has no matching receipt.
     * ElectrumServer.calculateNodeHistory compares the result with what the node holds and updates it.
     */
    static Set<BlockTransactionHashIndex> nodeTransactionOutputs(Wallet wallet, Set<BlockTransactionHash> history, WalletNode node) {
        Set<BlockTransactionHashIndex> transactionOutputs = new TreeSet<>();

        //First check all provided txes that pay to this node
        Script nodeScript = node.getOutputScript();
        Map<Sha256Hash, BlockTransactionHash> txHashHistory = new HashMap<>();
        for(BlockTransactionHash reference : history) {
            txHashHistory.put(reference.getHash(), reference);
            BlockTransaction blockTransaction = wallet.getTransactions().get(reference.getHash());
            if(blockTransaction == null) {
                throw new IllegalStateException("Did not retrieve transaction for hash " + reference.getHashAsString());
            } else if(blockTransaction.equals(ElectrumServer.UNFETCHABLE_BLOCK_TRANSACTION)) {
                throw new IllegalStateException("Could not retrieve transaction for hash " + reference.getHashAsString());
            }
            Transaction transaction = blockTransaction.getTransaction();

            for(int outputIndex = 0; outputIndex < transaction.getOutputs().size(); outputIndex++) {
                TransactionOutput output = transaction.getOutputs().get(outputIndex);
                if (output.getScript().equals(nodeScript)) {
                    BlockTransactionHashIndex receivingTXO = new BlockTransactionHashIndex(reference.getHash(), reference.getHeight(), blockTransaction.getDate(), reference.getFee(), output.getIndex(), output.getValue());
                    transactionOutputs.add(receivingTXO);
                }
            }
        }

        //Then check all provided txes that pay from this node
        for(BlockTransactionHash reference : history) {
            BlockTransaction blockTransaction = wallet.getTransactions().get(reference.getHash());
            if(blockTransaction == null || blockTransaction.equals(ElectrumServer.UNFETCHABLE_BLOCK_TRANSACTION)) {
                throw new IllegalStateException("Could not retrieve transaction for hash " + reference.getHashAsString());
            }
            Transaction transaction = blockTransaction.getTransaction();

            for(int inputIndex = 0; inputIndex < transaction.getInputs().size(); inputIndex++) {
                TransactionInput input = transaction.getInputs().get(inputIndex);
                Sha256Hash previousHash = input.getOutpoint().getHash();
                BlockTransaction previousTransaction = wallet.getTransactions().get(previousHash);

                if(previousTransaction == null) {
                    //No referenced transaction found, cannot check if spends from wallet
                    //This is fine so long as all referenced transactions have been returned, in which case this refers to a transaction that does not affect this wallet
                    continue;
                } else if(previousTransaction.equals(ElectrumServer.UNFETCHABLE_BLOCK_TRANSACTION)) {
                    throw new IllegalStateException("Could not retrieve transaction for hash " + reference.getHashAsString());
                }

                BlockTransactionHash spentTxHash = txHashHistory.get(previousHash);
                if(spentTxHash == null) {
                    //No previous transaction history found, cannot check if spends from wallet
                    //This is fine so long as all referenced transactions have been returned, in which case this refers to a transaction that does not affect this wallet node
                    continue;
                }

                TransactionOutput spentOutput = previousTransaction.getTransaction().getOutputs().get((int)input.getOutpoint().getIndex());
                if(spentOutput.getScript().equals(nodeScript)) {
                    BlockTransactionHashIndex spendingTXI = new BlockTransactionHashIndex(reference.getHash(), reference.getHeight(), blockTransaction.getDate(), reference.getFee(), inputIndex, spentOutput.getValue());
                    BlockTransactionHashIndex spentTXO = new BlockTransactionHashIndex(spentTxHash.getHash(), spentTxHash.getHeight(), previousTransaction.getDate(), spentTxHash.getFee(), spentOutput.getIndex(), spentOutput.getValue(), spendingTXI);

                    Optional<BlockTransactionHashIndex> optionalReference = transactionOutputs.stream().filter(receivedTXO -> receivedTXO.getHash().equals(spentTXO.getHash()) && receivedTXO.getIndex() == spentTXO.getIndex()).findFirst();
                    if(optionalReference.isEmpty()) {
                        throw new IllegalStateException("Found spent transaction output " + spentTXO + " but no record of receiving it");
                    }

                    BlockTransactionHashIndex receivedTXO = optionalReference.get();
                    receivedTXO.setSpentBy(spendingTXI);
                }
            }
        }

        return transactionOutputs;
    }

    /** Some servers can return the same tx as multiple ScriptHashTx entries with different heights. Take the highest height only */
    static Set<BlockTransactionHash> highestHeightReferences(ScriptHashTx[] txes) {
        Set<BlockTransactionHash> references = new TreeSet<>();
        Map<Sha256Hash, BlockTransactionHash> byHash = new HashMap<>(txes.length * 2);
        for(ScriptHashTx tx : txes) {
            BlockTransactionHash ref = tx.getBlockchainTransactionHash();
            BlockTransactionHash existing = byHash.get(ref.getHash());
            if(existing == null) {
                references.add(ref);
                byHash.put(ref.getHash(), ref);
            } else if(existing.getHeight() < ref.getHeight()) {
                references.remove(existing);
                references.add(ref);
                byHash.put(ref.getHash(), ref);
            }
        }

        return references;
    }

    /**
     * Adds references to a node's existing set. Where an identical reference is already there, an earlier-height entry for the same tx is
     * replaced, as before; the hash index is only built when that happens, and matches the first entry the old linear scan would have found.
     */
    static void mergeReferences(Set<BlockTransactionHash> existingReferences, Set<BlockTransactionHash> references) {
        Map<Sha256Hash, BlockTransactionHash> firstByHash = null;
        for(BlockTransactionHash reference : references) {
            if(!existingReferences.add(reference)) {
                if(firstByHash == null) {
                    firstByHash = new HashMap<>(existingReferences.size() * 2);
                    for(BlockTransactionHash existing : existingReferences) {
                        firstByHash.putIfAbsent(existing.getHash(), existing);
                    }
                }

                BlockTransactionHash existingReference = firstByHash.get(reference.getHash());
                if(existingReference != null && existingReference.getHeight() < reference.getHeight()) {
                    existingReferences.remove(existingReference);
                    existingReferences.add(reference);
                    firstByHash = null;
                }
            } else if(firstByHash != null) {
                BlockTransactionHash first = firstByHash.get(reference.getHash());
                if(first == null || reference.compareTo(first) < 0) {
                    firstByHash.put(reference.getHash(), reference);
                }
            }
        }
    }
}
