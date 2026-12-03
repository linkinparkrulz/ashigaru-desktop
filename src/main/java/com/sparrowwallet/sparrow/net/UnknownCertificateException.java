package com.sparrowwallet.sparrow.net;

import java.security.cert.Certificate;
import java.security.cert.CertificateException;

/**
 * A clearnet server's certificate that no recognised authority vouches for (or that is not for the server's name), and that the user has not
 * approved before. The certificate is carried so the user can be asked whether to trust it; approving it pins it (trust on first use).
 */
public class UnknownCertificateException extends CertificateException {
    private final Certificate certificate;

    public UnknownCertificateException(String message, Certificate certificate, Throwable cause) {
        super(message, cause);
        this.certificate = certificate;
    }

    public Certificate getCertificate() {
        return certificate;
    }

    /**
     * The unrecognised-certificate dialog: it does not call a hostname mismatch "expected", says that Yes pins this exact
     * certificate, and labels the fingerprint so it can be checked against the operator's published one.
     */
    public String approvalMessage(String host) {
        return "The certificate provided by the server at " + host +
                " is not signed by a recognised authority, or is not for this name." +
                "\n\nIf this is your own server with a self-signed certificate, that is expected. If you chose a public or CA-signed server, or the name does not match, do not continue." +
                "\n\nSHA-256 of the certificate:\n" + getFingerprint() +
                "\n\nYes pins this exact certificate. Later connections will require it, and will warn if it changes." +
                "\n\nTrust this certificate for this server?";
    }

    /** The certificate's SHA-256 fingerprint (colon separated hex), for the user to compare with the server's own */
    public String getFingerprint() {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(certificate.getEncoded());
            StringBuilder sb = new StringBuilder();
            for(int i = 0; i < digest.length; i++) {
                if(i > 0) {
                    sb.append(':');
                }
                sb.append(String.format(java.util.Locale.ROOT, "%02X", digest[i]));
            }
            return sb.toString();
        } catch(Exception e) {
            return "unknown";
        }
    }
}
