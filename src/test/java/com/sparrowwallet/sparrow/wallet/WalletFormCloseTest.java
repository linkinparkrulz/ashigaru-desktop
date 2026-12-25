package com.sparrowwallet.sparrow.wallet;

import com.sparrowwallet.drongo.wallet.BlockTransactionHash;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.WalletBlockHeightChangedEvent;
import com.sparrowwallet.sparrow.event.WalletHistoryClearedEvent;
import com.sparrowwallet.sparrow.gui.AshigaruGui;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import com.sparrowwallet.sparrow.testutil.SampleWallets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** A closed wallet must leave memory: neither its forms' timers nor its transactions' event subscriptions may hold it */
class WalletFormCloseTest {
    private static final int HEIGHT = 800_000;

    @TempDir
    Path dir;

    @BeforeEach
    void services() throws Exception {
        JavaFXTestSupport.ensureStarted();
        if(AppServices.get() == null) {
            AppServices.initialize(null);
        }
    }

    @Test
    void lockedWalletIsCollectedWhileAnotherStaysOpen() throws Exception {
        Field instance = AshigaruGui.class.getDeclaredField("instance");
        instance.setAccessible(true);
        Object previous = instance.get(null);
        fx(() -> { instance.set(null, new AshigaruGui()); return null; });
        try {
            String keptId = open("kept");
            String lockedId = open("locked");
            Wallet kept = AshigaruGui.get().getWalletForms().get(keptId).getWallet();
            List<WeakReference<?>> closed = fx(() -> {
                WalletForm form = AshigaruGui.get().getWalletForms().get(lockedId);
                List<WeakReference<?>> refs = new ArrayList<>(List.of(new WeakReference<>(form), new WeakReference<>(form.getWallet())));
                form.getNestedWalletForms().forEach(nested -> refs.add(new WeakReference<>(nested)));
                return refs;
            });
            assertEquals(5, closed.size(), "the master form, its wallet and the Premix, Postmix and Badbank forms");
            assertEquals(4, registeredEntries(kept));

            fx(() -> { AshigaruGui.removeWallet(lockedId); return null; });

            for(WeakReference<?> ref : closed) {
                awaitCollected(ref);
            }
            assertEquals(4, registeredEntries(kept), "the open wallet's transactions still follow the block height");
            fx(() -> { AshigaruGui.removeWallet(keptId); return null; });
            assertEquals(0, registeredEntries(kept));
        } finally {
            instance.set(null, previous);
        }
    }

    @Test
    void refreshingTheTransactionsDoesNotAddSubscribers() throws Exception {
        Wallet wallet = fundedWallet("refreshed");
        List<Integer> counts = fx(() -> {
            WalletTransactionsEntry transactions = new WalletTransactionsEntry(wallet);
            List<Integer> registered = new ArrayList<>(List.of(registeredEntries(wallet)));
            for(int i = 0; i < 20; i++) {
                transactions.updateTransactions();
            }
            registered.add(registeredEntries(wallet));

            SampleWallets.fund(wallet, 4, 90_000L, HEIGHT, new Date(), null);
            transactions.updateTransactions();
            registered.add(registeredEntries(wallet));
            transactions.dispose();
            registered.add(registeredEntries(wallet));
            return registered;
        });
        assertEquals(List.of(4, 4, 5, 0), counts);
    }

    @Test
    void confirmationsOfShownEntriesStillUpdate() throws Exception {
        Wallet wallet = fundedWallet("confirming");
        WalletTransactionsEntry transactions = fx(() -> {
            WalletTransactionsEntry entry = new WalletTransactionsEntry(wallet);
            entry.updateTransactions();
            return entry;
        });
        assertEquals(Set.of(1), confirmations(transactions));

        newHeight(wallet, HEIGHT + 2);
        assertEquals(Set.of(3), confirmations(transactions));
        assertEquals(4, registeredEntries(wallet));

        newHeight(wallet, HEIGHT + BlockTransactionHash.BLOCKS_TO_FULLY_CONFIRM);
        assertEquals(Set.of(BlockTransactionHash.BLOCKS_TO_FULLY_CONFIRM + 1), confirmations(transactions));
        assertEquals(0, registeredEntries(wallet), "a fully confirmed transaction has nothing left to follow");
        fx(() -> { transactions.dispose(); return null; });
    }

    @Test
    void clearedHistoryAndClosedFormLeaveNoSubscribers() throws Exception {
        Wallet wallet = fundedWallet("cleared");
        WalletForm form = new WalletForm(new Storage(dir.resolve("cleared.mv.db").toFile()), wallet);
        WalletTransactionsEntry before = fx(form::getWalletTransactionsEntry);
        assertEquals(4, registeredEntries(wallet));

        WalletTransactionsEntry after = fx(() -> {
            form.walletHistoryCleared(new WalletHistoryClearedEvent(wallet, wallet, form.getWalletId()));
            return form.getWalletTransactionsEntry();
        });
        assertNotSame(before, after);
        assertEquals(4, registeredEntries(wallet), "only the new list's entries");

        //A view refresh queued before the close runs after it
        fx(() -> { form.dispose(); form.getWalletTransactionsEntry().updateTransactions(); return null; });
        assertEquals(0, registeredEntries(wallet));
    }

    private static Wallet fundedWallet(String name) throws Exception {
        Wallet wallet = SampleWallets.whirlpoolWallet(name);
        wallet.setStoredBlockHeight(HEIGHT);
        for(int i = 0; i < 4; i++) {
            SampleWallets.fund(wallet, i, 100_000L + i, HEIGHT, new Date(), null);
        }
        return wallet;
    }

    /** Opens a wallet as the app does, and its transactions view */
    private String open(String name) throws Exception {
        Wallet wallet = fundedWallet(name);
        Storage storage = new Storage(dir.resolve(name + ".mv.db").toFile());
        return fx(() -> {
            AshigaruGui.addWallet(storage, wallet);
            wallet.getChildWallets().forEach(child -> AshigaruGui.addWallet(storage, child));
            AshigaruGui.get().getWalletForms().get(storage.getWalletId(wallet)).getWalletTransactionsEntry();
            return storage.getWalletId(wallet);
        });
    }

    private static void newHeight(Wallet wallet, int height) throws Exception {
        fx(() -> {
            wallet.setStoredBlockHeight(height);
            EventManager.get().post(new WalletBlockHeightChangedEvent(wallet, height));
            return null;
        });
    }

    private static Set<Integer> confirmations(WalletTransactionsEntry transactions) {
        Set<Integer> confirmations = new HashSet<>();
        transactions.getChildren().forEach(entry -> confirmations.add(((TransactionEntry)entry).getConfirmations()));
        return confirmations;
    }

    /** How many transactions of this wallet the event bus holds */
    private static int registeredEntries(Wallet wallet) throws Exception {
        Object registry = field(EventManager.get(), "subscribers");
        Set<Object> entries = Collections.newSetFromMap(new IdentityHashMap<>());
        for(Object subscribers : ((Map<?, ?>)field(registry, "subscribers")).values()) {
            for(Object subscriber : (Collection<?>)subscribers) {
                if(field(subscriber, "target") instanceof TransactionEntry entry && entry.getWallet() == wallet) {
                    entries.add(entry);
                }
            }
        }
        return entries.size();
    }

    private static Object field(Object target, String name) throws Exception {
        for(Class<?> type = target.getClass(); ; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch(NoSuchFieldException e) {
                if(type == Object.class) {
                    throw e;
                }
            }
        }
    }

    private static void awaitCollected(WeakReference<?> ref) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while(ref.get() != null && System.nanoTime() < until) {
            System.gc();
            Thread.sleep(50);
        }
        assertNull(ref.get(), "still in memory after the wallet was closed");
    }

    /** Unlike JavaFXTestSupport.runAndWait, passes on what the FX thread returned or threw */
    private static <T> T fx(Callable<T> work) throws Exception {
        FutureTask<T> task = new FutureTask<>(work);
        JavaFXTestSupport.runAndWait(task);
        return task.get();
    }
}
