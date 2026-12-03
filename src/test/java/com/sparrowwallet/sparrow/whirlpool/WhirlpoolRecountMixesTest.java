package com.sparrowwallet.sparrow.whirlpool;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The mixes done of a Postmix coin is the length of its chain of remixes back through the Postmix receive coins */
class WhirlpoolRecountMixesTest {
    private static Wallet postmix() throws Exception {
        Wallet master = SampleWallets.whirlpoolWallet("Recount");
        return master.getChildWallet(StandardAccount.WHIRLPOOL_POSTMIX);
    }

    /** A remix spending {@code spent} to the Postmix receive address at {@code index}, recorded the way a server's answer would */
    private static BlockTransactionHashIndex remix(Wallet wallet, BlockTransactionHashIndex spent, int index, int height) {
        WalletNode purpose = wallet.getNode(KeyPurpose.RECEIVE);
        purpose.fillToIndex(wallet, index + 5);
        WalletNode node = purpose.getChildren().stream().filter(child -> child.getIndex() == index).findFirst().orElseThrow();

        Transaction tx = new Transaction();
        tx.addInput(spent.getHash(), spent.getIndex(), new Script(new byte[0]));
        tx.addInput(Sha256Hash.of(("other " + index).getBytes()), 0, new Script(new byte[0]));
        tx.addOutput(5_000, new ECKey());
        tx.addOutput(spent.getValue(), node.getAddress());
        Sha256Hash txid = tx.getTxId();
        Date date = new Date();
        wallet.updateTransactions(Map.of(txid, new BlockTransaction(txid, height, date, 0L, tx)));

        BlockTransactionHashIndex coin = new BlockTransactionHashIndex(txid, height, date, 0L, 1, spent.getValue());
        node.updateTransactionOutputs(wallet, Set.of(coin));
        spent.setSpentBy(new BlockTransactionHashIndex(txid, height, date, 0L, 0, spent.getValue()));
        return coin;
    }

    @Test
    void countsTheChainOfRemixes() throws Exception {
        Wallet postmix = postmix();
        BlockTransactionHashIndex first = SampleWallets.fund(postmix, 0, 1_000_000, 100, new Date(), null);
        BlockTransactionHashIndex second = remix(postmix, first, 1, 101);
        BlockTransactionHashIndex third = remix(postmix, second, 2, 102);

        Whirlpool whirlpool = new Whirlpool(com.sparrowwallet.drongo.Network.MAINNET, null);
        try {
            assertEquals(1, whirlpool.recountMixesDone(postmix, first));
            assertEquals(2, whirlpool.recountMixesDone(postmix, second));
            assertEquals(3, whirlpool.recountMixesDone(postmix, third));

            //The shared outpoint set gives the same answers as building it per coin
            Set<HashIndex> outpoints = Whirlpool.getReceiveOutpoints(postmix);
            assertEquals(3, outpoints.size());
            assertEquals(3, Whirlpool.recountMixesDone(postmix, third, outpoints));
            assertEquals(1, Whirlpool.recountMixesDone(postmix, first, outpoints));
        } finally {
            com.samourai.whirlpool.client.wallet.WhirlpoolEventService.getInstance().unregister(whirlpool);
        }
    }

    @Test
    void aCoinFromOutsideThePostmixReceiveChainEndsTheCount() throws Exception {
        Wallet postmix = postmix();
        BlockTransactionHashIndex first = SampleWallets.fund(postmix, 0, 1_000_000, 100, new Date(), null);
        //Spent through change, not a receive coin: the walk back stops there
        BlockTransactionHashIndex change = SampleWallets.spendWithChange(postmix, first, 100_000, 899_000, 0, 101, new Date());
        BlockTransactionHashIndex remixed = remix(postmix, change, 1, 102);

        assertEquals(1, Whirlpool.recountMixesDone(postmix, remixed, Whirlpool.getReceiveOutpoints(postmix)));
    }
}
