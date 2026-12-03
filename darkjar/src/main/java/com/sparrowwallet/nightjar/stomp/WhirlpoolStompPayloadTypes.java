package com.sparrowwallet.nightjar.stomp;

import com.samourai.whirlpool.protocol.websocket.messages.ConfirmInputRequest;
import com.samourai.whirlpool.protocol.websocket.messages.ConfirmInputResponse;
import com.samourai.whirlpool.protocol.websocket.messages.ErrorResponse;
import com.samourai.whirlpool.protocol.websocket.messages.RegisterInputRequest;
import com.samourai.whirlpool.protocol.websocket.messages.RevealOutputRequest;
import com.samourai.whirlpool.protocol.websocket.messages.SigningRequest;
import com.samourai.whirlpool.protocol.websocket.messages.SubscribePoolResponse;
import com.samourai.whirlpool.protocol.websocket.notifications.ConfirmInputMixStatusNotification;
import com.samourai.whirlpool.protocol.websocket.notifications.FailMixStatusNotification;
import com.samourai.whirlpool.protocol.websocket.notifications.RegisterOutputMixStatusNotification;
import com.samourai.whirlpool.protocol.websocket.notifications.RevealOutputMixStatusNotification;
import com.samourai.whirlpool.protocol.websocket.notifications.SigningMixStatusNotification;
import com.samourai.whirlpool.protocol.websocket.notifications.SuccessMixStatusNotification;

import java.util.Map;

import static java.util.Map.entry;

/**
 * Allowlist of STOMP payload types the coordinator may name in
 * {@code WhirlpoolProtocol.HEADER_MESSAGE_TYPE}.
 * <p>
 * Enumerated from the protocol sources on the classpath:
 * {@code darkjar/src/main/java/com/samourai/whirlpool/protocol/websocket/messages}
 * and {@code .../notifications}. Abstract types ({@code MixStatusNotification})
 * and the {@code MixStatus} enum are omitted because they are not instantiable
 * wire messages. Types are referenced by class literal so this class never calls
 * {@code Class.forName} on a coordinator-supplied name.
 */
public final class WhirlpoolStompPayloadTypes {
    private static final String MESSAGES_PREFIX = "com.samourai.whirlpool.protocol.websocket.messages.";
    private static final String NOTIFICATIONS_PREFIX = "com.samourai.whirlpool.protocol.websocket.notifications.";
    private static final int LOG_TYPE_MAX_CHARS = 128;

    public static final Map<String, Class<?>> ALLOWED = Map.ofEntries(
            entry(ConfirmInputRequest.class.getName(), ConfirmInputRequest.class),
            entry(ConfirmInputResponse.class.getName(), ConfirmInputResponse.class),
            entry(ErrorResponse.class.getName(), ErrorResponse.class),
            entry(RegisterInputRequest.class.getName(), RegisterInputRequest.class),
            entry(RevealOutputRequest.class.getName(), RevealOutputRequest.class),
            entry(SigningRequest.class.getName(), SigningRequest.class),
            entry(SubscribePoolResponse.class.getName(), SubscribePoolResponse.class),
            entry(ConfirmInputMixStatusNotification.class.getName(), ConfirmInputMixStatusNotification.class),
            entry(FailMixStatusNotification.class.getName(), FailMixStatusNotification.class),
            entry(RegisterOutputMixStatusNotification.class.getName(), RegisterOutputMixStatusNotification.class),
            entry(RevealOutputMixStatusNotification.class.getName(), RevealOutputMixStatusNotification.class),
            entry(SigningMixStatusNotification.class.getName(), SigningMixStatusNotification.class),
            entry(SuccessMixStatusNotification.class.getName(), SuccessMixStatusNotification.class)
    );

    private WhirlpoolStompPayloadTypes() {
    }

    /**
     * Returns the allowlisted class for {@code messageType}, or {@code null} if
     * the name is missing, nested ({@code $}), outside the protocol packages, or
     * otherwise unknown. Does not load or initialize any class named by the
     * argument.
     */
    public static Class<?> resolve(String messageType) {
        if (messageType == null || messageType.isEmpty()) {
            return null;
        }
        if (messageType.indexOf('$') >= 0) {
            return null;
        }
        if (!messageType.startsWith(MESSAGES_PREFIX) && !messageType.startsWith(NOTIFICATIONS_PREFIX)) {
            return null;
        }
        return ALLOWED.get(messageType);
    }

    /**
     * Short, printable summary of a type name for logs. Never includes a frame body.
     */
    public static String describeType(String messageType) {
        if (messageType == null) {
            return "<null>";
        }
        if (messageType.isEmpty()) {
            return "<empty>";
        }
        StringBuilder sb = new StringBuilder(Math.min(messageType.length(), LOG_TYPE_MAX_CHARS));
        int limit = Math.min(messageType.length(), LOG_TYPE_MAX_CHARS);
        for (int i = 0; i < limit; i++) {
            char c = messageType.charAt(i);
            if (c >= 32 && c < 127) {
                sb.append(c);
            } else {
                sb.append('?');
            }
        }
        if (messageType.length() > LOG_TYPE_MAX_CHARS) {
            sb.append("...");
        }
        return sb.toString();
    }
}
