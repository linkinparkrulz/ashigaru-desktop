package com.sparrowwallet.sparrow.swap;

import com.sparrowwallet.drongo.KeyPurpose;
import com.sparrowwallet.drongo.wallet.StandardAccount;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.drongo.wallet.WalletNode;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Postmix change addresses kept for swap refunds. Each swap from Postmix change gets one of its own, labelled
 * {@link #LABEL} and recorded with the swap, and it is never handed out again. A coin that comes back to one is a
 * refund: it must never be offered to Whirlpool, nor swapped again.
 */
public final class SwapRefunds {
    /** The label a refund address carries in the wallet */
    public static final String LABEL = "Swap refund";

    //Every refund address recorded with a swap, by any identity, so a node is never reserved twice
    private static final Set<String> recorded = ConcurrentHashMap.newKeySet();

    private SwapRefunds() {}

    /** Adds refund addresses read from a swap record, or recorded as a swap starts */
    public static void record(Collection<String> addresses) {
        for(String address : addresses) {
            if(address != null && !address.isEmpty()) {
                recorded.add(address);
            }
        }
    }

    public static void record(String address) {
        if(address != null && !address.isEmpty()) {
            recorded.add(address);
        }
    }

    /** Forgets every recorded address; for tests */
    static void clear() {
        recorded.clear();
    }

    /** Whether this address was kept for a swap refund, by its record or by the label it was given */
    public static boolean isRefundNode(WalletNode node) {
        if(node == null) {
            return false;
        }
        if(LABEL.equals(node.getLabel())) {
            return true;
        }
        try {
            return recorded.contains(node.getAddress().toString());
        } catch(Exception e) {
            return false;
        }
    }

    /** Whether an address string was kept for a swap refund */
    public static boolean isRefundAddress(String address) {
        return address != null && recorded.contains(address);
    }

    /**
     * Keeps a fresh address on Postmix's change chain for one swap's refund: the first one past the highest used
     * that has no history, no label and was never kept for another swap. It is labelled here; the caller saves the
     * label and records the address with the swap before the engine is given it.
     */
    public static WalletNode reserve(Wallet postmix) {
        if(postmix.getStandardAccountType() != StandardAccount.WHIRLPOOL_POSTMIX) {
            throw new IllegalArgumentException("Refunds of Postmix change go back to Postmix only");
        }
        WalletNode chain = postmix.getNode(KeyPurpose.CHANGE);
        Integer highestUsed = chain.getHighestUsedIndex();
        int index = highestUsed == null ? 0 : highestUsed + 1;
        while(true) {
            if(index >= chain.getChildren().size()) {
                chain.fillToIndex(postmix, index);
            }
            WalletNode candidate = null;
            for(WalletNode child : chain.getChildren()) {
                if(child.getIndex() == index) {
                    candidate = child;
                    break;
                }
            }
            if(candidate == null) {
                throw new IllegalStateException("Could not derive Postmix change address " + index);
            }
            boolean free = !candidate.isUsed() && (candidate.getLabel() == null || candidate.getLabel().isEmpty())
                    && !recorded.contains(candidate.getAddress().toString());
            if(free) {
                candidate.setLabel(LABEL);
                recorded.add(candidate.getAddress().toString());
                return candidate;
            }
            index++;
        }
    }
}
