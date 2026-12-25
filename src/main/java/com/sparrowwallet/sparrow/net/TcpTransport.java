package com.sparrowwallet.sparrow.net;

import com.github.arteam.simplejsonrpc.server.JsonRpcServer;
import com.google.common.net.HostAndPort;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.sparrowwallet.sparrow.io.Config;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.SocketFactory;
import javax.net.ssl.SSLHandshakeException;
import java.io.*;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/**
 * One connection to an Electrum server. Several requests can wait for their answers at once, matched by request id, so a slow line costs one wait for
 * many of them. Only one at a time is sent until {@link #allowRequestsInFlight()}: that is for servers known to cope.
 */
public class TcpTransport implements CloseableTransport, TimeoutCounter {
    private static final Logger log = LoggerFactory.getLogger(TcpTransport.class);

    public static final int DEFAULT_MAX_TIMEOUT = 34;
    private static final int[] BASE_READ_TIMEOUT_SECS = {3, 8, 16, DEFAULT_MAX_TIMEOUT};
    private static final int[] SLOW_READ_TIMEOUT_SECS = {34, 68, 124, 208};
    public static final long PER_REQUEST_READ_TIMEOUT_MILLIS = 50;
    public static final int SOCKET_READ_TIMEOUT_MILLIS = 5000;

    protected final HostAndPort server;
    protected final SocketFactory socketFactory;
    protected final int[] readTimeouts;

    protected Socket socket;

    /** How many messages may wait for their answers together. Servers slow down or drop clients that ask for too much at once */
    static final int MAX_REQUESTS_IN_FLIGHT = 10;

    private final CountDownLatch readReadySignal = new CountDownLatch(1);
    private final CountDownLatch firstRequestSignal = new CountDownLatch(1);

    private final Object writeLock = new Object();
    private final Semaphore requestSlots = new Semaphore(1, true);
    private boolean requestsInFlightAllowed;
    private final Map<String, PendingRequest> pendingRequests = new ConcurrentHashMap<>();

    private volatile boolean running = false;
    private volatile boolean closed = false;
    private int readTimeoutIndex;
    private volatile long lastReceivedNanos = System.nanoTime();

    private final JsonRpcServer jsonRpcServer = new JsonRpcServer();
    private final SubscriptionService subscriptionService = new SubscriptionService();

    private volatile Exception lastException;

    public TcpTransport(HostAndPort server) {
        this(server, null);
    }

    public TcpTransport(HostAndPort server, HostAndPort proxy) {
        this.server = server;
        this.socketFactory = (proxy == null ? SocketFactory.getDefault() : new ProxySocketFactory(proxy));

        int[] timeouts = (Config.get().getServerType() == ServerType.BITCOIN_CORE && Protocol.isOnionAddress(Config.get().getCoreServer()) ?
                Arrays.copyOf(SLOW_READ_TIMEOUT_SECS, SLOW_READ_TIMEOUT_SECS.length) : Arrays.copyOf(BASE_READ_TIMEOUT_SECS, BASE_READ_TIMEOUT_SECS.length));
        if(Config.get().getMaxServerTimeout() > timeouts[timeouts.length - 1]) {
            timeouts[timeouts.length - 1] = Config.get().getMaxServerTimeout();
        }
        this.readTimeouts = timeouts;
    }

    /** Lets several requests wait for their answers together from now on */
    synchronized void allowRequestsInFlight() {
        if(!requestsInFlightAllowed) {
            requestsInFlightAllowed = true;
            requestSlots.release(MAX_REQUESTS_IN_FLIGHT - 1);
        }
    }

    @Override
    public @NotNull String pass(@NotNull String request) throws IOException {
        PendingRequest pendingRequest = new PendingRequest(request.startsWith("["), requestIds(request));
        try {
            requestSlots.acquire();
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted before sending request");
        }

        try {
            pendingRequest.ids.forEach(id -> pendingRequests.put(id, pendingRequest));
            //Checked once the request can be found: a read failure after this fails it, and one before is seen here
            if(lastException != null) {
                throw readFailure();
            }
            writeRequest(request);
            return awaitResponse(pendingRequest);
        } finally {
            pendingRequest.ids.forEach(id -> pendingRequests.remove(id, pendingRequest));
            requestSlots.release();
        }
    }

    private void writeRequest(String request) throws IOException {
        if(log.isTraceEnabled()) {
            log.trace("Sending to electrum server at " + server + ": " + request);
        }

        if(socket == null) {
            throw new IllegalStateException("Socket connection has not been established.");
        }

        synchronized(writeLock) {
            PrintWriter out = new PrintWriter(new BufferedWriter(new OutputStreamWriter(socket.getOutputStream())));
            out.println(request);
            out.flush();
        }
    }

    private String awaitResponse(PendingRequest pendingRequest) throws IOException {
        try {
            //Ensure read thread has started
            if(!readReadySignal.await(2, TimeUnit.SECONDS)) {
                throw new IOException("Read thread did not start");
            }
            firstRequestSignal.countDown();

            int timeoutIndex = getTimeoutCount();
            long sentNanos = System.nanoTime();
            while(true) {
                //Answers to the requests ahead of this one come first, and a slow line takes long over a large one, so the server is only given up on
                //once it has sent nothing at all for the time allowed
                long quietSince = lastReceivedNanos - sentNanos > 0 ? lastReceivedNanos : sentNanos;
                long waitNanos = TimeUnit.MILLISECONDS.toNanos((readTimeouts[timeoutIndex] * 1000L) + (largestPendingRequest() * PER_REQUEST_READ_TIMEOUT_MILLIS)) - (System.nanoTime() - quietSince);
                if(waitNanos <= 0) {
                    lengthenTimeout(timeoutIndex);
                    throw new IOException("No response from server");
                }

                try {
                    String response = pendingRequest.response.get(waitNanos, TimeUnit.NANOSECONDS);
                    shortenLongestTimeout();
                    return response;
                } catch(TimeoutException e) {
                    //Look again whether the server has sent anything meanwhile
                }
            }
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for response");
        } catch(ExecutionException e) {
            throw readFailure();
        }
    }

    private IOException readFailure() {
        return new IOException("Error reading response: " + lastException.getMessage(), lastException);
    }

    /** Requests in the largest message waiting: the server may be working on that one, whichever is being waited for */
    private int largestPendingRequest() {
        return pendingRequests.values().stream().mapToInt(pendingRequest -> pendingRequest.ids.size()).max().orElse(1);
    }

    /** Requests waiting together time out together, which counts as one timeout */
    private synchronized void lengthenTimeout(int timeoutIndex) {
        if(readTimeoutIndex == timeoutIndex) {
            readTimeoutIndex = Math.min(readTimeoutIndex + 1, readTimeouts.length - 1);
            log.warn("No response from server, setting read timeout to " + readTimeouts[readTimeoutIndex] + " secs");
        }
    }

    private synchronized void shortenLongestTimeout() {
        if(readTimeoutIndex == readTimeouts.length - 1) {
            readTimeoutIndex--;
        }
    }

    public void readInputLoop() throws ServerException {
        readReadySignal.countDown();

        try {
            try {
                //Don't start reading until first RPC request is sent
                firstRequestSignal.await();
            } catch(InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            BufferedReader in = new BufferedReader(new InputStreamReader(new ReceivedInputStream(socket.getInputStream()), StandardCharsets.UTF_8));

            while(running) {
                try {
                    String received = readInputStream(in);
                    if(received.contains("method") && !received.contains("error")) {
                        //Handle subscription notification
                        jsonRpcServer.handle(received, subscriptionService);
                    } else {
                        //Handle client's response
                        completeRequest(received);
                    }
                } catch(Exception e) {
                    log.trace("Connection error while reading", e);
                    failRequests(e);
                }
            }
        } catch(IOException e) {
            if(!closed) {
                log.error("Error opening socket inputstream", e);
            }
            failRequests(e);
        }
    }

    /** Hands an answer to the request with its id. One that nothing waits for any more is dropped: a request that timed out may still be answered */
    private void completeRequest(String received) {
        List<String> ids;
        try {
            ids = requestIds(received);
        } catch(IllegalArgumentException e) {
            log.debug("Ignoring an answer that is not JSON-RPC", e);
            return;
        }

        for(String id : ids) {
            PendingRequest pendingRequest = pendingRequests.get(id);
            if(pendingRequest != null && pendingRequest.batch == received.startsWith("[")) {
                pendingRequest.response.complete(received);
                return;
            }
        }
    }

    private void failRequests(Exception e) {
        if(running) {
            lastException = e;
            //Allow this thread to terminate as we will need to reconnect with a new transport anyway
            running = false;
            pendingRequests.values().forEach(pendingRequest -> pendingRequest.response.completeExceptionally(e));
        }
    }

    /** The ids in a JSON-RPC message, or in each message of a batch. An id that is null, as in an answer to a request the server could not read, is left out */
    static List<String> requestIds(String message) {
        List<String> ids = new ArrayList<>();
        try(JsonReader reader = new JsonReader(new StringReader(message))) {
            if(reader.peek() == JsonToken.BEGIN_ARRAY) {
                reader.beginArray();
                while(reader.hasNext()) {
                    readId(reader, ids);
                }
            } else {
                readId(reader, ids);
            }
        } catch(IOException | IllegalStateException e) {
            throw new IllegalArgumentException("Not a JSON-RPC message", e);
        }
        return ids;
    }

    private static void readId(JsonReader reader, List<String> ids) throws IOException {
        reader.beginObject();
        while(reader.hasNext()) {
            if(reader.nextName().equals("id") && reader.peek() != JsonToken.NULL) {
                ids.add(reader.nextString());
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
    }

    protected String readInputStream(BufferedReader in) throws IOException {
        String response = readLine(in);

        if(response == null) {
            throw new IOException("Could not connect to server" + (Config.get().hasServer() ? " at " + Config.get().getServer().getUrl() : ""));
        }

        return response;
    }

    private String readLine(BufferedReader in) throws IOException {
        while(!socket.isClosed()) {
            try {
                return in.readLine();
            } catch(SocketTimeoutException e) {
                //ignore and continue
            }
        }

        return null;
    }

    public void connect() throws ServerException {
        try {
            createSocket();
            log.debug("Created " + socket);
            socket.setSoTimeout(SOCKET_READ_TIMEOUT_MILLIS);
            running = true;
        } catch(SSLHandshakeException e) {
            throw new TlsServerException(server, e);
        } catch(IOException e) {
            if(e.getStackTrace().length > 0 && e.getStackTrace()[0].getClassName().contains("SocksSocketImpl")) {
                throw new ProxyServerException(e);
            }

            throw new ServerException(e);
        }
    }

    public boolean isConnected() {
        return socket != null && running && !closed;
    }

    protected void createSocket() throws IOException {
        socket = socketFactory.createSocket();
        socket.connect(SocketTargets.target(server.getHost(), server.getPortOrDefault(getDefaultPort()), socketFactory instanceof ProxySocketFactory));
    }

    protected int getDefaultPort() {
        return Protocol.TCP.getDefaultPort();
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() throws IOException {
        if(socket != null) {
            socket.close();
        }
        closed = true;
    }

    @Override
    public synchronized int getTimeoutCount() {
        return readTimeoutIndex;
    }

    /** Notes when anything last arrived */
    private class ReceivedInputStream extends FilterInputStream {
        private ReceivedInputStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int received = super.read();
            lastReceivedNanos = System.nanoTime();
            return received;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int received = super.read(buffer, offset, length);
            lastReceivedNanos = System.nanoTime();
            return received;
        }
    }

    /** A message waiting for its answer: one request, or a batch */
    private static class PendingRequest {
        private final boolean batch;
        private final List<String> ids;
        private final CompletableFuture<String> response = new CompletableFuture<>();

        private PendingRequest(boolean batch, List<String> ids) {
            this.batch = batch;
            this.ids = ids;
        }
    }
}
