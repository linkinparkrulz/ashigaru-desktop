package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.drongo.wallet.Wallet;

public class WalletHistoryClearedEvent extends WalletSettingsChangedEvent {
    private final Integer scanGapLimit;

    public WalletHistoryClearedEvent(Wallet wallet, Wallet pastWallet, String walletId) {
        this(wallet, pastWallet, walletId, null);
    }

    /**
     * @param scanGapLimit how many unused addresses past the last used one the history fetch that follows searches,
     *                     for that fetch only; null for the wallet's own gap limit
     */
    public WalletHistoryClearedEvent(Wallet wallet, Wallet pastWallet, String walletId, Integer scanGapLimit) {
        super(wallet, pastWallet, walletId);
        this.scanGapLimit = scanGapLimit;
    }

    public Integer getScanGapLimit() {
        return scanGapLimit;
    }
}
