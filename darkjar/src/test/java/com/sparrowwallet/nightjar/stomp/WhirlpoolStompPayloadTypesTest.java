package com.sparrowwallet.nightjar.stomp;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Lookalike type names that must not resolve. The app's JavaStompClientAllowlistTest pins the exact allowlist and the obvious gadget
 * classes; these are the near-misses: case, whitespace, sub-packages, arrays, unicode and control characters.
 */
class WhirlpoolStompPayloadTypesTest {
    private static final String MESSAGES = "com.samourai.whirlpool.protocol.websocket.messages.";
    private static final String NOTIFICATIONS = "com.samourai.whirlpool.protocol.websocket.notifications.";

    @Test
    void onlyTheExactNameResolves() {
        String good = MESSAGES + "SubscribePoolResponse";
        assertNotNull(WhirlpoolStompPayloadTypes.resolve(good));
        for(String near : List.of(
                good + " ",
                " " + good,
                good + "\n",
                good + "\u0000",
                good.toLowerCase(),
                MESSAGES.toUpperCase() + "SubscribePoolResponse",
                MESSAGES + "subscribePoolResponse",
                MESSAGES + "sub.SubscribePoolResponse",
                MESSAGES + "..SubscribePoolResponse",
                MESSAGES,
                NOTIFICATIONS,
                NOTIFICATIONS + "MixStatusNotification",
                MESSAGES + "MixMessage",
                "[L" + good + ";",
                good + "[]",
                "com.samourai.whirlpool.protocol.websocket.MixMessage",
                MESSAGES + "Subscribe\u0420oolResponse",
                "java.lang.Object",
                "ch.qos.logback.core.db.DriverManagerConnectionSource")) {
            assertNull(WhirlpoolStompPayloadTypes.resolve(near), near);
        }
    }

    @Test
    void everyAllowedTypeIsAConcreteClassInAProtocolPackage() {
        for(Map.Entry<String, Class<?>> entry : WhirlpoolStompPayloadTypes.ALLOWED.entrySet()) {
            Class<?> type = entry.getValue();
            assertTrue(entry.getKey().startsWith(MESSAGES) || entry.getKey().startsWith(NOTIFICATIONS), entry.getKey());
            assertFalse(java.lang.reflect.Modifier.isAbstract(type.getModifiers()), entry.getKey());
            assertFalse(type.isInterface() || type.isEnum() || type.isArray(), entry.getKey());
            assertNull(type.getEnclosingClass(), entry.getKey());
        }
    }

    @Test
    void aLoggedTypeIsPrintableAndBounded() {
        assertEquals("a?b?c", WhirlpoolStompPayloadTypes.describeType("a\nb\u0000c"));
        assertEquals("caf?", WhirlpoolStompPayloadTypes.describeType("caf\u00e9"));
        assertEquals(128 + 3, WhirlpoolStompPayloadTypes.describeType("x".repeat(10_000)).length());
        assertEquals("x".repeat(128), WhirlpoolStompPayloadTypes.describeType("x".repeat(128)), "exactly the limit is not cut");
    }
}
