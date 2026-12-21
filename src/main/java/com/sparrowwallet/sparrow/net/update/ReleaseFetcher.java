package com.sparrowwallet.sparrow.net.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.net.TorUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Fetches release metadata and files, always through the configured proxy when there is one, so an
 * update check does not announce this install over clearnet.
 */
public class ReleaseFetcher {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ReleaseFetcher.class);

    private static final int CONNECT_TIMEOUT = 30000;
    private static final int READ_TIMEOUT = 60000;
    /** The most any one response may hold through the proxy: the release packages are a few hundred MB; each caller checks its own size too */
    static final long MAX_DOWNLOAD_BYTES = 2L * 1024 * 1024 * 1024;
    /** The most release metadata (the GitHub API's JSON) that is read into memory */
    static final long MAX_METADATA_BYTES = 16L * 1024 * 1024;

    /** A release as published on GitHub. */
    public record Release(String tag, List<ReleaseAsset> assets) {
        public ReleaseAsset asset(String name) {
            return assets.stream().filter(a -> a.name().equals(name)).findFirst().orElse(null);
        }
    }

    /** Reports download progress; returning false cancels the transfer. */
    public interface Progress {
        boolean onProgress(long bytesRead, long total);
    }

    /** A response that was not 200 OK, with its status, so a caller can tell a refusal from a failure */
    public static class HttpStatusException extends IOException {
        private final int status;

        public HttpStatusException(int status, String url) {
            super("HTTP " + status + " for " + url);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    /** How many times a refused check gets a new Tor identity and asks again */
    static final int MAX_NEW_IDENTITIES = 2;
    /** Tor acts on at most one NEWNYM every 10 seconds, so a second one sooner would not give a new exit */
    static final long NEW_IDENTITY_WAIT_MILLIS = 10_000;

    /** Gets a new Tor identity: new circuits, so most likely a new exit, for new connections. Replaced in tests */
    static Runnable newIdentity = () -> TorUtils.changeIdentity(AppServices.getTorProxy());
    /** Waits; replaced in tests */
    static java.util.function.LongConsumer pause = millis -> {
        try {
            Thread.sleep(millis);
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    };
    /** Whether requests go through Tor, so a new identity can help; replaced in tests */
    static java.util.function.BooleanSupplier overTor = AppServices::isUsingProxy;
    /** The API's latest release as JSON; replaced in tests */
    static Fetch latestJson = () -> get(ReleaseTrust.LATEST_RELEASE_URL);

    interface Fetch {
        String get() throws IOException;
    }

    public static Release fetchLatestRelease() throws IOException {
        for(int identities = 0; ; identities++) {
            try {
                return parseRelease(JsonParser.parseString(latestJson.get()).getAsJsonObject());
            } catch(HttpStatusException e) {
                //The API allows 60 requests an hour from one address without an account, and a Tor exit is shared by many people,
                //so it often answers 403 or 429. Another exit has its own allowance: get a new Tor identity and ask again
                if((e.status() != 403 && e.status() != 429) || !overTor.getAsBoolean()) {
                    throw e;
                }
                if(identities >= MAX_NEW_IDENTITIES) {
                    throw new IOException(e.getMessage() + " (GitHub's limit on requests without an account, from "
                            + (MAX_NEW_IDENTITIES + 1) + " Tor exits; try again later)", e);
                }
                log.info("GitHub refused the update check (HTTP " + e.status() + "); asking again with a new Tor identity");
                newIdentity.run();
                pause.accept(identities == 0 ? 2_000 : NEW_IDENTITY_WAIT_MILLIS);
            }
        }
    }

    private static void checkTor(String url) throws IOException {
        if(Config.get().requiresInternalTor() && !AppServices.isTorRunning()) {
            throw new IOException("The bundled Tor is not running; refusing to connect to " + url + " over clearnet");
        }
    }

    static Release parseRelease(JsonObject json) throws IOException {
        JsonElement tagElement = json.get("tag_name");
        if(tagElement == null || tagElement.isJsonNull()) {
            throw new IOException("The latest release has no tag");
        }

        List<ReleaseAsset> assets = new ArrayList<>();
        JsonElement assetsElement = json.get("assets");
        if(assetsElement != null && assetsElement.isJsonArray()) {
            for(JsonElement element : assetsElement.getAsJsonArray()) {
                JsonObject asset = element.getAsJsonObject();
                JsonElement name = asset.get("name");
                JsonElement url = asset.get("browser_download_url");
                if(name == null || url == null || name.isJsonNull() || url.isJsonNull()) {
                    continue;
                }
                JsonElement size = asset.get("size");
                assets.add(new ReleaseAsset(name.getAsString(), url.getAsString(),
                        size == null || size.isJsonNull() ? 0L : size.getAsLong()));
            }
        }

        return new Release(tagElement.getAsString(), assets);
    }

    /** Downloads a small text asset, such as SHA256SUMS or the signature, into memory. */
    public static byte[] fetchBytes(String url, int maxBytes) throws IOException {
        Opened connection = open(url, "text/plain, */*");
        try(InputStream in = connection.in()) {
            byte[] buffer = new byte[8192];
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            int read;
            while((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
                if(out.size() > maxBytes) {
                    throw new IOException("Attestation file at " + url + " is larger than expected");
                }
            }
            return out.toByteArray();
        } finally {
            connection.close();
        }
    }

    /**
     * Downloads to a temporary file beside the destination and moves it into place only on success,
     * so a cancelled or failed transfer never leaves something that looks like a complete download.
     */
    public static void download(String url, Path destination, long expectedSize, Progress progress) throws IOException {
        Files.createDirectories(destination.getParent());
        checkFreeSpace(destination, expectedSize);

        Path partial = destination.resolveSibling(destination.getFileName() + ".part");
        Opened connection = open(url, "application/octet-stream, */*");
        long total = connection.contentLength();
        if(total <= 0) {
            total = expectedSize;
        }

        try(InputStream in = connection.in(); OutputStream out = Files.newOutputStream(partial)) {
            byte[] buffer = new byte[64 * 1024];
            long read = 0;
            int count;
            while((count = in.read(buffer)) > 0) {
                out.write(buffer, 0, count);
                read += count;
                if(progress != null && !progress.onProgress(read, total)) {
                    throw new CancelledException();
                }
            }
        } catch(IOException e) {
            Files.deleteIfExists(partial);
            throw e;
        } finally {
            connection.close();
        }

        Files.move(partial, destination, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Thrown when the user cancels a download; distinguishable from a genuine transfer failure. */
    public static class CancelledException extends IOException {
        public CancelledException() {
            super("Download cancelled");
        }
    }

    private static void checkFreeSpace(Path destination, long expectedSize) throws IOException {
        if(expectedSize <= 0) {
            return;
        }

        //Leave room for the temporary file and the move, rather than filling the disk exactly
        long required = expectedSize * 2;
        long usable = destination.getParent().toFile().getUsableSpace();
        if(usable > 0 && usable < required) {
            throw new IOException("Not enough free space to download the update: "
                    + (required / 1024 / 1024) + " MB needed, " + (usable / 1024 / 1024) + " MB available");
        }
    }

    private static String get(String url) throws IOException {
        Opened connection = open(url, "application/vnd.github+json");
        if(connection.contentLength() > MAX_METADATA_BYTES) {
            connection.close();
            throw new IOException("Release information at " + url + " is larger than expected");
        }
        StringBuilder builder = new StringBuilder();
        try(BufferedReader reader = new BufferedReader(new InputStreamReader(capped(connection.in(), MAX_METADATA_BYTES), StandardCharsets.UTF_8))) {
            String line;
            while((line = reader.readLine()) != null) {
                builder.append(line).append('\n');
            }
        } finally {
            connection.close();
        }
        return builder.toString();
    }

    /** An open response: its body, its length if known (-1 otherwise), and how to close it */
    record Opened(InputStream in, long contentLength, java.io.Closeable closer) implements java.io.Closeable {
        @Override
        public void close() {
            try {
                closer.close();
            } catch(IOException e) {
                //Closing after the body was read; nothing to do
            }
        }
    }

    private static Opened open(String url, String accept) throws IOException {
        checkTor(url);

        Proxy proxy = AppServices.getProxy();
        //GitHub rejects API requests without a User-Agent
        java.util.Map<String, String> headers = java.util.Map.of("User-Agent", "Ashigaru-Desktop", "Accept", accept);
        if(proxy != null) {
            //Through the proxy with the name unresolved: HttpURLConnection would look github.com up on this computer first (AD-38)
            com.sparrowwallet.sparrow.net.ProxiedHttp.Response response = com.sparrowwallet.sparrow.net.ProxiedHttp.request("GET", new URL(url), headers, null,
                    proxy, null, CONNECT_TIMEOUT, READ_TIMEOUT, MAX_DOWNLOAD_BYTES);
            if(response.status() != HttpURLConnection.HTTP_OK) {
                response.close();
                throw new HttpStatusException(response.status(), url);
            }
            return new Opened(response.body(), response.contentLength(), response);
        }

        HttpURLConnection connection = (HttpURLConnection)new URL(url).openConnection();
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(CONNECT_TIMEOUT);
        connection.setReadTimeout(READ_TIMEOUT);
        headers.forEach(connection::setRequestProperty);

        int code = connection.getResponseCode();
        if(code != HttpURLConnection.HTTP_OK) {
            connection.disconnect();
            throw new HttpStatusException(code, url);
        }

        //The same cap as through the proxy: a declared length over it is refused at once, and a body that runs past it fails when it does
        long contentLength = connection.getContentLengthLong();
        if(contentLength > MAX_DOWNLOAD_BYTES) {
            connection.disconnect();
            throw new IOException("Response too large: " + contentLength + " bytes for " + url);
        }
        return new Opened(capped(connection.getInputStream(), MAX_DOWNLOAD_BYTES), contentLength, connection::disconnect);
    }

    /** A stream that fails once more than {@code cap} bytes have been read from it */
    static InputStream capped(InputStream in, long cap) {
        return new java.io.FilterInputStream(in) {
            private long count;

            private void counted(long n) throws IOException {
                count += n;
                if(count > cap) {
                    throw new IOException("Response too large: more than " + cap + " bytes");
                }
            }

            @Override
            public int read() throws IOException {
                int c = super.read();
                if(c != -1) {
                    counted(1);
                }
                return c;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                if(n > 0) {
                    counted(n);
                }
                return n;
            }

            @Override
            public long skip(long n) throws IOException {
                long skipped = super.skip(n);
                counted(skipped);
                return skipped;
            }
        };
    }

    private ReleaseFetcher() {}
}
