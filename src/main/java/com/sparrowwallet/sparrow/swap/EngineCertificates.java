package com.sparrowwallet.sparrow.swap;

import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.sparrow.io.Server;
import com.sparrowwallet.sparrow.io.Storage;
import com.sparrowwallet.sparrow.net.Protocol;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Map;

/**
 * The certificate the swap engine must see from the user's Electrum server: the one Ashigaru's own wallet connection
 * trusts. That is the certificate file chosen in Settings → Server, else the one saved the first time the wallet
 * connected (certs/&lt;host&gt;, as {@code TcpOverTlsTransport} saves it). Without it the engine checked a self-signed
 * server against the public authorities and refused it ("invalid peer certificate"), while the wallet was connected.
 * The engine leaves an onion server unchecked whatever is sent: its address already proves who it is.
 */
public final class EngineCertificates {
    private static final Logger log = LoggerFactory.getLogger(EngineCertificates.class);

    private EngineCertificates() {}

    /** Host to the certificate's DER in hex, for the engine; empty for a plain TCP server or when none is trusted yet */
    public static Map<String, String> forServer(Server server, File configuredCertificate) {
        if(server == null || server.getProtocol() != Protocol.SSL) {
            return Map.of();
        }
        String host = server.getHost();
        File file = configuredCertificate != null && configuredCertificate.exists() ? configuredCertificate : Storage.getCertificateFile(host);
        String der = derHex(file);
        return der == null ? Map.of() : Map.of(host, der);
    }

    /** A certificate file (PEM or DER) as DER in hex, or null when there is none or it cannot be read */
    static String derHex(File file) {
        if(file == null || !file.isFile()) {
            return null;
        }
        try(InputStream in = new FileInputStream(file)) {
            Certificate certificate = CertificateFactory.getInstance("X.509").generateCertificate(in);
            return Utils.bytesToHex(certificate.getEncoded());
        } catch(Exception e) {
            log.warn("Could not read the server certificate " + file + " for the swap engine: " + e.getMessage());
            return null;
        }
    }
}
