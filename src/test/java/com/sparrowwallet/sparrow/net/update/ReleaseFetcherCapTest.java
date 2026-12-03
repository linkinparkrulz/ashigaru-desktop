package com.sparrowwallet.sparrow.net.update;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.*;

/** T2(e): ReleaseFetcher's download cap also holds without a proxy and for release metadata */
class ReleaseFetcherCapTest {
    @Test
    void aStreamPastTheCapFails() throws IOException {
        InputStream within = ReleaseFetcher.capped(new ByteArrayInputStream(new byte[10]), 10);
        assertEquals(10, within.readAllBytes().length);

        InputStream over = ReleaseFetcher.capped(new ByteArrayInputStream(new byte[11]), 10);
        IOException refused = assertThrows(IOException.class, over::readAllBytes);
        assertTrue(refused.getMessage().contains("too large"), refused.getMessage());

        InputStream single = ReleaseFetcher.capped(new ByteArrayInputStream(new byte[3]), 2);
        single.read();
        single.read();
        assertThrows(IOException.class, single::read);
    }

    @Test
    void everyPathIsCapped() throws IOException {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/sparrowwallet/sparrow/net/update/ReleaseFetcher.java"));
        assertTrue(source.contains("capped(connection.getInputStream(), MAX_DOWNLOAD_BYTES)"), "the direct path");
        assertTrue(source.contains("capped(connection.in(), MAX_METADATA_BYTES)"), "get()");
        assertTrue(source.contains("contentLength > MAX_DOWNLOAD_BYTES"), "a declared length over the cap is refused at once");
    }
}
