package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** T10b: the passphrase check before deleting a wallet with no password, moved out of AshigaruMainController */
class WalletDeleteDialogsTest {
    private static Wallet withPassphrase(String passphrase) throws Exception {
        Wallet wallet = new Wallet("delete-me");
        wallet.setPolicyType(PolicyType.SINGLE);
        wallet.setScriptType(ScriptType.P2WPKH);
        wallet.getKeystores().add(Keystore.fromSeed(new DeterministicSeed(SampleWallets.MNEMONIC, passphrase, 0, DeterministicSeed.Type.BIP39),
                ScriptType.P2WPKH.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, wallet.getKeystores(), 1));
        return wallet;
    }

    @Test
    void theRightPassphraseMatchesAndAWrongOneDoesNot() throws Exception {
        Wallet wallet = withPassphrase("correct horse");
        assertTrue(WalletDeleteDialogs.verifyWalletPassphrase(wallet, "correct horse"));
        assertFalse(WalletDeleteDialogs.verifyWalletPassphrase(wallet, ""));
        assertFalse(WalletDeleteDialogs.verifyWalletPassphrase(wallet, "correct horse "));
    }

    @Test
    void noPassphraseMeansAnEmptyOne() throws Exception {
        Wallet wallet = withPassphrase("");
        assertTrue(WalletDeleteDialogs.verifyWalletPassphrase(wallet, ""));
        assertFalse(WalletDeleteDialogs.verifyWalletPassphrase(wallet, "anything"));
    }

    @Test
    void theWalletKeepsItsOwnPassphraseAfterTheCheck() throws Exception {
        Wallet wallet = withPassphrase("correct horse");
        assertFalse(WalletDeleteDialogs.verifyWalletPassphrase(wallet, "wrong"));
        assertEquals("correct horse", wallet.getKeystores().get(0).getSeed().getPassphrase().asString());
        assertTrue(WalletDeleteDialogs.verifyWalletPassphrase(wallet, "correct horse"));
    }

    @Test
    void aWalletWithoutSeedWordsHasNothingToCheck() throws Exception {
        Wallet watchOnly = withPassphrase("");
        Keystore keystore = watchOnly.getKeystores().get(0);
        keystore.setSeed(null);
        assertTrue(WalletDeleteDialogs.verifyWalletPassphrase(watchOnly, "anything"));
    }
}
