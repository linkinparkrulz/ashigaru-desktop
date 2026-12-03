package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.crypto.Argon2KeyDeriver;
import com.sparrowwallet.drongo.crypto.InvalidPasswordException;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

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

    @Test
    void aWrongPasswordIsStillRefused() throws Exception {
        File walletFile = copyFixture();
        Storage storage = new Storage(walletFile);
        assertThrows(InvalidPasswordException.class, () -> storage.loadEncryptedWallet(new SecureString("not-the-password")));
    }
}
