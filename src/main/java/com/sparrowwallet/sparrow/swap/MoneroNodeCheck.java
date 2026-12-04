package com.sparrowwallet.sparrow.swap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Asks Monero nodes for their block height through Tor, from Settings → Swaps, without the swap engine. The engine runs only while the
 * Swaps screen is open or a swap is under way, and "Check nodes" used to need it, so from Settings it answered "Turn swaps on first" even
 * with swaps on. This asks each node's RPC for /get_height over Tor, the way the engine reaches them, and reports in the engine's form:
 * one entry per node, {"node", "ok", "height"} or {"node", "ok": false, "error"}.
 */
public final class MoneroNodeCheck {
    /** As the engine's own check */
    static final long TIMEOUT_SECONDS = 60;

    /** A GET through Tor, returning the body */
    public interface Fetch {
        String get(String url) throws Exception;
    }

    private MoneroNodeCheck() {}

    /** Every node at once, each with its own minute; returns when all have answered or run out of time */
    public static JsonArray check(List<String> nodes, Fetch fetch) {
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(nodes.size(), 8)), runnable -> {
            Thread thread = new Thread(runnable, "MoneroNodeCheck");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<CompletableFuture<JsonObject>> asked = new ArrayList<>();
            for(String node : nodes) {
                asked.add(CompletableFuture.supplyAsync(() -> ask(node, fetch), pool)
                        .completeOnTimeout(failed(node, "No answer within " + TIMEOUT_SECONDS + " seconds"), TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
            JsonArray results = new JsonArray();
            asked.forEach(future -> results.add(future.join()));
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    static JsonObject ask(String node, Fetch fetch) {
        try {
            long height = height(fetch.get(url(node)));
            JsonObject result = new JsonObject();
            result.addProperty("node", node);
            result.addProperty("ok", true);
            result.addProperty("height", height);
            return result;
        } catch(Exception e) {
            Throwable cause = e.getCause() != null && e.getMessage() == null ? e.getCause() : e;
            return failed(node, cause instanceof TimeoutException ? "No answer within " + TIMEOUT_SECONDS + " seconds"
                    : cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage());
        }
    }

    /** A node is host:port; its RPC answers over plain HTTP, which Tor carries (an onion address is encrypted end to end) */
    static String url(String node) {
        return "http://" + node.trim() + "/get_height";
    }

    /** The height from a /get_height answer: {"height": 3312345, "status": "OK", ...} */
    static long height(String body) {
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(body == null ? "" : body);
        } catch(RuntimeException e) {
            throw new IllegalStateException("Not a Monero node's answer");
        }
        if(parsed == null || !parsed.isJsonObject() || !parsed.getAsJsonObject().has("height")) {
            throw new IllegalStateException("Not a Monero node's answer");
        }
        JsonObject answer = parsed.getAsJsonObject();
        if(answer.has("status") && !"OK".equals(answer.get("status").getAsString())) {
            throw new IllegalStateException("The node answered: " + answer.get("status").getAsString());
        }
        return answer.get("height").getAsLong();
    }

    private static JsonObject failed(String node, String error) {
        JsonObject result = new JsonObject();
        result.addProperty("node", node);
        result.addProperty("ok", false);
        result.addProperty("error", error);
        return result;
    }
}
