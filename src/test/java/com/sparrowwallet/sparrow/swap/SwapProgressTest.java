package com.sparrowwallet.sparrow.swap;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class SwapProgressTest {
    private static final Instant T0 = Instant.parse("2026-10-26T18:13:29Z");

    private static JsonObject event(String type, String content) {
        return JsonParser.parseString("{\"channelName\":\"SwapProgress\",\"event\":{\"event\":{\"type\":\"" + type + "\""
                + (content == null ? "" : ",\"content\":" + content) + "},\"swap_id\":\"12e8facc-8dc4-4184-bfa9-38ee87333dc2\"}}").getAsJsonObject();
    }

    @Test
    void readsTheEventFromARealSwap() {
        //Exactly as it appeared in the first mainnet swap's log
        JsonObject payload = JsonParser.parseString("{\"channelName\":\"SwapProgress\",\"event\":{\"event\":{\"type\":\"CheckingMoneroNodeConnectivity\"},"
                + "\"swap_id\":\"12e8facc-8dc4-4184-bfa9-38ee87333dc2\"}}").getAsJsonObject();
        assertEquals("12e8facc-8dc4-4184-bfa9-38ee87333dc2", SwapProgress.swapId(payload));
        SwapProgress.Status status = SwapProgress.read(payload, null, T0);
        assertEquals(SwapProgress.Step.NODES, status.step());
        assertFalse(status.finished());
    }

    @Test
    void aStepKeepsItsStartWhenRepeatedAndFlagsWhenSlow() {
        SwapProgress.Status first = SwapProgress.read(event("CheckingMoneroNodeConnectivity", null), null, T0);
        SwapProgress.Status again = SwapProgress.read(event("Resuming", null), first, T0.plusSeconds(30));
        assertEquals(T0, again.since());
        assertFalse(again.isSlow(T0.plus(Duration.ofMinutes(1))));
        assertTrue(again.isSlow(T0.plus(Duration.ofMinutes(3))));

        SwapProgress.Status next = SwapProgress.read(event("SwapSetupInflight", "{\"btc_lock_amount\":373999}"), again, T0.plusSeconds(60));
        assertEquals(SwapProgress.Step.TERMS, next.step());
        assertEquals(T0.plusSeconds(60), next.since());
    }

    @Test
    void theReserveCheckIsItsOwnStepAndSaysWhatItIsRetrying() {
        SwapProgress.Status first = SwapProgress.read(event("VerifyingReserveProof", "{\"status\":{\"type\":\"Verifying\"}}"), null, T0);
        assertEquals(SwapProgress.Step.RESERVE, first.step());
        assertNull(first.detail());

        SwapProgress.Status retry = SwapProgress.read(event("VerifyingReserveProof",
                "{\"status\":{\"type\":\"RequestingNewQuote\",\"content\":{\"problem\":\"ProofInvalid\",\"attempt\":1,\"max_attempts\":5}}}"), first, T0.plusSeconds(20));
        assertEquals("The maker's proof of its XMR is not valid; trying again", retry.detail());
        assertEquals(T0, retry.since());
        assertFalse(retry.finished());
    }

    @Test
    void aMakerThatCannotProveItsReserveStopsTheSwapWithNothingLocked() {
        SwapProgress.Status failed = SwapProgress.read(event("ReserveProofVerificationFailed", "{\"problem\":\"ReserveTooSmall\"}"), null, T0);
        assertEquals(SwapProgress.Step.RESERVE, failed.step());
        assertEquals("The maker does not hold enough XMR", failed.detail());

        JsonObject payload = new JsonObject();
        payload.addProperty("error", "The maker does not hold enough XMR for this swap, so the swap was not started.");
        SwapProgress.Status stopped = SwapProgress.stopped(payload, failed, T0.plusSeconds(1));
        assertEquals(SwapProgress.Step.RESERVE, stopped.stoppedAfter());
        assertTrue(stopped.detail().contains("Nothing was locked"), stopped.detail());
    }

    @Test
    void confirmationsAreShown() {
        SwapProgress.Status xmr = SwapProgress.read(event("XmrLockTxInMempool",
                "{\"xmr_lock_txid\":\"ab\",\"xmr_lock_tx_confirmations\":3,\"xmr_lock_tx_target_confirmations\":10}"), null, T0);
        assertEquals(SwapProgress.Step.MAKER_CONFIRM, xmr.step());
        assertEquals("3 of 10 confirmations", xmr.detail());

        SwapProgress.Status btc = SwapProgress.read(event("BtcLockTxInMempool",
                "{\"btc_lock_txid\":\"00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff\",\"btc_lock_confirmations\":null}"), null, T0);
        assertEquals(SwapProgress.Step.LOCK_CONFIRM, btc.step());
        assertTrue(btc.detail().startsWith("0 confirmations"));
    }

    @Test
    void onceTheLockIsConfirmedTheWaitIsOnTheMaker() {
        String txid = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
        for(String confirmations : new String[] {"null", "0"}) {
            SwapProgress.Status waiting = SwapProgress.read(event("BtcLockTxInMempool", "{\"btc_lock_txid\":\"" + txid + "\",\"btc_lock_confirmations\":" + confirmations + "}"), null, T0);
            assertEquals(SwapProgress.Step.LOCK_CONFIRM, waiting.step(), confirmations);
        }
        SwapProgress.Status first = SwapProgress.read(event("BtcLockTxInMempool", "{\"btc_lock_txid\":\"" + txid + "\",\"btc_lock_confirmations\":1}"), null, T0);
        assertEquals(SwapProgress.Step.MAKER_LOCK, first.step());
        assertTrue(first.detail().startsWith("1 confirmation ·"));

        //The engine repeats the event with each new confirmation: the step and its start stay, the count follows
        SwapProgress.Status fourth = SwapProgress.read(event("BtcLockTxInMempool", "{\"btc_lock_txid\":\"" + txid + "\",\"btc_lock_confirmations\":4}"), first, T0.plusSeconds(1800));
        assertEquals(SwapProgress.Step.MAKER_LOCK, fourth.step());
        assertEquals(T0, fourth.since());
        assertTrue(fourth.detail().startsWith("4 confirmations ·"));

        //A reorg that drops the lock back to the mempool returns the screen to confirming
        SwapProgress.Status dropped = SwapProgress.read(event("BtcLockTxInMempool", "{\"btc_lock_txid\":\"" + txid + "\",\"btc_lock_confirmations\":0}"), fourth, T0.plusSeconds(2400));
        assertEquals(SwapProgress.Step.LOCK_CONFIRM, dropped.step());

        //The maker's own lock then replaces the detail
        SwapProgress.Status seen = SwapProgress.read(event("VerifyingXmrLockTx", "{\"xmr_lock_txid\":\"" + txid + "\"}"), fourth, T0.plusSeconds(2000));
        assertEquals(SwapProgress.Step.MAKER_LOCK, seen.step());
        assertTrue(seen.detail().startsWith(SwapProgress.MAKER_LOCK_DETAIL));
    }

    @Test
    void theFullLockTxidIsKeptForCopyingAndTheDetailStaysShort() {
        String txid = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";
        SwapProgress.Status lock = SwapProgress.read(event("BtcLockTxInMempool", "{\"btc_lock_txid\":\"" + txid + "\",\"btc_lock_confirmations\":0}"), null, T0);
        assertEquals(txid, lock.lockTxid());
        assertFalse(lock.detail().contains(txid));

        //Later steps keep it, as the lock is still the transaction your BTC is in
        SwapProgress.Status seen = SwapProgress.read(event("VerifyingXmrLockTx", "{\"xmr_lock_txid\":\"ab\"}"), lock, T0.plusSeconds(600));
        assertEquals(txid, seen.lockTxid());
        assertEquals(txid, seen.withDetail("other").lockTxid());
    }

    @Test
    void endsAreFinished() {
        SwapProgress.Status done = SwapProgress.read(event("XmrRedeemed", "{\"xmr_redeem_txids\":[\"cafe\"],\"xmr_receive_pool\":[]}"), null, T0);
        assertEquals(SwapProgress.Step.DONE, done.step());
        assertTrue(done.finished());

        SwapProgress.Status refunded = SwapProgress.read(event("BtcRefunded", "{\"btc_refund_txid\":\"beef\"}"), null, T0);
        assertEquals(SwapProgress.Step.REFUNDED, refunded.step());
        assertTrue(refunded.finished());
    }

    @Test
    void aStopSaysWhetherAnythingWasLocked() {
        SwapProgress.Status checking = SwapProgress.read(event("CheckingMoneroNodeConnectivity", null), null, T0);
        JsonObject stop = JsonParser.parseString("{\"swapId\":\"x\",\"error\":\"Monero daemon RPC health check failed\"}").getAsJsonObject();
        SwapProgress.Status stopped = SwapProgress.stopped(stop, checking, T0.plusSeconds(90));
        assertEquals(SwapProgress.Step.STOPPED, stopped.step());
        assertTrue(stopped.detail().contains("health check failed"));
        assertTrue(stopped.detail().contains("Nothing was locked"));

        SwapProgress.Status locked = SwapProgress.read(event("BtcLockTxInMempool", "{\"btc_lock_txid\":\"aa\",\"btc_lock_confirmations\":1}"), null, T0);
        String afterLock = SwapProgress.stopped(stop, locked, T0).detail();
        assertTrue(afterLock.contains("cancelled and refunded to Badbank"));
        assertTrue(afterLock.contains("minus network fees"));
    }

    @Test
    void aMakerOnAnotherProtocolIsExplainedNotJustQuoted() {
        //From the field: a v5.0.1 maker, which the version 4 engine of the time could not negotiate a swap with
        JsonObject stop = JsonParser.parseString("{\"swapId\":\"x\",\"error\":\"Failed to setup swap after retries: A network error occurred while setting up the swap: "
                + "Dial upgrade error during swap setup. The peer may not support the swap setup protocol.: no protocols could be agreed upon\"}").getAsJsonObject();
        SwapProgress.Status stopped = SwapProgress.stopped(stop, SwapProgress.read(event("ReceivedQuote", null), null, T0), T0);
        assertTrue(stopped.detail().contains("does not speak the same swap protocol"));
        assertTrue(stopped.detail().contains("Choose a maker running version 5"));
        assertTrue(stopped.detail().contains("no protocols could be agreed upon"), "the engine's own words stay available");
        assertTrue(stopped.detail().contains("Nothing was locked"));
    }

    @Test
    void aMakerThatDoesNotAnswerIsExplained() {
        String reason = SwapProgress.stopReason("Failed to setup swap after retries: Failed to read spot price response from Alice", null);
        assertTrue(reason.startsWith("The maker did not answer the swap request"));
        assertTrue(reason.contains("Failed to read spot price response"));
        assertTrue(reason.contains("Nothing was locked"));
    }

    @Test
    void unknownEventsKeepTheStep() {
        SwapProgress.Status terms = SwapProgress.read(event("SwapSetupInflight", "{}"), null, T0);
        SwapProgress.Status unknown = SwapProgress.read(event("SomethingNew", null), terms, T0.plusSeconds(5));
        assertEquals(SwapProgress.Step.TERMS, unknown.step());
        assertEquals("SomethingNew", unknown.detail());
    }

    @Test
    void aSwapFoundAgainAfterARestartIsPlacedFromTheEnginesRecord() {
        SwapProgress.Status running = SwapProgress.fromState("btc is locked", false, true, T0);
        assertEquals(SwapProgress.Step.LOCK_CONFIRM, running.step());
        assertFalse(running.finished());

        //Not running and not over: it stopped where it got to, so its recovery can be shown
        SwapProgress.Status stopped = SwapProgress.fromState("xmr lock transaction seen", false, false, T0);
        assertEquals(SwapProgress.Step.STOPPED, stopped.step());
        assertEquals(SwapProgress.Step.MAKER_CONFIRM, stopped.stoppedAfter());
        assertTrue(stopped.finished());

        assertEquals(SwapProgress.Step.DONE, SwapProgress.fromState("xmr is redeemed", true, false, T0).step());
        assertEquals(SwapProgress.Step.REFUNDED, SwapProgress.fromState("btc is refunded", true, false, T0).step());
        assertEquals(SwapProgress.Step.REFUND_WAIT, SwapProgress.fromState("waiting for cancel timelock expiration", false, true, T0).step());
        assertEquals(SwapProgress.Step.REFUNDING, SwapProgress.fromState("btc cancel is published", false, true, T0).step());
        assertEquals(SwapProgress.Step.TERMS, SwapProgress.fromState("quote has been requested", false, true, T0).step());
    }

    @Test
    void aPunishedSwapIsSaidPlainlyAndAnUnknownStateIsNotInvented() {
        SwapProgress.Status punished = SwapProgress.fromState("btc is punished", true, false, T0);
        assertEquals(SwapProgress.Step.STOPPED, punished.step());
        assertTrue(punished.detail().contains("maker took the BTC"));
        assertEquals(SwapProgress.Step.WORKING, SwapProgress.fromState("something new", false, true, T0).step());
        assertEquals(SwapProgress.Step.WORKING, SwapProgress.fromState(null, false, true, T0).step());
    }

    @Test
    void whereASwapStoppedIsKeptAcrossMoreThanOneStopNotice() {
        SwapProgress.Status locked = SwapProgress.read(event("XmrLockTxInMempool", "{\"xmr_lock_tx_confirmations\":2,\"xmr_lock_tx_target_confirmations\":10}"), null, T0);
        JsonObject stop = JsonParser.parseString("{\"swapId\":\"x\",\"error\":\"boom\"}").getAsJsonObject();
        SwapProgress.Status first = SwapProgress.stopped(stop, locked, T0);
        assertEquals(SwapProgress.Step.MAKER_CONFIRM, first.stoppedAfter());
        SwapProgress.Status second = SwapProgress.stopped(stop, first, T0);
        assertEquals(SwapProgress.Step.MAKER_CONFIRM, second.stoppedAfter(), "a second notice does not forget where it stopped");
    }

    @Test
    void aStopWhilePublishingTheLockDoesNotClaimTheBtcIsLocked() {
        SwapProgress.Status publishing = SwapProgress.read(event("BtcLockPublishInflight", null), null, T0);
        assertEquals(SwapProgress.Step.LOCK_PUBLISH, publishing.step());
        JsonObject stop = JsonParser.parseString("{\"swapId\":\"x\",\"error\":\"Failed to publish Bitcoin lock transaction: general SOCKS server failure\"}").getAsJsonObject();
        SwapProgress.Status stopped = SwapProgress.stopped(stop, publishing, T0);
        assertEquals(SwapProgress.Step.LOCK_PUBLISH, stopped.stoppedAfter());
        assertTrue(stopped.detail().contains("general SOCKS server failure"));
        assertTrue(stopped.detail().contains("cannot tell whether the lock reached the Bitcoin network"), stopped.detail());
        assertTrue(stopped.detail().contains("Settings → Server"));
        assertFalse(stopped.detail().contains("Your BTC is locked"), stopped.detail());
        assertFalse(stopped.detail().contains("Nothing was locked: the coin"), stopped.detail());
    }

    @Test
    void aHeldDepositIsNotFinishedUntilTheEngineSaysSo() {
        SwapProgress.Status partial = SwapProgress.fromState("btc is partially refunded", false, true, T0);
        assertEquals(SwapProgress.Step.REFUNDED, partial.step());
        assertFalse(partial.finished(), "the maker's amnesty is still to come");
        assertFalse(SwapProgress.fromState("btc is withheld", false, true, T0).finished());
        //Not running: it stopped with the deposit out, which is what lets it be offered for recovery
        SwapProgress.Status stopped = SwapProgress.fromState("btc is partially refunded", false, false, T0);
        assertEquals(SwapProgress.Step.STOPPED, stopped.step());
        assertEquals(SwapProgress.Step.REFUNDED, stopped.stoppedAfter());
        //Once the engine counts it complete, it is
        assertTrue(SwapProgress.fromState("btc is partially refunded", true, false, T0).finished());
        assertTrue(SwapProgress.fromState("btc is refunded", false, false, T0).finished());
    }

    @Test
    void aSwapStoppedWithItsDepositOutNeedsAttention() {
        com.google.gson.JsonArray list = com.google.gson.JsonParser.parseString(
                "[{\"swapId\":\"aaaaaaaa-1\",\"state\":\"btc is partially refunded\",\"complete\":false,\"running\":false},"
                + "{\"swapId\":\"bbbbbbbb-2\",\"state\":\"btc is refunded\",\"complete\":true,\"running\":false}]").getAsJsonArray();
        java.util.List<SwapAttention> needing = SwapAttention.of(list, T0);
        assertEquals(1, needing.size());
        assertEquals("aaaaaaaa-1", needing.get(0).swapId());
    }
}
