package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.address.Address;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.BlockTransaction;
import com.sparrowwallet.drongo.wallet.BlockTransactionHashIndex;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.UnitFormat;
import com.sparrowwallet.sparrow.gui.AshigaruWalletController.TxnRow;
import com.sparrowwallet.sparrow.gui.AshigaruWalletController.UtxoRow;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import com.sparrowwallet.sparrow.wallet.Entry;
import com.sparrowwallet.sparrow.wallet.TransactionEntry;
import com.sparrowwallet.sparrow.wallet.UtxoEntry;
import com.sparrowwallet.sparrow.wallet.WalletTransactionsEntry;
import com.sparrowwallet.sparrow.wallet.WalletUtxosEntry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** T10: the account tables' row building, moved out of AshigaruWalletController, gives the same rows as the inline loops did */
class WalletTableRowsTest {
    private static final String ALICE_CODE = "PM8TJTLJbPRGxSbc8EJi42Wrr6QbNSaSSVJ5Y3E4pbCYiTHUskHg13935Ubb7q8tx9GVbh2UuRnBc3WSyJHhUrw8KhprKnn9eDznYGieTzFcwQRya4GA";

    @BeforeAll
    static void appServices() {
        //WalletUtxosEntry asks AppServices for the Whirlpool services, as WalletCreationRegressionTest sets up
        if(com.sparrowwallet.sparrow.AppServices.get() == null) {
            com.sparrowwallet.sparrow.AppServices.initialize(null);
        }
    }

    private static Wallet fundedWallet() throws Exception {
        Wallet wallet = SampleWallets.whirlpoolWallet("rows");
        wallet.setStoredBlockHeight(800_300);
        SampleWallets.fund(wallet, 0, 50_000L, 800_000, new Date(1_700_000_000_000L), "small");
        SampleWallets.fund(wallet, 1, 2_000_000L, 800_100, new Date(1_700_100_000_000L), null);
        SampleWallets.fund(wallet, 2, 700_000L, 0, null, "From Alice");
        SampleWallets.fund(wallet, 3, 700_001L, 800_200, new Date(1_700_200_000_000L), "From Bob");
        return wallet;
    }

    @Test
    void utxoRowsAreTheSameAsTheInlineLoopGave() throws Exception {
        Wallet wallet = fundedWallet();
        for(UnitFormat fmt : UnitFormat.values()) {
            WalletUtxosEntry entry = new WalletUtxosEntry(wallet);
            List<UtxoRow> rows = WalletTableRows.utxoRows(entry.getChildren(), fmt);
            List<UtxoRow> before = utxoRowsAsBefore(entry.getChildren(), fmt);
            assertEquals(before.size(), rows.size());
            for(int i = 0; i < rows.size(); i++) {
                assertEquals(describe(before.get(i)), describe(rows.get(i)));
                assertSame(before.get(i).utxoEntry, rows.get(i).utxoEntry);
                assertFalse(rows.get(i).selected.get());
            }
        }
    }

    @Test
    void utxoRowsLargestFirstWithUnconfirmedAndBlankLabels() throws Exception {
        Wallet wallet = fundedWallet();
        List<UtxoRow> rows = WalletTableRows.utxoRows(new WalletUtxosEntry(wallet).getChildren(), UnitFormat.DOT);
        assertEquals(List.of(2_000_000L, 700_001L, 700_000L, 50_000L), rows.stream().map(r -> r.utxoEntry.getValue()).toList());
        assertEquals("", rows.get(0).label);
        assertEquals("Unconfirmed", rows.get(2).date);
        assertEquals(new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(1_700_000_000_000L)), rows.get(3).date);
        assertEquals(UnitFormat.DOT.formatBtcValue(50_000L) + " BTC", rows.get(3).value);
        BlockTransactionHashIndex hashIndex = rows.get(3).utxoEntry.getHashIndex();
        assertEquals(hashIndex.getHash() + ":" + hashIndex.getIndex(), rows.get(3).output);
        assertEquals(rows.get(3).utxoEntry.getAddress().toString(), rows.get(3).address);
    }

    @Test
    void entriesOfTheWrongKindAreSkipped() throws Exception {
        Wallet wallet = fundedWallet();
        List<Entry> mixed = new ArrayList<>(new WalletUtxosEntry(wallet).getChildren());
        List<Entry> txns = new ArrayList<>(new WalletTransactionsEntry(wallet).getChildren());
        mixed.addAll(txns);
        assertEquals(4, WalletTableRows.utxoRows(mixed, UnitFormat.DOT).size());
        assertEquals(txns.size(), WalletTableRows.txnRows(mixed, UnitFormat.DOT, Map.of()).size());
        assertTrue(WalletTableRows.utxoRows(List.of(), UnitFormat.DOT).isEmpty());
    }

    @Test
    void txnRowsAreTheSameAsTheInlineLoopGave() throws Exception {
        Wallet wallet = fundedWallet();
        PaymentCode alice = new PaymentCode(ALICE_CODE);
        Map<String, PaymentCode> codes = Map.of("Alice", alice);
        for(UnitFormat fmt : UnitFormat.values()) {
            WalletTransactionsEntry entry = new WalletTransactionsEntry(wallet);
            List<TxnRow> rows = WalletTableRows.txnRows(entry.getChildren(), fmt, codes);
            assertEquals(txnRowsAsBefore(entry.getChildren(), fmt, codes), rows);
        }
    }

    @Test
    void txnRowsMostRecentFirstSignedAndWithTheSendersCode() throws Exception {
        Wallet wallet = fundedWallet();
        PaymentCode alice = new PaymentCode(ALICE_CODE);
        WalletTransactionsEntry entry = new WalletTransactionsEntry(wallet);
        List<TxnRow> rows = WalletTableRows.txnRows(entry.getChildren(), UnitFormat.DOT, Map.of("Alice", alice));
        List<Entry> oldestFirst = new ArrayList<>(entry.getChildren());
        assertEquals(oldestFirst.size(), rows.size());
        for(int i = 0; i < rows.size(); i++) {
            assertSame(oldestFirst.get(oldestFirst.size() - 1 - i), rows.get(i).txnEntry());
        }
        for(TxnRow row : rows) {
            assertTrue(row.amount().startsWith("+"), row.amount());
            assertTrue(row.amount().endsWith(" BTC"), row.amount());
            assertEquals("From Alice".equals(row.label()) ? alice : null, row.paymentCode(), row.label());
        }
        assertTrue(rows.stream().anyMatch(r -> r.date().equals("Unconfirmed")));
        assertTrue(rows.stream().anyMatch(r -> r.label().equals("From Bob") && r.paymentCode() == null));
    }

    @Test
    void senderPaymentCodesComeFromTheMasterWalletsBip47AccountsWithoutTheScriptTypeSuffix() throws Exception {
        Wallet wallet = SampleWallets.whirlpoolWallet("codes");
        assertTrue(WalletTableRows.senderPaymentCodes(wallet).isEmpty());

        PaymentCode alice = new PaymentCode(ALICE_CODE);
        wallet.addChildWallet(alice, ScriptType.P2WPKH, "Alice " + ScriptType.P2WPKH.getName());
        Map<String, PaymentCode> codes = WalletTableRows.senderPaymentCodes(wallet);
        assertEquals(Map.of("Alice", alice), codes);

        //A child account (Postmix here) looks the codes up on its master
        Wallet postmix = wallet.getChildWallets().stream().filter(child -> !child.isBip47()).findFirst().orElseThrow();
        assertEquals(codes, WalletTableRows.senderPaymentCodes(postmix));
    }

    @Test
    void aLabelWithoutTheSuffixIsUsedAsItIs() throws Exception {
        Wallet wallet = SampleWallets.whirlpoolWallet("codes");
        PaymentCode alice = new PaymentCode(ALICE_CODE);
        wallet.addChildWallet(alice, ScriptType.P2WPKH, "Alice");
        assertEquals(Map.of("Alice", alice), WalletTableRows.senderPaymentCodes(wallet));
    }

    private static String describe(UtxoRow row) {
        return row.date + "|" + row.output + "|" + row.address + "|" + row.label + "|" + row.value;
    }

    /** AshigaruWalletController.refreshUtxoTable's loop at d3823d0, with utxoRows.add(row) collecting into a list */
    private static List<UtxoRow> utxoRowsAsBefore(Collection<Entry> children, UnitFormat fmt) {
        List<UtxoRow> utxoRows = new ArrayList<>();
        List<Entry> sorted = new ArrayList<>(children);
        sorted.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        DateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm");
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
            utxoRows.add(new UtxoRow(date, output, address, label, value, utxoEntry));
        }
        return utxoRows;
    }

    /** AshigaruWalletController.refreshTransactionTable's loop at d3823d0, with txnRows.add(...) collecting into a list */
    private static List<TxnRow> txnRowsAsBefore(Collection<Entry> children, UnitFormat fmt, Map<String, PaymentCode> senderCodes) {
        List<TxnRow> txnRows = new ArrayList<>();
        DateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        List<Entry> entries = new ArrayList<>(children);
        Collections.reverse(entries);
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
            txnRows.add(new TxnRow(date, txid, label, amount, txEntry, paymentCode));
        }
        return txnRows;
    }
}
