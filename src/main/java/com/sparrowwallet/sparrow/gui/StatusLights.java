package com.sparrowwallet.sparrow.gui;

import com.sparrowwallet.sparrow.swap.SwapLight;
import com.sparrowwallet.sparrow.whirlpool.CoordinatorStatus;

import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * What the two lights at the top right say: the text, the tooltip and the connection style class, or no text to hide the
 * light. Moved out of AshigaruMainController.refreshLights unchanged; the controller still reads the state and applies
 * the result with setLight. The swap service's counts and status are read through suppliers, at the same point and as
 * many times as the inline code read them.
 */
final class StatusLights {
    /** A light to show, or to hide when {@code text} is null */
    record Light(String text, String tooltip, String styleClass) {
        static final Light HIDDEN = new Light(null, null, null);
    }

    private StatusLights() {}

    static Light coordinator(CoordinatorStatus.State state, String detail) {
        String text = switch (state) {
            case OK -> "Coordinator";
            case CONNECTING -> "Coordinator \u00b7 connecting\u2026";
            case UNREACHABLE -> "Coordinator \u00b7 unreachable";
            case UNKNOWN -> "Coordinator \u00b7 idle";
        };
        return new Light(text, detail, switch (state) {
            case OK -> "connected";
            case CONNECTING -> "connecting";
            case UNREACHABLE -> "unreachable";
            case UNKNOWN -> null;
        });
    }

    /** The swap light for a state, or null to leave the light as it is (no state does that today) */
    static Light swap(SwapLight.State swapState, IntSupplier unfinishedCount, IntSupplier olderIdentityUnfinishedCount, Supplier<String> status) {
        switch (swapState) {
            case OK -> {
                return new Light("Swaps", status.get(), "connected");
            }
            case STARTING -> {
                return new Light("Swaps \u00b7 starting\u2026", status.get(), "connecting");
            }
            case FAILED -> {
                return new Light("Swaps \u00b7 not running", status.get(), "unreachable");
            }
            case UNFINISHED_DOWN -> {
                int count = unfinishedCount.getAsInt();
                if(count < 0) {
                    //Swap data is there and the list of unfinished swaps is not: say so, rather than "0"
                    return new Light("Swaps \u00b7 unfinished unknown, not running", "Ashigaru has swap data but does not know whether any swap is "
                            + "unfinished, and the swap engine is not running to say. An unfinished swap holds BTC that only a running engine can complete or "
                            + "refund. Turn swaps on in Settings \u2192 Swaps, keep Tor running and keep Ashigaru open, so the engine can check. "
                            + status.get(), "unreachable");
                }
                return new Light("Swaps \u00b7 " + count + " unfinished, not running", count + (count == 1 ? " swap still holds" : " swaps still hold")
                        + " BTC, and nothing is working to complete or refund " + (count == 1 ? "it" : "them") + " while the swap engine is not running. "
                        + "Turn swaps on in Settings \u2192 Swaps, keep Tor running and keep Ashigaru open. " + status.get(), "unreachable");
            }
            case OLDER_IDENTITY_UNFINISHED -> {
                int count = olderIdentityUnfinishedCount.getAsInt();
                return new Light("Swaps \u00b7 " + count + " unfinished under an older identity", count + (count == 1 ? " swap" : " swaps")
                        + " recorded under an earlier swap identity " + (count == 1 ? "is" : "are") + " unfinished. The running engine only works on its own "
                        + "identity's swaps, so nothing is completing or refunding " + (count == 1 ? "it" : "them") + ". Keep the swaps folder as it is and "
                        + "ask for help before starting a new swap.", "unreachable");
            }
            case HIDDEN -> {
                return Light.HIDDEN;
            }
        }
        //Like the inline switch statement, a state it did not list leaves the light as it is
        return null;
    }
}
