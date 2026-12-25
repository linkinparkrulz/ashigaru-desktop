package com.sparrowwallet.sparrow.swap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Where a swap is, in plain words. eigenwallet reports its progress as typed events (the GUI's
 * {@code TauriSwapProgressEvent}); this turns each into one of a fixed set of steps, with what is
 * happening, what comes next and how long the step normally takes.
 */
public final class SwapProgress {
    public enum Step {
        RESERVE("Checking the maker's XMR", "Asking your Monero node whether the maker holds enough XMR for this swap, as it claims.",
                "Then the swap is set up with the maker.", Duration.ofMinutes(2)),
        NODES("Checking the Monero nodes", "Making sure every Monero node can be reached through Tor.",
                "The terms are agreed with the maker.", Duration.ofMinutes(2)),
        TERMS("Agreeing terms with the maker", "Exchanging the swap's keys and signatures with the maker over Tor.",
                "You review the final terms and approve them.", Duration.ofMinutes(5)),
        APPROVAL("Waiting for you", "Ashigaru is asking you to approve the final terms.",
                "Nothing is locked until you approve.", Duration.ofSeconds(90)),
        LOCK_PUBLISH("Publishing your BTC lock", "Sending your signed lock transaction to the Bitcoin network.",
                "The lock confirms on the Bitcoin chain.", Duration.ofMinutes(5)),
        LOCK_CONFIRM("Your BTC lock is confirming", "Waiting for the lock transaction to confirm.",
                "Once it does, the maker locks the XMR.", Duration.ofMinutes(60)),
        MAKER_LOCK("Waiting for the maker's XMR", "Your BTC lock is confirmed. The maker locks its XMR once it has seen the lock, and Ashigaru checks it pays the agreed amount.",
                "If the maker never locks, Ashigaru cancels the swap and refunds your BTC " + SwapCopy.cancelAfter() + " after your lock confirms.", Duration.ofMinutes(30)),
        MAKER_CONFIRM("The maker's XMR is confirming", "Every Monero node must see the maker's lock fully confirmed.",
                "Then Ashigaru releases its side so the maker can take the BTC.", Duration.ofMinutes(40)),
        RELEASE("Releasing your side", "Handing the maker the key to the BTC, now that the XMR is safely locked.",
                "The maker takes the BTC, which reveals the key to the XMR.", Duration.ofMinutes(30)),
        CLAIM("Claiming your XMR", "Sending the XMR to your address.", "Done once it is published.", Duration.ofMinutes(30)),
        DONE("Done: XMR sent to your address", "The swap is complete.", "", null),
        REFUND_WAIT("Waiting to cancel", "The swap did not complete. Ashigaru cancels it once the timelock expires, " + SwapCopy.cancelAfter() + " after the lock confirms.",
                "Then the BTC is refunded to Badbank, minus network fees.", null),
        REFUNDING("Refunding to Badbank", "Cancelling the swap and refunding the BTC to Badbank.",
                "Done once the refund confirms.", Duration.ofMinutes(60)),
        REFUNDED("Refunded to Badbank", "The BTC came back to Badbank.", "", null),
        STOPPED("Stopped", "The swap stopped.", "", null),
        WORKING("Working", "The swap is progressing.", "", null);

        private final String title;
        private final String doing;
        private final String next;
        private final Duration usual;

        Step(String title, String doing, String next, Duration usual) {
            this.title = title;
            this.doing = doing;
            this.next = next;
            this.usual = usual;
        }

        public String getTitle() {
            return title;
        }

        public String getDoing() {
            return doing;
        }

        public String getNext() {
            return next;
        }

        /** How long this step normally takes, or null when it has no usual length */
        public Duration getUsual() {
            return usual;
        }
    }

    /** The happy path, in order, for the step list */
    public static final List<Step> MAIN_STEPS = List.of(Step.RESERVE, Step.NODES, Step.TERMS, Step.APPROVAL, Step.LOCK_PUBLISH,
            Step.LOCK_CONFIRM, Step.MAKER_LOCK, Step.MAKER_CONFIRM, Step.RELEASE, Step.CLAIM, Step.DONE);

    /**
     * A swap's latest step, what is known about it, and since when. For a swap that stopped,
     * {@code stoppedAfter} is the step it had reached, so the screens can say where it stopped. {@code lockTxid} is the
     * full txid of your BTC lock once the engine has reported it, so it can be copied: {@code detail} carries it shortened,
     * and is what goes in the swap log.
     */
    public record Status(Step step, String detail, Instant since, boolean finished, Step stoppedAfter, String lockTxid) {
        public Status(Step step, String detail, Instant since, boolean finished) {
            this(step, detail, since, finished, null, null);
        }

        public Status(Step step, String detail, Instant since, boolean finished, Step stoppedAfter) {
            this(step, detail, since, finished, stoppedAfter, null);
        }

        public Status withDetail(String newDetail) {
            return new Status(step, newDetail, since, finished, stoppedAfter, lockTxid);
        }

        /** True when the step has gone on well past its usual length */
        public boolean isSlow(Instant now) {
            return !finished && step.getUsual() != null && Duration.between(since, now).compareTo(step.getUsual()) > 0;
        }
    }

    private SwapProgress() {}

    /** The swap id of a SwapProgress event payload, or null */
    public static String swapId(JsonObject payload) {
        JsonObject wrapper = wrapper(payload);
        return wrapper != null && wrapper.has("swap_id") ? wrapper.get("swap_id").getAsString() : null;
    }

    /**
     * Reads a SwapProgress event payload, {@code {"channelName":"SwapProgress","event":{"swap_id":..,
     * "event":{"type":..,"content":..}}}}. Keeps {@code since} when the step has not changed.
     */
    public static Status read(JsonObject payload, Status previous, Instant now) {
        JsonObject wrapper = wrapper(payload);
        JsonObject event = wrapper == null || !wrapper.has("event") ? null : wrapper.getAsJsonObject("event");
        String type = event == null || !event.has("type") ? "" : event.get("type").getAsString();
        JsonObject content = event != null && event.has("content") && event.get("content").isJsonObject() ? event.getAsJsonObject("content") : new JsonObject();

        Step step;
        String detail = null;
        boolean finished = false;
        String lockTxid = null;
        switch(type) {
            case "VerifyingReserveProof" -> {
                step = Step.RESERVE;
                detail = reserveDetail(content);
            }
            case "ReserveProofVerificationFailed" -> {
                //The reason follows in the swap_stopped notification
                step = Step.RESERVE;
                detail = reserveProblem(content);
            }
            case "Resuming", "CheckingMoneroNodeConnectivity" -> step = Step.NODES;
            case "ReceivedQuote", "SwapSetupInflight", "RetrievingMoneroBlockheight" -> step = Step.TERMS;
            case "BtcLockPublishInflight" -> step = Step.LOCK_PUBLISH;
            case "BtcLockTxInMempool" -> {
                //The engine repeats this event on every new confirmation until the maker's XMR lock arrives, so once the lock is
                //confirmed the wait is on the maker, however many confirmations it has by then
                step = lockConfirmed(content) ? Step.MAKER_LOCK : Step.LOCK_CONFIRM;
                detail = confirmations(content, "btc_lock_confirmations", null) + " · " + txid(content, "btc_lock_txid");
                lockTxid = fullTxid(content, "btc_lock_txid");
            }
            case "VerifyingXmrLockTx" -> {
                step = Step.MAKER_LOCK;
                detail = MAKER_LOCK_DETAIL + txid(content, "xmr_lock_txid") + " seen, checking it on every node";
            }
            case "XmrLockTxInMempool", "WaitingForXmrConfirmationsBeforeRedeem" -> {
                step = type.equals("XmrLockTxInMempool") ? Step.MAKER_CONFIRM : Step.CLAIM;
                detail = confirmations(content, "xmr_lock_tx_confirmations", "xmr_lock_tx_target_confirmations");
            }
            case "InflightEncSig", "EncryptedSignatureSent" -> step = Step.RELEASE;
            case "ConstructingMoneroRedeem", "PublishingMoneroRedeem", "XmrRedeemPublished" -> step = Step.CLAIM;
            case "XmrRedeemed" -> {
                step = Step.DONE;
                finished = true;
                detail = "XMR transaction " + firstTxid(content, "xmr_redeem_txids");
            }
            case "WaitingForCancelTimelockExpiration", "CancelTimelockExpired" -> step = Step.REFUND_WAIT;
            case "BtcCancelPublished", "BtcCancelled", "BtcRefundPublished", "BtcEarlyRefundPublished",
                 "BtcPartialRefundPublished", "WaitingForEarnestDepositTimelockExpiration", "BtcWithholdPublished",
                 "BtcMercyPublished" -> step = Step.REFUNDING;
            case "BtcRefunded", "BtcEarlyRefunded" -> {
                step = Step.REFUNDED;
                finished = true;
                detail = "Refund " + txid(content, content.has("btc_refund_txid") ? "btc_refund_txid" : "btc_early_refund_txid");
            }
            case "BtcPartiallyRefunded", "BtcWithheld", "BtcAmnestyReceived", "BtcMercyConfirmed" -> {
                step = Step.REFUNDED;
                finished = type.equals("BtcAmnestyReceived") || type.equals("BtcMercyConfirmed");
                detail = refundDetail(type, content);
            }
            default -> {
                step = previous != null ? previous.step() : Step.WORKING;
                detail = type.isEmpty() ? null : type;
            }
        }

        Instant since = previous != null && previous.step() == step ? previous.since() : now;
        //The lock txid stays known once reported, through the steps that follow it
        if(lockTxid == null && previous != null) {
            lockTxid = previous.lockTxid();
        }
        return new Status(step, detail, since, finished, null, lockTxid);
    }

    /**
     * Where a swap stands from the engine's own record of it, for a swap that has sent no progress events,
     * such as one found again after Ashigaru restarted. {@code state} is eigenwallet's name for the swap's
     * state ("btc is locked", "btc is refunded"). A swap that is not running and not finished is shown as
     * stopped at the step it reached, which is what lets its recovery be shown.
     */
    public static Status fromState(String state, boolean complete, boolean running, Instant now) {
        String s = state == null ? "" : state.toLowerCase(Locale.ROOT);
        Step step;
        String detail = null;
        if(s.contains("xmr is redeemed")) {
            step = Step.DONE;
        } else if(s.equals("btc is refunded") || s.equals("btc is early refunded")) {
            step = Step.REFUNDED;
        } else if(s.contains("partially refunded")) {
            step = Step.REFUNDED;
            detail = "Part of the BTC came back; the maker may hold its deposit.";
        } else if(s.contains("withheld")) {
            step = Step.REFUNDED;
            detail = "The maker kept its deposit.";
        } else if(s.contains("amnesty is confirmed")) {
            step = Step.REFUNDED;
            detail = "All of the deposit came back too";
        } else if(s.contains("punished")) {
            return new Status(Step.STOPPED, "The refund was not published in time, and the maker took the BTC.", now, true, Step.REFUND_WAIT);
        } else if(s.contains("safely aborted")) {
            return new Status(Step.STOPPED, "The swap was safely aborted. Nothing was locked.", now, true, Step.TERMS);
        } else if(s.contains("waiting for cancel timelock") || s.contains("cancel timelock is expired")) {
            step = Step.REFUND_WAIT;
        } else if(s.contains("cancel is published") || s.contains("is cancelled") || s.contains("refund is published") || s.contains("refund timelock")
                || s.contains("partial refund is published") || s.contains("withhold is published") || s.contains("amnesty is published")) {
            step = Step.REFUNDING;
        } else if(s.contains("redeem tx") || s.equals("btc is redeemed")) {
            step = Step.CLAIM;
        } else if(s.contains("encrypted signature") || s.equals("xmr is locked")) {
            step = Step.RELEASE;
        } else if(s.contains("xmr lock transaction seen")) {
            step = Step.MAKER_CONFIRM;
        } else if(s.contains("xmr lock transaction candidate")) {
            step = Step.MAKER_LOCK;
        } else if(s.equals("btc is locked")) {
            step = Step.LOCK_CONFIRM;
        } else if(s.contains("btc lock ready to publish")) {
            step = Step.LOCK_PUBLISH;
        } else if(s.contains("quote has been requested") || s.contains("execution setup done")) {
            step = Step.TERMS;
        } else {
            step = Step.WORKING;
        }
        //A partial refund or a withheld deposit leaves the maker's amnesty to come: the engine does not count the swap complete until it is
        //confirmed, and neither does Ashigaru, so the swap stays on the unfinished list and its recovery is offered
        boolean finished = (step == Step.DONE || step == Step.REFUNDED) && (complete || !awaitsDeposit(state));
        if(finished || running) {
            return new Status(step, detail, now, finished);
        }
        //Not running and not over: it stopped at the step it reached
        return new Status(Step.STOPPED, "The swap is not running.", now, true, step);
    }

    /** Whether the engine's state for a swap says part of the BTC (the maker's deposit, its amnesty) has still to come back */
    static boolean awaitsDeposit(String state) {
        String s = state == null ? "" : state.toLowerCase(Locale.ROOT);
        return s.contains("partially refunded") || (s.contains("withheld") && !s.contains("withhold is published"));
    }

    /** The status of a swap that stopped, from its swap_stopped notification */
    public static Status stopped(JsonObject payload, Status previous, Instant now) {
        Step reached = previous == null ? null : previous.step() == Step.STOPPED ? previous.stoppedAfter() : previous.step();
        if(payload.has("error")) {
            return new Status(Step.STOPPED, stopReason(payload.get("error").getAsString(), previous), now, true, reached);
        }
        if(previous != null && previous.finished()) {
            return previous;
        }
        String state = payload.has("state") ? payload.get("state").getAsString() : "";
        return new Status(Step.STOPPED, state.isEmpty() ? "The swap stopped." : "Stopped at: " + state, now, true, reached);
    }

    /** The engine's error, with what it means for the user's coin */
    static String stopReason(String error, Status previous) {
        String refusal = MakerRefusals.explain(error);
        if(refusal != null) {
            error = refusal + "\n\nThe engine said: " + error;
        }
        if(error.contains("Failed to read spot price response")) {
            error = "The maker did not answer the swap request. It may be out of XMR, running software that does not work with this one, "
                    + "or unreachable over Tor; try another maker.\n\nThe engine said: " + error;
        }
        if(error.contains("no protocols could be agreed upon") || error.contains("may not support the swap setup protocol")) {
            error = "This maker does not speak the same swap protocol as this version of Ashigaru, most likely because it still runs eigenwallet 4 "
                    + "(version 5 changed the protocol and both sides must run it). Choose a maker running version 5.\n\n"
                    + "The engine said: " + error;
        }
        boolean beforeLock = previous == null || previous.step().ordinal() <= Step.APPROVAL.ordinal();
        Step before = previous == null ? null : previous.step() == Step.STOPPED ? previous.stoppedAfter() : previous.step();
        if(before == Step.LOCK_PUBLISH) {
            //The engine saves the signed lock before it tries to publish it, so it cannot tell whether it got out
            return error + "\n\nThe swap stopped while publishing the BTC lock, and Ashigaru cannot tell whether the lock reached the Bitcoin network. "
                    + "Check Badbank: if the coin is still there, nothing was locked. When the swap engine next starts it tries the lock again only while the maker "
                    + "is still waiting for it (about 10 minutes); after that, a lock that never got out is dropped and the swap is closed with nothing locked. "
                    + "Fix the Bitcoin server in Settings → Server first.";
        }
        String consequence = beforeLock
                ? "Nothing was locked: the coin is still in Badbank and can be swapped again."
                : "Your BTC is locked. Reopen Ashigaru with swaps on to resume the swap. If it cannot complete, it is cancelled and refunded to Badbank "
                + "(minus network fees) after the timelock, or you can cancel it yourself from Your swaps once the timelock has expired.";
        return error + "\n\n" + consequence;
    }

    /** What the reserve check is doing beyond its first look: null while it verifies, otherwise what went wrong and that it is trying again */
    private static String reserveDetail(JsonObject content) {
        JsonElement status = content.get("status");
        if(status == null || !status.isJsonObject() || !status.getAsJsonObject().has("content") || !status.getAsJsonObject().get("content").isJsonObject()) {
            return null;
        }
        String problem = reserveProblem(status.getAsJsonObject().getAsJsonObject("content"));
        return problem == null ? null : problem + "; trying again";
    }

    private static String reserveProblem(JsonObject content) {
        JsonElement problem = content.get("problem");
        if(problem == null || !problem.isJsonPrimitive()) {
            return null;
        }
        return switch(problem.getAsString()) {
            case "MoneroNodeUnreachable" -> "The Monero node did not answer";
            case "MakerUnreachable" -> "The maker did not answer";
            case "ProofMissing" -> "The maker sent no proof of its XMR";
            case "ProofInvalid" -> "The maker's proof of its XMR is not valid";
            case "ReserveTooSmall" -> "The maker does not hold enough XMR";
            default -> "The maker's XMR could not be checked";
        };
    }

    private static JsonObject wrapper(JsonObject payload) {
        if(payload == null) {
            return null;
        }
        //The notification payload is the TauriEvent: {"channelName":"SwapProgress","event":{...}}
        if(payload.has("channelName") && payload.has("event") && payload.get("event").isJsonObject()) {
            return payload.getAsJsonObject("event");
        }
        return payload;
    }

    /** Confirmations the maker needs to see on our BTC lock before it locks its XMR (eigenwallet's mainnet bitcoin_finality_confirmations) */
    static final int LOCK_FINAL_CONFIRMATIONS = 1;

    /** Start of the detail of the maker's own XMR lock, as opposed to the detail of our BTC lock while the maker is awaited */
    static final String MAKER_LOCK_DETAIL = "Maker's lock ";

    private static boolean lockConfirmed(JsonObject content) {
        JsonElement value = content.get("btc_lock_confirmations");
        return value != null && value.isJsonPrimitive() && value.getAsLong() >= LOCK_FINAL_CONFIRMATIONS;
    }

    private static String confirmations(JsonObject content, String field, String targetField) {
        JsonElement value = content.get(field);
        String current = value == null || value.isJsonNull() ? "0" : value.getAsString();
        if(targetField != null && content.has(targetField)) {
            return current + " of " + content.get(targetField).getAsString() + " confirmations";
        }
        return current + " confirmation" + ("1".equals(current) ? "" : "s");
    }

    private static String fullTxid(JsonObject content, String field) {
        JsonElement value = content.get(field);
        if(value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
            return null;
        }
        String txid = value.getAsString();
        return txid.isBlank() ? null : txid;
    }

    private static String txid(JsonObject content, String field) {
        JsonElement value = content.get(field);
        if(value == null || value.isJsonNull()) {
            return "";
        }
        String txid = value.isJsonPrimitive() ? value.getAsString() : value.toString();
        return txid.length() > 16 ? txid.substring(0, 8) + "…" + txid.substring(txid.length() - 8) : txid;
    }

    private static String firstTxid(JsonObject content, String field) {
        JsonElement value = content.get(field);
        if(value instanceof JsonArray array && !array.isEmpty()) {
            JsonObject holder = new JsonObject();
            holder.add("txid", array.get(0));
            return txid(holder, "txid");
        }
        return "";
    }

    private static String refundDetail(String type, JsonObject content) {
        long lock = content.has("btc_lock_amount") ? content.get("btc_lock_amount").getAsLong() : 0;
        long amnesty = content.has("btc_amnesty_amount") ? content.get("btc_amnesty_amount").getAsLong() : 0;
        String amounts = String.format(Locale.ROOT, "%s BTC refunded", WalletSwapHost.btc(lock - amnesty));
        return switch(type) {
            case "BtcPartiallyRefunded" -> amounts + "; the maker holds " + WalletSwapHost.btc(amnesty) + " BTC as its deposit for now";
            case "BtcWithheld" -> amounts + "; the maker kept its " + WalletSwapHost.btc(amnesty) + " BTC deposit";
            default -> "All of the deposit came back too";
        };
    }
}
