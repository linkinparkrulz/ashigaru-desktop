package com.sparrowwallet.sparrow.net;

import com.github.arteam.simplejsonrpc.client.exception.JsonRpcBatchException;
import com.google.common.net.HostAndPort;
import com.google.gson.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** Several requests waiting on one connection: each gets its own answer, and no more are sent at once than allowed */
@Timeout(60)
class TcpTransportTest {
    private final ExecutorService callers = Executors.newCachedThreadPool();
    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();
    private ServerSocket server;
    private Socket accepted;
    private TcpTransport transport;
    private Thread reader;

    @BeforeEach
    void connect() throws Exception {
        server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        transport = new TcpTransport(HostAndPort.fromParts("127.0.0.1", server.getLocalPort()));
        transport.connect();
        accepted = server.accept();
        reader = new Thread(() -> {
            try {
                transport.readInputLoop();
            } catch(ServerException e) {
                throw new IllegalStateException(e);
            }
        });
        reader.start();
        callers.submit(() -> {
            BufferedReader in = new BufferedReader(new InputStreamReader(accepted.getInputStream(), StandardCharsets.UTF_8));
            for(String line = in.readLine(); line != null; line = in.readLine()) {
                received.add(line);
            }
            return null;
        });
    }

    @AfterEach
    void close() throws Exception {
        transport.close();
        reader.interrupt();
        accepted.close();
        server.close();
        callers.shutdownNow();
        reader.join(10_000);
        assertFalse(reader.isAlive(), "the read thread ends with its connection");
    }

    @Test
    void answersOutOfOrderReachTheirOwnRequests() throws Exception {
        transport.allowRequestsInFlight();
        Future<String> first = pass("{\"id\":1,\"method\":\"a\"}");
        received.take();
        Future<String> batch = pass("[{\"id\":2,\"method\":\"b\"},{\"id\":3,\"method\":\"b\"}]");
        received.take();

        String batchAnswer = "[{\"id\":3,\"result\":{\"id\":1}},{\"id\":2,\"result\":\"x\"}]";
        answer(batchAnswer);
        assertEquals(batchAnswer, batch.get());
        assertFalse(first.isDone());
        answer("{\"result\":{\"id\":2},\"id\":1}");
        assertEquals("{\"result\":{\"id\":2},\"id\":1}", first.get());
    }

    @Test
    void oneAtATimeUntilMoreAreAllowedThenNoMoreThanTheLimit() throws Exception {
        List<Future<String>> requests = new ArrayList<>();
        for(int id = 0; id < 15; id++) {
            requests.add(pass("{\"id\":" + id + ",\"method\":\"a\"}"));
        }
        String only = received.poll(5, TimeUnit.SECONDS);
        assertNotNull(only);
        assertNull(received.poll(300, TimeUnit.MILLISECONDS), "a server not known to cope gets one request at a time");

        transport.allowRequestsInFlight();
        transport.allowRequestsInFlight();
        List<String> sent = new ArrayList<>(List.of(only));
        while(sent.size() < TcpTransport.MAX_REQUESTS_IN_FLIGHT) {
            sent.add(received.take());
        }
        assertNull(received.poll(300, TimeUnit.MILLISECONDS), "the limit holds");

        for(int i = 0; i < 15; i++) {
            String request = i < sent.size() ? sent.get(i) : received.take();
            answer("{\"id\":" + TcpTransport.requestIds(request).get(0) + ",\"result\":null}");
        }
        for(Future<String> request : requests) {
            request.get();
        }
    }

    @Test
    void aDroppedConnectionFailsEveryWaitingRequestAtOnce() throws Exception {
        transport.allowRequestsInFlight();
        List<Future<String>> requests = List.of(pass("{\"id\":1,\"method\":\"a\"}"), pass("{\"id\":2,\"method\":\"a\"}"), pass("[{\"id\":3,\"method\":\"a\"}]"));
        for(int i = 0; i < requests.size(); i++) {
            received.take();
        }
        long start = System.nanoTime();
        accepted.close();
        for(Future<String> request : requests) {
            assertInstanceOf(IOException.class, assertThrows(ExecutionException.class, request::get).getCause());
        }
        assertThrows(IOException.class, () -> transport.pass("{\"id\":4,\"method\":\"a\"}"), "and later ones");
        assertTrue(System.nanoTime() - start < 2_000_000_000L, "without waiting for a timeout");
        assertFalse(transport.isConnected());
    }

    @Test
    void aSilentServerTimesOutOnceForRequestsWaitingTogetherAndALateAnswerIsDropped() throws Exception {
        transport.allowRequestsInFlight();
        Future<String> first = pass("{\"id\":1,\"method\":\"a\"}");
        Future<String> second = pass("{\"id\":2,\"method\":\"a\"}");
        assertThrows(ExecutionException.class, first::get);
        assertThrows(ExecutionException.class, second::get);
        assertEquals(1, transport.getTimeoutCount());

        received.take();
        received.take();
        answer("{\"id\":1,\"result\":\"late\"}");
        Future<String> third = pass("{\"id\":3,\"method\":\"a\"}");
        received.take();
        answer("{\"id\":3,\"result\":\"own\"}");
        assertEquals("{\"id\":3,\"result\":\"own\"}", third.get());
    }

    @Test
    void aLargeAnswerOnASlowLineIsWaitedForWhileItArrives() throws Exception {
        Future<String> request = pass("{\"id\":1,\"method\":\"a\"}");
        received.take();
        String answer = "{\"id\":1,\"result\":\"0123456789\"}";
        //Longer than the first timeout of 3 seconds in all, but never quiet for that long
        for(String part : answer.split("(?<=\\G.{4})")) {
            accepted.getOutputStream().write(part.getBytes(StandardCharsets.UTF_8));
            accepted.getOutputStream().flush();
            Thread.sleep(600);
        }
        answer("");
        assertEquals(answer, request.get());
        assertEquals(0, transport.getTimeoutCount());
    }

    @Test
    void pagesAreSentTogetherAndErrorsKeepTheOtherAnswers() throws Exception {
        transport.allowRequestsInFlight();
        PagedBatchRequestBuilder<String, String> builder = PagedBatchRequestBuilder.create(transport, new AtomicLong()).keysType(String.class).returnType(String.class);
        for(int i = 0; i < 250; i++) {
            builder.add("tx" + i, "get", i);
        }
        Future<Map<String, String>> result = callers.submit(() -> builder.execute());

        List<String> pages = List.of(received.take(), received.take(), received.take());
        for(String page : pages) {
            JsonArray answers = new JsonArray();
            for(JsonElement request : JsonParser.parseString(page).getAsJsonArray()) {
                int number = request.getAsJsonObject().get("params").getAsJsonArray().get(0).getAsInt();
                JsonObject answer = new JsonObject();
                answer.addProperty("jsonrpc", "2.0");
                answer.add("id", request.getAsJsonObject().get("id"));
                if(number == 5) {
                    answer.add("error", JsonParser.parseString("{\"code\":1,\"message\":\"no\"}"));
                } else {
                    answer.addProperty("result", "raw" + number);
                }
                answers.add(answer);
            }
            answer(answers.toString());
        }

        JsonRpcBatchException e = assertInstanceOf(JsonRpcBatchException.class, assertThrows(ExecutionException.class, result::get).getCause());
        assertEquals(Set.of("tx5"), e.getErrors().keySet());
        assertEquals(249, e.getSuccesses().size());
        assertEquals("raw249", e.getSuccesses().get("tx249"));
    }

    @Test
    void idsAreReadFromTheMessageItselfOnly() {
        assertEquals(List.of("7"), TcpTransport.requestIds("{\"result\":{\"id\":9,\"txid\":\"\\\"id\\\":8\"},\"id\":7}"));
        assertEquals(List.of("1", "m/0"), TcpTransport.requestIds("[{\"id\":1},{\"id\":\"m/0\"}]"));
        assertEquals(List.of(), TcpTransport.requestIds("{\"id\":null,\"error\":{}}"));
        assertThrows(IllegalArgumentException.class, () -> TcpTransport.requestIds("not json"));
    }

    private Future<String> pass(String request) {
        return callers.submit(() -> transport.pass(request));
    }

    private void answer(String line) throws IOException {
        accepted.getOutputStream().write((line + "\n").getBytes(StandardCharsets.UTF_8));
        accepted.getOutputStream().flush();
    }
}
