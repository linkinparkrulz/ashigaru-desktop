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
 * and the server has connected, and is tried again on the next connection if the directory could not be reached. Codes still
 * waiting when Ashigaru quits are not kept; Tools, PayNym creates the PayNym for them.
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
    /** What is told once a PayNym exists. Replaced by tests, which have no FX thread to post from. */
    static java.util.function.Consumer<PaymentCode> created = code -> Platform.runLater(() -> {
        PayNymAvatar.forget(code);
        EventManager.get().post(new PayNymChangedEvent(code));
    });

    /** Payment codes of new wallets whose PayNym has not been created yet, and those being created now */
    private static final Set<String> waiting = new LinkedHashSet<>();
    private static final Set<String> running = new LinkedHashSet<>();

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
        try {
            PaymentCode paymentCode = new PaymentCode(code);
            claimSource.get().create(paymentCode);
            synchronized(waiting) {
                waiting.remove(code);
            }
            log.info("Created the PayNym of a new wallet");
            created.accept(paymentCode);
        } catch(Exception e) {
            log.info("Could not create the PayNym of a new wallet yet; it is tried again on the next connection", e);
        } finally {
            synchronized(waiting) {
                running.remove(code);
            }
        }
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
        }
    }
}
