package com.sparrowwallet.sparrow.net;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sparrowwallet.drongo.Network;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.AshigaruTerminal;
import com.sparrowwallet.sparrow.Mode;
import com.sparrowwallet.sparrow.event.ConnectionEvent;
import com.sparrowwallet.sparrow.event.FeeRatesUpdatedEvent;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.ConfigTestSupport;
import com.sparrowwallet.sparrow.io.Server;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.concurrent.Service;
import javafx.util.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Connecting to the server does not wait for mempool.space, whose onion may be slow or never answer: no wallet syncs until the connection
 * is reported. A fake Tor proxy stands in for both.
 */
class ThirdPartyFeeRatesTest {
    private static final String SERVER = "fakefakefakefakefakefakefakefakefakefakefakefakefakefake.onion";

    private final CountDownLatch feeRatesAsked = new CountDownLatch(1);
    private final CountDownLatch answerFeeRates = new CountDownLatch(1);

    @TempDir
    Path home;

    private ServerSocket proxy;
    private Network network;
    private String previousHome;
    private ElectrumServer.ConnectionService connection;

    @BeforeEach
    void connectThroughAFakeProxy() throws Exception {
        JavaFXTestSupport.ensureStarted();
        proxy = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Thread accept = new Thread(() -> {
            while(!proxy.isClosed()) {
                try {
                    Socket client = proxy.accept();
                    Thread serve = new Thread(() -> serve(client), "fake-proxy");
                    serve.setDaemon(true);
                    serve.start();
                } catch(IOException e) {
                    return;
                }
            }
        }, "fake-proxy-accept");
        accept.setDaemon(true);
        accept.start();

        previousHome = System.getProperty(AshigaruTerminal.APP_HOME_PROPERTY);
        network = Network.get();
        ConfigTestSupport.resetInstance();
        System.setProperty(AshigaruTerminal.APP_HOME_PROPERTY, home.toAbsolutePath().toString());
        Network.set(Network.MAINNET);
        Config config = Config.get();
        config.setMode(Mode.ONLINE);
        config.setServerType(ServerType.ELECTRUM_SERVER);
        config.setElectrumServer(new Server("tcp://" + SERVER + ":50001"));
        config.setUseProxy(true);
        config.setProxyServer("127.0.0.1:" + proxy.getLocalPort());
        config.setFeeRatesSource(FeeRatesSource.MEMPOOL_SPACE);
    }

    @AfterEach
    void restore() throws Exception {
        answerFeeRates.countDown();
        if(connection != null) {
            JavaFXTestSupport.runAndWait(connection::cancel);
        }
        proxy.close();
        ConfigTestSupport.resetInstance();
        if(previousHome == null) {
            System.clearProperty(AshigaruTerminal.APP_HOME_PROPERTY);
        } else {
            System.setProperty(AshigaruTerminal.APP_HOME_PROPERTY, previousHome);
        }
        Network.set(network);
    }

    @Test
    void theConnectionIsReportedWhileTheThirdPartyHangsAndItsRatesFollow() throws Exception {
        connection = connectionService();
        FeeRatesUpdatedEvent connected = valueOf(connection).get(20, TimeUnit.SECONDS);

        assertInstanceOf(ConnectionEvent.class, connected);
        assertEquals(1, feeRatesAsked.getCount(), "the third party is asked after the connection is made, not during it");
        for(Integer blocks : AppServices.TARGET_BLOCKS_RANGE) {
            assertEquals(10d, connected.getTargetBlockFeeRates().get(blocks), 0.001, "the server's own estimate for " + blocks);
        }

        ElectrumServer.ThirdPartyFeeRatesService thirdParty = connection.takeThirdPartyFeeRates();
        assertNotNull(thirdParty);
        assertNull(connection.takeThirdPartyFeeRates(), "asked once for a connection");
        CompletableFuture<FeeRatesUpdatedEvent> rates = valueOf(thirdParty);
        assertTrue(feeRatesAsked.await(20, TimeUnit.SECONDS));
        assertFalse(rates.isDone());
        answerFeeRates.countDown();
        Map<Integer, Double> updated = rates.get(20, TimeUnit.SECONDS).getTargetBlockFeeRates();
        assertEquals(7d, updated.get(1), 0.001, "mempool.space's fastest fee");
        assertEquals(connected.getTargetBlockFeeRates().keySet(), updated.keySet().stream().filter(AppServices.TARGET_BLOCKS_RANGE::contains).collect(Collectors.toSet()));
    }

    @Test
    void theServersOwnRatesLeaveNothingToAsk() throws Exception {
        Config.get().setFeeRatesSource(FeeRatesSource.ELECTRUM_SERVER);
        connection = connectionService();
        assertInstanceOf(ConnectionEvent.class, valueOf(connection).get(20, TimeUnit.SECONDS));
        assertNull(connection.takeThirdPartyFeeRates());
        assertEquals(1, feeRatesAsked.getCount());
    }

    /** Pings after a while, as in the app. Without a period it pings without a pause, and one during cancel leaves its connection to the next test */
    private static ElectrumServer.ConnectionService connectionService() {
        ElectrumServer.ConnectionService service = new ElectrumServer.ConnectionService();
        service.setPeriod(Duration.minutes(1));
        return service;
    }

    /** Starts the service and gives what it first returns */
    private static CompletableFuture<FeeRatesUpdatedEvent> valueOf(Service<FeeRatesUpdatedEvent> service) throws InterruptedException {
        CompletableFuture<FeeRatesUpdatedEvent> value = new CompletableFuture<>();
        JavaFXTestSupport.runAndWait(() -> {
            service.setOnSucceeded(event -> value.complete(service.getValue()));
            service.setOnFailed(event -> value.completeExceptionally(service.getException()));
            service.start();
        });
        return value;
    }

    private void serve(Socket client) {
        try(client) {
            DataInputStream in = new DataInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();
            if(SERVER.equals(acceptConnect(in, out))) {
                String line;
                while((line = readTo(in, "\n")) != null) {
                    JsonObject request = JsonParser.parseString(line).getAsJsonObject();
                    out.write(("{\"jsonrpc\":\"2.0\",\"id\":" + request.get("id") + ",\"result\":" + answer(request.get("method").getAsString()) + "}\n").getBytes(StandardCharsets.UTF_8));
                }
            } else {
                readTo(in, "\r\n\r\n");
                feeRatesAsked.countDown();
                answerFeeRates.await();
                String body = "{\"fastestFee\":7,\"halfHourFee\":5,\"hourFee\":3,\"economyFee\":2,\"minimumFee\":1}";
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + body.length() + "\r\n\r\n" + body).getBytes(StandardCharsets.UTF_8));
            }
            out.flush();
        } catch(IOException | InterruptedException e) {
            //the other side is done
        }
    }

    private static String answer(String method) {
        return switch(method) {
            case "server.version" -> "[\"electrs 0.9\",\"1.4\"]";
            case "server.banner" -> "\"fake\"";
            case "blockchain.headers.subscribe" -> "{\"height\":850000,\"hex\":\"" + "00".repeat(80) + "\"}";
            case "blockchain.estimatefee" -> "0.0001";
            case "mempool.get_fee_histogram" -> "[[5,100000]]";
            case "blockchain.relayfee" -> "0.00001";
            default -> "null";
        };
    }

    /** SOCKS5 for the server's connection, SOCKS4a for web requests; gives the host asked for */
    private static String acceptConnect(DataInputStream in, OutputStream out) throws IOException {
        if(in.readUnsignedByte() == 4) {
            in.readFully(new byte[7]);
            readTo(in, "\0");
            String host = readTo(in, "\0");
            out.write(new byte[] {0, 0x5a, 0, 0, 0, 0, 0, 0});
            return host;
        }
        byte[] methods = new byte[in.readUnsignedByte()];
        in.readFully(methods);
        boolean open = new String(methods, StandardCharsets.ISO_8859_1).indexOf(0) >= 0;
        out.write(new byte[] {5, (byte)(open ? 0 : 2)});
        if(!open) {
            in.readUnsignedByte();
            in.readFully(new byte[in.readUnsignedByte()]);
            in.readFully(new byte[in.readUnsignedByte()]);
            out.write(new byte[] {1, 0});
        }
        in.readFully(new byte[4]);
        byte[] host = new byte[in.readUnsignedByte()];
        in.readFully(host);
        in.readUnsignedShort();
        out.write(new byte[] {5, 0, 0, 1, 127, 0, 0, 1, 0, 80});
        return new String(host, StandardCharsets.US_ASCII);
    }

    /** What comes before the ending, or null at the end of the stream */
    private static String readTo(DataInputStream in, String ending) throws IOException {
        StringBuilder text = new StringBuilder();
        while(text.indexOf(ending, Math.max(0, text.length() - ending.length())) < 0) {
            int next = in.read();
            if(next < 0) {
                return null;
            }
            text.append((char)next);
        }
        return text.substring(0, text.length() - ending.length());
    }
}
