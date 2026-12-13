package com.sparrowwallet.sparrow.swap;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class XmrPriceTest {
    @Test
    void cheaperOfferIsBetterThanMarket() {
        //Market 0.004 BTC per XMR; an offer at 396,000 sats per XMR is 1% cheaper
        assertEquals(1.0, XmrPrice.offerVersusMarket(396_000, 0.004), 1e-9);
        assertEquals(-2.5, XmrPrice.offerVersusMarket(410_000, 0.004), 1e-9);
    }

    @Test
    void aClientWithNoTorProxyNeverFetchesThePrice() {
        assertThrows(IllegalStateException.class, () -> XmrPrice.requireTor(null));
        XmrPrice.requireTor(com.google.common.net.HostAndPort.fromParts("127.0.0.1", 9050));
    }

    @Test
    void aConfiguredProxyThatIsNotShownToBeTorIsRefused() {
        assertThrows(IllegalStateException.class, () -> XmrPrice.requireTorExit(false));
        XmrPrice.requireTorExit(true);
    }

    @Test
    void thePriceComesOnlyFromTheChartXmrOnion() {
        assertEquals("http://q4mjodfg6bbq4rvm4n6qcxttpqbgyrrbretqaezgn75in55uztqidgad.onion/lite", XmrPrice.LITE_URL);
        assertTrue(XmrPrice.LITE_URL.startsWith("http://"));
        assertTrue(XmrPrice.LITE_URL.contains(".onion/lite"));
        assertFalse(XmrPrice.LITE_URL.contains("coingecko"));
        assertFalse(XmrPrice.LITE_URL.contains("kraken"));
    }

    @Test
    void theLitePageHeadlineBtcPriceIsTheMarket() {
        //The markup ChartXMR's /lite page returned: the average is the BTC figure in the top price.
        //The table's BTC figures are single sources and must not be used.
        String html = """
                <div class="top-price">
                  <div><span class="big-p">$346.33</span><span class="sub-p">0.007206 BTC</span></div>
                  <div class="status"><span class="dot"></span><span class="">Live · Updated 10s ago</span></div>
                </div>
                <div class="bar-nav"><a href="/lite" class="pill active">USD</a><a href="/lite/btc" class="pill">BTC</a></div>
                <table class="vtable"><tbody><tr><td><strong>Bisq</strong></td><td class="num">$348.45<small>0.007236 BTC · +0.61%</small></td></tr>
                <tr><td><strong>Eigenwallet</strong></td><td class="num">$349.77<small>0.007264 BTC · +0.99%</small></td></tr></tbody></table>
                """;
        XmrPrice.Snapshot price = XmrPrice.parseLite(html);
        assertEquals(0.007206, price.btcPerXmr(), 1e-12);
        assertEquals("ChartXMR", price.source());
        assertEquals(1, price.history().size());
        assertEquals(0.007206, price.history().get(0)[1], 1e-12);
    }

    @Test
    void aNonBreakingSpaceBeforeBtcStillReads() {
        String html = "<div class=\"top-price\"><span class=\"sub-p\">0.004100&nbsp;BTC</span></div><div class=\"bar-nav\"></div>";
        assertEquals(0.004100, XmrPrice.parseLite(html).btcPerXmr(), 1e-12);
    }

    @Test
    void aMarketMoreThanTwentyPercentFromTheMakersIsUnavailable() {
        //400,000 sats is 0.004 BTC per XMR. Exactly 20% either way still stands; further is refused.
        long quote = 400_000L;
        double median = quote / 100_000_000d;
        assertEquals(median * 1.2, XmrPrice.trusted(median * 1.2, List.of(quote)));
        assertEquals(median * 0.8, XmrPrice.trusted(median * 0.8, List.of(quote)));
        assertNull(XmrPrice.trusted(median * 1.2 * 1.001, List.of(quote)));
        assertNull(XmrPrice.trusted(median * 0.8 * 0.999, List.of(quote)));
        //A dollar figure mis-read as BTC (the /lite headline's other number) is nowhere near the makers
        assertNull(XmrPrice.trusted(346.33, List.of(quote, 410_000L, 390_000L)));
    }

    @Test
    void theMedianOfTheMakerQuotesIsWhatTheMarketIsCheckedAgainst() {
        //300,000 and 500,000 sats: the median is 0.004, not either quote. 0.0048 is 20% over that median.
        double median = 0.004;
        assertEquals(median, XmrPrice.trusted(median, List.of(500_000L, 300_000L)));
        assertNull(XmrPrice.trusted(median * 1.25, List.of(500_000L, 300_000L)));
        //No positive maker price, so there is nothing to disagree with
        assertEquals(0.007206, XmrPrice.trusted(0.007206, List.of()));
        assertEquals(0.007206, XmrPrice.trusted(0.007206, List.of(0L, -1L)));
        assertNull(XmrPrice.trusted(0, List.of(400_000L)));
        assertNull(XmrPrice.trusted(Double.NaN, List.of(400_000L)));
    }

    @Test
    void aPageWithNoHeadlineBtcPriceIsRefused() {
        String dollarsOnly = "<div class=\"top-price\"><span class=\"big-p\">$346.33</span></div><div class=\"bar-nav\"></div>"
                + "<td class=\"num\">0.007236 BTC</td>";
        assertThrows(IllegalStateException.class, () -> XmrPrice.parseLite(dollarsOnly));
        assertThrows(IllegalStateException.class, () -> XmrPrice.parseLite(null));
        assertThrows(IllegalStateException.class, () -> XmrPrice.parseLite("<div class=\"top-price\">0 BTC</div><div class=\"bar-nav\">"));
    }
}
