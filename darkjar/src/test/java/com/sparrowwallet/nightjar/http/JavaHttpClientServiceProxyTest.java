package com.sparrowwallet.nightjar.http;

import com.google.common.net.HostAndPort;
import com.samourai.http.client.HttpUsage;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.websocket.client.WebSocketClient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Whirlpool HTTP client on Jetty 12, through a stand-in for Tor's SOCKS port: host names go to the proxy (SOCKS4a), nothing is
 * resolved on this computer, and TLS through the tunnel checks the certificate against the host asked for.
 */
class JavaHttpClientServiceProxyTest {
    private static final char[] PASSWORD = "changeit".toCharArray();

    @TempDir
    static Path tls;

    /**
     * A test CA and a server certificate for good.test only, signed by it, made with the JDK's keytool (no key material in the repository):
     * server.p12 holds the server key and chain, trust.p12 the CA certificate.
     */
    @BeforeAll
    static void makeCertificates() throws Exception {
        keytool("-genkeypair", "-alias", "ca", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=Ashigaru Test CA",
                "-ext", "bc:c", "-validity", "3650", "-keystore", "ca.p12");
        keytool("-exportcert", "-rfc", "-alias", "ca", "-keystore", "ca.p12", "-file", "ca.pem");
        keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.pem", "-keystore", "trust.p12");
        keytool("-genkeypair", "-alias", "server", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=good.test",
                "-validity", "3650", "-keystore", "server.p12");
        keytool("-certreq", "-alias", "server", "-keystore", "server.p12", "-file", "server.csr");
        keytool("-gencert", "-alias", "ca", "-keystore", "ca.p12", "-infile", "server.csr", "-outfile", "server.pem",
                "-ext", "san=dns:good.test", "-ext", "eku=serverAuth", "-validity", "3650", "-rfc");
        keytool("-importcert", "-noprompt", "-alias", "ca", "-file", "ca.pem", "-keystore", "server.p12");
        keytool("-importcert", "-alias", "server", "-file", "server.pem", "-keystore", "server.p12");
    }

    private static void keytool(String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
        command.addAll(List.of(args));
        command.addAll(List.of("-storetype", "PKCS12", "-storepass", new String(PASSWORD)));
        Process process = new ProcessBuilder(command).directory(tls.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "keytool timed out");
        assertEquals(0, process.exitValue(), "keytool " + String.join(" ", args) + ": " + output);
    }

    /** What the fake SOCKS server read from the client */
    private record SocksRequest(int version, int command, int port, byte[] ip, String host) {}

    /** Accepts one SOCKS4 connection, grants it, then answers one HTTP request on the tunnel (over TLS when a context is given) */
    private static Future<SocksRequest> fakeSocks(ServerSocket server, SSLContext tls) {
        return Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; }).submit(() -> {
            try(Socket socket = server.accept()) {
                socket.setSoTimeout(10_000);
                DataInputStream in = new DataInputStream(socket.getInputStream());
                int version = in.readUnsignedByte();
                int command = in.readUnsignedByte();
                int port = in.readUnsignedShort();
                byte[] ip = new byte[4];
                in.readFully(ip);
                readNulTerminated(in); //user id
                String host = (ip[0] == 0 && ip[1] == 0 && ip[2] == 0 && ip[3] != 0) ? readNulTerminated(in) : null;
                OutputStream out = socket.getOutputStream();
                out.write(new byte[] {0, 0x5A, 0, 0, 0, 0, 0, 0});
                out.flush();

                Socket tunnel = socket;
                if(tls != null) {
                    SSLSocket sslSocket = (SSLSocket)tls.getSocketFactory().createSocket(socket, null, socket.getPort(), false);
                    sslSocket.setUseClientMode(false);
                    try {
                        sslSocket.startHandshake();
                    } catch(IOException e) {
                        //The client refused the certificate
                        return new SocksRequest(version, command, port, ip, host);
                    }
                    tunnel = sslSocket;
                }
                BufferedReader reader = new BufferedReader(new InputStreamReader(tunnel.getInputStream(), StandardCharsets.ISO_8859_1));
                String line;
                while((line = reader.readLine()) != null && !line.isEmpty()) {
                    //request line and headers
                }
                byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                OutputStream tunnelOut = tunnel.getOutputStream();
                tunnelOut.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                tunnelOut.write(body);
                tunnelOut.flush();
                return new SocksRequest(version, command, port, ip, host);
            }
        });
    }

    private static String readNulTerminated(DataInputStream in) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int b;
        while((b = in.readUnsignedByte()) != 0) {
            bytes.write(b);
        }
        return bytes.toString(StandardCharsets.US_ASCII);
    }

    private static KeyStore load(String name) throws Exception {
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try(InputStream in = new FileInputStream(tls.resolve(name).toFile())) {
            keyStore.load(in, PASSWORD);
        }
        return keyStore;
    }

    /** A server certificate for good.test only, signed by a test CA */
    private static SSLContext serverTls() throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(load("server.p12"), PASSWORD);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);
        return context;
    }

    /** The production client, trusting the test CA instead of the JDK's roots */
    private static HttpClient client(ServerSocket proxy) throws Exception {
        HttpClient client = JavaHttpClientService.computeHttpClient(HttpUsage.COORDINATOR_REST,
                HostAndPort.fromParts(InetAddress.getLoopbackAddress().getHostAddress(), proxy.getLocalPort()), "test");
        client.getSslContextFactory().setTrustStore(load("trust.p12"));
        client.start();
        return client;
    }

    @Test
    void theClientChecksHostNamesByDefault() {
        SslContextFactory.Client sslContextFactory = JavaHttpClientService.newSslContextFactory();
        assertEquals("HTTPS", sslContextFactory.getEndpointIdentificationAlgorithm());
        assertFalse(sslContextFactory.isTrustAll());
    }

    @Test
    void aHostNameGoesToTheProxyAsSocks4a() throws Exception {
        try(ServerSocket proxy = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Future<SocksRequest> request = fakeSocks(proxy, null);
            HttpClient client = client(proxy);
            try {
                //.invalid never resolves (RFC 6761), so a lookup on this computer would fail the request
                ContentResponse response = client.GET("http://coordinator.invalid:8080/rest/pools");
                assertEquals(200, response.getStatus());
                assertEquals("{\"ok\":true}", response.getContentAsString());
            } finally {
                client.stop();
            }
            SocksRequest socks = request.get(10, TimeUnit.SECONDS);
            assertEquals(4, socks.version());
            assertEquals(1, socks.command());
            assertEquals(8080, socks.port());
            assertEquals("coordinator.invalid", socks.host(), "SOCKS4a: the proxy is given the name to resolve");
        }
    }

    @Test
    void tlsThroughTheProxyAcceptsTheRightHost() throws Exception {
        try(ServerSocket proxy = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Future<SocksRequest> request = fakeSocks(proxy, serverTls());
            HttpClient client = client(proxy);
            try {
                ContentResponse response = client.GET("https://good.test/");
                assertEquals(200, response.getStatus());
            } finally {
                client.stop();
            }
            assertEquals("good.test", request.get(10, TimeUnit.SECONDS).host());
        }
    }

    @Test
    void tlsThroughTheProxyRefusesACertificateForAnotherHost() throws Exception {
        try(ServerSocket proxy = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Future<SocksRequest> request = fakeSocks(proxy, serverTls());
            HttpClient client = client(proxy);
            try {
                //A certificate from a trusted CA, but for good.test: a man in the middle with any valid certificate
                ExecutionException e = assertThrows(ExecutionException.class, () -> client.GET("https://bad.test/"));
                Throwable cause = e;
                while(cause != null && !(cause instanceof SSLHandshakeException)) {
                    cause = cause.getCause();
                }
                assertNotNull(cause, "expected a TLS handshake failure, got " + e);
            } finally {
                client.stop();
            }
            assertEquals("bad.test", request.get(10, TimeUnit.SECONDS).host());
        }
    }

    @Test
    void stoppingAWebsocketClientLeavesTheSharedHttpClientRunning() throws Exception {
        HttpClient httpClient = JavaHttpClientService.computeHttpClient(HttpUsage.COORDINATOR_WEBSOCKET, null, "test");
        httpClient.start();
        try {
            //As JavaStompClient: the shared client is started first, the wrapper made, started and stopped
            WebSocketClient webSocketClient = new WebSocketClient(httpClient);
            webSocketClient.start();
            webSocketClient.stop();
            assertTrue(httpClient.isRunning(), "the shared HttpClient must survive a websocket disconnect");
        } finally {
            httpClient.stop();
        }
    }
}
