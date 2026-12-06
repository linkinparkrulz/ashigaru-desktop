package com.sparrowwallet.sparrow.io;

import com.sparrowwallet.drongo.SecureString;
import com.sparrowwallet.drongo.crypto.InvalidPasswordException;
import javafx.application.Platform;
import javafx.concurrent.Worker;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** T3: the password given to LoadWalletService is cleared whether the load works, the password is wrong, or the file is broken */
class LoadWalletServicePasswordTest {
    private static final String PASSWORD = "t3-throwaway-pw";

    @TempDir
    Path tempDir;

    @BeforeAll
    static void startFx() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
        } catch(IllegalStateException alreadyStarted) {
            latch.countDown();
        }
        assertTrue(latch.await(10, TimeUnit.SECONDS));
    }

    private File fixture() throws Exception {
        File walletFile = tempDir.resolve("v151-encrypted.mv.db").toFile();
        try(InputStream in = getClass().getResourceAsStream(IoTest.IO_TEST_PATH + "v151-encrypted.mv.db.b64")) {
            assertNotNull(in, "fixture missing");
            Files.write(walletFile.toPath(), Base64.getMimeDecoder().decode(in.readAllBytes()));
        }
        return walletFile;
    }

    /** How the service ended, read on the FX thread (a Worker's state may only be read there) */
    private record Outcome(Worker.State state, Throwable exception, WalletAndKey value) {}

    /** Runs the service on the FX thread, as the app does, and returns how it ended */
    private static Outcome run(Storage storage, SecureString password) throws Exception {
        CompletableFuture<Outcome> done = new CompletableFuture<>();
        Platform.runLater(() -> {
            Storage.LoadWalletService service = new Storage.LoadWalletService(storage, password);
            service.setOnSucceeded(e -> done.complete(new Outcome(service.getState(), null, service.getValue())));
            service.setOnFailed(e -> done.complete(new Outcome(service.getState(), service.getException(), null)));
            service.start();
        });
        return done.get(120, TimeUnit.SECONDS);
    }

    private static void assertCleared(SecureString password, int length) {
        assertEquals(length, password.length());
        assertEquals("0".repeat(length), password.asString(), "every character overwritten");
    }

    @Test
    void aWrongPasswordIsClearedAfterTheFailedLoad() throws Exception {
        Storage storage = new Storage(fixture());
        SecureString wrong = new SecureString("not-the-password");
        Outcome worker = run(storage, wrong);
        assertEquals(Worker.State.FAILED, worker.state());
        assertTrue(worker.exception() instanceof InvalidPasswordException, String.valueOf(worker.exception()));
        assertCleared(wrong, "not-the-password".length());
    }

    @Test
    void aFileThatIsNotAWalletAlsoClearsThePassword() throws Exception {
        File broken = tempDir.resolve("broken.mv.db").toFile();
        Files.write(broken.toPath(), new byte[4096]);
        SecureString password = new SecureString(PASSWORD);
        Outcome worker = run(new Storage(broken), password);
        assertEquals(Worker.State.FAILED, worker.state());
        assertCleared(password, PASSWORD.length());
    }

    @Test
    void theRightPasswordIsClearedOnceTheWalletIsLoaded() throws Exception {
        Storage storage = new Storage(fixture());
        SecureString password = new SecureString(PASSWORD);
        Outcome worker = run(storage, password);
        try {
            assertEquals(Worker.State.SUCCEEDED, worker.state(), String.valueOf(worker.exception()));
            assertNotNull(worker.value().getWallet());
            assertCleared(password, PASSWORD.length());
        } finally {
            if(worker.value() != null) {
                worker.value().clear();
            }
            storage.close();
        }
    }
}
