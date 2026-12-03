package com.sparrowwallet.sparrow.net;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Version is what the release check uses to refuse a downgrade, so its ordering and what it rejects matter */
class VersionTest {
    @Test
    void numbersAreComparedAsNumbersNotText() {
        assertTrue(new Version("1.10.0").compareTo(new Version("1.9.9")) > 0);
        assertTrue(new Version("1.5.1").compareTo(new Version("1.5.2")) < 0);
        assertTrue(new Version("2").compareTo(new Version("1.99.99")) > 0);
        assertEquals(0, new Version("1.5.1").compareTo(new Version("1.5.1")));
    }

    @Test
    void missingTrailingPartsCountAsZero() {
        assertEquals(0, new Version("1.5").compareTo(new Version("1.5.0")));
        assertEquals(0, new Version("1.5.0.0").compareTo(new Version("1.5")));
        assertTrue(new Version("1.5.0.1").compareTo(new Version("1.5")) > 0);
        assertEquals(new Version("1.5"), new Version("1.5.0"));
        assertNotEquals(new Version("1.5"), new Version("1.5.1"));
    }

    @Test
    void nullSortsLowAndEqualsHandlesNullAndOtherTypes() {
        assertEquals(1, new Version("1.0").compareTo(null));
        assertNotEquals(null, new Version("1.0"));
        assertNotEquals("1.0", new Version("1.0"));
        assertEquals("1.0", new Version("1.0").get());
    }

    @Test
    void onlyDotSeparatedDigitsAreAccepted() {
        for(String bad : new String[] {"", "v1.5.1", "1.5.1+f6833e3", "1.5.1-rc1", "1..5", ".1", "1.", "1.5 ", " 1.5", "1,5", "a.b", "1.5.1\n"}) {
            assertThrows(IllegalArgumentException.class, () -> new Version(bad), "'" + bad + "' must be refused");
        }
        assertThrows(IllegalArgumentException.class, () -> new Version(null));
    }

    @Test
    void aSuffixedBuildVersionIsOnlyComparableOnceTheSuffixIsStripped() {
        //The running app's version has a +commit suffix in CI builds: ReleaseVerifier is handed the bare number
        assertThrows(IllegalArgumentException.class, () -> new Version(com.sparrowwallet.sparrow.AshigaruTerminal.APP_VERSION + "+f6833e3"));
        assertNotNull(new Version(com.sparrowwallet.sparrow.AshigaruTerminal.APP_VERSION));
    }
}
