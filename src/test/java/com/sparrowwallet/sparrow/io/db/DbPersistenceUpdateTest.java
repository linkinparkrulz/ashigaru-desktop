package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.crypto.EncryptionType;
import com.sparrowwallet.drongo.crypto.Key;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.WalletHistoryChangedEvent;
import com.sparrowwallet.sparrow.event.WalletUtxoStatusChangedEvent;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.io.WalletAndKey;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** An encrypted wallet DB still saves, takes batched updates in one transaction, and reopens with what was written */
class DbPersistenceUpdateTest {
    private static final String PASSWORD = "t6-pass";
    private static final Date DATE = new Date(1_700_000_000_000L);

    @BeforeAll
    static void startFx() throws Exception {
        //Storage.close() runs on a JavaFX Service
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
        } catch(IllegalStateException alreadyStarted) {
            latch.countDown();
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS));
    }

    @Test
    void schemaNamesAreCheckedBeforeADrop() {
        Set<String> existing = Set.of("wallet_master", "wallet_Postmix", "wallet_Account #1", "PUBLIC", "wallet_x`; drop all objects; --");
        assertTrue(DbPersistence.isDroppableSchema("wallet_Postmix", existing));
        assertTrue(DbPersistence.isDroppableSchema("wallet_Account #1", existing));
        assertFalse(DbPersistence.isDroppableSchema("wallet_master", existing), "never the master");
        assertFalse(DbPersistence.isDroppableSchema("PUBLIC", existing));
        assertFalse(DbPersistence.isDroppableSchema("wallet_Premix", existing), "not one that is missing");
        assertFalse(DbPersistence.isDroppableSchema("wallet_x`; drop all objects; --", existing), "never one with a backtick");
        assertFalse(DbPersistence.isDroppableSchema("wallet_", existing));
        assertFalse(DbPersistence.isDroppableSchema(null, existing));
    }

    @Test
    void addLatestKeepsOneOfEachAndTheNewestObject() {
        Set<String> set = new LinkedHashSet<>();
        String first = new String("a");
        String second = new String("a");
        DbPersistence.addLatest(set, List.of(first, "b"));
        DbPersistence.addLatest(set, List.of(second, "c", "b"));
        assertEquals(3, set.size());
        assertSame(second, set.stream().filter(s -> s.equals("a")).findFirst().orElseThrow());
        assertEquals(List.of("a", "c", "b"), new ArrayList<>(set));
    }

    @Test
    void anEncryptedWalletTakesUpdatesAndReopens(@TempDir Path tempDir) throws Exception {
        File walletFile = tempDir.resolve("T6Db.mv.db").toFile();
        Wallet wallet = SampleWallets.whirlpoolWallet("T6Db");
        BlockTransactionHashIndex first = SampleWallets.fund(wallet, 0, 500_000, 800_000, DATE, "first coin");
        com.sparrowwallet.drongo.ExtendedKey xpub = wallet.getKeystores().get(0).getExtendedPublicKey();

        Storage storage = new Storage(walletFile);
        ECKey encFull = storage.getEncryptionKey(new SecureString(PASSWORD));
        Key key = new Key(encFull.getPrivKeyBytes(), storage.getKeyDeriver().getSalt(), EncryptionType.Deriver.ARGON2);
        wallet.encrypt(key);
        storage.setEncryptionPubKey(ECKey.fromPublicOnly(encFull));
        storage.saveWallet(wallet);
        for(Wallet child : wallet.getChildWallets()) {
            child.encrypt(key);
            storage.saveWallet(child);
        }
        closeAndWait(storage);

        //Reopen, then change history and a UTXO status several times before one flush
        storage = new Storage(walletFile);
        WalletAndKey loaded = storage.loadEncryptedWallet(new SecureString(PASSWORD));
        Wallet reopened = loaded.getWallet();
        assertEquals(3, reopened.getChildWallets().size());
        //A hot wallet loads without its xpub until unlocked; put it back so the test can derive a new address
        reopened.getKeystores().get(0).setExtendedPublicKey(xpub);
        BlockTransactionHashIndex second = SampleWallets.fund(reopened, 3, 250_000, 800_005, DATE, "second coin");
        WalletNode secondNode = reopened.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(n -> n.getIndex() == 3).findFirst().orElseThrow();
        for(int i = 0; i < 3; i++) {
            EventManager.get().post(new WalletHistoryChangedEvent(reopened, storage, List.of(secondNode), List.of()));
        }
        BlockTransactionHashIndex firstReloaded = reopened.getWalletUtxos().keySet().stream().filter(u -> u.getHash().equals(first.getHash())).findFirst().orElseThrow();
        firstReloaded.setStatus(Status.FROZEN);
        EventManager.get().post(new WalletUtxoStatusChangedEvent(reopened, List.of(firstReloaded)));
        EventManager.get().post(new WalletUtxoStatusChangedEvent(reopened, List.of(firstReloaded)));
        storage.updateWallet(reopened);
        closeAndWait(storage);

        storage = new Storage(walletFile);
        Wallet third = storage.loadEncryptedWallet(new SecureString(PASSWORD)).getWallet();
        try {
            assertEquals(3, third.getChildWallets().size());
            Map<BlockTransactionHashIndex, WalletNode> utxos = third.getWalletUtxos();
            assertEquals(2, utxos.size(), "both coins are there");
            BlockTransactionHashIndex frozen = utxos.keySet().stream().filter(u -> u.getHash().equals(first.getHash())).findFirst().orElseThrow();
            assertEquals(Status.FROZEN, frozen.getStatus());
            assertEquals("first coin", frozen.getLabel());
            assertTrue(utxos.keySet().stream().anyMatch(u -> u.getHash().equals(second.getHash())));
            assertTrue(third.getTransactions().containsKey(second.getHash()));
            WalletNode reloadedNode = third.getNode(KeyPurpose.RECEIVE).getChildren().stream().filter(n -> n.getIndex() == 3).findFirst().orElseThrow();
            assertEquals(1, reloadedNode.getTransactionOutputs().size(), "the node changed three times is written once");
        } finally {
            closeAndWait(storage);
        }
    }

    @Test
    void aShortFileIsNotEncrypted(@TempDir Path tempDir) throws Exception {
        File shortFile = tempDir.resolve("short.mv.db").toFile();
        Files.write(shortFile.toPath(), new byte[]{'H', '2'});
        assertFalse(new DbPersistence().isEncrypted(shortFile));
    }

    private static void closeAndWait(Storage storage) throws InterruptedException {
        storage.close();
        long deadline = System.currentTimeMillis() + 90_000;
        while(!storage.isClosed() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertTrue(storage.isClosed(), "storage closed");
    }
}
