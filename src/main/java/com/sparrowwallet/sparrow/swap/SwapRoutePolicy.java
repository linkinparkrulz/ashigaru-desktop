package com.sparrowwallet.sparrow.swap;

import com.google.common.net.HostAndPort;

import java.util.List;

/**
 * Which Bitcoin servers and Monero nodes the swap engine may reach through a proxy that is not Ashigaru's own Tor: onion hosts, and hosts on
 * the user's own network or computer. Moved out of SwapService unchanged; SwapService still applies it when the engine starts.
 */
final class SwapRoutePolicy {
    private SwapRoutePolicy() {}

    /**
     * Why these hosts must not be reached through this route, or null. Ashigaru's own Tor reaches anything; through a Settings proxy only onion
     * hosts (and hosts on the user's own network or computer) are allowed, so nothing on the clearnet depends on that proxy being Tor.
     */
    static String clearnetOverSettingsProxy(TorRoute.Route route, List<String> electrumUrls, List<String> moneroNodes) {
        if(route == null || route.internal()) {
            return null;
        }
        for(String url : electrumUrls) {
            String host = hostOf(url.replaceFirst("^[a-z]+://", ""));
            if(!onionOrLocal(host)) {
                return "The Bitcoin server " + host + " is not an onion address, and the swap engine would reach it through the proxy in Settings. "
                        + "With that proxy, swaps only use onion servers and nodes (or ones on your own network).";
            }
        }
        for(String node : moneroNodes) {
            String host = hostOf(node);
            if(!onionOrLocal(host)) {
                return "The Monero node " + host + " is not an onion address, and the swap engine would reach it through the proxy in Settings. "
                        + "With that proxy, swaps only use onion servers and nodes (or ones on your own network).";
            }
        }
        return null;
    }

    private static String hostOf(String hostAndPort) {
        try {
            return HostAndPort.fromString(hostAndPort.replaceFirst("/.*$", "")).getHost().toLowerCase(java.util.Locale.ROOT);
        } catch(IllegalArgumentException e) {
            return hostAndPort;
        }
    }

    static boolean onionOrLocal(String host) {
        if(host == null) {
            return false;
        }
        if(host.endsWith(".onion") || host.equals("localhost") || host.endsWith(".local") || host.endsWith(".localhost")) {
            return true;
        }
        if(!com.google.common.net.InetAddresses.isInetAddress(host)) {
            return false;
        }
        java.net.InetAddress address = com.google.common.net.InetAddresses.forString(host);
        return address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
                || address instanceof java.net.Inet6Address && (address.getAddress()[0] & 0xfe) == 0xfc;
    }
}
