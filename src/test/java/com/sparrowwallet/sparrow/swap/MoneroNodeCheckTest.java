package com.sparrowwallet.sparrow.swap;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MoneroNodeCheckTest {
    private static final String ONION = "cakexmrl7bonq7ovjka5kuwuyd3f7qnkz6z6s6dmsy3uckwra7bvggyd.onion:18081";

    @Test
    void asksEachNodeForItsHeightOverHttp() {
        assertEquals("http://" + ONION + "/get_height", MoneroNodeCheck.url(ONION));
        assertEquals(3312345, MoneroNodeCheck.height("{\"hash\":\"ab\",\"height\":3312345,\"status\":\"OK\",\"untrusted\":false}"));
    }

    @Test
    void reportsInTheEnginesForm() {
        JsonArray results = MoneroNodeCheck.check(List.of(ONION, "dead.onion:18089", "odd.onion:18081"), url -> {
            if(url.contains("dead")) {
                throw new java.io.IOException("Connection refused");
            }
            if(url.contains("odd")) {
                return "<html>not a node</html>";
            }
            return "{\"height\":3312345,\"status\":\"OK\"}";
        });
        assertEquals(3, results.size());
        JsonObject up = results.get(0).getAsJsonObject();
        assertEquals(ONION, up.get("node").getAsString());
        assertTrue(up.get("ok").getAsBoolean());
        assertEquals(3312345, up.get("height").getAsLong());
        JsonObject dead = results.get(1).getAsJsonObject();
        assertFalse(dead.get("ok").getAsBoolean());
        assertEquals("Connection refused", dead.get("error").getAsString());
        assertFalse(results.get(2).getAsJsonObject().get("ok").getAsBoolean(), "a web page is not a node's answer");
        assertEquals(List.of("dead.onion:18089: Connection refused", "odd.onion:18081: Not a Monero node's answer"),
                SwapService.unreachable(results));
    }

    @Test
    void aNodeThatIsBusySaysSo() {
        assertThrows(IllegalStateException.class, () -> MoneroNodeCheck.height("{\"height\":1,\"status\":\"BUSY\"}"));
    }
}
