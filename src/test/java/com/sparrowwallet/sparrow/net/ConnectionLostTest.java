package com.sparrowwallet.sparrow.net;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.protocol.BlockHeader;
import com.sparrowwallet.drongo.protocol.Sha256Hash;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.io.Server;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.concurrent.Worker;
import org.junit.jupiter.api.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** A connection the server ends is reported at once, and one closed here is not */
@Timeout(60)
class ConnectionLostTest {
    private final ServerType serverType = Config.get().getServerType();
    private final Server electrumServer = Config.get().getElectrumServer();
    private final FeeRatesSource feeRatesSource = Config.get().getFeeRatesSource();
    private final boolean useProxy = Config.get().isUseProxy();
    private final BlockingQueue<Duration> lost = new LinkedBlockingQueue<>();
    private final CountDownLatch connected = new CountDownLatch(1);
    private volatile Socket accepted;
    private ServerSocket server;
    private ElectrumServer.ConnectionService service;

    @BeforeEach
    void connect() throws Exception {
        server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread serverThread = new Thread(this::serve);
        serverThread.setDaemon(true);
        serverThread.start();

        ElectrumServer.closeActiveConnection();
        Config.get().setServerType(ServerType.ELECTRUM_SERVER);
        Config.get().setElectrumServer(new Server("tcp://127.0.0.1:" + server.getLocalPort()));
        Config.get().setFeeRatesSource(FeeRatesSource.MINIMUM);
        Config.get().setUseProxy(false);

        JavaFXTestSupport.runAndWait(() -> {
            service = new ElectrumServer.ConnectionService();
            service.setPeriod(javafx.util.Duration.hours(1));
            service.setOnConnectionLost(lost::add);
            service.lastValueProperty().addListener((observable, previous, value) -> connected.countDown());
            service.start();
        });
        assertTrue(connected.await(20, TimeUnit.SECONDS), "connected");
    }

    @AfterEach
    void close() throws Exception {
        JavaFXTestSupport.runAndWait(service::cancel);
        server.close();
        Config.get().setServerType(serverType);
        Config.get().setElectrumServer(electrumServer);
        Config.get().setFeeRatesSource(feeRatesSource);
        Config.get().setUseProxy(useProxy);
    }

    @Test
    void aDropIsReportedWithoutWaitingForThePing() throws Exception {
        accepted.close();
        assertNotNull(lost.poll(5, TimeUnit.SECONDS));
    }

    @Test
    void closingItOurselvesIsNotADrop() throws Exception {
        JavaFXTestSupport.runAndWait(service::cancel);
        assertNull(lost.poll(1, TimeUnit.SECONDS));
        assertEquals(Worker.State.CANCELLED, stateOnFx());
    }

    private Worker.State stateOnFx() throws Exception {
        CompletableFuture<Worker.State> state = new CompletableFuture<>();
        JavaFXTestSupport.runAndWait(() -> state.complete(service.getState()));
        return state.get();
    }

    private void serve() {
        try {
            accepted = server.accept();
            BufferedReader in = new BufferedReader(new InputStreamReader(accepted.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(new OutputStreamWriter(accepted.getOutputStream(), StandardCharsets.UTF_8), true);
            String header = Utils.bytesToHex(new BlockHeader(1, Sha256Hash.ZERO_HASH, Sha256Hash.ZERO_HASH, null, 1_300_000_000L, 0x1d00ffffL, 1).bitcoinSerialize());
            for(String line = in.readLine(); line != null; line = in.readLine()) {
                JsonObject request = JsonParser.parseString(line).getAsJsonObject();
                String result = switch(request.get("method").getAsString()) {
                    case "server.version" -> "[\"plain 1.0\",\"1.4\"]";
                    case "server.banner" -> "\"\"";
                    case "blockchain.headers.subscribe" -> "{\"height\":1,\"hex\":\"" + header + "\"}";
                    case "blockchain.estimatefee", "blockchain.relayfee" -> "0.00001";
                    case "mempool.get_fee_histogram" -> "[]";
                    default -> "null";
                };
                out.println("{\"jsonrpc\":\"2.0\",\"id\":" + request.get("id") + ",\"result\":" + result + "}");
            }
        } catch(IOException e) {
            //Closed
        }
    }
}
