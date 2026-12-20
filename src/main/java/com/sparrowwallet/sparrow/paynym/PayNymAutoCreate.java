package com.sparrowwallet.sparrow.paynym;

import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.control.PayNymAvatar;
import com.sparrowwallet.sparrow.event.PayNymChangedEvent;
import com.sparrowwallet.sparrow.net.TorOnly;
import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Creates the PayNym of a wallet made with a new seed, as Ashigaru Mobile does: the directory lists the payment code under a
 * name and draws its picture, which the wallet then shows, and Tools, PayNym only has to claim it. Creating needs nothing but
 * the payment code, so nothing is signed. It goes through Tor like every PayNym request: a code waits here until Tor is up
 * and the server has connected. If the directory cannot be reached, as when a new Tor circuit to it times out, the code is
 * tried again on a timer, after 30 seconds and then less often up to every 10 minutes, and on each new connection. Creating
 * an entry that is already there changes nothing, so trying again is safe. Codes still waiting when Ashigaru quits are not
 * kept; Tools, PayNym creates the PayNym for them.
 */
public final class PayNymAutoCreate {
    private static final Logger log = LoggerFactory.getLogger(PayNymAutoCreate.class);

    /** The directory. Replaced by tests, which have no Tor. */
    static Supplier<PayNymClaim> claimSource = PayNymClaim::new;
    /** Why the directory cannot be reached now, or null. Replaced by tests. */
    static Supplier<String> torRefusal = TorOnly::refusal;
    /** Where requests run: off the FX thread. Replaced by tests, which run them in place. */
    static Executor background = runnable -> {
        Thread thread = new Thread(runnable, "paynym-create");
        thread.setDaemon(true);
        thread.start();
    };
    /** Runs an attempt after a delay in milliseconds. Replaced by tests, which run it when they choose. */
    static java.util.function.BiConsumer<Long, Runnable> later = (delay, runnable) -> {
        java.util.concurrent.CompletableFuture.delayedExecutor(delay, java.util.concurrent.TimeUnit.MILLISECONDS).execute(runnable);
    };
    static final long FIRST_RETRY_MILLIS = 30_000;
    static final long MAX_RETRY_MILLIS = 10 * 60_000;

    /** What is told once a PayNym exists. Replaced by tests, which have no FX thread to post from. */
    static java.util.function.Consumer<PaymentCode> created = code -> Platform.runLater(() -> {
        PayNymAvatar.forget(code);
        EventManager.get().post(new PayNymChangedEvent(code));
    });

    /** Payment codes of new wallets whose PayNym has not been created yet, and those being created now */
    private static final Set<String> waiting = new LinkedHashSet<>();
    private static final Set<String> running = new LinkedHashSet<>();
    /** How long the next timed retry of each failed code waits */
    private static final java.util.Map<String, Long> backoff = new java.util.HashMap<>();
    /** Whether a timed retry is already set, so failures do not pile them up */
    private static boolean retrySet;

    private PayNymAutoCreate() {}

    /** A wallet with a newly generated seed was saved: its PayNym is created now, or once Tor and the server are up */
    public static void newWallet(PaymentCode code) {
        if(code == null) {
            return;
        }
        synchronized(waiting) {
            waiting.add(code.toString());
        }
        attempt();
    }

    /** Creates every PayNym still waiting, if the directory can be reached now. Called again on each server connection. */
    public static void attempt() {
        if(torRefusal.get() != null) {
            //A timed retry stops here while Tor is down: the next connection tries again
            return;
        }
        List<String> codes;
        synchronized(waiting) {
            codes = new ArrayList<>(waiting);
            codes.removeAll(running);
            running.addAll(codes);
        }
        for(String code : codes) {
            background.execute(() -> create(code));
        }
    }

    private static void create(String code) {
        long retry = 0;
        try {
            PaymentCode paymentCode = new PaymentCode(code);
            claimSource.get().create(paymentCode);
            synchronized(waiting) {
                waiting.remove(code);
                backoff.remove(code);
            }
            log.info("Created the PayNym of a new wallet");
            created.accept(paymentCode);
        } catch(Exception e) {
            long delay;
            synchronized(waiting) {
                delay = backoff.getOrDefault(code, FIRST_RETRY_MILLIS);
                backoff.put(code, Math.min(delay * 2, MAX_RETRY_MILLIS));
            }
            log.info("Could not create the PayNym of a new wallet yet; trying again in " + (delay / 1000) + " seconds", e);
            retry = delay;
        } finally {
            synchronized(waiting) {
                running.remove(code);
            }
        }
        if(retry > 0) {
            retryIn(retry);
        }
    }

    private static void retryIn(long delay) {
        synchronized(waiting) {
            if(retrySet) {
                return;
            }
            retrySet = true;
        }
        later.accept(delay, () -> {
            synchronized(waiting) {
                retrySet = false;
            }
            attempt();
        });
    }

    /** The payment codes still waiting, for tests */
    static List<String> waiting() {
        synchronized(waiting) {
            return new ArrayList<>(waiting);
        }
    }

    static void clear() {
        synchronized(waiting) {
            waiting.clear();
            running.clear();
            backoff.clear();
            retrySet = false;
        }
    }
}
