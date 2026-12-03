package com.sparrowwallet.sparrow.io;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class StorageSecretsTest {
    //A throwaway self-signed certificate (CN=t3-test), generated for this test only
    private static final String CERT_B64 = "MIIBOzCB4qADAgECAgkAm3lRBpn49NowCgYIKoZIzj0EAwMwEjEQMA4GA1UEAxMHdDMtdGVzdDAeFw0yNjEyMDMxMzQ5MTBaFw0zNjExMzAxMzQ5MTBaMBIxEDAOBgNVBAMTB3QzLXRlc3QwWTATBgcqhkjOPQIBBggqhkjOPQMBBwNCAAT45o5c7wYAZzCyn3aoHce6UMT0+bpmAEEkcx53ZQQoHciELzRQenm1uKZZwgF3TSpk7086mC9YbwRpCw2JYzQioyEwHzAdBgNVHQ4EFgQUBR/1jsXqToNEnzBFcLLpE5ZudJYwCgYIKoZIzj0EAwMDSAAwRQIhAOTTgJqH1aIfFjsdUPOPyYG3Rd3gn3GDaRzp1qHevAe/AiAXv95NWiqoYAFQ5/8NVdjlk1nBT1rMVu6zCAzDC05Fig==";

    @TempDir
    File tempDir;

    private static Certificate cert() throws Exception {
        return CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(CERT_B64)));
    }

    @Test
    void aCertificateIsSavedOwnerOnlyInTheCertsDirectory() throws Exception {
        File certsDir = new File(tempDir, "certs");
        assertTrue(certsDir.mkdirs());
        assertTrue(Storage.saveCertificate(certsDir, "electrum.example.org", cert()));
        File saved = new File(certsDir, "electrum.example.org");
        assertTrue(Files.readString(saved.toPath()).startsWith("-----BEGIN CERTIFICATE-----"));
        if(saved.toPath().getFileSystem().supportedFileAttributeViews().contains("posix")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(saved.toPath())));
        }
    }

    @Test
    void anExistingCertificateWithWiderPermissionsIsTightened() throws Exception {
        File certsDir = new File(tempDir, "certs");
        assertTrue(certsDir.mkdirs());
        File existing = new File(certsDir, "host.example");
        Files.writeString(existing.toPath(), "old");
        Assumptions.assumeTrue(existing.toPath().getFileSystem().supportedFileAttributeViews().contains("posix"));
        Files.setPosixFilePermissions(existing.toPath(), PosixFilePermissions.fromString("rw-rw-rw-"));
        assertTrue(Storage.saveCertificate(certsDir, "host.example", cert()));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(existing.toPath())));
        assertTrue(Files.readString(existing.toPath()).startsWith("-----BEGIN CERTIFICATE-----"));
    }

    @Test
    void aHostNameThatLeavesTheCertsDirectoryIsRefused() throws Exception {
        File certsDir = new File(tempDir, "certs");
        assertTrue(certsDir.mkdirs());
        for(String host : new String[] {"../escape", "../../escape", "sub/dir", "/etc/escape", "..", ".", ""}) {
            assertFalse(Storage.saveCertificate(certsDir, host, cert()), host);
        }
        assertFalse(Storage.saveCertificate(certsDir, null, cert()));
        assertFalse(new File(tempDir, "escape").exists());
        assertFalse(new File(certsDir, "sub").exists());
    }
}
