package com.sparrowwallet.sparrow.swap;

import org.junit.jupiter.api.Test;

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
    void aPageWithNoHeadlineBtcPriceIsRefused() {
        String dollarsOnly = "<div class=\"top-price\"><span class=\"big-p\">$346.33</span></div><div class=\"bar-nav\"></div>"
                + "<td class=\"num\">0.007236 BTC</td>";
        assertThrows(IllegalStateException.class, () -> XmrPrice.parseLite(dollarsOnly));
        assertThrows(IllegalStateException.class, () -> XmrPrice.parseLite(null));
        assertThrows(IllegalStateException.class, () -> XmrPrice.parseLite("<div class=\"top-price\">0 BTC</div><div class=\"bar-nav\">"));
    }
}
