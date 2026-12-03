package com.sparrowwallet.sparrow.net;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The hash indexes in ElectrumServer give the same answers as the linear scans they replaced */
class ElectrumServerIndexingTest {
    private static final Date DATE = new Date(1_700_000_000_000L);

    @Test
    void highestHeightReferencesMatchTheOldCollector() {
        Random random = new Random(6);
        for(int round = 0; round < 500; round++) {
            ScriptHashTx[] txes = randomTxes(random, 1 + random.nextInt(30), 6);
            assertEquals(oldHighestHeight(txes), ElectrumServer.highestHeightReferences(txes));
        }
    }

    @Test
    void mergeReferencesMatchesTheOldMerge() {
        Random random = new Random(66);
        for(int round = 0; round < 500; round++) {
            Set<BlockTransactionHash> existingOld = new TreeSet<>();
            Set<BlockTransactionHash> existingNew = new TreeSet<>();
            //Existing sets can hold the same tx at more than one height, so the replace path is exercised too
            for(ScriptHashTx tx : randomTxes(random, random.nextInt(20), 6)) {
                existingOld.add(tx.getBlockchainTransactionHash());
                existingNew.add(tx.getBlockchainTransactionHash());
            }
            Set<BlockTransactionHash> references = new TreeSet<>();
            for(ScriptHashTx tx : randomTxes(random, random.nextInt(20), 6)) {
                references.add(tx.getBlockchainTransactionHash());
            }

            oldMerge(existingOld, references);
            ElectrumServer.mergeReferences(existingNew, references);
            assertEquals(new ArrayList<>(existingOld), new ArrayList<>(existingNew));
        }
    }

    @Test
    void cachedScriptHashesMatchAFreshHash() throws Exception {
        Wallet wallet = SampleWallets.whirlpoolWallet("T6Hashes");
        WalletNode receive = wallet.getNode(KeyPurpose.RECEIVE);
        receive.fillToIndex(wallet, 30);
        for(WalletNode node : receive.getChildren()) {
            String expected = Utils.bytesToHex(Utils.reverseBytes(Sha256Hash.hash(node.getOutputScript().getProgram())));
            assertEquals(expected, ElectrumServer.getScriptHash(node));
            assertEquals(expected, ElectrumServer.getScriptHash(node));
            assertEquals(expected, ElectrumServer.getScriptHash(node.getAddress()));
        }
    }

    @Test
    void subscribedStatusesAreCappedAndKeepTheLatest() {
        String scriptHash = "t6-cap-" + System.nanoTime();
        try {
            for(int i = 0; i < ElectrumServer.MAX_SUBSCRIBED_STATUSES * 4; i++) {
                ElectrumServer.updateSubscribedScriptHashStatus(scriptHash, "status" + i);
            }
            List<String> statuses = ElectrumServer.getSubscribedScriptHashes().get(scriptHash);
            assertEquals(ElectrumServer.MAX_SUBSCRIBED_STATUSES, statuses.size());
            assertEquals("status" + (ElectrumServer.MAX_SUBSCRIBED_STATUSES * 4 - 1), ElectrumServer.getSubscribedScriptHashStatus(scriptHash));

            ElectrumServer.updateSubscribedScriptHashStatus(scriptHash, null);
            assertNull(ElectrumServer.getSubscribedScriptHashStatus(scriptHash));
        } finally {
            ElectrumServer.getSubscribedScriptHashes().remove(scriptHash);
        }
    }

    @Test
    void postmixLabelsStillFollowARemix() throws Exception {
        Wallet master = SampleWallets.whirlpoolWallet("T6Postmix");
        Wallet postmix = master.getChildWallet(StandardAccount.WHIRLPOOL_POSTMIX);
        BlockTransactionHashIndex mixed = SampleWallets.fund(postmix, 0, 1_000_000, 800_000, DATE, "mixed coin");
        BlockTransactionHashIndex remixed = SampleWallets.spendWithChange(postmix, mixed, 10_000, 989_000, 0, 800_010, DATE);
        remixed.setLabel(null);
        master.getUtxoMixes().put(mixKey(mixed), new UtxoMixData(1, null));
        master.getUtxoMixes().put(mixKey(remixed), new UtxoMixData(2, null));

        BlockTransactionHashIndex unmixed = new BlockTransactionHashIndex(remixed.getHash(), remixed.getHeight(), DATE, 0L, 5, 1L);
        new ElectrumServer().copyPostmixLabels(postmix, new TreeSet<>(Set.of(remixed, unmixed)));
        assertEquals("mixed coin", remixed.getLabel());
        assertNull(unmixed.getLabel(), "an output with no mix data is not labelled");
    }

    @Test
    void badbankLabelsStillComeFromTheDepositCoin() throws Exception {
        Wallet master = SampleWallets.whirlpoolWallet("T6Badbank");
        Wallet badbank = master.getChildWallet(StandardAccount.WHIRLPOOL_BADBANK);
        BlockTransactionHashIndex deposit = SampleWallets.fund(master, 0, 2_000_000, 800_000, DATE, "deposit coin");
        BlockTransactionHashIndex tx0Change = SampleWallets.spendWithChange(master, deposit, 1_000_000, 990_000, 0, 800_010, DATE);

        BlockTransactionHashIndex badbankChange = new BlockTransactionHashIndex(tx0Change.getHash(), 800_010, DATE, 0L, 2, 50_000);
        BlockTransactionHashIndex elsewhere = new BlockTransactionHashIndex(Sha256Hash.of(new byte[]{6}), 800_010, DATE, 0L, 0, 50_000);
        new ElectrumServer().copyBadbankLabels(badbank, new TreeSet<>(Set.of(badbankChange, elsewhere)));
        assertEquals("From deposit coin", badbankChange.getLabel());
        assertNull(elsewhere.getLabel());
    }

    private static Sha256Hash mixKey(BlockTransactionHashIndex txo) {
        return Sha256Hash.of(txo.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static ScriptHashTx[] randomTxes(Random random, int count, int distinctHashes) {
        ScriptHashTx[] txes = new ScriptHashTx[count];
        for(int i = 0; i < count; i++) {
            ScriptHashTx tx = new ScriptHashTx();
            tx.tx_hash = Sha256Hash.of(new byte[]{(byte)random.nextInt(distinctHashes)}).toString();
            tx.height = random.nextInt(5) - 1;
            tx.fee = random.nextInt(3);
            txes[i] = tx;
        }
        return txes;
    }

    /** The collector getReferences used before T6 */
    private static Set<BlockTransactionHash> oldHighestHeight(ScriptHashTx[] txes) {
        return Arrays.stream(txes).map(ScriptHashTx::getBlockchainTransactionHash)
                .collect(TreeSet::new, (set, ref) -> {
                    Optional<BlockTransactionHash> optExisting = set.stream().filter(prev -> prev.getHash().equals(ref.getHash())).findFirst();
                    if(optExisting.isPresent()) {
                        if(optExisting.get().getHeight() < ref.getHeight()) {
                            set.remove(optExisting.get());
                            set.add(ref);
                        }
                    } else {
                        set.add(ref);
                    }
                }, TreeSet::addAll);
    }

    /** The merge getReferences used before T6 */
    private static void oldMerge(Set<BlockTransactionHash> existingReferences, Set<BlockTransactionHash> references) {
        for(BlockTransactionHash reference : references) {
            if(!existingReferences.add(reference)) {
                Optional<BlockTransactionHash> optionalReference = existingReferences.stream().filter(tr -> tr.getHash().equals(reference.getHash())).findFirst();
                if(optionalReference.isPresent()) {
                    BlockTransactionHash existingReference = optionalReference.get();
                    if(existingReference.getHeight() < reference.getHeight()) {
                        existingReferences.remove(existingReference);
                        existingReferences.add(reference);
                    }
                }
            }
        }
    }
}
