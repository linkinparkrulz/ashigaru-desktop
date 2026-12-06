package com.sparrowwallet.sparrow.io.db;

import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.*;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.sparrow.io.Storage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The hardware-wallet importers are gone, but a wallet file written by an older version can still hold a keystore whose source and model are a
 * hardware wallet's. The wallet database stores both as enum ordinals, so the enums keep every value, in order, and such a wallet still opens.
 */
class HardwareKeystoreCompatTest {
    @Test
    void keystoreSourceOrdinalsAreStable() {
        assertEquals(List.of("HW_USB", "HW_AIRGAPPED", "SW_SEED", "SW_WATCH", "SW_PAYMENT_CODE"),
                java.util.Arrays.stream(KeystoreSource.values()).map(Enum::name).toList());
    }

    @Test
    void walletModelOrdinalsAreStable() {
        assertEquals(List.of("SEED", "SPARROW", "BITCOIN_CORE", "ELECTRUM", "TREZOR_1", "TREZOR_T", "COLDCARD", "LEDGER_NANO_S", "LEDGER_NANO_X",
                        "DIGITALBITBOX_01", "KEEPKEY", "SPECTER_DESKTOP", "COBO_VAULT", "BITBOX_02", "SPECTER_DIY", "PASSPORT", "BLUE_WALLET", "KEYSTONE",
                        "SEEDSIGNER", "CARAVAN", "GORDIAN_SEED_TOOL", "JADE", "LEDGER_NANO_S_PLUS", "EPS", "TAPSIGNER", "SATSCARD", "LABELS", "BSMS",
                        "KRUX", "SATOCHIP", "TRANSACTIONS", "AIRGAP_VAULT", "TREZOR_SAFE_3", "SATSCHIP"),
                java.util.Arrays.stream(WalletModel.values()).map(Enum::name).toList());
        assertEquals(WalletModel.COLDCARD, WalletModel.getModel("coldcard"));
    }

    @Test
    void aWalletWithAHardwareKeystoreSavesAndReopens(@TempDir Path tempDir) throws Exception {
        for(Object[] pair : new Object[][] {{KeystoreSource.HW_AIRGAPPED, WalletModel.COLDCARD}, {KeystoreSource.HW_USB, WalletModel.TREZOR_T},
                {KeystoreSource.HW_AIRGAPPED, WalletModel.JADE}, {KeystoreSource.HW_AIRGAPPED, WalletModel.SEEDSIGNER}}) {
            KeystoreSource source = (KeystoreSource) pair[0];
            WalletModel model = (WalletModel) pair[1];
            Keystore fromSeed = Keystore.fromSeed(new DeterministicSeed("abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about",
                    "", 0, DeterministicSeed.Type.BIP39), ScriptType.P2WPKH.getDefaultDerivation());
            Keystore hw = new Keystore("HW key");
            hw.setSource(source);
            hw.setWalletModel(model);
            hw.setKeyDerivation(fromSeed.getKeyDerivation());
            hw.setExtendedPublicKey(fromSeed.getExtendedPublicKey());

            Wallet wallet = new Wallet("Hw" + model);
            wallet.setPolicyType(PolicyType.SINGLE);
            wallet.setScriptType(ScriptType.P2WPKH);
            wallet.getKeystores().add(hw);
            wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, wallet.getKeystores(), 1));
            wallet.checkWallet();

            File walletFile = tempDir.resolve(wallet.getName() + ".mv.db").toFile();
            Storage storage = new Storage(walletFile);
            storage.setEncryptionPubKey(Storage.NO_PASSWORD_KEY);
            storage.saveWallet(wallet);

            Wallet reloaded = new Storage(walletFile).loadUnencryptedWallet().getWallet();
            assertTrue(reloaded.isValid());
            Keystore back = reloaded.getKeystores().get(0);
            assertEquals(source, back.getSource());
            assertEquals(model, back.getWalletModel());
            assertEquals(wallet.getFreshNode(com.sparrowwallet.drongo.KeyPurpose.RECEIVE).getAddress().toString(),
                    reloaded.getFreshNode(com.sparrowwallet.drongo.KeyPurpose.RECEIVE).getAddress().toString());
        }
    }
}
