package com.sparrowwallet.sparrow.swap;

import com.sparrowwallet.sparrow.net.ProxiedHttp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.Proxy;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The market XMR/BTC price, to compare maker offers against. Fetched only through Tor, and only from
 * ChartXMR's onion {@code /lite} page: Ashigaru's web client goes direct when Tor is down, and swap
 * users should not leak that they are looking at Monero. There is no clearnet price source. A failed
 * fetch stays failed.
 *
 * <p>{@code /lite} is an HTML page, not JSON. The price in use is the figure in the top of the page
 * that is given in BTC (the peer-to-peer average, for example {@code 0.007206 BTC} beside the dollar
 * price). The chart under it is a dollar SVG and is not read. Other BTC figures further down the page
 * are single sources, not the average, and are not read either.
 */
public final class XmrPrice {
    private static final Logger log = LoggerFactory.getLogger(XmrPrice.class);

    /** ChartXMR's no-JS page. HTTP to the onion only: Tor authenticates the address, and nothing else is asked */
    static final String LITE_URL = "http://q4mjodfg6bbq4rvm4n6qcxttpqbgyrrbretqaezgn75in55uztqidgad.onion/lite";
    static final String SOURCE = "ChartXMR";
    /** Further than this from the median maker quote, the reading is not used to label or hide offers */
    public static final double MAX_OFF_MAKERS = 0.20;
    /** Shown in place of the market line when {@link #trusted} refuses the reading */
    public static final String TOO_FAR_FROM_MAKERS = "Market price unavailable: it is more than 20% from the makers' prices.";

    private static final Map<String, String> HEADERS = Map.of(
            "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36",
            "Accept", "text/html");
    private static final int CONNECT_TIMEOUT_MILLIS = 30_000;
    private static final int READ_TIMEOUT_MILLIS = 30_000;
    /** The /lite page is tens of KiB of HTML. Anything near this is not that page */
    private static final long MAX_BODY_BYTES = 1024L * 1024;
    private static final Pattern BTC_PRICE = Pattern.compile("(?<![0-9.])([0-9]+(?:\\.[0-9]+)?)\\s*BTC");

    /** BTC for one XMR now. {@code history} is that one reading as (epoch millis, BTC per XMR): /lite does not give a BTC series */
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
        return fromChartXmr(proxy);
    }

    private static Snapshot fromChartXmr(Proxy proxy) throws IOException {
        log.info("Requesting the XMR price from ChartXMR over Tor");
        return parseLite(getText(proxy, LITE_URL));
    }

    private static String getText(Proxy proxy, String url) throws IOException {
        //Redirects are not followed: a redirect off this onion would be a clearnet fetch, and the price is only read from this page
        try(ProxiedHttp.Response response = ProxiedHttp.request("GET", new URL(url), HEADERS, null, proxy, null,
                CONNECT_TIMEOUT_MILLIS, READ_TIMEOUT_MILLIS, MAX_BODY_BYTES, null, false)) {
            if(response.status() != 200) {
                throw new IOException("HTTP " + response.status() + " from " + new URL(url).getHost());
            }
            String body = response.bodyText();
            if(body == null || body.isBlank()) {
                throw new IOException("Empty answer from " + new URL(url).getHost());
            }
            return body;
        }
    }

    /**
     * The BTC price from a {@code /lite} page. The number read is the one in the top price, before the
     * range links: that is the average. A BTC figure in the source table is a single venue and is left out.
     */
    static Snapshot parseLite(String html) {
        if(html == null) {
            throw new IllegalStateException("ChartXMR returned no BTC price");
        }
        int start = indexOfClass(html, "top-price");
        int end = indexOfClass(html, "bar-nav");
        if(start < 0 || end <= start) {
            throw new IllegalStateException("ChartXMR returned no BTC price");
        }
        String top = html.substring(start, end)
                .replace("&nbsp;", " ")
                .replace("&#160;", " ")
                .replace("&#xa0;", " ")
                .replace("&#xA0;", " ");
        Matcher matcher = BTC_PRICE.matcher(top);
        if(!matcher.find()) {
            throw new IllegalStateException("ChartXMR returned no BTC price");
        }
        double btcPerXmr;
        try {
            btcPerXmr = Double.parseDouble(matcher.group(1));
        } catch(NumberFormatException e) {
            throw new IllegalStateException("ChartXMR returned no BTC price");
        }
        if(!(btcPerXmr > 0) || Double.isInfinite(btcPerXmr)) {
            throw new IllegalStateException("ChartXMR returned no BTC price");
        }
        long now = System.currentTimeMillis();
        return new Snapshot(btcPerXmr, List.of(new double[] {now, btcPerXmr}), SOURCE);
    }

    /** The first {@code class="name"} or {@code class="name }, or -1 */
    private static int indexOfClass(String html, String className) {
        int exact = html.indexOf("class=\"" + className + "\"");
        if(exact >= 0) {
            return exact;
        }
        return html.indexOf("class=\"" + className + " ");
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

    /**
     * The market price to compare offers with, or null when it should be shown as unavailable. With no positive maker
     * price there is nothing to check, so the reading stands. Otherwise a reading more than {@link #MAX_OFF_MAKERS} from
     * the median of the makers' prices (sats per XMR, the same unit as an offer) is refused: a shifted page or a bad
     * reading must not hide honest offers or leave a fake one looking fair.
     */
    public static Double trusted(double marketBtcPerXmr, Collection<Long> makerPriceSats) {
        if(!(marketBtcPerXmr > 0) || Double.isInfinite(marketBtcPerXmr)) {
            return null;
        }
        List<Double> makers = new ArrayList<>();
        if(makerPriceSats != null) {
            for(Long sats : makerPriceSats) {
                if(sats != null && sats > 0) {
                    makers.add(sats / 100_000_000d);
                }
            }
        }
        if(makers.isEmpty()) {
            return marketBtcPerXmr;
        }
        Collections.sort(makers);
        double median = median(makers);
        if(!(median > 0) || Double.isInfinite(median)) {
            return null;
        }
        //A hair past the bound from rounding still counts as 20%. Anything clearly further is refused.
        double ratio = marketBtcPerXmr / median;
        if(ratio < 1 - MAX_OFF_MAKERS - 1e-9 || ratio > 1 + MAX_OFF_MAKERS + 1e-9) {
            return null;
        }
        return marketBtcPerXmr;
    }

    private static double median(List<Double> sorted) {
        int mid = sorted.size() / 2;
        if(sorted.size() % 2 == 1) {
            return sorted.get(mid);
        }
        return (sorted.get(mid - 1) + sorted.get(mid)) / 2d;
    }

    /**
     * How much better (positive) or worse an offer is than the market, in percent. Makers quote the
     * BTC price of one XMR, so a lower price is better for the taker.
     */
    public static double offerVersusMarket(long offerSatsPerXmr, double marketBtcPerXmr) {
        double offer = offerSatsPerXmr / 100_000_000d;
        return (marketBtcPerXmr - offer) / marketBtcPerXmr * 100;
    }
}
