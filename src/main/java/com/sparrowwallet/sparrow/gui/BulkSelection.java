package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.gui.AshigaruWalletController.UtxoRow;

import java.util.List;

/**
 * Ticks or clears every coin at once for Select all / Clear selection. Each row's tick listener works out the action buttons again; while
 * the rows are being set it is held off (the listeners check {@link #active()}), and the buttons are worked out once, after the last row.
 */
final class BulkSelection {
    private boolean active;

    /** True while {@link #set} is changing the rows: a row's tick listener leaves the buttons to the call that follows */
    boolean active() {
        return active;
    }

    /** Sets every row's tick, then runs {@code after} once */
    void set(List<UtxoRow> rows, boolean selected, Runnable after) {
        active = true;
        try {
            rows.forEach(r -> r.selected.set(selected));
        } finally {
            active = false;
        }
        after.run();
    }
}
