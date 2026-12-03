package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.gui.AshigaruWalletController.UtxoRow;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** T10b: Select all on a big account works the action buttons out once, not once per coin */
class BulkSelectionTest {
    /** Rows wired the way AshigaruWalletController.refreshUtxoTable wires them: each tick works the buttons out unless a bulk change is on */
    private static List<UtxoRow> rows(int n, BulkSelection bulk, AtomicInteger buttonUpdates) {
        List<UtxoRow> rows = new ArrayList<>();
        for(int i = 0; i < n; i++) {
            UtxoRow row = new UtxoRow("d", "o" + i, "a", "", "v", null);
            row.selected.addListener((obs, o, n2) -> {
                if(!bulk.active()) buttonUpdates.incrementAndGet();
            });
            rows.add(row);
        }
        return rows;
    }

    @Test
    void selectAllOnTwoHundredAndFiftyCoinsUpdatesTheButtonsOnce() {
        BulkSelection bulk = new BulkSelection();
        AtomicInteger updates = new AtomicInteger();
        List<UtxoRow> rows = rows(250, bulk, updates);

        List<Boolean> seenByAfter = new ArrayList<>();
        bulk.set(rows, true, () -> {
            assertFalse(bulk.active());
            rows.forEach(r -> seenByAfter.add(r.selected.get()));
            updates.incrementAndGet();
        });
        assertEquals(1, updates.get());
        assertEquals(250, seenByAfter.size());
        assertTrue(seenByAfter.stream().allMatch(b -> b), "the buttons are worked out with every row already ticked");

        updates.set(0);
        bulk.set(rows, false, updates::incrementAndGet);
        assertEquals(1, updates.get());
        assertTrue(rows.stream().noneMatch(r -> r.selected.get()));
    }

    @Test
    void ticksOneAtATimeStillUpdateTheButtonsEachTime() {
        BulkSelection bulk = new BulkSelection();
        AtomicInteger updates = new AtomicInteger();
        List<UtxoRow> rows = rows(3, bulk, updates);
        rows.get(0).selected.set(true);
        rows.get(2).selected.set(true);
        rows.get(0).selected.set(false);
        assertEquals(3, updates.get());
    }

    @Test
    void theGuardIsLiftedEvenIfARowListenerThrows() {
        BulkSelection bulk = new BulkSelection();
        UtxoRow row = new UtxoRow("d", "o", "a", "", "v", null);
        row.selected.addListener((obs, o, n) -> {
            throw new IllegalStateException("listener");
        });
        //JavaFX reports a listener's exception to the thread's handler instead of throwing it, as for any tick
        bulk.set(List.of(row), true, () -> {});
        assertFalse(bulk.active());
        assertTrue(row.selected.get());
    }

    @Test
    void theControllerUsesTheGuardForSelectAllAndForEveryRowListener() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/sparrowwallet/sparrow/gui/AshigaruWalletController.java"));
        assertTrue(source.contains("if (!bulkSelecting.active()) updateActionButtons();"), "each row's tick listener is guarded");
        assertTrue(source.contains("bulkSelecting.set(utxoRows, selectAll, () -> {"), "Select all sets the rows through the guard");
        assertFalse(source.contains("utxoRows.forEach(r -> r.selected.set(selectAll));"), "no unguarded loop is left");
    }
}
