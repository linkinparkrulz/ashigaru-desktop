package com.sparrowwallet.sparrow.net;

import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Refresh searches further than the wallet's gap limit, but never less far */
class ScanGapLimitTest {
    @Test
    void withoutAScanTheWalletsOwnLimitIsUsed() {
        Wallet wallet = new Wallet("Test");
        assertEquals(Wallet.DEFAULT_LOOKAHEAD, ElectrumServer.effectiveGapLimit(wallet, null));
    }

    @Test
    void aWiderScanIsUsed() {
        Wallet wallet = new Wallet("Test");
        assertEquals(1000, ElectrumServer.effectiveGapLimit(wallet, 1000));
    }

    @Test
    void aWalletLimitAboveTheScanIsKept() {
        Wallet wallet = new Wallet("Test");
        wallet.setGapLimit(1500);
        assertEquals(1500, ElectrumServer.effectiveGapLimit(wallet, 1000));
    }
}
