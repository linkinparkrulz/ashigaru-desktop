package com.sparrowwallet.sparrow.io;

/**
 * Lets a test outside this package start from a fresh Config, as ConfigEncodingTest does (resetInstance is package-private).
 * Call it before changing the app home back: settings are written a moment after they change, to whatever the home is by then, so a write
 * still waiting would put the test's settings in the developer's own config file.
 */
public final class ConfigTestSupport {
    private ConfigTestSupport() {}

    public static void resetInstance() {
        Config.get().writeRemainingConfig();
        Config.resetInstance();
    }
}
