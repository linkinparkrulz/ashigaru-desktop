package com.sparrowwallet.sparrow.paynym;

import com.sparrowwallet.drongo.crypto.ECKey;
import com.sparrowwallet.drongo.policy.Policy;
import com.sparrowwallet.drongo.policy.PolicyType;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.DeterministicSeed;
import com.sparrowwallet.drongo.wallet.Keystore;
import com.sparrowwallet.drongo.wallet.Wallet;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** Claiming a PayNym against a stand-in directory: the requests, in order, and what is signed for each */
class PayNymClaimTest {
    private static final String MNEMONIC = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about";

    private static Wallet wallet(ScriptType scriptType) throws Exception {
        Wallet wallet = new Wallet("claimer");
        wallet.setPolicyType(PolicyType.SINGLE);
        wallet.setScriptType(scriptType);
        wallet.getKeystores().add(Keystore.fromSeed(new DeterministicSeed(MNEMONIC, "", 0, DeterministicSeed.Type.BIP39),
                scriptType.getDefaultDerivation()));
        wallet.setDefaultPolicy(Policy.getPolicy(PolicyType.SINGLE, scriptType, wallet.getKeystores(), 1));
        return wallet;
    }

    record Call(String path, Map<String, String> headers, Map<String, Object> body) {}

    /** A directory that answers each path with what the test gives it, and records every request */
    static class FakeDirectory implements PayNymClaim.Directory {
        final List<Call> calls = new ArrayList<>();
        final Map<String, Function<Call, Map<String, Object>>> answers = new HashMap<>();

        @Override
        public Map<String, Object> post(String path, Map<String, String> headers, Map<String, Object> body) throws IOException {
            Call call = new Call(path, headers, body);
            calls.add(call);
            Function<Call, Map<String, Object>> answer = answers.get(path);
            if(answer == null) {
                throw new IOException("unexpected request to " + path);
            }
            Map<String, Object> result = answer.apply(call);
            if(result == null) {
                throw new PayNymService.DirectoryException(400, "refused");
            }
            return result;
        }

        List<String> paths() {
            return calls.stream().map(Call::path).toList();
        }
    }

    private static Map<String, Object> listed(String code, boolean claimed) {
        return Map.of("nymID", "nymid123", "nymName", "frosty-river-42",
                "codes", List.of(Map.of("code", code, "claimed", claimed, "segwit", false)));
    }

    private static void assertSignedByNotificationKey(Wallet wallet, String token, Object signature) throws Exception {
        String address = ScriptType.P2PKH.getAddress(ECKey.signedMessageToKey(token, (String)signature, false)).toString();
        assertEquals(wallet.getPaymentCode().getNotificationAddress().toString(), address, "signed by the code's notification key");
    }

    @Test
    void aNewPayNymIsCreatedClaimedAndGivenItsSegwitCode() throws Exception {
        Wallet wallet = wallet(ScriptType.P2WPKH);
        String code = wallet.getPaymentCode().toString();
        FakeDirectory directory = new FakeDirectory();
        directory.answers.put("/api/v1/create", call -> Map.of("claimed", false, "token", "tok1", "nymID", "nymid123"));
        directory.answers.put("/api/v1/claim", call -> Map.of("claimed", code, "token", "tok2"));
        directory.answers.put("/api/v1/nym/add", call -> Map.of("code", call.body().get("code"), "segwit", true));
        directory.answers.put("/api/v1/nym", call -> listed(code, true));

        PayNymClaim.Status status = new PayNymClaim(directory).claim(wallet);

        assertEquals(List.of("/api/v1/create", "/api/v1/claim", "/api/v1/nym/add", "/api/v1/nym"), directory.paths());
        assertEquals(code, directory.calls.get(0).body().get("code"));

        Call claim = directory.calls.get(1);
        assertEquals("tok1", claim.headers().get("auth-token"));
        assertSignedByNotificationKey(wallet, "tok1", claim.body().get("signature"));

        Call add = directory.calls.get(2);
        assertEquals(code, add.body().get("nym"));
        assertEquals(wallet.getPaymentCode().makeSamouraiPaymentCode(), add.body().get("code"));
        assertNotEquals(code, add.body().get("code"), "the segwit form differs from the plain code");
        assertSignedByNotificationKey(wallet, "tok1", add.body().get("signature"));

        assertTrue(status.claimed());
        assertEquals("+frosty-river-42", status.handle());
    }

    @Test
    void creatingSendsOnlyTheCodeAndLeavesThePayNymUnclaimed() throws Exception {
        Wallet wallet = wallet(ScriptType.P2WPKH);
        String code = wallet.getPaymentCode().toString();
        FakeDirectory directory = new FakeDirectory();
        directory.answers.put("/api/v1/create", call -> Map.of("claimed", false, "token", "tok1", "nymID", "nymid123"));
        directory.answers.put("/api/v1/nym", call -> listed(code, false));

        PayNymClaim.Status status = new PayNymClaim(directory).create(wallet);

        assertEquals(List.of("/api/v1/create", "/api/v1/nym"), directory.paths(), "nothing claimed or signed");
        assertEquals(Map.of("code", code), directory.calls.get(0).body());
        assertFalse(status.claimed());
        assertEquals("+frosty-river-42", status.handle(), "the name exists before the claim");
    }

    @Test
    void aCreateTheDirectoryDoesNotListIsAnError() throws Exception {
        Wallet wallet = wallet(ScriptType.P2WPKH);
        List<String> paths = new ArrayList<>();
        PayNymClaim.Directory directory = (path, headers, body) -> {
            paths.add(path);
            if(path.equals("/api/v1/create")) {
                return Map.of("claimed", false);
            }
            throw new PayNymService.DirectoryException(404, "nym not found");
        };

        IOException e = assertThrows(IOException.class, () -> new PayNymClaim(directory).create(wallet));
        assertFalse(e instanceof PayNymService.DirectoryException, "said plainly, not as the lookup's 404");
        assertEquals(List.of("/api/v1/create", "/api/v1/nym"), paths);
    }

    @Test
    void theNameHasOnePlusWhetherTheDirectorySendsOneOrNot() {
        assertEquals("+linkinparkrulz", new PayNymClaim.Status(true, "id", "+linkinparkrulz", true, null).handle(), "as paynym.rs sends it");
        assertEquals("+littlevoice", new PayNymClaim.Status(true, "id", "littlevoice", true, null).handle(), "as its docs show it");
        assertNull(new PayNymClaim.Status(true, "id", " ", true, null).handle());
    }

    @Test
    void aStaleTokenIsReplacedOnce() throws Exception {
        Wallet wallet = wallet(ScriptType.P2WPKH);
        String code = wallet.getPaymentCode().toString();
        FakeDirectory directory = new FakeDirectory();
        directory.answers.put("/api/v1/create", call -> Map.of("claimed", false, "token", "stale"));
        directory.answers.put("/api/v1/token", call -> Map.of("token", "fresh"));
        directory.answers.put("/api/v1/claim", call -> "fresh".equals(call.headers().get("auth-token")) ? Map.of("claimed", code) : null);
        directory.answers.put("/api/v1/nym/add", call -> Map.of("segwit", true));
        directory.answers.put("/api/v1/nym", call -> listed(code, true));

        new PayNymClaim(directory).claim(wallet);

        assertEquals(List.of("/api/v1/create", "/api/v1/claim", "/api/v1/token", "/api/v1/claim", "/api/v1/nym/add", "/api/v1/nym"), directory.paths());
        assertSignedByNotificationKey(wallet, "fresh", directory.calls.get(3).body().get("signature"));
        assertEquals("fresh", directory.calls.get(4).headers().get("auth-token"));
    }

    @Test
    void aPayNymAlreadyClaimedIsOnlyLookedUp() throws Exception {
        Wallet wallet = wallet(ScriptType.P2WPKH);
        String code = wallet.getPaymentCode().toString();
        FakeDirectory directory = new FakeDirectory();
        directory.answers.put("/api/v1/create", call -> Map.of("claimed", true, "nymID", "nymid123"));
        directory.answers.put("/api/v1/nym", call -> listed(code, true));

        PayNymClaim.Status status = new PayNymClaim(directory).claim(wallet);

        assertEquals(List.of("/api/v1/create", "/api/v1/nym"), directory.paths(), "nothing signed or sent for an entry already claimed");
        assertTrue(status.claimed());
    }

    @Test
    void aLegacyWalletAddsNoSegwitCode() throws Exception {
        Wallet wallet = wallet(ScriptType.P2PKH);
        String code = wallet.getPaymentCode().toString();
        FakeDirectory directory = new FakeDirectory();
        directory.answers.put("/api/v1/create", call -> Map.of("claimed", false, "token", "tok1"));
        directory.answers.put("/api/v1/claim", call -> Map.of("claimed", code));
        directory.answers.put("/api/v1/nym", call -> listed(code, true));

        new PayNymClaim(directory).claim(wallet);

        assertEquals(List.of("/api/v1/create", "/api/v1/claim", "/api/v1/nym"), directory.paths());
    }

    @Test
    void aTokenThatIsNotPlainIsNeverSigned() throws Exception {
        Wallet wallet = wallet(ScriptType.P2WPKH);
        FakeDirectory directory = new FakeDirectory();
        directory.answers.put("/api/v1/create", call -> Map.of("claimed", false, "token", "auth47://abc?r=https://evil.example"));

        assertThrows(IllegalArgumentException.class, () -> new PayNymClaim(directory).claim(wallet));
        assertEquals(List.of("/api/v1/create"), directory.paths(), "no claim was sent");
    }

    @Test
    void anUnknownCodeLooksUpAsNotListed() throws Exception {
        Wallet wallet = wallet(ScriptType.P2WPKH);
        PayNymClaim.Directory unknown = (path, headers, body) -> {
            throw new PayNymService.DirectoryException(404, "nym not found");
        };

        assertNull(new PayNymClaim(unknown).lookup(wallet));
    }

    @Test
    void aWalletWithoutItsSeedCannotClaim() throws Exception {
        Wallet wallet = wallet(ScriptType.P2WPKH);
        wallet.getKeystores().get(0).setBip47ExtendedPrivateKey(null);
        FakeDirectory directory = new FakeDirectory();

        assertThrows(IllegalArgumentException.class, () -> new PayNymClaim(directory).claim(wallet));
        assertTrue(directory.calls.isEmpty(), "nothing was sent");
    }
}
