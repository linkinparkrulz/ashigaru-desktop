package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.protocol.HashIndex;
import com.sparrowwallet.drongo.protocol.Script;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.WalletTabData;
import com.sparrowwallet.sparrow.TabData;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import com.sparrowwallet.sparrow.whirlpool.Whirlpool;
import com.sparrowwallet.sparrow.whirlpool.WhirlpoolServices;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** The coins of the Whirlpool rings: their mix counts, and how often the Postmix receive outpoints are gathered to work them out */
class WhirlpoolRingsCoinsTest {
    @TempDir
    File dir;

    private Wallet master;
    private Wallet premix;
    private Wallet postmix;
    private List<WalletForm> nestedForms;
    private Whirlpool whirlpool;
    private Object windowKey;
    private String walletId;
    private final List<Wallet> built = new ArrayList<>();

    private final Function<Wallet, Set<HashIndex>> counting = wallet -> {
        built.add(wallet);
        return Whirlpool.getReceiveOutpoints(wallet);
    };

    @BeforeEach
    void openWallet() throws Exception {
        if(AppServices.get() == null) {
            AppServices.initialize(null);
        }

        master = SampleWallets.whirlpoolWallet("rings");
        premix = master.getChildWallet(StandardAccount.WHIRLPOOL_PREMIX);
        postmix = master.getChildWallet(StandardAccount.WHIRLPOOL_POSTMIX);

        //An open wallet with a Whirlpool, without which nothing is recounted
        Storage storage = new Storage(new File(dir, "rings.mv.db"));
        walletId = storage.getWalletId(master);
        whirlpool = new Whirlpool(Network.MAINNET, null);
        WalletForm masterForm = new WalletForm(storage, master);
        nestedForms = List.of(new WalletForm(storage, premix), new WalletForm(storage, postmix));
        windowKey = null;
        walletWindows().put(windowKey, new ArrayList<>(List.of(new WalletTabData(TabData.TabType.WALLET, masterForm))));
        whirlpools().put(walletId, whirlpool);
    }

    @AfterEach
    void closeWallet() throws Exception {
        walletWindows().remove(windowKey);
        whirlpools().remove(walletId);
        com.samourai.whirlpool.client.wallet.WhirlpoolEventService.getInstance().unregister(whirlpool);
    }

    @Test
    void remixedFirstMixAndUnmixedCoinsKeepTheirCountsWithOneSetOfOutpoints() {
        //Mixed three times, twice and once, plus a Premix coin not mixed yet
        BlockTransactionHashIndex first = SampleWallets.fund(postmix, 0, 1_000_000, 100, new Date(), null);
        remix(remix(first, 1, 101), 2, 102);
        remix(SampleWallets.fund(postmix, 3, 2_000_000, 103, new Date(), null), 4, 104);
        SampleWallets.fund(postmix, 5, 3_000_000, 105, new Date(), null);
        SampleWallets.fund(premix, 0, 4_000_000, 106, new Date(), null);

        assertEquals(List.of(0, 1, 2, 3), mixes(AshigaruWalletController.whirlpoolCoins(nestedForms, counting)));
        assertEquals(List.of(postmix), built, "one set for the three Postmix coins");
    }

    @Test
    void aCoinArrivingAfterARedrawIsCountedOnTheNext() {
        BlockTransactionHashIndex first = SampleWallets.fund(postmix, 0, 1_000_000, 100, new Date(), null);
        assertEquals(List.of(1), mixes(AshigaruWalletController.whirlpoolCoins(nestedForms, counting)));

        remix(first, 1, 101);
        nestedForms.get(1).getWalletUtxosEntry().updateUtxos();

        assertEquals(List.of(2), mixes(AshigaruWalletController.whirlpoolCoins(nestedForms, counting)));
    }

    @Test
    void savedCountsAreUsedWithoutGatheringOutpoints() {
        BlockTransactionHashIndex coin = SampleWallets.fund(postmix, 0, 1_000_000, 100, new Date(), null);
        master.getUtxoMixes().put(Sha256Hash.of(coin.toString().getBytes(StandardCharsets.UTF_8)), new UtxoMixData(7, null));

        assertEquals(List.of(7), mixes(AshigaruWalletController.whirlpoolCoins(nestedForms, counting)));
        assertEquals(List.of(), built);
    }

    private static List<Integer> mixes(List<WhirlpoolView.Coin> coins) {
        return coins.stream().map(WhirlpoolView.Coin::mixes).sorted().toList();
    }

    /** A remix spending {@code spent} to the Postmix receive address at {@code index}, recorded the way a server's answer would */
    private BlockTransactionHashIndex remix(BlockTransactionHashIndex spent, int index, int height) {
        WalletNode purpose = postmix.getNode(KeyPurpose.RECEIVE);
        purpose.fillToIndex(postmix, index + 5);
        WalletNode node = purpose.getChildren().stream().filter(child -> child.getIndex() == index).findFirst().orElseThrow();

        Transaction tx = new Transaction();
        tx.addInput(spent.getHash(), spent.getIndex(), new Script(new byte[0]));
        tx.addOutput(5_000, new ECKey());
        tx.addOutput(spent.getValue(), node.getAddress());
        Sha256Hash txid = tx.getTxId();
        Date date = new Date();
        postmix.updateTransactions(Map.of(txid, new BlockTransaction(txid, height, date, 0L, tx)));

        BlockTransactionHashIndex coin = new BlockTransactionHashIndex(txid, height, date, 0L, 1, spent.getValue());
        node.updateTransactionOutputs(postmix, Set.of(coin));
        spent.setSpentBy(new BlockTransactionHashIndex(txid, height, date, 0L, 0, spent.getValue()));
        return coin;
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> walletWindows() throws Exception {
        Field field = AppServices.class.getDeclaredField("walletWindows");
        field.setAccessible(true);
        return (Map<Object, Object>)field.get(AppServices.get());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Whirlpool> whirlpools() throws Exception {
        Field field = WhirlpoolServices.class.getDeclaredField("whirlpoolMap");
        field.setAccessible(true);
        return (Map<String, Whirlpool>)field.get(AppServices.getWhirlpoolServices());
    }
}
