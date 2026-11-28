package com.sparrowwallet.sparrow.swap;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.protocol.Transaction;
import com.sparrowwallet.drongo.protocol.TransactionInput;
import com.sparrowwallet.drongo.protocol.TransactionOutput;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;

import java.util.Map;

/**
 * Which Postmix coins may be swapped: change only, meaning a coin on Postmix's change chain (m/84'/0'/2147483646'/1/*)
 * left over from the user's own spend. A mixed coin, on the receive chain, never: it is worth more kept private. Nor
 * is a coin that looks like a mix output, or a swap refund. Checked by the wallet view, by the swap service and by the
 * host that builds the lock, so a direct call cannot get past it.
 */
public final class PostmixChangeRule {
    private PostmixChangeRule() {}

    public enum Refusal {
        NOT_POSTMIX("Only Postmix change can be swapped from Postmix."),
        MIXED("Mixed coins can't be swapped: only Postmix change, left over from your own spends."),
        NOT_OWN_SPEND("Only Postmix change left over from your own spends can be swapped."),
        POOL_SIZED("This coin looks like a mix output, so it can't be swapped."),
        SWAP_REFUND("Swap refunds can't be swapped again."),
        NOT_IN_WALLET("This coin is not in Postmix.");

        private final String message;

        Refusal(String message) {
            this.message = message;
        }

        public String getMessage() {
            return message;
        }
    }

    /** Null when the coin may be swapped, else why not */
    public static Refusal check(Wallet postmix, BlockTransactionHashIndex coin) {
        if(postmix == null || postmix.getStandardAccountType() != StandardAccount.WHIRLPOOL_POSTMIX) {
            return Refusal.NOT_POSTMIX;
        }
        WalletNode node = nodeOf(postmix, coin);
        if(node == null) {
            return Refusal.NOT_IN_WALLET;
        }
        return check(postmix, coin, node);
    }

    /** As {@link #check(Wallet, BlockTransactionHashIndex)}, for a coin whose address is already known */
    public static Refusal check(Wallet postmix, BlockTransactionHashIndex coin, WalletNode node) {
        if(postmix == null || postmix.getStandardAccountType() != StandardAccount.WHIRLPOOL_POSTMIX) {
            return Refusal.NOT_POSTMIX;
        }
        if(node == null || node.getKeyPurpose() != KeyPurpose.CHANGE) {
            return Refusal.MIXED;
        }
        if(SwapRefunds.isRefundNode(node)) {
            return Refusal.SWAP_REFUND;
        }
        BlockTransaction parent = postmix.getWalletTransaction(coin.getHash());
        if(parent == null || !spendsFrom(postmix, parent.getTransaction())) {
            return Refusal.NOT_OWN_SPEND;
        }
        if(hasTwin(parent.getTransaction(), coin)) {
            return Refusal.POOL_SIZED;
        }
        return null;
    }

    /** The address a coin of this wallet sits on, or null when it is not one of the wallet's coins */
    static WalletNode nodeOf(Wallet wallet, BlockTransactionHashIndex coin) {
        for(Map.Entry<BlockTransactionHashIndex, WalletNode> txo : wallet.getWalletTxos().entrySet()) {
            if(txo.getKey().getHash().equals(coin.getHash()) && txo.getKey().getIndex() == coin.getIndex()) {
                return txo.getValue();
            }
        }
        return null;
    }

    /** Whether the transaction spends at least one coin of this wallet: the user's own spend, not a payment in or a refund */
    static boolean spendsFrom(Wallet wallet, Transaction transaction) {
        for(TransactionInput input : transaction.getInputs()) {
            for(BlockTransactionHashIndex txo : wallet.getWalletTxos().keySet()) {
                if(txo.getHash().equals(input.getOutpoint().getHash()) && txo.getIndex() == input.getOutpoint().getIndex()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether another output of the transaction has exactly this coin's value, as every output of a mix does */
    static boolean hasTwin(Transaction transaction, BlockTransactionHashIndex coin) {
        int index = 0;
        for(TransactionOutput output : transaction.getOutputs()) {
            if(index != coin.getIndex() && output.getValue() == coin.getValue()) {
                return true;
            }
            index++;
        }
        return false;
    }
}
