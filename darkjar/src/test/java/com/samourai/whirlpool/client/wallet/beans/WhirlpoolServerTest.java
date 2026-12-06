package com.samourai.whirlpool.client.wallet.beans;

import org.bitcoinj.params.MainNetParams;
import org.bitcoinj.params.TestNet3Params;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Each coordinator's network and addresses. The app picks the server for a network (WhirlpoolStateTest) and only ever uses the onion
 * addresses (TorOnlyTest); this pins what those servers are.
 */
class WhirlpoolServerTest {
    @Test
    void eachServerHasTheNetworkItsCoinsAreOn() {
        assertSame(MainNetParams.get(), WhirlpoolServer.MAINNET.getParams());
        assertSame(TestNet3Params.get(), WhirlpoolServer.TESTNET.getParams());
        assertSame(TestNet3Params.get(), WhirlpoolServer.INTEGRATION.getParams());
        assertSame(TestNet3Params.get(), WhirlpoolServer.LOCAL_TESTNET.getParams());
        assertEquals(4, WhirlpoolServer.values().length, "no TESTNET4 coordinator exists (T5 review)");
    }

    @Test
    void theRealCoordinatorsAreOnionServicesOverPlainHttp() {
        for(WhirlpoolServer server : new WhirlpoolServer[] {WhirlpoolServer.MAINNET, WhirlpoolServer.TESTNET, WhirlpoolServer.INTEGRATION}) {
            for(String url : new String[] {server.getServerUrlOnion(), server.getServerUrlOutputReg()}) {
                URI uri = URI.create(url);
                assertEquals("http", uri.getScheme(), url);
                assertTrue(uri.getHost().matches("[a-z2-7]{56}\\.onion"), "a v3 onion: " + url);
            }
            assertTrue(server.getServerUrlClear().startsWith("https://"), server.name());
        }
        //Mainnet registers outputs at a different onion from the one it takes inputs at
        assertNotEquals(WhirlpoolServer.MAINNET.getServerUrlOnion(), WhirlpoolServer.MAINNET.getServerUrlOutputReg());
        //No two networks share a coordinator
        assertNotEquals(WhirlpoolServer.MAINNET.getServerUrlOnion(), WhirlpoolServer.TESTNET.getServerUrlOnion());
    }

    @Test
    void getServerUrlPicksTheOnionOrTheClearAddress() {
        assertEquals(WhirlpoolServer.MAINNET.getServerUrlOnion(), WhirlpoolServer.MAINNET.getServerUrl(true));
        assertEquals(WhirlpoolServer.MAINNET.getServerUrlClear(), WhirlpoolServer.MAINNET.getServerUrl(false));
    }

    @Test
    void findTakesOnlyTheExactName() {
        assertEquals(Optional.of(WhirlpoolServer.MAINNET), WhirlpoolServer.find("MAINNET"));
        assertEquals(Optional.of(WhirlpoolServer.TESTNET), WhirlpoolServer.find("TESTNET"));
        assertEquals(Optional.empty(), WhirlpoolServer.find("mainnet"));
        assertEquals(Optional.empty(), WhirlpoolServer.find("TESTNET4"));
        assertEquals(Optional.empty(), WhirlpoolServer.find("testnet3"));
        assertEquals(Optional.empty(), WhirlpoolServer.find(""));
        assertEquals(Optional.empty(), WhirlpoolServer.find(null));
    }
}
