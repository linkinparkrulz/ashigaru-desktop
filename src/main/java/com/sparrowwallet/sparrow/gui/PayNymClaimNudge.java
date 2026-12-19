package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.net.TorOnly;
import com.sparrowwallet.sparrow.paynym.Bip47Signing;
import com.sparrowwallet.sparrow.paynym.PayNymClaim;
import javafx.application.Platform;
import javafx.scene.control.Hyperlink;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The "Claim your PayNym" link under the open wallet's name. It shows while the wallet's PayNym exists at paynym.rs but is not
 * claimed yet, which is how a new wallet's PayNym starts out (see {@link com.sparrowwallet.sparrow.paynym.PayNymAutoCreate}),
 * and opens Tools, PayNym on that wallet. Finding out asks the directory about the payment code, as the wallet's picture
 * already does, so it is only done through Tor; without Tor the link stays hidden.
 */
final class PayNymClaimNudge {
    private static final Logger log = LoggerFactory.getLogger(PayNymClaimNudge.class);

    /** The directory. Replaced by tests, which have no Tor. */
    static Supplier<PayNymClaim> claimSource = PayNymClaim::new;
    /** Why the directory cannot be reached now, or null. Replaced by tests. */
    static Supplier<String> torRefusal = TorOnly::refusal;
    /** Where requests run: off the FX thread. Replaced by tests, which run them in place. */
    static Executor background = runnable -> {
        Thread thread = new Thread(runnable, "paynym-nudge");
        thread.setDaemon(true);
        thread.start();
    };

    private final Hyperlink link;
    /** Payment codes whose PayNym is claimed: claiming cannot be undone, so they are not asked about again */
    private final Set<String> claimed = new HashSet<>();
    /** The wallet the link is for now: an answer about any other wallet is dropped */
    private Wallet current;

    PayNymClaimNudge(Hyperlink link, Consumer<Wallet> openClaim) {
        this.link = link;
        link.setOnAction(event -> {
            if(current != null) {
                openClaim.accept(current);
            }
        });
        hide();
    }

    /** The open wallet changed, or might have a different answer now: hides the link and asks again. Null for none. */
    void show(Wallet wallet) {
        Wallet master = wallet == null ? null : (wallet.isMasterWallet() ? wallet : wallet.getMasterWallet());
        current = master;
        hide();
        if(master == null || !Bip47Signing.canSign(master) || torRefusal.get() != null) {
            return;
        }
        String code = master.getPaymentCode().toString();
        if(claimed.contains(code)) {
            return;
        }
        PayNymClaim claim = claimSource.get();
        background.execute(() -> {
            try {
                PayNymClaim.Status status = claim.lookup(master);
                Platform.runLater(() -> {
                    if(status != null && status.claimed()) {
                        claimed.add(code);
                    }
                    if(current == master) {
                        visible(status != null && !status.claimed());
                    }
                });
            } catch(Exception e) {
                log.debug("Could not ask whether the wallet's PayNym is claimed", e);
            }
        });
    }

    boolean isShowing() {
        return link.isVisible();
    }

    private void hide() {
        visible(false);
    }

    private void visible(boolean visible) {
        link.setVisible(visible);
        link.setManaged(visible);
    }
}
