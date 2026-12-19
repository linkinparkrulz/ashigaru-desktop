package com.sparrowwallet.sparrow.paynym;

import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.net.TorOnly;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** A new wallet's PayNym is created once Tor is up, and kept waiting until the directory can be reached */
class PayNymAutoCreateTest {
    private static final String MNEMONIC = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";

    private final List<String> paths = new ArrayList<>();
    private final List<PaymentCode> told = new ArrayList<>();
    private final AtomicBoolean reachable = new AtomicBoolean(true);
    private final List<Runnable> queued = new ArrayList<>();
    private String refusal;

    private static PaymentCode code() throws Exception {
        Wallet wallet = new Wallet("new");
        wallet.setPolicyType(PolicyType.SINGLE);
        wallet.setScriptType(ScriptType.P2WPKH);
        wallet.getKeystores().add(Keystore.fromSeed(new DeterministicSeed(MNEMONIC, "", 0, DeterministicSeed.Type.BIP39),
                ScriptType.P2WPKH.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, ScriptType.P2WPKH, wallet.getKeystores(), 1));
        return wallet.getPaymentCode();
    }

    @BeforeEach
    void setUp() {
        PayNymAutoCreate.clear();
        PayNymAutoCreate.torRefusal = () -> refusal;
        PayNymAutoCreate.background = queued::add;
        PayNymAutoCreate.created = told::add;
        PayNymAutoCreate.claimSource = () -> new PayNymClaim((path, headers, body) -> {
            paths.add(path);
            if(!reachable.get()) {
                throw new IOException("no route to the directory");
            }
            return switch(path) {
                case "/api/v1/create" -> Map.of("claimed", false, "token", "tok1");
                case "/api/v1/nym" -> Map.of("nymID", "nymid123", "nymName", "frosty-river-42",
                        "codes", List.of(Map.of("code", body.get("nym"), "claimed", false, "segwit", false)));
                default -> throw new IOException("unexpected " + path);
            };
        });
    }

    @AfterEach
    void restore() {
        PayNymAutoCreate.clear();
        PayNymAutoCreate.claimSource = PayNymClaim::new;
        PayNymAutoCreate.torRefusal = TorOnly::refusal;
    }

    private void runQueued() {
        List<Runnable> now = new ArrayList<>(queued);
        queued.clear();
        now.forEach(Runnable::run);
    }

    @Test
    void aNewWalletsPayNymIsCreatedRightAwayWithTor() throws Exception {
        PaymentCode code = code();
        PayNymAutoCreate.newWallet(code);
        runQueued();

        assertEquals(List.of("/api/v1/create", "/api/v1/nym"), paths, "created, never claimed");
        assertEquals(List.of(code), told);
        assertTrue(PayNymAutoCreate.waiting().isEmpty());
    }

    @Test
    void withoutTorItWaitsForTheNextConnection() throws Exception {
        refusal = "Tor is not running";
        PaymentCode code = code();
        PayNymAutoCreate.newWallet(code);
        PayNymAutoCreate.attempt();
        runQueued();
        assertTrue(paths.isEmpty(), "nothing is sent without Tor");
        assertEquals(List.of(code.toString()), PayNymAutoCreate.waiting());

        refusal = null;
        PayNymAutoCreate.attempt();
        runQueued();
        assertEquals(List.of("/api/v1/create", "/api/v1/nym"), paths);
        assertEquals(List.of(code), told);
        assertTrue(PayNymAutoCreate.waiting().isEmpty());
    }

    @Test
    void aFailedCreateIsTriedAgainLater() throws Exception {
        reachable.set(false);
        PaymentCode code = code();
        PayNymAutoCreate.newWallet(code);
        runQueued();
        assertTrue(told.isEmpty());
        assertEquals(List.of(code.toString()), PayNymAutoCreate.waiting());

        reachable.set(true);
        PayNymAutoCreate.attempt();
        runQueued();
        assertEquals(List.of(code), told);
        assertTrue(PayNymAutoCreate.waiting().isEmpty());
    }

    @Test
    void aCreateAlreadyRunningIsNotStartedTwice() throws Exception {
        PaymentCode code = code();
        PayNymAutoCreate.newWallet(code);
        PayNymAutoCreate.attempt();
        PayNymAutoCreate.attempt();
        assertEquals(1, queued.size(), "one request per code at a time");
        runQueued();
        assertEquals(List.of(code), told);
    }

    @Test
    void noCodeNoRequest() {
        PayNymAutoCreate.newWallet(null);
        assertTrue(queued.isEmpty());
        assertTrue(PayNymAutoCreate.waiting().isEmpty());
    }
}
