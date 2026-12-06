package com.sparrowwallet.sparrow.net;

import com.google.common.net.HostAndPort;
import com.sparrowwallet.sparrow.AppServices;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class TorUtils {
    private static final Logger log = LoggerFactory.getLogger(TorUtils.class);

    /** How long to wait to reach an external Tor's control port, and for each of its replies */
    static final int CONTROL_TIMEOUT_MILLIS = 5000;
    /** The longest control reply line read; a 250 reply is a few bytes */
    private static final int MAX_REPLY_LINE = 1024;

    public static void changeIdentity(HostAndPort proxy) {
        if(AppServices.isTorRunning()) {
            Tor.getDefault().changeIdentity();
        } else if(proxy != null) {
            HostAndPort control = HostAndPort.fromParts(proxy.getHost(), proxy.getPort() + 1);
            //Bounded: this may be called on the JavaFX thread (the New Tor Identity menu), and an unanswering port must not hang it
            try(Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(control.getHost(), control.getPort()), CONTROL_TIMEOUT_MILLIS);
                socket.setSoTimeout(CONTROL_TIMEOUT_MILLIS);
                if(!writeNewNym(socket)) {
                    log.warn("Tor at " + control + " did not accept NEWNYM; Tor circuits were not changed");
                }
            } catch(Exception e) {
                log.warn("Error connecting to " + control + ", no Tor ControlPort configured? (" + e.getMessage() + ")");
            }
        }
    }

    /** Authenticates (no password) and signals NEWNYM, checking each reply: true only when both were answered 250 */
    static boolean writeNewNym(Socket socket) throws IOException {
        log.debug("Sending NEWNYM to " + socket);
        OutputStream out = socket.getOutputStream();
        InputStream in = socket.getInputStream();

        out.write("AUTHENTICATE \"\"\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
        String authReply = readReply(in);
        if(!authReply.startsWith("250")) {
            log.warn("Tor control port refused authentication: " + authReply);
            return false;
        }

        out.write("SIGNAL NEWNYM\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
        String signalReply = readReply(in);
        if(!signalReply.startsWith("250")) {
            log.warn("Tor control port refused NEWNYM: " + signalReply);
            return false;
        }

        out.write("QUIT\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
        return true;
    }

    /** One reply line from the control port (its final line, for a multi-line reply), within the socket's timeout */
    static String readReply(InputStream in) throws IOException {
        while(true) {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            int c;
            while((c = in.read()) != -1 && c != '\n') {
                if(line.size() >= MAX_REPLY_LINE) {
                    throw new IOException("Tor control reply too long");
                }
                line.write(c);
            }
            if(c == -1 && line.size() == 0) {
                throw new IOException("Tor control port closed the connection");
            }
            String text = line.toString(StandardCharsets.US_ASCII).trim();
            //"250-..." and "250+..." continue a reply; "250 ..." (status, space) ends it
            if(text.length() < 4 || text.charAt(3) == ' ' || c == -1) {
                return text;
            }
        }
    }
}
