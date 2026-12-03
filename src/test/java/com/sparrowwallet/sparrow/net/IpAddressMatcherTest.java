package com.sparrowwallet.sparrow.net;

import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.AshigaruTerminal;
import com.sparrowwallet.sparrow.io.Config;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The decision of whether a server is on the user's own network (reached directly) or goes through Tor. A name must never be
 * looked up with the system resolver while a proxy is configured.
 */
class IpAddressMatcherTest {
    @TempDir
    Path home;

    private String previousHome;
    private Network previousNetwork;

    @BeforeEach
    void isolateHome() {
        previousHome = System.getProperty(AshigaruTerminal.APP_HOME_PROPERTY);
        previousNetwork = Network.get();
        com.sparrowwallet.sparrow.io.ConfigTestSupport.resetInstance();
        System.setProperty(AshigaruTerminal.APP_HOME_PROPERTY, home.toAbsolutePath().toString());
        Network.set(Network.MAINNET);
    }

    @AfterEach
    void restoreHome() {
        com.sparrowwallet.sparrow.io.ConfigTestSupport.resetInstance();
        if(previousHome == null) {
            System.clearProperty(AshigaruTerminal.APP_HOME_PROPERTY);
        } else {
            System.setProperty(AshigaruTerminal.APP_HOME_PROPERTY, previousHome);
        }
        Network.set(previousNetwork);
    }

    @Test
    void aSubnetMatchesOnTheBitsOfItsMask() {
        IpAddressMatcher net = new IpAddressMatcher("192.168.1.0/24");
        assertTrue(net.matches("192.168.1.1"));
        assertTrue(net.matches("192.168.1.255"));
        assertFalse(net.matches("192.168.2.1"));
        //A mask that is not a whole number of bytes
        IpAddressMatcher shared = new IpAddressMatcher("100.64.0.0/10");
        assertTrue(shared.matches("100.64.0.1"));
        assertTrue(shared.matches("100.127.255.254"));
        assertFalse(shared.matches("100.128.0.1"));
        assertFalse(shared.matches("100.63.255.255"));
        IpAddressMatcher private172 = new IpAddressMatcher("172.16.0.0/12");
        assertTrue(private172.matches("172.31.255.255"));
        assertFalse(private172.matches("172.32.0.1"));
        assertFalse(private172.matches("172.15.255.255"));
    }

    @Test
    void aSingleAddressMatchesOnlyItselfAndAZeroMaskMatchesEveryAddressOfItsFamily() {
        IpAddressMatcher one = new IpAddressMatcher("10.1.2.3");
        assertTrue(one.matches("10.1.2.3"));
        assertFalse(one.matches("10.1.2.4"));
        IpAddressMatcher all = new IpAddressMatcher("0.0.0.0/0");
        assertTrue(all.matches("8.8.8.8"));
    }

    @Test
    void anIpv4MatcherNeverMatchesAnIpv6AddressAndTheOtherWayAround() {
        assertFalse(new IpAddressMatcher("10.0.0.0/8").matches("::1"));
        assertFalse(new IpAddressMatcher("fe80::/10").matches("10.0.0.1"));
        IpAddressMatcher linkLocal = new IpAddressMatcher("fe80::/10");
        assertTrue(linkLocal.matches("fe80::1"));
        assertFalse(linkLocal.matches("2001:db8::1"));
    }

    @Test
    void theUsersOwnNetworkIsLocalWithoutAProxy() {
        assertFalse(AppServicesProbe.usingProxy());
        for(String local : new String[] {"localhost", "127.0.0.1", "10.0.0.5", "10.255.255.255", "172.16.0.1", "172.31.1.1", "192.168.0.10", "100.64.1.1"}) {
            assertTrue(IpAddressMatcher.isLocalNetworkAddress(local), local);
        }
        for(String remote : new String[] {"8.8.8.8", "172.32.0.1", "172.15.0.1", "192.169.0.1", "11.0.0.1", "100.128.0.1", "2001:db8::1"}) {
            assertFalse(IpAddressMatcher.isLocalNetworkAddress(remote), remote);
        }
    }

    @Test
    void withAProxyOnlyNamesThatCanOnlyBeLocalAreLocalAndNothingIsResolved() {
        Config.get().setUseProxy(true);
        assertTrue(AppServicesProbe.usingProxy());
        //Names that can only be local: no dot, or a local-only suffix
        for(String local : new String[] {"localhost", "LOCALHOST", "umbrel", "raspberrypi", "node.local", "NODE.LOCAL", "nas.lan", "box.home.arpa"}) {
            assertTrue(IpAddressMatcher.isLocalNetworkAddress(local), local);
        }
        //Anything else is the proxy's business, and is not looked up here (these names do not resolve: a lookup would throw or hang)
        for(String remote : new String[] {"electrum.example.com", "mempool.space", "example.local.com", "xyz.invalid"}) {
            assertFalse(IpAddressMatcher.isLocalNetworkAddress(remote), remote);
        }
        //Literal addresses are still judged by their range
        assertTrue(IpAddressMatcher.isLocalNetworkAddress("192.168.1.20"));
        assertFalse(IpAddressMatcher.isLocalNetworkAddress("8.8.8.8"));
    }

    @Test
    void aNullAddressIsNotLocal() {
        Config.get().setUseProxy(true);
        assertFalse(IpAddressMatcher.isLocalNetworkAddress(null));
    }

    /** AppServices.isUsingProxy without starting Tor: Config's flag is the only input when Tor is not running */
    private static final class AppServicesProbe {
        static boolean usingProxy() {
            return com.sparrowwallet.sparrow.AppServices.isUsingProxy();
        }
    }
}
