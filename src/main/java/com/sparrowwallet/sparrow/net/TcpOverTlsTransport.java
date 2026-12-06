package com.sparrowwallet.sparrow.net;

import com.google.common.net.HostAndPort;
import com.sparrowwallet.sparrow.io.Storage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.*;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.*;
import java.security.cert.*;
import java.security.cert.Certificate;

public class TcpOverTlsTransport extends TcpTransport {
    private static final Logger log = LoggerFactory.getLogger(TcpOverTlsTransport.class);

    protected final SSLSocketFactory sslSocketFactory;
    //The pinned certificate file, or null when the certificate is checked against authorities (clearnet) or not at all (onion)
    protected final File pinnedCertificate;

    public TcpOverTlsTransport(HostAndPort server) throws NoSuchAlgorithmException, KeyManagementException, CertificateException, KeyStoreException, IOException {
        super(server);

        this.pinnedCertificate = Storage.getCertificateFile(server.getHost());
        TrustManager[] trustManagers = getTrustManagers(pinnedCertificate);

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, trustManagers, new SecureRandom());

        this.sslSocketFactory = sslContext.getSocketFactory();
    }

    public TcpOverTlsTransport(HostAndPort server, File crtFile) throws IOException, CertificateException, NoSuchAlgorithmException, KeyStoreException, KeyManagementException {
        super(server);

        this.pinnedCertificate = crtFile;
        TrustManager[] trustManagers = getTrustManagers(crtFile);

        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, trustManagers, null);

        sslSocketFactory = sslContext.getSocketFactory();
    }

    /**
     * How the server's certificate is checked:
     * <ul>
     * <li>a pinned certificate (configured by the user, or approved / first seen earlier) is the only certificate trusted;</li>
     * <li>with no pin, an onion server's certificate is not checked against authorities: the onion address already authenticates the server;</li>
     * <li>with no pin, a clearnet server's certificate must chain to a recognised authority and be for the server's name. One that does not is
     *     refused with an {@link UnknownCertificateException}, so the user can approve it. Approving (Yes) pins that exact certificate;
     *     a successful CA-checked handshake is not pinned. This is how a private server with a self-signed certificate is added.</li>
     * </ul>
     */
    private TrustManager[] getTrustManagers(File crtFile) throws IOException, CertificateException, NoSuchAlgorithmException, KeyStoreException {
        if(crtFile == null) {
            if(Protocol.isOnionHost(server.getHost())) {
                return new TrustManager[] { new OnionTrustManager(server.getHost()) };
            }
            return new TrustManager[] { new AuthorityTrustManager(server.getHost(), defaultTrustManager()) };
        }

        Certificate certificate;
        try(FileInputStream crtStream = new FileInputStream(crtFile)) {
            certificate = CertificateFactory.getInstance("X.509").generateCertificate(crtStream);
        }
        if(certificate instanceof X509Certificate) {
            try {
                X509Certificate x509Certificate = (X509Certificate)certificate;
                x509Certificate.checkValidity();
            } catch(CertificateExpiredException e) {
                //Allow expired certificates so long as they have been previously used or explicitly approved
                //These will usually be self-signed certificates that users may not have the expertise to renew
            } catch(CertificateException e) {
                //Keep trusting only the pinned certificate (e.g. one not yet valid due to clock skew) rather than silently falling back to trusting any certificate
                log.warn("Pinned certificate for " + server.getHost() + " is not currently valid: " + e.getMessage());
            }
        }

        KeyStore keyStore = KeyStore.getInstance(KeyStore.getDefaultType());
        keyStore.load(null, null);
        keyStore.setCertificateEntry("electrum-server", certificate);

        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init(keyStore);

        return trustManagerFactory.getTrustManagers();
    }

    /** The platform's trust manager (the JDK's recognised authorities) */
    static X509ExtendedTrustManager defaultTrustManager() throws NoSuchAlgorithmException, KeyStoreException {
        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagerFactory.init((KeyStore)null);
        for(TrustManager trustManager : trustManagerFactory.getTrustManagers()) {
            if(trustManager instanceof X509ExtendedTrustManager extendedTrustManager) {
                return extendedTrustManager;
            }
        }
        throw new KeyStoreException("No default X509 trust manager");
    }

    /** Whether the handshake checks the certificate against authorities and the server's name (no pin, clearnet host) */
    protected boolean verifiesHostname() {
        return pinnedCertificate == null && !Protocol.isOnionHost(server.getHost());
    }

    private static void requireCertificate(X509Certificate[] certs) throws CertificateException {
        if(certs == null || certs.length == 0) {
            throw new CertificateException("No server certificate provided");
        }
    }

    /** An unpinned onion server: no authority check (the onion address authenticates the server); an expired certificate still needs approval */
    static final class OnionTrustManager extends X509ExtendedTrustManager {
        private final String host;

        OnionTrustManager(String host) {
            this.host = host;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] certs, String authType) throws CertificateException {
            requireCertificate(certs);
            try {
                certs[0].checkValidity();
            } catch(CertificateExpiredException e) {
                if(Storage.getCertificateFile(host) == null) {
                    throw new UnknownCertificateExpiredException(e.getMessage(), certs[0]);
                }
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] certs, String authType, java.net.Socket socket) throws CertificateException {
            checkServerTrusted(certs, authType);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] certs, String authType, SSLEngine engine) throws CertificateException {
            checkServerTrusted(certs, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] certs, String authType) throws CertificateException {
            throw new CertificateException("Not a server");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] certs, String authType, java.net.Socket socket) throws CertificateException {
            throw new CertificateException("Not a server");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] certs, String authType, SSLEngine engine) throws CertificateException {
            throw new CertificateException("Not a server");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /**
     * An unpinned clearnet server: the platform's authorities, and the server's name (the socket's endpoint identification is set to HTTPS).
     * A certificate they refuse is reported as an {@link UnknownCertificateException} (or, when expired, an {@link UnknownCertificateExpiredException})
     * so that the user can approve and pin it.
     */
    static final class AuthorityTrustManager extends X509ExtendedTrustManager {
        private final String host;
        private final X509ExtendedTrustManager delegate;

        AuthorityTrustManager(String host, X509ExtendedTrustManager delegate) {
            this.host = host;
            this.delegate = delegate;
        }

        private void checkExpired(X509Certificate[] certs) throws CertificateException {
            requireCertificate(certs);
            try {
                certs[0].checkValidity();
            } catch(CertificateExpiredException e) {
                throw new UnknownCertificateExpiredException(e.getMessage(), certs[0]);
            }
        }

        private CertificateException unknown(X509Certificate[] certs, CertificateException e) {
            if(e instanceof UnknownCertificateExpiredException) {
                return e;
            }
            return new UnknownCertificateException("The certificate of " + host + " is not signed by a recognised authority, or is not for this name", certs[0], e);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] certs, String authType) throws CertificateException {
            //Without a socket the name cannot be checked: only reached if the JDK bypasses the extended methods, so refuse
            checkExpired(certs);
            throw unknown(certs, new CertificateException("the server's name could not be checked"));
        }

        @Override
        public void checkServerTrusted(X509Certificate[] certs, String authType, java.net.Socket socket) throws CertificateException {
            checkExpired(certs);
            try {
                delegate.checkServerTrusted(certs, authType, socket);
            } catch(CertificateException e) {
                throw unknown(certs, e);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] certs, String authType, SSLEngine engine) throws CertificateException {
            checkExpired(certs);
            try {
                delegate.checkServerTrusted(certs, authType, engine);
            } catch(CertificateException e) {
                throw unknown(certs, e);
            }
        }

        @Override
        public void checkClientTrusted(X509Certificate[] certs, String authType) throws CertificateException {
            throw new CertificateException("Not a server");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] certs, String authType, java.net.Socket socket) throws CertificateException {
            throw new CertificateException("Not a server");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] certs, String authType, SSLEngine engine) throws CertificateException {
            throw new CertificateException("Not a server");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return delegate.getAcceptedIssuers();
        }
    }

    protected void createSocket() throws IOException {
        socket = sslSocketFactory.createSocket();
        socket.connect(SocketTargets.target(server.getHost(), server.getPortOrDefault(Protocol.SSL.getDefaultPort()), false));
        startHandshake((SSLSocket)socket);
    }

    protected void startHandshake(SSLSocket sslSocket) throws IOException {
        if(verifiesHostname()) {
            SSLParameters sslParameters = sslSocket.getSSLParameters();
            sslParameters.setEndpointIdentificationAlgorithm("HTTPS");
            sslSocket.setSSLParameters(sslParameters);
        }
        sslSocket.addHandshakeCompletedListener(event -> {
            if(shouldSaveCertificate()) {
                try {
                    Certificate[] certs = event.getPeerCertificates();
                    if(certs.length > 0) {
                        Storage.saveCertificate(server.getHost(), certs[0]);
                    }
                } catch(SSLPeerUnverifiedException e) {
                    log.warn("Attempting to retrieve certificate for unverified peer", e);
                }
            }
        });

        sslSocket.startHandshake();
    }

    protected boolean shouldSaveCertificate() {
        //Never on a successful handshake. A CA-checked clearnet certificate renews often; silently pinning it would treat every
        //renewal as a change and train the user to click through. A certificate is saved only when the user answers Yes on the
        //unrecognised or expired dialog (trust on first use), or when they configured a cert file themselves.
        return false;
    }

    @Override
    protected int getDefaultPort() {
        return Protocol.SSL.getDefaultPort();
    }
}
