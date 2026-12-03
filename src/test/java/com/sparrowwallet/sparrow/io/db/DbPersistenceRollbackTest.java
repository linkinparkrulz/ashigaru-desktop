package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.crypto.EncryptionType;
import com.sparrowwallet.drongo.crypto.Key;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.KeystoreLabelsChangedEvent;
import com.sparrowwallet.sparrow.event.WalletGapLimitChangedEvent;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T6: one transaction per update. A write that fails part way (here a keystore label too long for its column, written after the gap
 * limit) leaves nothing of that update in the file, and the dirty set is kept so the next update writes all of it.
 */
class DbPersistenceRollbackTest {
    private static final String PASSWORD = "t14b-pass";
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

    private static void changeGapLimitAndKeystoreLabel(Storage storage, Wallet wallet, int gapLimit, String label) {
        int previous = wallet.getGapLimit();
        wallet.setGapLimit(gapLimit);
        EventManager.get().post(new WalletGapLimitChangedEvent(storage.getWalletId(wallet), wallet, previous));
        Keystore keystore = wallet.getKeystores().get(0);
        keystore.setLabel(label);
        EventManager.get().post(new KeystoreLabelsChangedEvent(wallet, wallet, storage.getWalletId(wallet), List.of(keystore)));
    }

    @Test
    void aFailurePartWayLeavesNothingOfThatUpdateInTheFile(@TempDir Path dir) throws Exception {
        File walletFile = create(dir, "T14bRollback");

        Storage storage = new Storage(walletFile);
        Wallet wallet = storage.loadEncryptedWallet(new SecureString(PASSWORD)).getWallet();
        int originalGap = wallet.getGapLimit();
        String originalLabel = wallet.getKeystores().get(0).getLabel();
        assertNotEquals(77, originalGap);
        changeGapLimitAndKeystoreLabel(storage, wallet, 77, TOO_LONG);
        storage.updateWallet(wallet);
        closeAndWait(storage);

        storage = new Storage(walletFile);
        try {
            Wallet reopened = storage.loadEncryptedWallet(new SecureString(PASSWORD)).getWallet();
            assertEquals(originalGap, reopened.getGapLimit(), "the gap limit was written before the failure and rolled back with it");
            assertEquals(originalLabel, reopened.getKeystores().get(0).getLabel());
        } finally {
            closeAndWait(storage);
        }
    }

    @Test
    void theFailedChangesAreKeptAndWrittenByTheNextUpdate(@TempDir Path dir) throws Exception {
        File walletFile = create(dir, "T14bRetry");

        Storage storage = new Storage(walletFile);
        Wallet wallet = storage.loadEncryptedWallet(new SecureString(PASSWORD)).getWallet();
        changeGapLimitAndKeystoreLabel(storage, wallet, 77, TOO_LONG);
        storage.updateWallet(wallet);
        //The label is fixed in place, as the user would retype it; no new gap limit event is sent
        wallet.getKeystores().get(0).setLabel("Fixed label");
        storage.updateWallet(wallet);
        closeAndWait(storage);

        storage = new Storage(walletFile);
        try {
            Wallet reopened = storage.loadEncryptedWallet(new SecureString(PASSWORD)).getWallet();
            assertEquals(77, reopened.getGapLimit(), "kept from the failed update and written by the next one");
            assertEquals("Fixed label", reopened.getKeystores().get(0).getLabel());
        } finally {
            closeAndWait(storage);
        }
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
