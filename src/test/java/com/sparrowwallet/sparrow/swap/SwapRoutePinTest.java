package com.sparrowwallet.sparrow.swap;

import com.google.common.net.HostAndPort;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T10d: pins the Settings-proxy route rule (which servers and nodes may be reached through a proxy that is not Ashigaru's own Tor), written
 * and run against SwapService before the rule moved out (SwapRoutePolicy), and run again after. Exact messages, and the host each names.
 */
class SwapRoutePinTest {
    private static final TorRoute.Route SETTINGS = new TorRoute.Route(HostAndPort.fromParts("127.0.0.1", 9150), false);
    private static final TorRoute.Route OWN = new TorRoute.Route(HostAndPort.fromParts("127.0.0.1", 19050), true);
    private static final String TAIL = ", and the swap engine would reach it through the proxy in Settings. "
            + "With that proxy, swaps only use onion servers and nodes (or ones on your own network).";

    @Test
    void theMessageNamesTheFirstClearnetHostServersFirst() {
        assertEquals("The Bitcoin server electrum.example.org is not an onion address" + TAIL,
                SwapService.clearnetOverSettingsProxy(SETTINGS, List.of("ssl://Electrum.Example.org:50002/path", "tcp://other.example:1"), List.of("node.example:18081")));
        assertEquals("The Monero node node.example is not an onion address" + TAIL,
                SwapService.clearnetOverSettingsProxy(SETTINGS, List.of("tcp://printer.local:50001"), List.of("192.168.0.9:18081", "node.example:18081")));
    }

    @Test
    void noRouteOrOwnTorAllowsAnything() {
        assertNull(SwapService.clearnetOverSettingsProxy(null, List.of("ssl://electrum.example.org:50002"), List.of("node.example:18081")));
        assertNull(SwapService.clearnetOverSettingsProxy(OWN, List.of("ssl://electrum.example.org:50002"), List.of("node.example:18081")));
        assertNull(SwapService.clearnetOverSettingsProxy(SETTINGS, List.of(), List.of()));
    }

    @Test
    void hostsAreReadThroughBracketsPortsPathsAndBadInput() {
        assertNull(SwapService.clearnetOverSettingsProxy(SETTINGS, List.of("tcp://[fd00::5]:50001"), List.of("[::1]:18081", "box.localhost:1")));
        assertEquals("The Monero node [bad is not an onion address" + TAIL,
                SwapService.clearnetOverSettingsProxy(SETTINGS, List.of(), List.of("[bad")), "a host that does not parse is named as it is");
        assertEquals("The Bitcoin server 169.254.1.1:x is not an onion address" + TAIL,
                SwapService.clearnetOverSettingsProxy(SETTINGS, List.of("ssl://169.254.1.1:x"), List.of()), "a bad port leaves the whole string, which is no address");
    }

    @Test
    void onionOrLocal() {
        assertTrue(SwapService.onionOrLocal("abc.onion"));
        assertTrue(SwapService.onionOrLocal("box.local"));
        assertTrue(SwapService.onionOrLocal("127.0.0.1"));
        assertTrue(SwapService.onionOrLocal("10.1.2.3"));
        assertTrue(SwapService.onionOrLocal("169.254.0.1"));
        assertTrue(SwapService.onionOrLocal("fe80::1"));
        assertFalse(SwapService.onionOrLocal(null));
        assertFalse(SwapService.onionOrLocal("onion.example"));
        assertFalse(SwapService.onionOrLocal("1.1.1.1"));
        assertFalse(SwapService.onionOrLocal("fe00::1"));
    }
}
