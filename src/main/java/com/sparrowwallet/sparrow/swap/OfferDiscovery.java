package com.sparrowwallet.sparrow.swap;

import java.time.Duration;
import java.time.Instant;

/**
 * What the Swaps screen says while it waits for offers. Makers are found through Tor and answer one by one over about two minutes
 * after the swap engine starts; the screen used to show one line ("No makers yet") for all of that, and it read as stuck. This turns
 * the engine's state and the time since it started into a stage, a progress figure and words that set the wait.
 *
 * @param progress how far through the usual wait, 0 to 1, or -1 when it cannot be told (starting, or slower than usual)
 */
public record OfferDiscovery(Phase phase, double progress, String headline, String detail) {
    public enum Phase {
        /** The engine is starting: it connects through Tor before it can look for makers */
        STARTING,
        /** Running, and no maker has answered yet */
        SEARCHING,
        /** Some offers are in, and more may come */
        COLLECTING,
        /** Longer than usual and still nothing */
        SLOW,
        /** Nothing to wait for: the offers are in, or the engine is not running */
        DONE
    }

    /** How long makers usually take to answer, as testers saw it */
    static final Duration USUAL = Duration.ofMinutes(2);
    /** Past this with no offer, the wait is called slower than usual */
    static final Duration SLOW_AFTER = Duration.ofMinutes(3);
    /** Offers keep arriving for about this long after the engine starts */
    static final Duration COLLECTING_FOR = Duration.ofSeconds(150);
    /** The bar never reaches the end by the clock alone: only the offers arriving can finish it */
    private static final double MAX_BY_TIME = 0.95;

    static final OfferDiscovery DONE = new OfferDiscovery(Phase.DONE, 1, "", "");

    public boolean showing() {
        return phase != Phase.DONE;
    }

    /**
     * @param starting      the engine is starting
     * @param running       the engine is running
     * @param engineStarted when the running engine started, or null
     * @param offers        how many usable offers there are now
     */
    public static OfferDiscovery of(boolean starting, boolean running, Instant engineStarted, Instant now, int offers) {
        if(!running) {
            return starting ? new OfferDiscovery(Phase.STARTING, -1, "Starting the swap engine",
                    "It connects through Tor first, then looks for makers. Offers usually start to arrive within about 2 minutes.") : DONE;
        }
        if(engineStarted == null) {
            return DONE;
        }
        Duration elapsed = Duration.between(engineStarted, now);
        if(elapsed.isNegative()) {
            elapsed = Duration.ZERO;
        }
        double byTime = Math.min(MAX_BY_TIME, (double)elapsed.toMillis() / USUAL.toMillis());
        String clock = clock(elapsed);
        if(offers == 0) {
            if(elapsed.compareTo(SLOW_AFTER) >= 0) {
                return new OfferDiscovery(Phase.SLOW, -1, "Still looking for makers",
                        "No maker has answered after " + clock + ". Through Tor this can take longer: keep this screen open and offers appear here "
                                + "as they arrive.");
            }
            return new OfferDiscovery(Phase.SEARCHING, byTime, "Finding makers through Tor",
                    clock + " so far, usually about 2 minutes. Offers appear here as makers answer.");
        }
        if(elapsed.compareTo(COLLECTING_FOR) < 0) {
            return new OfferDiscovery(Phase.COLLECTING, Math.max(byTime, 0.5), offers + (offers == 1 ? " offer" : " offers") + " so far",
                    "More makers may answer in the next minute or so. You can choose an offer now.");
        }
        return DONE;
    }

    /** "0:42", "2:05" */
    static String clock(Duration elapsed) {
        long seconds = elapsed.getSeconds();
        return String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
