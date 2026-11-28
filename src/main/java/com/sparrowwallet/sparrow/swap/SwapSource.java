package com.sparrowwallet.sparrow.swap;

import com.sparrowwallet.drongo.wallet.StandardAccount;

/**
 * Where a swap's coin comes from, and so where its BTC goes back to if the swap fails. A Badbank coin is refunded
 * to a fresh Badbank address; Postmix change is refunded to a fresh address on Postmix's change chain, never to
 * Badbank. Either way the swap spends that one whole coin and nothing else.
 */
public enum SwapSource {
    BADBANK(StandardAccount.WHIRLPOOL_BADBANK, "Badbank"),
    POSTMIX_CHANGE(StandardAccount.WHIRLPOOL_POSTMIX, "Postmix change");

    private final StandardAccount account;
    private final String refundDestination;

    SwapSource(StandardAccount account, String refundDestination) {
        this.account = account;
        this.refundDestination = refundDestination;
    }

    /** The account the coin is spent from */
    public StandardAccount getAccount() {
        return account;
    }

    /** Where a refund goes, as the screens say it: "Badbank" or "Postmix change" */
    public String getRefundDestination() {
        return refundDestination;
    }

    /** The source a swap of a coin in this account would be; null for an account swaps are not taken from */
    public static SwapSource of(StandardAccount account) {
        for(SwapSource source : values()) {
            if(source.account == account) {
                return source;
            }
        }
        return null;
    }

    /** A source read back from disk; a record written before sources existed is a Badbank swap */
    public static SwapSource parse(String name) {
        if(name != null) {
            for(SwapSource source : values()) {
                if(source.name().equals(name)) {
                    return source;
                }
            }
        }
        return BADBANK;
    }
}
