package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.net.TorOnly;
import com.sparrowwallet.sparrow.paynym.PayNymClaim;
import com.sparrowwallet.sparrow.paynym.PayNymService;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.scene.control.Hyperlink;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** The sidebar's "Claim your PayNym" link: shown only for a PayNym that exists and is not claimed, and only through Tor */
class PayNymClaimNudgeTest {
    private static final String MNEMONIC = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";

    /** What the stand-in directory answers for the wallet: "none", "unclaimed" or "claimed" */
    private String state = "unclaimed";
    private String refusal;
    private final List<String> asked = new ArrayList<>();

    @BeforeAll
    static void startToolkit() throws Exception {
        JavaFXTestSupport.ensureStarted();
        javafx.application.Platform.setImplicitExit(false);
    }

    @AfterEach
    void restore() {
        PayNymClaimNudge.claimSource = PayNymClaim::new;
        PayNymClaimNudge.torRefusal = TorOnly::refusal;
    }

    private static Wallet wallet() throws Exception {
        Wallet wallet = new Wallet("main");
        wallet.setPolicyType(PolicyType.SINGLE);
        wallet.setScriptType(ScriptType.P2WPKH);
        wallet.getKeystores().add(Keystore.fromSeed(new DeterministicSeed(MNEMONIC, "", 0, DeterministicSeed.Type.BIP39),
                ScriptType.P2WPKH.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, wallet.getKeystores(), 1));
        return wallet;
    }

    private void onFx(Runnable action) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        JavaFXTestSupport.runAndWait(() -> {
            try {
                action.run();
            } catch(Throwable t) {
                failure.set(t);
            }
        });
        if(failure.get() instanceof AssertionError error) {
            throw error;
        } else if(failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    private record Nudge(Hyperlink link, PayNymClaimNudge nudge, List<Wallet> opened) {}

    private Nudge nudge() throws Exception {
        PayNymClaimNudge.torRefusal = () -> refusal;
        PayNymClaimNudge.background = Runnable::run;
        PayNymClaimNudge.claimSource = () -> new PayNymClaim((path, headers, body) -> {
            asked.add(path);
            if(state.equals("none")) {
                throw new PayNymService.DirectoryException(404, "nym not found");
            }
            return Map.of("nymID", "nymid123", "nymName", "frosty-river-42",
                    "codes", List.of(Map.of("code", body.get("nym"), "claimed", state.equals("claimed"), "segwit", true)));
        });
        AtomicReference<Nudge> nudge = new AtomicReference<>();
        List<Wallet> opened = new ArrayList<>();
        onFx(() -> {
            Hyperlink link = new Hyperlink("Claim your PayNym");
            nudge.set(new Nudge(link, new PayNymClaimNudge(link, opened::add), opened));
        });
        return nudge.get();
    }

    /** Shows the wallet, then lets the directory's answer land on the FX thread */
    private void show(Nudge n, Wallet wallet) throws Exception {
        onFx(() -> n.nudge().show(wallet));
        onFx(() -> {});
    }

    @Test
    void anUnclaimedPayNymShowsTheLinkWhichOpensTheClaim() throws Exception {
        Wallet wallet = wallet();
        Nudge n = nudge();
        onFx(() -> assertFalse(n.link().isVisible()));
        show(n, wallet);
        onFx(() -> {
            assertTrue(n.link().isVisible());
            assertTrue(n.link().isManaged());
            n.link().fire();
        });
        assertEquals(List.of(wallet), n.opened());
    }

    @Test
    void aClaimedPayNymShowsNoLinkAndIsNotAskedAboutAgain() throws Exception {
        state = "claimed";
        Wallet wallet = wallet();
        Nudge n = nudge();
        show(n, wallet);
        onFx(() -> assertFalse(n.link().isVisible()));
        show(n, wallet);
        assertEquals(List.of("/api/v1/nym"), asked, "a claim cannot be undone, so it is asked about once");
    }

    @Test
    void noPayNymAtAllShowsNoLink() throws Exception {
        state = "none";
        Nudge n = nudge();
        show(n, wallet());
        onFx(() -> assertFalse(n.link().isVisible()));
    }

    @Test
    void withoutTorNothingIsAskedAndNoLinkShows() throws Exception {
        refusal = "Tor is not running";
        Nudge n = nudge();
        show(n, wallet());
        onFx(() -> assertFalse(n.link().isVisible()));
        assertTrue(asked.isEmpty());
    }

    @Test
    void claimingHidesTheLinkOnTheNextCheck() throws Exception {
        Wallet wallet = wallet();
        Nudge n = nudge();
        show(n, wallet);
        onFx(() -> assertTrue(n.link().isVisible()));
        state = "claimed";
        show(n, wallet);
        onFx(() -> assertFalse(n.link().isVisible()));
    }

    @Test
    void closingTheWalletHidesTheLink() throws Exception {
        Nudge n = nudge();
        show(n, wallet());
        onFx(() -> assertTrue(n.link().isVisible()));
        show(n, null);
        onFx(() -> assertFalse(n.link().isVisible()));
    }

    @Test
    void aWatchOnlyWalletIsNotAskedAbout() throws Exception {
        Wallet wallet = wallet();
        wallet.getKeystores().get(0).setBip47ExtendedPrivateKey(null);
        Nudge n = nudge();
        show(n, wallet);
        onFx(() -> assertFalse(n.link().isVisible()));
        assertTrue(asked.isEmpty());
    }
}
