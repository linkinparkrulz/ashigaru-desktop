package com.sparrowwallet.sparrow.whirlpool.dataPersister;

import com.google.common.eventbus.Subscribe;
import com.samourai.whirlpool.client.wallet.data.utxoConfig.UtxoConfigData;
import com.samourai.whirlpool.client.wallet.data.utxoConfig.UtxoConfigPersisted;
import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.crypto.EncryptionType;
import com.sparrowwallet.drongo.crypto.Key;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.UtxoMixData;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.KeystoreLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletUtxoMixesChangedEvent;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.io.db.DbPersistence;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Only the mix records that differ are posted for writing, and the wallet file still ends up holding exactly the current set */
class SparrowUtxoConfigPersisterTest {
    private static final String PASSWORD = "mix-pass";
    private static final String TOO_LONG = "x".repeat(300);

    @BeforeAll
    static void startFx() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
        } catch(IllegalStateException alreadyStarted) {
            latch.countDown();
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS));
    }

    public static class Posted {
        final List<WalletUtxoMixesChangedEvent> events = new ArrayList<>();

        @Subscribe
        public void mixes(WalletUtxoMixesChangedEvent event) {
            events.add(event);
        }
    }

    /** An open wallet file and a persister writing to it */
    private static class Session implements AutoCloseable {
        final Storage storage;
        final Wallet wallet;
        final SparrowUtxoConfigPersister persister;
        final Posted posted = new Posted();

        Session(File walletFile) throws Exception {
            storage = new Storage(walletFile);
            wallet = storage.loadEncryptedWallet(new SecureString(PASSWORD)).getWallet();
            persister = new SparrowUtxoConfigPersister("test") {
                @Override
                Wallet getWallet() {
                    return wallet;
                }
            };
            EventManager.get().register(posted);
        }

        /** What the Whirlpool client does after a mix: hands over every record it holds */
        void write(Map<String, Integer> mixes, Map<String, Long> expired) throws Exception {
            Map<String, UtxoConfigPersisted> configs = new HashMap<>();
            mixes.forEach((name, done) -> configs.put(hash(name).toString(), new UtxoConfigPersisted(done, expired.get(name))));
            persister.write(new UtxoConfigData(configs));
        }

        /** Saves and waits for it to succeed or fail, as a label fixed while the save is still queued would let it succeed */
        void save() throws Exception {
            storage.updateWallet(wallet);
            Field persistence = Storage.class.getDeclaredField("persistence");
            persistence.setAccessible(true);
            Field updateExecutor = DbPersistence.class.getDeclaredField("updateExecutor");
            updateExecutor.setAccessible(true);
            ((ExecutorService)updateExecutor.get(persistence.get(storage))).submit(() -> {}).get(60, TimeUnit.SECONDS);
        }

        void keystoreLabel(String label) {
            Keystore keystore = wallet.getKeystores().get(0);
            keystore.setLabel(label);
            EventManager.get().post(new KeystoreLabelsChangedEvent(wallet, wallet, storage.getWalletId(wallet), List.of(keystore)));
        }

        @Override
        public void close() throws InterruptedException {
            EventManager.get().unregister(posted);
            closeAndWait(storage);
        }
    }

    @Test
    void onlyNewAndDifferentRecordsArePosted(@TempDir Path dir) throws Exception {
        File walletFile = create(dir, "MixDelta");

        try(Session session = new Session(walletFile)) {
            session.write(Map.of("a", 1, "b", 2, "c", 3), Map.of());
            session.save();
            assertEquals(3, session.posted.events.get(0).getChangedUtxoMixes().size());

            session.write(Map.of("a", 1, "b", 2, "c", 3), Map.of());
            assertEquals(1, session.posted.events.size(), "nothing differs, so nothing is posted");

            session.write(Map.of("a", 1, "b", 5, "c", 3, "d", 0), Map.of("c", 1234L));
            session.save();
            WalletUtxoMixesChangedEvent event = session.posted.events.get(1);
            assertEquals(Set.of(hash("b"), hash("c"), hash("d")), event.getChangedUtxoMixes().keySet());
            assertTrue(event.getRemovedUtxoMixes().isEmpty());

            session.write(Map.of("a", 1, "b", 5, "c", 3, "d", 0), Map.of());
            session.save();
            assertEquals(Set.of(hash("c")), session.posted.events.get(2).getChangedUtxoMixes().keySet(), "no longer expired");
        }

        try(Session session = new Session(walletFile)) {
            assertStored(session, Map.of("a", "1", "b", "5", "c", "3", "d", "0"));
            session.write(Map.of("a", 1, "b", 5, "c", 3, "d", 0), Map.of());
            assertTrue(session.posted.events.isEmpty(), "what was loaded is not written back");
        }
    }

    @Test
    void removedRecordsLeaveTheFile(@TempDir Path dir) throws Exception {
        File walletFile = create(dir, "MixRemove");

        try(Session session = new Session(walletFile)) {
            session.write(Map.of("a", 1, "b", 2, "c", 3), Map.of());
            session.save();
            //b expires, then is purged in the same session
            session.write(Map.of("a", 1, "b", 2, "c", 3), Map.of("b", 99L));
            session.save();
            session.write(Map.of("a", 1, "c", 3), Map.of());
            session.save();
        }

        try(Session session = new Session(walletFile)) {
            assertStored(session, Map.of("a", "1", "c", "3"));
            //Changed, then removed before it has been written
            session.write(Map.of("a", 1, "c", 4), Map.of());
            session.write(Map.of("a", 1), Map.of());
            session.save();
        }

        try(Session session = new Session(walletFile)) {
            assertStored(session, Map.of("a", "1"));
        }
    }

    @Test
    void aFailedSaveIsRetriedWithoutAnotherMix(@TempDir Path dir) throws Exception {
        File walletFile = create(dir, "MixRetry");

        try(Session session = new Session(walletFile)) {
            session.write(Map.of("a", 1, "gone", 1), Map.of());
            session.save();
            //The keystore label is written after the mix records, so they are inserted and then rolled back
            session.write(Map.of("a", 2, "new", 7), Map.of());
            session.keystoreLabel(TOO_LONG);
            session.save();
            session.keystoreLabel("Fixed label");
            session.save();
        }

        try(Session session = new Session(walletFile)) {
            assertStored(session, Map.of("a", "2", "new", "7"));
        }
    }

    @Test
    void aRecordRemovedAndAddedAgainWhileSavesFailIsKept(@TempDir Path dir) throws Exception {
        File walletFile = create(dir, "MixBack");

        try(Session session = new Session(walletFile)) {
            session.write(Map.of("a", 1, "back", 3), Map.of());
            session.save();
            session.keystoreLabel(TOO_LONG);
            session.write(Map.of("a", 1), Map.of());
            session.save();
            session.write(Map.of("a", 1, "back", 3), Map.of());
            session.save();
            session.keystoreLabel("Fixed label");
            session.save();
        }

        try(Session session = new Session(walletFile)) {
            assertStored(session, Map.of("a", "1", "back", "3"));
        }
    }

    @Test
    void savingACopyElsewhereDoesNotMisdirectALaterRemoval(@TempDir Path dir) throws Exception {
        File walletFile = create(dir, "MixCopy");

        try(Session session = new Session(walletFile)) {
            session.write(Map.of("first", 1), Map.of());
            session.save();
            session.write(Map.of("a", 1, "b", 2, "c", 3), Map.of());
            session.save();
            //As an export does. The copy shares the records, and saving it numbers them for its own file
            Storage copy = new Storage(dir.resolve("Copy.mv.db").toFile());
            copy.saveWallet(session.wallet.copy());
            closeAndWait(copy);

            session.write(Map.of("a", 1, "c", 3), Map.of());
            session.save();
        }

        try(Session session = new Session(walletFile)) {
            assertStored(session, Map.of("a", "1", "c", "3"));
        }
    }

    private static Sha256Hash hash(String name) {
        return Sha256Hash.of(name.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertStored(Session session, Map<String, String> expected) {
        Map<Sha256Hash, String> want = new HashMap<>();
        expected.forEach((name, done) -> want.put(hash(name), done));
        Map<Sha256Hash, String> got = new HashMap<>();
        for(Map.Entry<Sha256Hash, UtxoMixData> entry : session.wallet.getUtxoMixes().entrySet()) {
            assertNull(entry.getValue().getExpired());
            got.put(entry.getKey(), Integer.toString(entry.getValue().getMixesDone()));
        }
        assertEquals(want, got);
    }

    private static File create(Path dir, String name) throws Exception {
        File walletFile = dir.resolve(name + ".mv.db").toFile();
        Wallet wallet = SampleWallets.whirlpoolWallet(name);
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
        return walletFile;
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
