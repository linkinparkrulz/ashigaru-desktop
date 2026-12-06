package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import com.sparrowwallet.sparrow.wallet.WalletForm;
import javafx.concurrent.Task;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** T10b: the label export task moved out of AshigaruMainController writes BIP329 lines for the wallet's labels */
class WalletLabelFilesTest {
    @Test
    void exportWritesTheWalletsLabelsWhenTheTaskRuns(@TempDir Path dir) throws Exception {
        JavaFXTestSupport.ensureStarted();
        Wallet wallet = SampleWallets.whirlpoolWallet("labels");
        wallet.setStoredBlockHeight(800_300);
        SampleWallets.fund(wallet, 0, 50_000L, 800_000, new Date(1_700_000_000_000L), "rent money");
        File file = dir.resolve("labels.jsonl").toFile();

        Task<Void> task = WalletLabelFiles.exportTask(new WalletForm(null, wallet), file);
        assertFalse(file.exists(), "nothing is written until the task runs");
        task.run();
        task.get();

        List<String> lines = Files.readAllLines(file.toPath());
        assertFalse(lines.isEmpty());
        assertTrue(lines.stream().anyMatch(line -> line.contains("\"rent money\"")), String.join("\n", lines));
        assertTrue(lines.stream().allMatch(line -> line.startsWith("{") && line.contains("\"type\"")), String.join("\n", lines));
    }

    @Test
    void importWithAMissingFileFails(@TempDir Path dir) throws Exception {
        JavaFXTestSupport.ensureStarted();
        Wallet wallet = SampleWallets.whirlpoolWallet("labels");
        Task<Void> task = WalletLabelFiles.importTask(List.of(new WalletForm(null, wallet)), dir.resolve("missing.jsonl").toFile());
        task.run();
        assertThrows(java.util.concurrent.ExecutionException.class, task::get);
    }
}
