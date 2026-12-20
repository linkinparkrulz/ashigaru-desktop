package com.sparrowwallet.sparrow.paynym;

import com.google.gson.Gson;
import com.sparrowwallet.drongo.bip47.InvalidPaymentCodeException;
import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.drongo.protocol.ScriptType;
import com.sparrowwallet.drongo.wallet.Wallet;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.net.ProxiedHttp;
import com.sparrowwallet.sparrow.net.TorOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Claims a wallet's PayNym at the directory, the way Ashigaru Mobile does, and reports what came of it. The steps follow the
 * directory's API (paymentcode.io/docs): create the entry for the payment code, take a token, sign the token with the code's
 * notification key, claim with that signature, then add the segwit form of the code so senders can pay to segwit addresses.
 *
 * <p>Claiming tells the directory the wallet's payment code and gives it a public name and avatar: anyone can then look the
 * name up and see the code. Nothing here runs until someone asks for it. Every request goes through Tor to the directory's
 * onion address, with the same time limit as a lookup, and is blocking: callers run it off the FX thread.
 */
public class PayNymClaim {
    private static final Logger log = LoggerFactory.getLogger(PayNymClaim.class);

    /** The directory's endpoints, as JSON in and out. Replaced by tests, which have no Tor and no directory. */
    public interface Directory {
        Map<String, Object> post(String path, Map<String, String> headers, Map<String, Object> body) throws IOException;

        /** The PayNym's picture, the PNG paynym.rs draws for a code it lists, or null when it has none */
        default byte[] avatar(String code) throws IOException {
            return null;
        }
    }

    /** The most a picture may weigh: paynym.rs sends 600 by 600 PNGs of well under this */
    static final int AVATAR_MAX_BYTES = 2 * 1024 * 1024;

    /**
     * What the directory holds for a payment code once it has been asked: whether it is claimed, its name, and its picture.
     * The picture is null when it could not be fetched; the rest stands without it.
     */
    public record Status(boolean claimed, String nymId, String nymName, boolean segwitAdded, byte[] avatar) {
        public String handle() {
            if(nymName == null || nymName.isBlank()) {
                return null;
            }
            //paynym.rs sends the name with its plus ("+linkinparkrulz"), though its docs show it bare: one plus either way
            String name = nymName.strip();
            return name.startsWith("+") ? name : "+" + name;
        }
    }

    private final Directory directory;

    public PayNymClaim() {
        this(new TorDirectory());
    }

    public PayNymClaim(Directory directory) {
        this.directory = directory;
    }

    /**
     * Whether the wallet's payment code is in the directory, and under which name. Sends only the payment code. Null when the
     * directory has never seen it: a code is only listed once someone has created its entry.
     */
    public Status lookup(Wallet wallet) throws IOException {
        return lookup(paymentCode(wallet));
    }

    Status lookup(PaymentCode code) throws IOException {
        Map<String, Object> nym;
        try {
            nym = directory.post("/api/v1/nym", Map.of(), Map.of("nym", code.toString()));
        } catch(PayNymService.DirectoryException e) {
            //An unknown code is a 404, not a failure
            if(e.getStatus() == 404) {
                return null;
            }
            throw e;
        }
        Status status = status(nym, code);
        //paynym.rs only draws a picture for a code it lists, so it is asked for once the code is known to be there
        byte[] avatar = null;
        try {
            avatar = directory.avatar(code.toString());
        } catch(IOException e) {
            log.info("Could not fetch the PayNym's picture", e);
        }
        return new Status(status.claimed(), status.nymId(), status.nymName(), status.segwitAdded(), avatar);
    }

    /**
     * Creates the wallet's PayNym without claiming it: the directory lists the payment code under a name and draws its picture,
     * so both can be shown before it is claimed, as Ashigaru Mobile does for a new wallet (see {@link PayNymAutoCreate}). An entry
     * that is already there is left as it is. Nothing is signed.
     */
    public Status create(Wallet wallet) throws IOException {
        Wallet master = wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
        if(!Bip47Signing.canSign(master)) {
            throw new IllegalArgumentException("This wallet has no payment code of its own. A PayNym needs a wallet with its seed, not watch-only or a hardware wallet.");
        }
        return create(paymentCode(master));
    }

    /** {@link #create(Wallet)} for a payment code alone: creating needs nothing more, as no key signs anything */
    public Status create(PaymentCode code) throws IOException {
        directory.post("/api/v1/create", Map.of(), Map.of("code", code.toString()));
        return requireListed(code);
    }

    /**
     * Claims the wallet's PayNym and returns what the directory then holds. An entry already claimed is left as it is, because
     * only the holder of the code's key could have claimed it: that is this wallet, from this or another app. The segwit form
     * of the code is only added to an entry this claims, for a wallet whose BIP47 payments use segwit, as Ashigaru Mobile does.
     */
    public Status claim(Wallet wallet) throws IOException {
        Wallet master = wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
        if(!Bip47Signing.canSign(master)) {
            throw new IllegalArgumentException("This wallet has no payment code of its own. A PayNym needs a wallet with its seed, not watch-only or a hardware wallet.");
        }
        PaymentCode code = paymentCode(master);

        Map<String, Object> created = directory.post("/api/v1/create", Map.of(), Map.of("code", code.toString()));
        if(Boolean.TRUE.equals(created.get("claimed"))) {
            log.info("PayNym for this payment code was already claimed");
            return requireListed(code);
        }

        String token = created.get("token") instanceof String t ? t : newToken(code);
        try {
            directory.post("/api/v1/claim", Map.of("auth-token", token), Map.of("signature", sign(master, token)));
        } catch(PayNymService.DirectoryException e) {
            //A token from /create can be stale by the time it is used: take a fresh one and try once more
            log.info("Claim with the first token was refused (HTTP " + e.getStatus() + "), trying a fresh token");
            token = newToken(code);
            directory.post("/api/v1/claim", Map.of("auth-token", token), Map.of("signature", sign(master, token)));
        }

        if(usesSegwit(master)) {
            String segwitCode = segwitCode(code);
            if(segwitCode != null && !segwitCode.equals(code.toString())) {
                Map<String, Object> body = new HashMap<>();
                body.put("nym", code.toString());
                body.put("code", segwitCode);
                body.put("signature", sign(master, token));
                try {
                    directory.post("/api/v1/nym/add", Map.of("auth-token", token), body);
                } catch(PayNymService.DirectoryException e) {
                    log.info("Adding the segwit code with the claim's token was refused (HTTP " + e.getStatus() + "), trying a fresh token");
                    String fresh = newToken(code);
                    body.put("signature", sign(master, fresh));
                    directory.post("/api/v1/nym/add", Map.of("auth-token", fresh), body);
                }
            }
        }

        return requireListed(code);
    }

    private Status requireListed(PaymentCode code) throws IOException {
        Status status = lookup(code);
        if(status == null) {
            throw new IOException("The PayNym directory accepted the request but does not list the payment code yet. Try again in a minute.");
        }
        return status;
    }

    private String newToken(PaymentCode code) throws IOException {
        Map<String, Object> answer = directory.post("/api/v1/token", Map.of(), Map.of("code", code.toString()));
        if(!(answer.get("token") instanceof String token)) {
            throw new IOException("The PayNym directory sent no token to sign");
        }
        return token;
    }

    /** The token signed as a Bitcoin message by the code's notification key, which is what the directory checks. Only a plain token is signed. */
    static String sign(Wallet wallet, String token) {
        Bip47Signing.checkPayNymToken(token);
        return Bip47Signing.notificationKey(wallet).signMessage(token, ScriptType.P2PKH);
    }

    static boolean usesSegwit(Wallet wallet) {
        return wallet.getScriptType() != ScriptType.P2PKH;
    }

    private static String segwitCode(PaymentCode code) {
        try {
            return code.makeSamouraiPaymentCode();
        } catch(InvalidPaymentCodeException e) {
            log.warn("Could not make the segwit form of the payment code", e);
            return null;
        }
    }

    private static PaymentCode paymentCode(Wallet wallet) {
        Wallet master = wallet.isMasterWallet() ? wallet : wallet.getMasterWallet();
        PaymentCode code = master.getPaymentCode();
        if(code == null) {
            throw new IllegalArgumentException("This wallet has no payment code.");
        }
        return code;
    }

    @SuppressWarnings("unchecked")
    static Status status(Map<String, Object> nym, PaymentCode code) {
        boolean claimed = false;
        boolean segwit = false;
        if(nym.get("codes") instanceof List<?> codes) {
            for(Object entry : codes) {
                if(entry instanceof Map<?, ?> map) {
                    if(code.toString().equals(map.get("code")) && Boolean.TRUE.equals(map.get("claimed"))) {
                        claimed = true;
                    }
                    if(Boolean.TRUE.equals(map.get("segwit"))) {
                        segwit = true;
                    }
                }
            }
        }
        return new Status(claimed, (String)nym.get("nymID"), (String)nym.get("nymName"), segwit, null);
    }

    /** The directory at its onion address through Tor, refused when offline or without Tor, as every PayNym request is */
    private static class TorDirectory implements Directory {
        @Override
        public Map<String, Object> post(String path, Map<String, String> headers, Map<String, Object> body) throws IOException {
            try {
                return PayNymService.postDirect(ProxiedHttp.socks(tor()), PayNymService.HOST_URL + path, headers, new Gson().toJson(body),
                        PayNymService.LOOKUP_TIMEOUT_MILLIS).blockingFirst();
            } catch(RuntimeException e) {
                //blockingFirst wraps a checked failure
                if(e.getCause() instanceof IOException io) {
                    throw io;
                }
                throw e;
            }
        }

        @Override
        public byte[] avatar(String code) throws IOException {
            if(!code.matches("PM8T[1-9A-HJ-NP-Za-km-z]{1,200}")) {
                throw new IOException("Not a payment code");
            }
            java.net.URL url = new java.net.URL(PayNymService.HOST_URL + "/" + code + "/avatar");
            try(ProxiedHttp.Response response = ProxiedHttp.request("GET", url, Map.of(), null, ProxiedHttp.socks(tor()), null,
                    PayNymService.LOOKUP_TIMEOUT_MILLIS, PayNymService.LOOKUP_TIMEOUT_MILLIS, AVATAR_MAX_BYTES, socket -> {})) {
                if(response.status() == 404) {
                    return null;
                }
                if(response.status() < 200 || response.status() >= 300) {
                    throw new PayNymService.DirectoryException(response.status(), null);
                }
                return response.body().readAllBytes();
            }
        }

        private static com.google.common.net.HostAndPort tor() throws IOException {
            String refusal = TorOnly.refusal();
            com.google.common.net.HostAndPort tor = refusal == null ? AppServices.getHttpClientService().getTorProxy() : null;
            if(tor == null) {
                throw new IOException("PayNym directory not contacted: " + (refusal != null ? refusal : "Tor is not running") + ".");
            }
            return tor;
        }
    }
}
