package com.sparrowwallet.sparrow;

import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.io.Server;
import com.sparrowwallet.sparrow.net.PublicElectrumServer;
import com.sparrowwallet.sparrow.net.ServerType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * First-run defaults and legacy server migration:
 * - Mainnet never connects to an unsigned default Electrum server (the user picks a BIP47-verified Dojo or private server).
 * - Offline mode is preserved on every network so nothing (not even Tor) reaches the network until turned online.
 * - Testnet4 retains its onion default for development and testing.
 */
class FirstRunDefaultsTest {
    @Test
    void offlineModeIsKeptAndNothingConnects() {
        for(Network network : new Network[] {Network.MAINNET, Network.TESTNET4}) {
            AshigaruTerminal.FirstRunDefaults defaults = AshigaruTerminal.firstRunDefaults(network, Mode.OFFLINE);
            assertEquals(Mode.OFFLINE, defaults.mode(), network.getName());
            assertFalse(defaults.connect(), network.getName() + ": no connection, so no Tor either");
            assertEquals(ServerType.PUBLIC_ELECTRUM_SERVER, defaults.serverType(), "the server type is set up for when the user goes online");
        }
    }

    @Test
    void mainnetHasNoUnsignedDefaultServerAndTestnet4KeepsItsOnionDefault() {
        for(Mode mode : new Mode[] {null, Mode.ONLINE}) {
            AshigaruTerminal.FirstRunDefaults mainnet = AshigaruTerminal.firstRunDefaults(Network.MAINNET, mode);
            assertEquals(Mode.ONLINE, mainnet.mode(), "Tor boots so the user can browse Dojo Bay");
            assertNull(mainnet.server(), "mainnet has no unsigned hardcoded default server");
            assertFalse(mainnet.connect(), "nothing connects to a third-party Electrum server until the user picks one");
            assertEquals(ServerType.PUBLIC_ELECTRUM_SERVER, mainnet.serverType());
        }

        AshigaruTerminal.FirstRunDefaults testnet4 = AshigaruTerminal.firstRunDefaults(Network.TESTNET4, null);
        assertEquals(Mode.ONLINE, testnet4.mode());
        assertTrue(testnet4.connect());
        assertEquals(PublicElectrumServer.TESTNET4_MEMPOOL_ONION, testnet4.server(), "an onion default (AD-32)");
        assertTrue(com.sparrowwallet.sparrow.net.Protocol.isOnionAddress(testnet4.server().getServer().getHostAndPort()));

        assertNull(AshigaruTerminal.firstRunDefaults(Network.SIGNET, null), "no defaults for other networks, as before");
    }

    @Test
    void retiredUnsignedMainnetPresetsAreFlaggedForMigrationOnlyOnMainnetPublicConfig() {
        for(String retiredUrl : PublicElectrumServer.RETIRED_MAINNET_URLS) {
            Server retired = new Server(retiredUrl, "Legacy preset");
            assertTrue(AshigaruTerminal.isRetiredMainnetPublicConfig(Network.MAINNET, ServerType.PUBLIC_ELECTRUM_SERVER, retired));
            assertFalse(AshigaruTerminal.isRetiredMainnetPublicConfig(Network.MAINNET, ServerType.ELECTRUM_SERVER, retired), "private servers are never migrated");
            assertFalse(AshigaruTerminal.isRetiredMainnetPublicConfig(Network.TESTNET4, ServerType.PUBLIC_ELECTRUM_SERVER, retired));
        }

        Server dojoBayServer = new Server("tcp://k3tauelvqb724if4roauzo5v4u4ha74clouplx55o3xownsa5beigqad.onion:50001", "max");
        assertFalse(AshigaruTerminal.isRetiredMainnetPublicConfig(Network.MAINNET, ServerType.PUBLIC_ELECTRUM_SERVER, dojoBayServer));
        assertFalse(AshigaruTerminal.isRetiredMainnetPublicConfig(Network.MAINNET, ServerType.PUBLIC_ELECTRUM_SERVER, null));
    }
}
