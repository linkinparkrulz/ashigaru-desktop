package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.io.WalletLabels;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import javafx.concurrent.Task;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.List;

/**
 * The background work of File > Export Labels and Import Labels (BIP329), moved out of AshigaruMainController unchanged. The controller
 * still asks for the file, starts the task on its own thread and reports the outcome.
 */
final class WalletLabelFiles {
    private WalletLabelFiles() {}

    /** Writes the wallet's labels to the file; the wallet is read when the task runs, as before */
    static Task<Void> exportTask(WalletForm form, File file) {
        return new Task<>() {
            @Override
            protected Void call() throws Exception {
                try(FileOutputStream fos = new FileOutputStream(file)) {
                    new WalletLabels().exportWallet(form.getWallet(), fos, null);
                }
                return null;
            }
        };
    }

    /** Reads labels from the file into the wallet and its accounts; the importer is made now, on the calling thread, as before */
    static Task<Void> importTask(List<WalletForm> forms, File file) {
        WalletLabels importer = new WalletLabels(forms);
        return new Task<>() {
            @Override
            protected Void call() throws Exception {
                try(FileInputStream fis = new FileInputStream(file)) {
                    importer.importWallet(fis, null);
                }
                return null;
            }
        };
    }
}
