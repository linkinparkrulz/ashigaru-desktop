package com.sparrowwallet.sparrow.net;

import com.google.common.net.HostAndPort;
import com.sparrowwallet.sparrow.Mode;
import com.sparrowwallet.sparrow.paynym.PayNymService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** AD-28: Whirlpool statistics, fee rates and the PayNym directory never go out directly, and nothing goes out offline */
class TorOnlyTest {
    private static final HostAndPort TOR = HostAndPort.fromParts("127.0.0.1", 9050);

    @Test
    void offlineOrWithoutATorProxyNothingIsFetched() {
        assertNotNull(TorOnly.refusal(Mode.OFFLINE, TOR), "offline, even with Tor running");
        assertNotNull(TorOnly.refusal(Mode.ONLINE, null), "no Tor proxy (starting or gone) is a refusal, not a direct connection");
        assertNotNull(TorOnly.refusal(null, null));
        assertNull(TorOnly.refusal(Mode.ONLINE, TOR));
        assertNull(TorOnly.refusal(null, TOR));
    }

    @Test
    void theServicesAreOnlyReachedAtTheirOnionAddresses() {
        assertTrue(PayNymService.HOST_URL.matches("http://[a-z2-7]{56}\\.onion"), PayNymService.HOST_URL);
        assertTrue(com.sparrowwallet.sparrow.gui.StatsControllerAccess.apiBase().matches("http://[a-z2-7]{56}\\.onion/api"));
    }

    @Test
    void withoutTorTheFeeRateSourceAddsNothingAndConnectsNowhere() {
        //No Tor in a test run: the refusal comes before any request, and the server's own estimates are kept
        assertEquals(Map.of(), FeeRatesSource.MEMPOOL_SPACE.getBlockTargetFeeRates(Map.of(1, 5.0, 6, 3.0)));
        assertEquals(Map.of(), FeeRatesSource.BITCOINFEES_EARN_COM.getBlockTargetFeeRates(Map.of(1, 5.0)));
    }

    //T2: the remaining services that could go out directly

    @Test
    void whirlpoolOnlyUsesItsOnionCoordinatorAndRefusesWithoutTor() throws Exception {
        com.sparrowwallet.sparrow.whirlpool.Whirlpool.TorRequiredHttpClientService noTor = new com.sparrowwallet.sparrow.whirlpool.Whirlpool.TorRequiredHttpClientService(null, 1000);
        for(com.samourai.http.client.HttpUsage usage : com.samourai.http.client.HttpUsage.values()) {
            //Handed out (the Whirlpool engine is built before Tor is up), but every request and websocket is refused
            com.sparrowwallet.nightjar.http.JavaHttpClient client = noTor.getHttpClient(usage);
            assertTrue(client instanceof com.sparrowwallet.nightjar.http.RefusingHttpClient, usage.toString());
            java.io.IOException refused = assertThrows(java.io.IOException.class, client::connect, usage.toString());
            assertTrue(refused.getMessage().contains("Tor"), refused.getMessage());
            Exception get = assertThrows(Exception.class, () -> client.getJson("http://example.com/", String.class, null));
            assertNotNull(get);
            assertThrows(Exception.class, () -> client.postString("http://example.com/", null, "text/plain", "x"));
            assertThrows(Exception.class, () -> client.getBytes("http://example.com/", null));
        }
        com.sparrowwallet.sparrow.whirlpool.Whirlpool.TorRequiredHttpClientService withTor = new com.sparrowwallet.sparrow.whirlpool.Whirlpool.TorRequiredHttpClientService(TOR, 1000);
        try {
            assertNotNull(withTor.getHttpClient(com.samourai.http.client.HttpUsage.values()[0]), "a client through the proxy (nothing is sent until a request)");
        } finally {
            withTor.shutdown();
        }
        //The clearnet coordinator is never chosen
        String source = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/sparrowwallet/sparrow/whirlpool/Whirlpool.java"));
        assertFalse(source.contains("getServerUrl(") || source.contains("getServerUrlClear("), "Whirlpool picks only the onion URL");
    }

    @Test
    void whirlpoolLosingItsTorProxyRefusesEveryRequestAndKeepsTheOnionCoordinator() throws Exception {
        //T2: setTorProxy(null), as when Tor stops, must not fall back to direct requests or to the clearnet coordinator
        com.sparrowwallet.sparrow.whirlpool.Whirlpool whirlpool = new com.sparrowwallet.sparrow.whirlpool.Whirlpool(com.sparrowwallet.drongo.Network.MAINNET, TOR);
        whirlpool.setTorProxy(null);
        Object serverApi = serverApi(whirlpool);
        String url = (String)field(serverApi, "urlServer");
        assertEquals(com.samourai.whirlpool.client.wallet.beans.WhirlpoolServer.MAINNET.getServerUrlOnion(), url);
        assertEquals(com.samourai.whirlpool.client.wallet.beans.WhirlpoolServer.MAINNET.getServerUrlOutputReg(), field(serverApi, "urlServerOutputReg"));
        for(String client : new String[] {"httpClientRest", "httpClientRegOutput"}) {
            Object http = field(serverApi, client);
            assertTrue(http instanceof com.sparrowwallet.nightjar.http.RefusingHttpClient, client);
        }
        java.io.IOException refused = assertThrows(java.io.IOException.class, ((com.samourai.whirlpool.client.whirlpool.ServerApi)serverApi)::fetchPools);
        assertEquals(com.sparrowwallet.sparrow.whirlpool.Whirlpool.TorRequiredHttpClientService.NO_TOR, refused.getMessage());

        //And back through Tor once a proxy is set again: real clients, still the onion
        whirlpool.setTorProxy(TOR);
        Object again = serverApi(whirlpool);
        assertEquals(com.samourai.whirlpool.client.wallet.beans.WhirlpoolServer.MAINNET.getServerUrlOnion(), field(again, "urlServer"));
        assertFalse(field(again, "httpClientRest") instanceof com.sparrowwallet.nightjar.http.RefusingHttpClient);
        whirlpool.setTorProxy(null);
    }

    private static Object serverApi(com.sparrowwallet.sparrow.whirlpool.Whirlpool whirlpool) throws Exception {
        Object config = field(whirlpool, "config");
        return config.getClass().getMethod("getServerApi").invoke(config);
    }

    private static Object field(Object target, String name) throws Exception {
        for(Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch(NoSuchFieldException e) {
                //look in the superclass
            }
        }
        throw new NoSuchFieldException(name);
    }

    @Test
    void exchangeRatesWithoutTorAreNotRequested() throws Exception {
        //No Tor in a test run: nothing is fetched and nothing is returned
        for(ExchangeSource source : new ExchangeSource[] {ExchangeSource.COINBASE, ExchangeSource.COINGECKO}) {
            assertNull(source.getExchangeRate(java.util.Currency.getInstance("USD")), source.toString());
            assertEquals(Map.of(), source.getHistoricalExchangeRates(java.util.Currency.getInstance("USD"), new java.util.Date(0), new java.util.Date(86_400_000L)), source.toString());
        }
        //Every request site in ExchangeSource is preceded by the refusal: two per source
        String text = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/sparrowwallet/sparrow/net/ExchangeSource.java"));
        assertEquals(4, text.split("TorOnly\\.refusal\\(\\)", -1).length - 1);
        assertEquals(4, text.split("httpClientService\\.requestJson\\(", -1).length - 1);
    }

    @Test
    void aTransactionIsNotBroadcastToAThirdPartyWithoutTor() {
        for(BroadcastSource source : BroadcastSource.values()) {
            BroadcastSource.BroadcastException refused = assertThrows(BroadcastSource.BroadcastException.class, () -> source.postTransactionData("00"), source.toString());
            assertTrue(refused.getMessage().startsWith("Not broadcast"), refused.getMessage());
        }
    }

    @Test
    void dojoBayIsNotFetchedWithoutTor() {
        java.io.IOException refused = assertThrows(java.io.IOException.class, () -> com.sparrowwallet.sparrow.net.dojo.DojoBayDirectory.fetch(null));
        assertTrue(refused.getMessage().startsWith("Dojo Bay not fetched"), refused.getMessage());
    }

    private static String lnurl(String url) {
        byte[] data = url.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] fiveBit = com.sparrowwallet.drongo.protocol.Bech32.convertBits(data, 0, data.length, 8, 5, true);
        return "lightning:" + com.sparrowwallet.drongo.protocol.Bech32.encode("lnurl", com.sparrowwallet.drongo.protocol.Bech32.Encoding.BECH32, fiveBit);
    }

    @Test
    void loginCallbacksMustBeHttpsUnlessOnion() throws Exception {
        String k1 = "00".repeat(32);
        assertThrows(IllegalArgumentException.class, () -> new LnurlAuth(new java.net.URI(lnurl("http://example.com/login?tag=login&k1=" + k1))));
        assertEquals("example.com", new LnurlAuth(new java.net.URI(lnurl("https://example.com/login?tag=login&k1=" + k1))).getDomain());
        assertNotNull(new LnurlAuth(new java.net.URI(lnurl("http://" + "a".repeat(56) + ".onion/login?tag=login&k1=" + k1))));

        assertThrows(IllegalArgumentException.class, () -> new Auth47(new java.net.URI("auth47://nonce?c=http://example.com/cb&r=x")));
        assertEquals("example.com", new Auth47(new java.net.URI("auth47://nonce?c=https://example.com/cb&r=x")).getCallback().getHost());
        assertNotNull(new Auth47(new java.net.URI("auth47://nonce?c=http://" + "a".repeat(56) + ".onion/cb&r=x")));
        assertThrows(IllegalArgumentException.class, () -> new Auth47(new java.net.URI("auth47://nonce?c=ftp://example.com/cb&r=x")));
    }

    @Test
    void theLnurlCallbackWithItsSignatureIsNotLogged() throws Exception {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/sparrowwallet/sparrow/net/LnurlAuth.java"));
        assertFalse(source.contains("\"Received from \" + callback + "), "the callback url carries sig and key");
    }
}
