package com.sparrowwallet.sparrow.whirlpool;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.net.HostAndPort;
import com.samourai.stomp.client.IStompClient;
import com.samourai.stomp.client.IStompMessage;
import com.samourai.wallet.util.MessageErrorListener;
import com.samourai.whirlpool.protocol.WhirlpoolProtocol;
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
import com.sparrowwallet.nightjar.http.JavaHttpClientService;
import com.sparrowwallet.nightjar.stomp.JavaStompClientService;
import com.sparrowwallet.nightjar.stomp.StompFrame;
import com.sparrowwallet.nightjar.stomp.WhirlpoolStompPayloadTypes;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Allowlist and frame-size tests for the SockJS/STOMP client.
 * Negative cases use only the type-name header strings requested for T1;
 * they do not construct gadget payloads.
 */
class JavaStompClientAllowlistTest {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static final Map<String, String> FIXTURES = Map.ofEntries(
            Map.entry(SubscribePoolResponse.class.getName(),
                    "{\"networkId\":\"main\",\"denomination\":1000000,\"mustMixBalanceMin\":1,\"mustMixBalanceCap\":2,\"mustMixBalanceMax\":3}"),
            Map.entry(ConfirmInputRequest.class.getName(),
                    "{\"mixId\":\"mix\",\"blindedBordereau64\":\"Yg==\",\"userHash\":\"hash\"}"),
            Map.entry(ConfirmInputResponse.class.getName(),
                    "{\"mixId\":\"mix\",\"signedBordereau64\":\"Yg==\"}"),
            Map.entry(ErrorResponse.class.getName(),
                    "{\"message\":\"rejected\"}"),
            Map.entry(RegisterInputRequest.class.getName(),
                    "{\"poolId\":\"0.01btc\",\"utxoHash\":\"aa\",\"utxoIndex\":0,\"signature\":\"sig\",\"liquidity\":false}"),
            Map.entry(RevealOutputRequest.class.getName(),
                    "{\"mixId\":\"mix\",\"receiveAddress\":\"bc1qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqxwbgws\"}"),
            Map.entry(SigningRequest.class.getName(),
                    "{\"mixId\":\"mix\",\"witnesses64\":[\"YQ==\"]}"),
            Map.entry(ConfirmInputMixStatusNotification.class.getName(),
                    "{\"mixId\":\"mix\",\"status\":\"CONFIRM_INPUT\",\"publicKey64\":\"YQ==\"}"),
            Map.entry(FailMixStatusNotification.class.getName(),
                    "{\"mixId\":\"mix\",\"status\":\"FAIL\"}"),
            Map.entry(RegisterOutputMixStatusNotification.class.getName(),
                    "{\"mixId\":\"mix\",\"status\":\"REGISTER_OUTPUT\",\"inputsHash\":\"abcd\"}"),
            Map.entry(RevealOutputMixStatusNotification.class.getName(),
                    "{\"mixId\":\"mix\",\"status\":\"REVEAL_OUTPUT\"}"),
            Map.entry(SigningMixStatusNotification.class.getName(),
                    "{\"mixId\":\"mix\",\"status\":\"SIGNING\",\"transaction64\":\"YQ==\"}"),
            Map.entry(SuccessMixStatusNotification.class.getName(),
                    "{\"mixId\":\"mix\",\"status\":\"SUCCESS\"}")
    );

    @Test
    void allowlistCoversEveryConcreteMessagesAndNotificationsType() {
        Set<String> expected = Set.of(
                ConfirmInputRequest.class.getName(),
                ConfirmInputResponse.class.getName(),
                ErrorResponse.class.getName(),
                RegisterInputRequest.class.getName(),
                RevealOutputRequest.class.getName(),
                SigningRequest.class.getName(),
                SubscribePoolResponse.class.getName(),
                ConfirmInputMixStatusNotification.class.getName(),
                FailMixStatusNotification.class.getName(),
                RegisterOutputMixStatusNotification.class.getName(),
                RevealOutputMixStatusNotification.class.getName(),
                SigningMixStatusNotification.class.getName(),
                SuccessMixStatusNotification.class.getName()
        );
        assertEquals(expected, WhirlpoolStompPayloadTypes.ALLOWED.keySet());
        assertThrows(UnsupportedOperationException.class,
                () -> WhirlpoolStompPayloadTypes.ALLOWED.put("java.lang.Runtime", Runtime.class));
        for (Map.Entry<String, Class<?>> entry : WhirlpoolStompPayloadTypes.ALLOWED.entrySet()) {
            assertEquals(entry.getKey(), entry.getValue().getName());
            assertSame(entry.getValue(), WhirlpoolStompPayloadTypes.resolve(entry.getKey()));
        }
    }

    @Test
    void everyAllowlistedTypeDeserializes() throws Exception {
        assertEquals(WhirlpoolStompPayloadTypes.ALLOWED.size(), FIXTURES.size());
        for (Map.Entry<String, Class<?>> entry : WhirlpoolStompPayloadTypes.ALLOWED.entrySet()) {
            String json = FIXTURES.get(entry.getKey());
            assertNotNull(json, "missing fixture for " + entry.getKey());
            Object payload = MAPPER.readValue(json, entry.getValue());
            assertNotNull(payload, entry.getKey());
            assertEquals(entry.getValue(), payload.getClass(), entry.getKey());
        }
    }

    @Test
    void resolveRejectsUnsafeAndUnknownTypesWithoutLoadingThem() {
        for (String messageType : List.of(
                "java.lang.Runtime",
                "com.zaxxer.hikari.HikariConfig",
                "java.lang.ProcessBuilder",
                "java.lang.Runtime$Version",
                "com.samourai.whirlpool.protocol.websocket.messages.SubscribePoolResponse$Evil")) {
            assertNull(WhirlpoolStompPayloadTypes.resolve(messageType), messageType);
        }
        assertNull(WhirlpoolStompPayloadTypes.resolve(null));
        assertNull(WhirlpoolStompPayloadTypes.resolve(""));
    }

    @Test
    void describeTypeOmitsPayloadAndTruncates() {
        assertEquals("<null>", WhirlpoolStompPayloadTypes.describeType(null));
        assertEquals("<empty>", WhirlpoolStompPayloadTypes.describeType(""));
        assertEquals("java.lang.Runtime", WhirlpoolStompPayloadTypes.describeType("java.lang.Runtime"));
        String longName = "A".repeat(200);
        String described = WhirlpoolStompPayloadTypes.describeType(longName);
        assertTrue(described.length() < 200);
        assertTrue(described.endsWith("..."));
        assertFalse(described.contains("{"));
    }

    @Test
    void decodeRejectsOversizedFrameHeadersAndBody() {
        String oversizedFrame = "MESSAGE\n\n" + "x".repeat(StompFrame.MAX_FRAME_BYTES + 1) + "\u0000";
        IllegalArgumentException frameEx = assertThrows(IllegalArgumentException.class,
                () -> StompFrame.decode(oversizedFrame));
        assertTrue(frameEx.getMessage().contains("frame exceeds max size"));
        assertFalse(frameEx.getMessage().contains("xxx"));

        String oversizedHeaders = "MESSAGE\ncustom:" + "h".repeat(StompFrame.MAX_HEADERS_BYTES + 1) + "\n\n{}\u0000";
        IllegalArgumentException headerEx = assertThrows(IllegalArgumentException.class,
                () -> StompFrame.decode(oversizedHeaders));
        assertTrue(headerEx.getMessage().contains("headers exceed max size"));

        String oversizedBody = "MESSAGE\n\n" + "b".repeat(StompFrame.MAX_BODY_BYTES + 1) + "\u0000";
        IllegalArgumentException bodyEx = assertThrows(IllegalArgumentException.class,
                () -> StompFrame.decode(oversizedBody));
        assertTrue(bodyEx.getMessage().contains("body exceeds max size"));

        StompFrame ok = StompFrame.decode(new StompFrame("MESSAGE", Map.of("destination", "/x"), "{\"ok\":true}").encode());
        assertNotNull(ok);
        assertEquals("{\"ok\":true}", ok.getBody());
    }

    @Test
    void clientDeliversAllowlistedTypesAndRejectsUnsafeTypesAndOversizedFrames() throws Exception {
        List<IStompMessage> delivered = new CopyOnWriteArrayList<>();
        List<String> errors = new CopyOnWriteArrayList<>();
        CountDownLatch subscribed = new CountDownLatch(1);
        CountDownLatch positives = new CountDownLatch(FIXTURES.size());
        CountDownLatch negatives = new CountDownLatch(6);
        CountDownLatch disconnected = new CountDownLatch(1);

        List<Map.Entry<String, String>> positiveMessages = new ArrayList<>(FIXTURES.entrySet());
        List<String> negativeTypes = List.of(
                "java.lang.Runtime",
                "com.zaxxer.hikari.HikariConfig",
                "java.lang.ProcessBuilder",
                "java.lang.Runtime$Version",
                ""
        );

        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            int port = server.getLocalPort();
            Thread serverThread = new Thread(() -> {
                try (Socket sock = server.accept()) {
                    InputStream in = sock.getInputStream();
                    OutputStream out = sock.getOutputStream();
                    performWebsocketUpgrade(in, out);
                    writeWsTextFrame(out, "o");
                    readWsTextFrame(in); // CONNECT
                    Map<String, String> connectedHeaders = new LinkedHashMap<>();
                    connectedHeaders.put("version", "1.2");
                    connectedHeaders.put("heart-beat", "0,0");
                    writeWsTextFrame(out, wrapSockJsServerFrame(new StompFrame("CONNECTED", connectedHeaders, null).encode()));

                    String subJson = readWsTextFrame(in);
                    StompFrame subFrame = StompFrame.decode(unwrapSockJsSingleFrame(subJson));
                    String subId = subFrame.getHeader("id");
                    subscribed.countDown();

                    BiConsumer<String, String> sendMessage = (type, body) -> {
                        try {
                            Map<String, String> headers = new LinkedHashMap<>();
                            headers.put("subscription", subId);
                            headers.put("destination", "/user/queue/reply");
                            headers.put(WhirlpoolProtocol.HEADER_PROTOCOL_VERSION, WhirlpoolProtocol.PROTOCOL_VERSION);
                            headers.put(WhirlpoolProtocol.HEADER_MESSAGE_TYPE, type);
                            writeWsTextFrame(out, wrapSockJsServerFrame(new StompFrame("MESSAGE", headers, body).encode()));
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    };

                    for (Map.Entry<String, String> fixture : positiveMessages) {
                        sendMessage.accept(fixture.getKey(), fixture.getValue());
                    }
                    if (!positives.await(10, TimeUnit.SECONDS)) {
                        return;
                    }
                    for (String type : negativeTypes) {
                        sendMessage.accept(type, "{}");
                    }
                    // Sixth negative: a type whose name contains '$' and an allowlisted prefix
                    sendMessage.accept(SubscribePoolResponse.class.getName() + "$Evil", "{}");
                    if (!negatives.await(10, TimeUnit.SECONDS)) {
                        return;
                    }

                    String hugeBody = "x".repeat(StompFrame.MAX_FRAME_BYTES + 1);
                    writeWsTextFrame(out, wrapSockJsServerFrame(
                            "MESSAGE\nsubscription:" + subId + "\ndestination:/user/queue/reply\n\n" + hugeBody + "\u0000"));
                    disconnected.await(10, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            }, "mock-stomp-allowlist-server");
            serverThread.setDaemon(true);
            serverThread.start();

            JavaHttpClientService httpService = new JavaHttpClientService((HostAndPort) null, 10_000);
            JavaStompClientService stompService = new JavaStompClientService(httpService);
            try {
                IStompClient client = stompService.newStompClient();
                CountDownLatch connectedLatch = new CountDownLatch(1);
                client.connect("ws://127.0.0.1:" + port + "/ws/connect", Map.of(), new MessageErrorListener<>() {
                    @Override
                    public void onMessage(Void message) {
                        connectedLatch.countDown();
                    }

                    @Override
                    public void onError(Throwable error) {
                        disconnected.countDown();
                    }
                });
                assertTrue(connectedLatch.await(5, TimeUnit.SECONDS), "STOMP CONNECTED should fire");

                client.subscribe(Map.of("destination", "/user/queue/reply"), new MessageErrorListener<>() {
                    @Override
                    public void onMessage(IStompMessage message) {
                        delivered.add(message);
                        positives.countDown();
                    }

                    @Override
                    public void onError(String error) {
                        errors.add(error);
                        negatives.countDown();
                    }
                });

                assertTrue(subscribed.await(5, TimeUnit.SECONDS), "SUBSCRIBE should reach the server");
                assertTrue(positives.await(10, TimeUnit.SECONDS),
                        "every allowlisted type should deserialize; got " + delivered.size());
                assertEquals(FIXTURES.size(), delivered.size());
                for (IStompMessage message : delivered) {
                    assertNotNull(message.getPayload());
                    assertTrue(WhirlpoolStompPayloadTypes.ALLOWED.containsValue(message.getPayload().getClass()),
                            "unexpected payload " + message.getPayload().getClass().getName());
                }

                assertTrue(negatives.await(10, TimeUnit.SECONDS),
                        "unsafe types should be rejected; got errors=" + errors);
                assertEquals(6, errors.size());
                for (String error : errors) {
                    assertEquals("unknown message type", error);
                    assertFalse(error.contains("{"));
                    assertFalse(error.contains("Runtime"));
                    assertFalse(error.contains("Hikari"));
                }

                assertTrue(disconnected.await(10, TimeUnit.SECONDS), "oversized frame should end the connection");
                client.disconnect();
            } finally {
                stompService.shutdown();
                httpService.shutdown();
            }
        }
    }

    private static void performWebsocketUpgrade(InputStream in, OutputStream out) throws Exception {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
        reader.readLine();
        String wsKey = null;
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
            if (line.toLowerCase().startsWith("sec-websocket-key:")) {
                wsKey = line.substring("sec-websocket-key:".length()).trim();
            }
        }
        String accept = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-1").digest(
                        (wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(response.getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static String wrapSockJsServerFrame(String stompFrame) throws Exception {
        return "a" + new ObjectMapper().writeValueAsString(new String[]{stompFrame});
    }

    private static String unwrapSockJsSingleFrame(String sockJsPayload) throws Exception {
        char type = sockJsPayload.charAt(0);
        String json = type == 'a' || type == 'c' ? sockJsPayload.substring(1) : sockJsPayload;
        String[] frames = new ObjectMapper().readValue(json, String[].class);
        return frames[0];
    }

    private static void writeWsTextFrame(OutputStream out, String text) throws IOException {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        out.write(0x81);
        if (payload.length < 126) {
            out.write(payload.length);
        } else if (payload.length <= 0xFFFF) {
            out.write(126);
            out.write((payload.length >>> 8) & 0xFF);
            out.write(payload.length & 0xFF);
        } else {
            out.write(127);
            long len = payload.length;
            for (int i = 7; i >= 0; i--) {
                out.write((int) ((len >>> (i * 8)) & 0xFF));
            }
        }
        out.write(payload);
        out.flush();
    }

    private static String readWsTextFrame(InputStream in) throws IOException {
        int b1 = in.read();
        int b2 = in.read();
        if (b1 < 0 || b2 < 0) {
            throw new IOException("EOF");
        }
        boolean masked = (b2 & 0x80) != 0;
        int len = b2 & 0x7F;
        if (len == 126) {
            len = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
        } else if (len == 127) {
            long l = 0;
            for (int i = 0; i < 8; i++) {
                l = (l << 8) | (in.read() & 0xFF);
            }
            len = (int) l;
        }
        byte[] mask = new byte[4];
        if (masked) {
            in.readNBytes(mask, 0, 4);
        }
        byte[] payload = in.readNBytes(len);
        if (masked) {
            for (int i = 0; i < payload.length; i++) {
                payload[i] ^= mask[i % 4];
            }
        }
        return new String(payload, StandardCharsets.UTF_8);
    }
}
