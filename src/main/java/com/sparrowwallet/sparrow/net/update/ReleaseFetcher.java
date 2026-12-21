package com.sparrowwallet.sparrow.net.update;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.io.Config;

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

    /** The most SHA256SUMS that is read when the release is listed without the API */
    static final int MAX_SUMS_BYTES = 64 * 1024;

    /** A tag or file name taken from GitHub's website: nothing that could change the path it is put into */
    private static final java.util.regex.Pattern SAFE_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]*");

    public static Release fetchLatestRelease() throws IOException {
        try {
            JsonObject json = JsonParser.parseString(get(ReleaseTrust.LATEST_RELEASE_URL)).getAsJsonObject();
            return parseRelease(json);
        } catch(HttpStatusException e) {
            //The API allows 60 requests an hour from one address without an account, and a Tor exit is shared by many people,
            //so it often answers 403 or 429. The website is not limited that way: ask it instead
            if(e.status() != 403 && e.status() != 429) {
                throw e;
            }
            try {
                return fetchLatestReleaseFromWebsite();
            } catch(IOException fallback) {
                throw new IOException(e.getMessage() + " (GitHub's limit on requests without an account; try again later)", fallback);
            }
        }
    }

    /**
     * The latest release without the API: its tag from where github.com's releases/latest page sends you, and its files from its
     * SHA256SUMS, which lists every package. Nothing here is trusted more than the API's answer would be: every file is still checked
     * against SHA256SUMS, and SHA256SUMS against the signed MESSAGE.txt.
     */
    static Release fetchLatestReleaseFromWebsite() throws IOException {
        String tag = tagFromLatestLocation(redirectLocation(ReleaseTrust.LATEST_RELEASE_PAGE_URL));
        byte[] sums = fetchBytes(downloadUrl(tag, ReleaseTrust.SUMS_ASSET), MAX_SUMS_BYTES);
        return releaseFromSums(tag, new String(sums, StandardCharsets.UTF_8));
    }

    /** The tag in the address github.com's releases/latest page redirects to, which must be this repository's release page */
    static String tagFromLatestLocation(String location) throws IOException {
        String prefix = ReleaseTrust.RELEASES_PAGE_URL + "/tag/";
        if(location == null || !location.startsWith(prefix)) {
            throw new IOException("GitHub did not say which release is the latest" + (location == null ? "" : ": " + location));
        }
        String tag = location.substring(prefix.length());
        if(!SAFE_NAME.matcher(tag).matches()) {
            throw new IOException("Unexpected release tag from GitHub: " + tag);
        }
        return tag;
    }

    /** The release's files as SHA256SUMS lists them, plus the files that attest to it */
    static Release releaseFromSums(String tag, String sums) throws IOException {
        List<ReleaseAsset> assets = new ArrayList<>();
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for(String line : sums.split("\\r?\\n")) {
            String[] parts = line.strip().split("\\s+\\*?", 2);
            if(parts.length == 2 && SAFE_NAME.matcher(parts[1]).matches()) {
                names.add(parts[1]);
            }
        }
        if(names.isEmpty()) {
            throw new IOException("The release " + tag + " lists no files in " + ReleaseTrust.SUMS_ASSET);
        }
        names.add(ReleaseTrust.SUMS_ASSET);
        names.add(ReleaseTrust.MESSAGE_ASSET);
        names.add(ReleaseTrust.SIGNATURE_ASSET);
        for(String name : names) {
            assets.add(new ReleaseAsset(name, downloadUrl(tag, name), 0L));
        }
        return new Release(tag, assets);
    }

    static String downloadUrl(String tag, String name) {
        return ReleaseTrust.RELEASES_PAGE_URL + "/download/" + tag + "/" + name;
    }

    /** Where a GET to {@code url} redirects, without following it */
    private static String redirectLocation(String url) throws IOException {
        checkTor(url);
        Proxy proxy = AppServices.getProxy();
        java.util.Map<String, String> headers = java.util.Map.of("User-Agent", "Ashigaru-Desktop", "Accept", "text/html");
        int status;
        String location;
        if(proxy != null) {
            try(com.sparrowwallet.sparrow.net.ProxiedHttp.Response response = com.sparrowwallet.sparrow.net.ProxiedHttp.request("GET", new URL(url), headers, null,
                    proxy, null, CONNECT_TIMEOUT, READ_TIMEOUT, MAX_METADATA_BYTES, null, false)) {
                status = response.status();
                location = response.headers().get("location");
            }
        } else {
            HttpURLConnection connection = (HttpURLConnection)new URL(url).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(CONNECT_TIMEOUT);
            connection.setReadTimeout(READ_TIMEOUT);
            headers.forEach(connection::setRequestProperty);
            try {
                status = connection.getResponseCode();
                location = connection.getHeaderField("Location");
            } finally {
                connection.disconnect();
            }
        }
        if(status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
            throw new HttpStatusException(status, url);
        }
        return location;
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
