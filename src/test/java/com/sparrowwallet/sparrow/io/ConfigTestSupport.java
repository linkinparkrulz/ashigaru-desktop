package com.sparrowwallet.sparrow.io;

/** Lets a test outside this package start from a fresh Config, as ConfigEncodingTest does (resetInstance is package-private) */
public final class ConfigTestSupport {
    private ConfigTestSupport() {}

    public static void resetInstance() {
        Config.resetInstance();
    }
}
