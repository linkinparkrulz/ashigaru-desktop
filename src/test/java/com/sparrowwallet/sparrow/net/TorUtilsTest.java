package com.sparrowwallet.sparrow.net;

import org.junit.jupiter.api.Test;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** T2(g): NEWNYM to an external Tor's control port is bounded in time and its replies are checked (a local fake control port) */
class TorUtilsTest {
    /** A control port that answers each command line with the next reply (or never answers, if replies run out) */
    private static ServerSocket controlPort(List<String> commands, String... replies) throws IOException {
        ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread thread = new Thread(() -> {
            try(Socket client = server.accept()) {
                BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                OutputStream out = client.getOutputStream();
                for(String reply : replies) {
                    String line = in.readLine();
                    if(line == null) {
                        return;
                    }
                    commands.add(line);
                    out.write((reply + "\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
                //Then silent until the client leaves
                while(in.readLine() != null) {
                    //read
                }
            } catch(IOException e) {
                //closed
            }
        }, "fake-tor-control");
        thread.setDaemon(true);
        thread.start();
        return server;
    }

    private static Socket connect(ServerSocket server) throws IOException {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
        socket.setSoTimeout(1000);
        return socket;
    }

    @Test
    void newNymIsAcceptedOnlyWhenBothRepliesAre250() throws Exception {
        List<String> commands = new CopyOnWriteArrayList<>();
        try(ServerSocket server = controlPort(commands, "250 OK", "250 OK"); Socket socket = connect(server)) {
            assertTrue(TorUtils.writeNewNym(socket));
        }
        assertEquals(List.of("AUTHENTICATE \"\"", "SIGNAL NEWNYM"), commands);
    }

    @Test
    void aRefusedAuthenticationStopsBeforeTheSignal() throws Exception {
        List<String> commands = new CopyOnWriteArrayList<>();
        try(ServerSocket server = controlPort(commands, "515 Authentication failed: Wrong length on authentication cookie."); Socket socket = connect(server)) {
            assertFalse(TorUtils.writeNewNym(socket));
        }
        assertEquals(List.of("AUTHENTICATE \"\""), commands);
    }

    @Test
    void aRefusedSignalIsReported() throws Exception {
        try(ServerSocket server = controlPort(new CopyOnWriteArrayList<>(), "250 OK", "552 Unrecognized signal"); Socket socket = connect(server)) {
            assertFalse(TorUtils.writeNewNym(socket));
        }
    }

    @Test
    void aSilentControlPortTimesOut() throws Exception {
        try(ServerSocket server = controlPort(new CopyOnWriteArrayList<>()); Socket socket = connect(server)) {
            socket.setSoTimeout(200);
            long start = System.nanoTime();
            assertThrows(SocketTimeoutException.class, () -> TorUtils.writeNewNym(socket));
            assertTrue((System.nanoTime() - start) / 1_000_000 < 5000);
        }
    }

    @Test
    void multiLineRepliesAreReadToTheirEnd() throws Exception {
        assertEquals("250 OK", TorUtils.readReply(new ByteArrayInputStream("250-a\r\n250-b\r\n250 OK\r\n".getBytes(StandardCharsets.US_ASCII))));
        assertThrows(IOException.class, () -> TorUtils.readReply(new ByteArrayInputStream(new byte[0])));
    }

    @Test
    void theChangeIdentityConnectionIsBounded() throws IOException {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/sparrowwallet/sparrow/net/TorUtils.java"));
        assertTrue(source.contains("socket.connect(new InetSocketAddress(control.getHost(), control.getPort()), CONTROL_TIMEOUT_MILLIS)"));
        assertTrue(source.contains("socket.setSoTimeout(CONTROL_TIMEOUT_MILLIS)"));
        //A null proxy (no Tor) is a no-op, not a crash
        assertDoesNotThrow(() -> TorUtils.changeIdentity(null));
    }
}
