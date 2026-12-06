package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.gui.AshigaruWalletController.TxnRow;
import com.sparrowwallet.sparrow.gui.AshigaruWalletController.UtxoRow;
import com.sparrowwallet.sparrow.wallet.Entry;
import com.sparrowwallet.sparrow.wallet.TransactionEntry;
import com.sparrowwallet.sparrow.wallet.UtxoEntry;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Builds the rows of the account view's UTXO and transaction tables from a wallet's entries, off the table itself. The
 * controller then adds them to its table in one go (after the same clear() as before) instead of firing one list change
 * per row. clear() then addAll() leaves the table's scroll position, selection and focus exactly as clear() then one
 * add() per row did; setAll() would not (it keeps the selected index across the refresh), so it is not used. See
 * TableRefreshEquivalenceTest.
 */
final class WalletTableRows {
    private WalletTableRows() {}

    /** UTXO rows, largest coin first; entries that are not coins are skipped */
    static List<UtxoRow> utxoRows(Collection<Entry> children, UnitFormat fmt) {
        List<Entry> sorted = new ArrayList<>(children);
        sorted.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));

        DateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm");

        List<UtxoRow> rows = new ArrayList<>(sorted.size());
        for (Entry entry : sorted) {
            if (!(entry instanceof UtxoEntry utxoEntry)) continue;
            BlockTransactionHashIndex hashIndex = utxoEntry.getHashIndex();

            String date    = hashIndex.getDate() != null ? df.format(hashIndex.getDate()) : "Unconfirmed";
            String output  = hashIndex.getHash().toString() + ":" + hashIndex.getIndex();
            String address;
            try {
                Address addr = utxoEntry.getAddress();
                address = addr != null ? addr.toString() : "";
            } catch(Exception e) {
                address = "";
            }
            String label   = utxoEntry.getLabel() != null ? utxoEntry.getLabel() : "";
            String value   = fmt.formatBtcValue(hashIndex.getValue()) + " BTC";

            rows.add(new UtxoRow(date, output, address, label, value, utxoEntry));
        }
        return rows;
    }

    /** Transaction rows, most recent first (the entries are oldest first); entries that are not transactions are skipped */
    static List<TxnRow> txnRows(Collection<Entry> children, UnitFormat fmt, Map<String, PaymentCode> senderCodes) {
        DateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm");

        List<Entry> entries = new ArrayList<>(children);
        // Most recent first
        Collections.reverse(entries);

        List<TxnRow> rows = new ArrayList<>(entries.size());
        for (Entry entry : entries) {
            if (!(entry instanceof TransactionEntry txEntry)) continue;
            BlockTransaction blockTx = txEntry.getBlockTransaction();

            String date = blockTx.getDate() != null ? df.format(blockTx.getDate()) : "Unconfirmed";
            String txid = blockTx.getHashAsString();
            String label = blockTx.getLabel() != null ? blockTx.getLabel() : "";
            long net = txEntry.getValue();
            String amount = (net >= 0 ? "+" : "") + fmt.formatBtcValue(net) + " BTC";

            PaymentCode paymentCode = null;
            if (label.startsWith("From ")) {
                paymentCode = senderCodes.get(label.substring("From ".length()).trim());
            }

            rows.add(new TxnRow(date, txid, label, amount, txEntry, paymentCode));
        }
        return rows;
    }

    /**
     * Builds a lookup from each BIP47 child wallet's label-base to its sender payment code.
     * The label-base mirrors how the "From ..." transaction label is generated in
     * {@code WalletNode}: the child wallet label minus its trailing " &lt;ScriptType&gt;" suffix.
     */
    static Map<String, PaymentCode> senderPaymentCodes(Wallet wallet) {
        Map<String, PaymentCode> codes = new HashMap<>();
        Wallet master = wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
        if (master == null) return codes;
        for (Wallet child : master.getChildWallets()) {
            if (!child.isBip47() || child.getLabel() == null || child.getKeystores().isEmpty()) continue;
            PaymentCode externalCode = child.getKeystores().get(0).getExternalPaymentCode();
            if (externalCode == null) continue;
            String suffix = " " + child.getScriptType().getName();
            String base = child.getLabel().endsWith(suffix)
                    ? child.getLabel().substring(0, child.getLabel().length() - suffix.length())
                    : child.getLabel();
            codes.put(base, externalCode);
        }
        return codes;
    }
}
