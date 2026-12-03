package com.sparrowwallet.sparrow.net;

import com.google.common.net.HostAndPort;
import com.sparrowwallet.sparrow.AshigaruTerminal;
import com.sparrowwallet.sparrow.io.Storage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.*;
import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T2(d): how an Electrum server's TLS certificate is checked, against a local TLS server (nothing leaves this computer).
 * <ul>
 * <li>pinned: only the pinned certificate is trusted, self-signed or not;</li>
 * <li>clearnet, unpinned: a recognised authority and the server's name, or an {@link UnknownCertificateException} the user can approve (then pinned);</li>
 * <li>onion, unpinned: no authority check (the onion address authenticates the server).</li>
 * </ul>
 * The "recognised authorities" here are a test root set as the JVM trust store for the test. The certificates and keys are made with the JDK's
 * keytool when the test runs (no key material is kept in the repository).
 */
class TcpOverTlsTransportTest {
    private static Path tls;
    private static final char[] PASSWORD = "changeit".toCharArray();
    private static final String ONION = "abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwx.onion";

    @TempDir
    Path tempDir;

    @org.junit.jupiter.api.BeforeAll
    static void certificatesMade(@TempDir Path dir) throws Exception {
        Path keytool = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").toLowerCase().contains("win") ? "keytool.exe" : "keytool");
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.isExecutable(keytool), "keytool is needed to make the test certificates");
        tls = dir;
        String p = "changeit";
        String ec = "-keyalg EC -groupname secp256r1 -validity 3650 -storetype PKCS12 -storepass " + p + " -keypass " + p;
        //A root, a server certificate for "localhost" it signs, and a self-signed one for "localhost"
        keytool(keytool, "-genkeypair -alias ca -dname CN=Test_Root -ext bc:c -keystore ca.p12 " + ec);
        keytool(keytool, "-exportcert -alias ca -keystore ca.p12 -storepass " + p + " -rfc -file ca.pem");
        keytool(keytool, "-genkeypair -alias server -dname CN=localhost -keystore ca-signed.p12 " + ec);
        keytool(keytool, "-certreq -alias server -keystore ca-signed.p12 -storepass " + p + " -file server.csr");
        keytool(keytool, "-gencert -alias ca -keystore ca.p12 -storepass " + p + " -infile server.csr -outfile server.pem -rfc -validity 3650 -ext san=dns:localhost -ext eku=serverAuth");
        keytool(keytool, "-importcert -noprompt -alias ca -keystore ca-signed.p12 -storepass " + p + " -file ca.pem");
        keytool(keytool, "-importcert -noprompt -alias server -keystore ca-signed.p12 -storepass " + p + " -file server.pem");
        keytool(keytool, "-genkeypair -alias server -dname CN=localhost -ext san=dns:localhost -keystore self-signed.p12 " + ec);
        keytool(keytool, "-exportcert -alias server -keystore self-signed.p12 -storepass " + p + " -rfc -file self-signed.pem");
        keytool(keytool, "-importcert -noprompt -alias ca -keystore authorities.p12 -storetype PKCS12 -storepass " + p + " -file ca.pem");
    }

    private static void keytool(Path keytool, String args) throws Exception {
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add(keytool.toString());
        command.addAll(java.util.Arrays.asList(args.split(" ")));
        Process process = new ProcessBuilder(command).directory(tls.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "keytool timed out");
        assertEquals(0, process.exitValue(), "keytool " + args + ": " + output);
    }

    private String oldHome;
    private String oldTrustStore, oldTrustStoreType, oldTrustStorePassword;

    @BeforeEach
    void isolated() throws IOException {
        //Saved certificates go to a temporary home, never the user's
        oldHome = System.getProperty(AshigaruTerminal.APP_HOME_PROPERTY);
        System.setProperty(AshigaruTerminal.APP_HOME_PROPERTY, tempDir.resolve("home").toString());
        Files.createDirectories(tempDir.resolve("home"));

        Path authorities = tempDir.resolve("authorities.p12");
        try(InputStream in = resource("authorities.p12")) {
            Files.copy(in, authorities);
        }
        oldTrustStore = System.getProperty("javax.net.ssl.trustStore");
        oldTrustStoreType = System.getProperty("javax.net.ssl.trustStoreType");
        oldTrustStorePassword = System.getProperty("javax.net.ssl.trustStorePassword");
        System.setProperty("javax.net.ssl.trustStore", authorities.toString());
        System.setProperty("javax.net.ssl.trustStoreType", "PKCS12");
        System.setProperty("javax.net.ssl.trustStorePassword", "changeit");

        //Each test starts with no saved pins (a previous test may have approved a certificate for localhost)
        java.io.File certs = new java.io.File(tempDir.resolve("home").toFile(), com.sparrowwallet.sparrow.io.Storage.CERTS_DIR);
        java.io.File[] saved = certs.listFiles();
        if(saved != null) {
            for(java.io.File file : saved) {
                file.delete();
            }
        }
    }

    @AfterEach
    void restored() {
        restore(AshigaruTerminal.APP_HOME_PROPERTY, oldHome);
        restore("javax.net.ssl.trustStore", oldTrustStore);
        restore("javax.net.ssl.trustStoreType", oldTrustStoreType);
        restore("javax.net.ssl.trustStorePassword", oldTrustStorePassword);
    }

    private static void restore(String key, String value) {
        if(value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }

    private static InputStream resource(String name) throws IOException {
        return Files.newInputStream(tls.resolve(name));
    }

    /** A TLS server on the loopback with the given key store, answering one connection; completes with whether its handshake succeeded */
    private static final class TlsServer implements AutoCloseable {
        final SSLServerSocket server;
        final CompletableFuture<Boolean> handshake = new CompletableFuture<>();

        TlsServer(String keyStore) throws Exception {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try(InputStream in = resource(keyStore)) {
                ks.load(in, PASSWORD);
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(ks, PASSWORD);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(kmf.getKeyManagers(), null, null);
            server = (SSLServerSocket)context.getServerSocketFactory().createServerSocket(0, 5, InetAddress.getLoopbackAddress());
            Thread thread = new Thread(() -> {
                try(SSLSocket socket = (SSLSocket)server.accept()) {
                    socket.setSoTimeout(10_000);
                    try {
                        socket.startHandshake();
                        handshake.complete(true);
                        //Hold the connection until the client closes it
                        socket.getInputStream().read();
                    } catch(IOException e) {
                        handshake.complete(false);
                    }
                } catch(IOException e) {
                    handshake.complete(false);
                }
            }, "test-tls-server");
            thread.setDaemon(true);
            thread.start();
        }

        int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    private Path pem(String name) throws IOException {
        Path file = tempDir.resolve(name);
        try(InputStream in = resource(name)) {
            Files.copy(in, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    private static Certificate certificate(Path pem) throws Exception {
        try(InputStream in = Files.newInputStream(pem)) {
            return CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
    }

    private static UnknownCertificateException unknownCertificate(Throwable e) {
        for(Throwable cause = e; cause != null; cause = cause.getCause()) {
            if(cause instanceof UnknownCertificateException unknown) {
                return unknown;
            }
        }
        return null;
    }

    @Test
    void aPinnedSelfSignedCertificateIsTrusted() throws Exception {
        try(TlsServer server = new TlsServer("self-signed.p12")) {
            TcpOverTlsTransport transport = new TcpOverTlsTransport(HostAndPort.fromParts("localhost", server.port()), pem("self-signed.pem").toFile());
            try {
                transport.connect();
            } finally {
                transport.close();
            }
            assertTrue(server.handshake.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void aPinDoesNotTrustAnyOtherCertificate() throws Exception {
        //Pinned to the self-signed certificate, the server presents an authority-signed one: refused, pins are exact
        try(TlsServer server = new TlsServer("ca-signed.p12")) {
            TcpOverTlsTransport transport = new TcpOverTlsTransport(HostAndPort.fromParts("localhost", server.port()), pem("self-signed.pem").toFile());
            TlsServerException refused = assertThrows(TlsServerException.class, transport::connect);
            assertNull(unknownCertificate(refused), "a pinned mismatch is the changed-certificate case, not a new approval");
            transport.close();
        }
    }

    @Test
    void anUnpinnedClearnetServerWithAnAuthoritySignedCertificateForItsNameIsTrusted() throws Exception {
        try(TlsServer server = new TlsServer("ca-signed.p12")) {
            TcpOverTlsTransport transport = new TcpOverTlsTransport(HostAndPort.fromParts("localhost", server.port()));
            assertTrue(transport.verifiesHostname());
            try {
                transport.connect();
            } finally {
                transport.close();
            }
            assertTrue(server.handshake.get(10, TimeUnit.SECONDS));
            assertFalse(transport.shouldSaveCertificate(), "a CA-checked handshake is not pinned");
            assertNull(Storage.getCertificateFile("localhost"), "no cert file is saved after a CA-valid clearnet connection");
        }
    }

    @Test
    void anUnpinnedClearnetServerWithACertificateForAnotherNameIsRefused() throws Exception {
        //The authority-signed certificate is for "localhost"; reached as 127.0.0.1 the name does not match
        try(TlsServer server = new TlsServer("ca-signed.p12")) {
            TcpOverTlsTransport transport = new TcpOverTlsTransport(HostAndPort.fromParts("127.0.0.1", server.port()));
            TlsServerException refused = assertThrows(TlsServerException.class, transport::connect);
            assertNotNull(unknownCertificate(refused), "refused as a certificate the user may approve: " + refused);
            transport.close();
            assertFalse(server.handshake.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void anUnpinnedSelfSignedPrivateServerIsRefusedUntilApprovedThenPinned() throws Exception {
        //The private-server flow: the first connection is refused with the certificate, the user approves it (AppServices or the
        //server settings save it, as here), and the next connection trusts exactly that certificate
        HostAndPort host = HostAndPort.fromParts("localhost", 0);
        try(TlsServer server = new TlsServer("self-signed.p12")) {
            host = HostAndPort.fromParts("localhost", server.port());
            TcpOverTlsTransport transport = new TcpOverTlsTransport(host);
            TlsServerException refused = assertThrows(TlsServerException.class, transport::connect);
            transport.close();
            UnknownCertificateException unknown = unknownCertificate(refused);
            assertNotNull(unknown, "refused as a certificate the user may approve: " + refused);
            assertEquals(certificate(pem("self-signed.pem")), unknown.getCertificate());
            assertTrue(unknown.getFingerprint().matches("([0-9A-F]{2}:){31}[0-9A-F]{2}"), unknown.getFingerprint());
            assertNull(Storage.getCertificateFile("localhost"), "nothing is pinned without approval");

            Storage.saveCertificate("localhost", unknown.getCertificate());
        }

        try(TlsServer server = new TlsServer("self-signed.p12")) {
            TcpOverTlsTransport approved = new TcpOverTlsTransport(HostAndPort.fromParts("localhost", server.port()));
            assertFalse(approved.verifiesHostname(), "pinned");
            try {
                approved.connect();
            } finally {
                approved.close();
            }
            assertTrue(server.handshake.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void anUnpinnedOnionServerIsNotCheckedAgainstAuthorities() throws Exception {
        //A self-signed certificate on an onion server, reached through a relaying SOCKS5 proxy: trusted without a pin or approval
        try(TlsServer server = new TlsServer("self-signed.p12"); ServerSocket proxy = new ServerSocket(0, 5, InetAddress.getLoopbackAddress())) {
            CompletableFuture<String> requested = relay(proxy, server.port());
            ProxyTcpOverTlsTransport transport = new ProxyTcpOverTlsTransport(HostAndPort.fromParts(ONION, 50002), HostAndPort.fromParts("127.0.0.1", proxy.getLocalPort()));
            assertFalse(transport.verifiesHostname());
            try {
                transport.connect();
            } finally {
                transport.close();
            }
            assertEquals(ONION, requested.get(10, TimeUnit.SECONDS));
            assertTrue(server.handshake.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void aYesOnTheApprovalPromptSavesTheCertificateAndAConfiguredFileIsStillHonoured() throws Exception {
        //The unrecognised-certificate dialog's Yes (AppServices / Server Preferences) calls Storage.saveCertificate, as here
        Certificate selfSigned = certificate(pem("self-signed.pem"));
        assertNull(Storage.getCertificateFile("private.example"));
        Storage.saveCertificate("private.example", selfSigned);
        assertNotNull(Storage.getCertificateFile("private.example"), "Yes on the prompt saves a pin");

        //A cert file the user configured is still the only certificate trusted (existing pin path)
        try(TlsServer server = new TlsServer("self-signed.p12")) {
            java.io.File configured = pem("self-signed.pem").toFile();
            TcpOverTlsTransport transport = new TcpOverTlsTransport(HostAndPort.fromParts("localhost", server.port()), configured);
            assertFalse(transport.verifiesHostname(), "a configured cert file is a pin");
            try {
                transport.connect();
            } finally {
                transport.close();
            }
            assertTrue(server.handshake.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void theApprovalDialogDoesNotCallAHostnameMismatchExpected() throws Exception {
        Certificate selfSigned = certificate(pem("self-signed.pem"));
        UnknownCertificateException unknown = new UnknownCertificateException("not signed", selfSigned, new java.security.cert.CertificateException("name"));
        String message = unknown.approvalMessage("electrum.example");
        assertTrue(message.startsWith("The certificate provided by the server at electrum.example is not signed by a recognised authority, or is not for this name."), message);
        assertTrue(message.contains("If this is your own server with a self-signed certificate, that is expected."), message);
        assertTrue(message.contains("If you chose a public or CA-signed server, or the name does not match, do not continue."), message);
        assertTrue(message.contains("SHA-256 of the certificate:\n" + unknown.getFingerprint()), message);
        assertTrue(message.contains("Yes pins this exact certificate. Later connections will require it, and will warn if it changes."), message);
        assertTrue(message.contains("Trust this certificate for this server?"), message);
        assertFalse(message.contains("This is expected for your own server"), "must not call a hostname mismatch expected as the first fact");
        //Both dialogs use this text
        String app = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/sparrowwallet/sparrow/AppServices.java"));
        String prefs = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/sparrowwallet/sparrow/preferences/ServerPreferencesController.java"));
        assertTrue(app.contains("unknownException.approvalMessage("));
        assertTrue(prefs.contains("unknownException.approvalMessage("));
        assertFalse(app.contains("This is expected for your own server"));
        assertFalse(prefs.contains("This is expected for your own server"));
    }

    @Test
    void theTrustAllManagerIsGone() throws IOException {
        String source = Files.readString(Path.of("src/main/java/com/sparrowwallet/sparrow/net/TcpOverTlsTransport.java"));
        assertFalse(source.contains("new X509TrustManager()"), "no anonymous trust-all manager");
        assertTrue(source.contains("try(FileInputStream"), "the certificate file is closed");
    }

    /** A SOCKS5 proxy that records the requested name and relays the connection to the local port */
    private static CompletableFuture<String> relay(ServerSocket proxy, int targetPort) {
        CompletableFuture<String> requested = new CompletableFuture<>();
        Thread thread = new Thread(() -> {
            try(Socket client = proxy.accept(); Socket target = new Socket(InetAddress.getLoopbackAddress(), targetPort)) {
                client.setSoTimeout(10_000);
                DataInputStream in = new DataInputStream(client.getInputStream());
                OutputStream out = client.getOutputStream();
                in.readUnsignedByte();
                in.readFully(new byte[in.readUnsignedByte()]);
                out.write(new byte[] {5, 0});
                in.readUnsignedByte(); in.readUnsignedByte(); in.readUnsignedByte();
                int atyp = in.readUnsignedByte();
                if(atyp == 3) {
                    byte[] name = new byte[in.readUnsignedByte()];
                    in.readFully(name);
                    requested.complete(new String(name, java.nio.charset.StandardCharsets.US_ASCII));
                } else {
                    in.readFully(new byte[atyp == 1 ? 4 : 16]);
                    requested.complete("(an address)");
                }
                in.readUnsignedShort();
                out.write(new byte[] {5, 0, 0, 1, 127, 0, 0, 1, 0, 80});
                out.flush();
                Thread back = new Thread(() -> pipe(target, client));
                back.setDaemon(true);
                back.start();
                pipe(client, target);
            } catch(IOException e) {
                requested.completeExceptionally(e);
            }
        }, "test-socks-relay");
        thread.setDaemon(true);
        thread.start();
        return requested;
    }

    private static void pipe(Socket from, Socket to) {
        try {
            from.getInputStream().transferTo(to.getOutputStream());
        } catch(IOException e) {
            //closed
        }
    }
}
