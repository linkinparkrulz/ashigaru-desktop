package com.sparrowwallet.sparrow.swap;

import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.sparrow.io.Server;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The engine is handed the certificate the wallet trusts for the user's server, so a self-signed server works for swaps too */
class EngineCertificatesTest {
    //Self-signed with CA:TRUE, the kind of certificate the engine refused with "CaUsedAsEndEntity"
    private static final String BODY = "MIIBhDCCASugAwIBAgIUWcdvyvcHc2ZuQhxFdFxV4nWcLggwCgYIKoZIzj0EAwIw"
            + "GDEWMBQGA1UEAwwNZWxlY3RydW0udGVzdDAeFw0yNjExMjkwMjQ3NTlaFw0zNjEx"
            + "MjYwMjQ3NTlaMBgxFjAUBgNVBAMMDWVsZWN0cnVtLnRlc3QwWTATBgcqhkjOPQIB"
            + "BggqhkjOPQMBBwNCAATBDKJVq0jOK+RwZXRNRzNPQj5uPBm+sTP/4xBPazIAi2Fe"
            + "NKUrkCZY4utnn2V7sB/86dz2IN5mGa7NvEjFtDjPo1MwUTAdBgNVHQ4EFgQUegMP"
            + "RtBlOxIg/KE8FLYRQUfljGswHwYDVR0jBBgwFoAUegMPRtBlOxIg/KE8FLYRQUfl"
            + "jGswDwYDVR0TAQH/BAUwAwEB/zAKBggqhkjOPQQDAgNHADBEAiEAzgqqbcCuOK04"
            + "r0I7key4VBqkKOfKQD33X7zRmAlbGGkCHy/913C4cK8OP8vrBdoQz8gq/L0YVAT+"
            + "pMSzdkV4o7c=";

    private static File pem(File dir) throws Exception {
        File file = new File(dir, "server.crt");
        Files.writeString(file.toPath(), "-----BEGIN CERTIFICATE-----\n" + BODY.replaceAll("(.{64})", "$1\n") + "\n-----END CERTIFICATE-----\n");
        return file;
    }

    @Test
    void theCertificateTheWalletTrustsIsHandedOnAsDer(@TempDir File dir) throws Exception {
        Map<String, String> certificates = EngineCertificates.forServer(new Server("ssl://192.168.1.20:50002"), pem(dir));
        assertEquals(Map.of("192.168.1.20", Utils.bytesToHex(Base64.getDecoder().decode(BODY))), certificates);
    }

    @Test
    void aPlainTcpServerHasNoCertificate(@TempDir File dir) throws Exception {
        assertTrue(EngineCertificates.forServer(new Server("tcp://192.168.1.20:50001"), pem(dir)).isEmpty());
        assertTrue(EngineCertificates.forServer(null, null).isEmpty());
    }

    @Test
    void anUnreadableCertificateIsLeftOutNotFatal(@TempDir File dir) throws Exception {
        File junk = new File(dir, "junk.crt");
        Files.writeString(junk.toPath(), "not a certificate");
        assertNull(EngineCertificates.derHex(junk));
        assertNull(EngineCertificates.derHex(null));
        assertNull(EngineCertificates.derHex(new File(dir, "missing.crt")));
    }
}
