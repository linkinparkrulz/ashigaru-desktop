package com.sparrowwallet.sparrow.swap;

import com.google.gson.Gson;
import com.sparrowwallet.sparrow.net.ProxiedHttp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The market XMR/BTC price, to compare maker offers against and chart the last day. Fetched only
 * through Tor: Ashigaru's web client goes direct when Tor is down, and swap users should not leak
 * that they are looking at Monero. CoinGecko first; Kraken when CoinGecko refuses Tor, as it often
 * does.
 */
public final class XmrPrice {
    private static final Logger log = LoggerFactory.getLogger(XmrPrice.class);

    private static final Map<String, String> HEADERS = Map.of(
            "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            "Accept", "application/json");
    private static final Gson GSON = new Gson();
    private static final int CONNECT_TIMEOUT_MILLIS = 30_000;
    private static final int READ_TIMEOUT_MILLIS = 30_000;
    /** A day of CoinGecko points or Kraken candles is tens of KiB; anything near this is not a price answer */
    private static final long MAX_BODY_BYTES = 4L * 1024 * 1024;

    /** BTC for one XMR now, and over the last day as (epoch millis, BTC per XMR) points, oldest first */
    public record Snapshot(double btcPerXmr, List<double[]> history, String source) {}

    private XmrPrice() {}

    /** Blocks; call off the JavaFX thread */
    public static Snapshot fetch() throws Exception {
        //One request per connection straight through the proxy that was checked, never the shared client, whose proxy can change or go while
        //this runs: a request that cannot reach that proxy fails, and does not go out directly. ProxiedHttp hands the host name to Tor and
        //starts no client of its own (no Jetty client per fetch).
        //One look at Tor gives both the proxy and whether it is Ashigaru's own; any other proxy must be shown to be Tor (TorRoute)
        TorRoute.Route route = TorRoute.current();
        requireTor(route == null ? null : route.proxy());
        requireTorExit(TorRoute.isTor(route));
        Proxy proxy = ProxiedHttp.socks(route.proxy());
        try {
            return fromCoinGecko(proxy);
        } catch(Exception e) {
            log.info("CoinGecko XMR price unavailable, trying Kraken: " + e.getMessage());
        }
        return fromKraken(proxy);
    }

    private static <T> T getJson(Proxy proxy, String url, Class<T> type) throws IOException {
        try(ProxiedHttp.Response response = ProxiedHttp.request("GET", new URL(url), HEADERS, null, proxy, null,
                CONNECT_TIMEOUT_MILLIS, READ_TIMEOUT_MILLIS, MAX_BODY_BYTES)) {
            if(response.status() != 200) {
                throw new IOException("HTTP " + response.status() + " from " + new URL(url).getHost());
            }
            T parsed = GSON.fromJson(response.bodyText(), type);
            if(parsed == null) {
                throw new IOException("Empty answer from " + new URL(url).getHost());
            }
            return parsed;
        } catch(com.google.gson.JsonParseException e) {
            throw new IOException("Unreadable answer from " + new URL(url).getHost(), e);
        }
    }

    /** A configured proxy that is not shown to be Tor is refused, not trusted */
    static void requireTorExit(boolean exitsThroughTor) {
        if(!exitsThroughTor) {
            throw new IllegalStateException("The XMR price is only fetched through Tor: the proxy in Settings is not marked as Tor, or did not answer through Tor");
        }
    }

    /** The price is never fetched without Tor: a client with no Tor proxy is refused */
    static void requireTor(com.google.common.net.HostAndPort clientTorProxy) {
        if(clientTorProxy == null) {
            throw new IllegalStateException("The XMR price is only fetched through Tor");
        }
    }

    private static Snapshot fromCoinGecko(Proxy proxy) throws Exception {
        CoinGeckoChart chart = getJson(proxy, "https://api.coingecko.com/api/v3/coins/monero/market_chart?vs_currency=btc&days=1",
                CoinGeckoChart.class);
        List<double[]> history = new ArrayList<>();
        for(List<Number> point : chart.prices) {
            if(point.size() >= 2) {
                history.add(new double[] {point.get(0).doubleValue(), point.get(1).doubleValue()});
            }
        }
        return snapshot(history, "CoinGecko");
    }

    @SuppressWarnings("unchecked")
    private static Snapshot fromKraken(Proxy proxy) throws Exception {
        KrakenOhlc ohlc = getJson(proxy, "https://api.kraken.com/0/public/OHLC?pair=XMRXBT&interval=15", KrakenOhlc.class);
        if(ohlc.error != null && !ohlc.error.isEmpty()) {
            throw new IllegalStateException("Kraken: " + ohlc.error);
        }
        List<double[]> history = new ArrayList<>();
        long dayAgo = System.currentTimeMillis() - 24L * 60 * 60 * 1000;
        for(Map.Entry<String, Object> entry : ohlc.result.entrySet()) {
            if(!(entry.getValue() instanceof List<?> rows)) {
                continue;
            }
            //[time, open, high, low, close, vwap, volume, count]
            for(Object row : rows) {
                List<Object> fields = (List<Object>)row;
                double time = Double.parseDouble(String.valueOf(fields.get(0))) * 1000;
                if(time >= dayAgo) {
                    history.add(new double[] {time, Double.parseDouble(String.valueOf(fields.get(4)))});
                }
            }
        }
        return snapshot(history, "Kraken");
    }

    private static Snapshot snapshot(List<double[]> history, String source) {
        if(history.isEmpty()) {
            throw new IllegalStateException(source + " returned no prices");
        }
        return new Snapshot(history.get(history.size() - 1)[1], history, source);
    }

    /**
     * How much better (positive) or worse an offer is than the market, in percent. Makers quote the
     * BTC price of one XMR, so a lower price is better for the taker.
     */
    public static double offerVersusMarket(long offerSatsPerXmr, double marketBtcPerXmr) {
        double offer = offerSatsPerXmr / 100_000_000d;
        return (marketBtcPerXmr - offer) / marketBtcPerXmr * 100;
    }

    private static class CoinGeckoChart {
        public List<List<Number>> prices = new ArrayList<>();
    }

    private static class KrakenOhlc {
        public List<String> error;
        public Map<String, Object> result = Map.of();
    }
}
