package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.crypto.Argon2KeyDeriver;
import com.sparrowwallet.drongo.crypto.InvalidPasswordException;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.WalletGapLimitChangedEvent;
import javafx.application.Platform;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A wallet written by Ashigaru v1.5.1 (tag v1.5.1, built and run outside Gradle so the production Argon2 parameters applied) must still
 * open. The fixture is a throwaway: the BIP39 test mnemonic "abandon ... about" with no passphrase, password {@value #PASSWORD}; the wallet was created as "v151wallet" but takes its name from the file.
 */
class ExistingWalletDecryptTest {
    private static final String PASSWORD = "t3-throwaway-pw";

    @TempDir
    Path tempDir;

    private File copyFixture() throws Exception {
        File walletFile = tempDir.resolve("v151-encrypted.mv.db").toFile();
        //Stored as base64 because the integration push cannot transport a binary resource; the
        //decoded bytes are G-Pen's v1.5.1 fixture (106,496 bytes, sha256 9d2a1de6...d528).
        try(InputStream in = getClass().getResourceAsStream(IoTest.IO_TEST_PATH + "v151-encrypted.mv.db.b64")) {
            assertNotNull(in, "fixture missing");
            byte[] decoded = Base64.getMimeDecoder().decode(in.readAllBytes());
            assertEquals(106496, decoded.length);
            Files.write(walletFile.toPath(), decoded);
        }
        return walletFile;
    }

    @Test
    void aV151EncryptedWalletStillDecrypts() throws Exception {
        File walletFile = copyFixture();
        Storage storage = new Storage(walletFile);
        WalletAndKey loaded = storage.loadEncryptedWallet(new SecureString(PASSWORD));
        Wallet wallet = loaded.getWallet();
        //The name comes from the file name
        assertEquals("v151-encrypted", wallet.getName());
        assertEquals(ScriptType.P2WPKH, wallet.getScriptType());
        assertEquals(3, wallet.getChildWallets().size());
        assertTrue(wallet.isEncrypted());
        assertSame(Argon2KeyDeriver.SPRW1_PARAMETERS, ((Argon2KeyDeriver)storage.getKeyDeriver()).getParameters());

        //The seed decrypts too, and is the one the wallet was made from
        Wallet copy = wallet.copy();
        copy.decrypt(loaded.getKey());
        assertEquals(12, copy.getKeystores().get(0).getSeed().getMnemonicCode().size());
        assertEquals("abandon", copy.getKeystores().get(0).getSeed().getMnemonicCode().get(0));
        //The master fingerprint of the BIP39 test mnemonic (a seed wallet stores no xpub: the app derives it again on load)
        Keystore derived = Keystore.fromSeed(copy.getKeystores().get(0).getSeed(), ScriptType.P2WPKH.getDefaultDerivation());
        assertEquals("73c5da0a", derived.getKeyDerivation().getMasterFingerprint());
        copy.clearPrivate();
        loaded.clear();
    }

    /** Opened, changed and saved with this build's H2, HikariCP, Flyway and Jackson, then opened again (T4 dependency upgrades) */
    @Test
    void aV151EncryptedWalletUpdatesAndReopens() throws Exception {
        CountDownLatch toolkit = new CountDownLatch(1);
        try {
            Platform.startup(toolkit::countDown);
        } catch(IllegalStateException e) {
            toolkit.countDown();
        }
        assertTrue(toolkit.await(10, TimeUnit.SECONDS));

        File walletFile = copyFixture();
        Storage storage = new Storage(walletFile);
        WalletAndKey loaded = storage.loadEncryptedWallet(new SecureString(PASSWORD));
        Wallet wallet = loaded.getWallet();
        int previousGap = wallet.getGapLimit();
        assertNotEquals(77, previousGap);
        wallet.setGapLimit(77);
        EventManager.get().post(new WalletGapLimitChangedEvent(storage.getWalletId(wallet), wallet, previousGap));
        storage.updateWallet(wallet);
        storage.close();
        for(int i = 0; i < 200 && !storage.isClosed(); i++) {
            Thread.sleep(50);
        }
        assertTrue(storage.isClosed());
        loaded.clear();

        Storage again = new Storage(walletFile);
        WalletAndKey reloaded = again.loadEncryptedWallet(new SecureString(PASSWORD));
        assertEquals(77, reloaded.getWallet().getGapLimit());
        assertEquals(3, reloaded.getWallet().getChildWallets().size());
        again.close();
        for(int i = 0; i < 200 && !again.isClosed(); i++) {
            Thread.sleep(50);
        }
        reloaded.clear();
    }

    @Test
    void aWrongPasswordIsStillRefused() throws Exception {
        File walletFile = copyFixture();
        Storage storage = new Storage(walletFile);
        assertThrows(InvalidPasswordException.class, () -> storage.loadEncryptedWallet(new SecureString("not-the-password")));
    }
}
