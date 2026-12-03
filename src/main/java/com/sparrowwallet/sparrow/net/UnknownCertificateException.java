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
