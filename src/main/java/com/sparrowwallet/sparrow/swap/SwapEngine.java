package com.sparrowwallet.sparrow.swap;

import com.google.common.net.HostAndPort;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sparrowwallet.drongo.Utils;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Java side of the embedded eigenwallet swap engine. Mainnet only. The engine reaches makers,
 * Electrum and the Monero node through Ashigaru's Tor and nothing else, so it cannot be started
 * without the Tor SOCKS proxy.
 *
 * <p>Calls block: {@link #start} waits for the engine to come up, so callers run them off the
 * JavaFX thread. Requests from the engine are handed to the {@link SwapHost} on a worker thread and
 * answered when the host's future completes.
 */
public class SwapEngine {
    private static final Logger log = LoggerFactory.getLogger(SwapEngine.class);
    private static final Gson GSON = new Gson();
    //JNA finds libashigaru_swap.so / .dylib / ashigaru_swap.dll under <os>-<arch>/ in the resources
    private static final String BUNDLED_NAME = "ashigaru_swap";

    private final SwapEngineLibrary library;
    /** Host requests (sign, fee rate, proofs...) run on a few threads at once; the engine asks one thing at a time per swap */
    static final int REQUEST_THREADS = 4;
    /** Requests beyond the busy threads wait here; past it a request is declined at once rather than piling up */
    static final int REQUEST_QUEUE = 64;
    //A "busy" decline must not fail a refund, punish, lock or approval; these wait for a slot instead
    private static final java.util.Set<String> MUST_QUEUE = java.util.Set.of("sign", "prove", "fund_lock", "approve");
    /** Notifications (progress, log lines) waiting for the host. The engine's forwarder thread waits when it is full, which is its backpressure */
    static final int NOTIFICATION_QUEUE = 1024;
    //Notifications run on one thread, in the order the engine sent them (a swap's progress must not be shown out of order);
    //requests on a small bounded pool, so a slow signing prompt does not hold up progress. Both made on start, stopped on shutdown.
    private volatile ThreadPoolExecutor notifications;
    private volatile ThreadPoolExecutor requests;
    //Held for as long as the engine lives: native code keeps calling it, and a collected JNA
    //callback crashes the JVM
    private SwapEngineLibrary.RequestCallback callback;
    private volatile SwapHost host;

    private SwapEngine(SwapEngineLibrary library) {
        this.library = library;
    }

    /** Loads the library bundled in the app's resources, which only swap builds include */
    public static SwapEngine loadBundled() throws SwapEngineException {
        //By class loader, as JNA itself looks: the <os>-<arch>/ folders are not packages of any module
        if(SwapEngine.class.getClassLoader().getResource(com.sun.jna.Platform.RESOURCE_PREFIX + "/" + System.mapLibraryName(BUNDLED_NAME)) == null) {
            throw new SwapEngineException("This build does not include the swap engine");
        }
        try {
            if(com.sun.jna.Platform.isWindows()) {
                loadWindowsRuntime();
            }
            return new SwapEngine(Native.load(BUNDLED_NAME, SwapEngineLibrary.class));
        } catch(UnsatisfiedLinkError | java.io.IOException e) {
            throw new SwapEngineException("The swap engine could not load: " + e.getMessage(), e);
        }
    }

    /**
     * The engine is cross-compiled with MinGW, whose runtime DLLs Windows does not have; swap builds
     * ship the ones it imports beside it. JNA unpacks the engine on its own, where Windows would not
     * find them, so they are loaded first: Windows then resolves the engine's imports from the
     * modules already in the process. libwinpthread comes first, as the other two import it.
     */
    private static void loadWindowsRuntime() throws java.io.IOException {
        Map<String, byte[]> dlls = new LinkedHashMap<>();
        for(String dll : List.of("libwinpthread-1.dll", "libgcc_s_seh-1.dll", "libstdc++-6.dll")) {
            try(java.io.InputStream in = SwapEngine.class.getClassLoader().getResourceAsStream(com.sun.jna.Platform.RESOURCE_PREFIX + "/" + dll)) {
                if(in != null) {
                    dlls.put(dll, in.readAllBytes());
                }
            }
        }
        if(dlls.isEmpty()) {
            return;
        }
        for(java.nio.file.Path file : installRuntime(com.sparrowwallet.sparrow.io.Storage.getSparrowHome().toPath().resolve(RUNTIME_DIR), dlls)) {
            System.load(file.toAbsolutePath().toString());
            log.debug("Loaded " + file.getFileName() + " for the swap engine");
        }
    }

    /** Under the app's home folder: one folder per set of MinGW runtime DLLs, named by their hash */
    static final String RUNTIME_DIR = "swap-runtime";

    /**
     * Puts the runtime DLLs in {@code base}/&lt;hash of their names and contents&gt;/ and returns their paths, in the order given. The folder
     * is the same every run of the same build, so nothing is left in the temp folder each start (Windows cannot delete a loaded DLL on
     * exit, so deleteOnExit never worked), and a different build gets its own folder. A file already there is used only when it is
     * byte for byte the shipped one; anything else is replaced before it is loaded. Folders of other builds are removed when possible.
     */
    static List<java.nio.file.Path> installRuntime(java.nio.file.Path base, Map<String, byte[]> dlls) throws java.io.IOException {
        java.security.MessageDigest digest = sha256();
        for(Map.Entry<String, byte[]> dll : dlls.entrySet()) {
            digest.update(dll.getKey().getBytes(StandardCharsets.UTF_8));
            digest.update((byte)0);
            digest.update(dll.getValue());
        }
        String hash = Utils.bytesToHex(digest.digest()).substring(0, 16);
        java.nio.file.Path dir = base.resolve(hash);
        java.nio.file.Files.createDirectories(dir);

        List<java.nio.file.Path> files = new ArrayList<>();
        for(Map.Entry<String, byte[]> dll : dlls.entrySet()) {
            java.nio.file.Path file = dir.resolve(dll.getKey());
            if(!java.nio.file.Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    || !java.util.Arrays.equals(java.nio.file.Files.readAllBytes(file), dll.getValue())) {
                java.nio.file.Path temp = java.nio.file.Files.createTempFile(dir, dll.getKey(), ".tmp");
                try {
                    java.nio.file.Files.write(temp, dll.getValue());
                    java.nio.file.Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } finally {
                    java.nio.file.Files.deleteIfExists(temp);
                }
            }
            files.add(file);
        }

        try(java.nio.file.DirectoryStream<java.nio.file.Path> others = java.nio.file.Files.newDirectoryStream(base)) {
            for(java.nio.file.Path other : others) {
                if(!other.equals(dir) && java.nio.file.Files.isDirectory(other, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                    deleteQuietly(other);
                }
            }
        } catch(java.io.IOException e) {
            log.debug("Could not tidy " + base, e);
        }
        return files;
    }

    private static void deleteQuietly(java.nio.file.Path dir) {
        //An older build's DLLs may still be loaded by another running Ashigaru; then they stay until a later start
        try(java.nio.file.DirectoryStream<java.nio.file.Path> files = java.nio.file.Files.newDirectoryStream(dir)) {
            for(java.nio.file.Path file : files) {
                java.nio.file.Files.deleteIfExists(file);
            }
            java.nio.file.Files.deleteIfExists(dir);
        } catch(java.io.IOException e) {
            log.debug("Could not remove " + dir, e);
        }
    }

    private static java.security.MessageDigest sha256() {
        try {
            return java.security.MessageDigest.getInstance("SHA-256");
        } catch(java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static SwapEngine load(File libraryFile) throws SwapEngineException {
        try {
            return new SwapEngine(Native.load(libraryFile.getAbsolutePath(), SwapEngineLibrary.class));
        } catch(UnsatisfiedLinkError e) {
            throw new SwapEngineException("Could not load the swap engine from " + libraryFile, e);
        }
    }

    /**
     * Starts the engine, replacing one already running. With a host and swap settings it can swap;
     * without, it only fetches quotes.
     *
     * @param electrumUrls e.g. tcp://host.onion:50001, reached through Tor
     * @param moneroNodes  onion host:port of each Monero node, reached through Tor over plain HTTP: the
     *                     first is the engine's node, the others witnesses that must agree with it
     * @param pastDataDirs earlier identities' data directories, read for the list of past swaps
     */
    //The certificates the next start hands the engine, by server host (see EngineCertificates)
    private java.util.Map<String, String> electrumCertificates = java.util.Map.of();

    /** The certificate the wallet trusts for each Electrum server, DER in hex, used by the next {@link #start} */
    public void setElectrumCertificates(java.util.Map<String, String> certificates) {
        this.electrumCertificates = certificates == null ? java.util.Map.of() : java.util.Map.copyOf(certificates);
    }

    public void start(File dataDir, HostAndPort torProxy, byte[] seed, SwapHost host, List<String> electrumUrls,
                      List<String> moneroNodes, List<File> pastDataDirs) throws SwapEngineException {
        try {
            if(seed.length != 32) {
                throw new IllegalArgumentException("Swap seed must be 32 bytes");
            }
            startWithSeed(dataDir, torProxy, seed, host, electrumUrls, moneroNodes, pastDataDirs);
        } finally {
            //identity.getSeed() is a clone. as_init blocks until Rust has copied the seed into Engine
            //and wiped its own JSON/hex buffers. The Java hex String and JNA-converted copy are
            //immutable / already handed off; this zeroes the only buffer we still own.
            java.util.Arrays.fill(seed, (byte)0);
        }
    }

    private void startWithSeed(File dataDir, HostAndPort torProxy, byte[] seed, SwapHost host, List<String> electrumUrls,
                      List<String> moneroNodes, List<File> pastDataDirs) throws SwapEngineException {
        startExecutors();
        if(host != null) {
            this.host = host;
            callback = this::onRequest;
            call(() -> library.as_set_callback(callback));
        }

        JsonObject config = new JsonObject();
        config.addProperty("dataDir", dataDir.getAbsolutePath());
        config.addProperty("socksHost", torProxy.getHost());
        config.addProperty("socksPort", torProxy.getPort());
        config.addProperty("seedHex", Utils.bytesToHex(seed));
        JsonArray past = new JsonArray();
        pastDataDirs.forEach(dir -> past.add(dir.getAbsolutePath()));
        config.add("pastDataDirs", past);
        if(host != null && electrumUrls != null && !electrumUrls.isEmpty() && moneroNodes != null && !moneroNodes.isEmpty()) {
            JsonObject swap = new JsonObject();
            JsonArray urls = new JsonArray();
            electrumUrls.forEach(urls::add);
            swap.add("electrumUrls", urls);
            JsonArray nodes = new JsonArray();
            moneroNodes.forEach(nodes::add);
            swap.add("moneroNodes", nodes);
            //Host to the certificate (DER, hex) the wallet's own connection trusts: the engine requires exactly it of that server
            JsonObject certificates = new JsonObject();
            electrumCertificates.forEach(certificates::addProperty);
            swap.add("electrumCertificates", certificates);
            config.add("swap", swap);
        }
        call(() -> library.as_init(GSON.toJson(config)));
    }

    /** Stops the engine. Unfinished swaps resume when an engine with the same data directory starts. */
    public void shutdown() throws SwapEngineException {
        try {
            call(library::as_shutdown);
        } finally {
            //After the engine: it sends nothing more once stopped. Queued notifications still reach the host; requests in hand finish,
            //and their answers are refused by the stopped engine as they would be after a timeout
            stopExecutors();
        }
    }

    private synchronized void startExecutors() {
        if(notifications == null || notifications.isShutdown()) {
            notifications = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(NOTIFICATION_QUEUE),
                    daemon("SwapEngine-notify"), (task, executor) -> waitForRoom(task, executor));
        }
        if(requests == null || requests.isShutdown()) {
            requests = new ThreadPoolExecutor(REQUEST_THREADS, REQUEST_THREADS, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(REQUEST_QUEUE),
                    daemon("SwapEngine-request"), new ThreadPoolExecutor.AbortPolicy());
            requests.allowCoreThreadTimeOut(true);
        }
    }

    private synchronized void stopExecutors() {
        if(notifications != null) {
            notifications.shutdown();
        }
        if(requests != null) {
            requests.shutdown();
        }
    }

    /** Whether both executors have stopped, for tests */
    boolean executorsStopped() {
        return (notifications == null || notifications.isShutdown()) && (requests == null || requests.isShutdown());
    }

    private static ThreadFactory daemon(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * A full notification queue makes the caller (the engine's single notify thread, never an engine worker) wait
     * until there is room, so progress and swap_stopped are not dropped and the order holds. Returns false only
     * once the executor is shutting down (or the wait is interrupted). Log lines are dropped on the Rust side
     * when its queue is full; this path is for notifications Rust already decided to keep.
     */
    private static boolean waitForRoom(Runnable task, ThreadPoolExecutor executor) {
        try {
            while(!executor.isShutdown()) {
                if(executor.getQueue().offer(task, 1, TimeUnit.SECONDS)) {
                    return true;
                }
            }
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log.debug("Dropped a swap engine notification: the engine has stopped");
        return false;
    }

    private void onRequest(long requestId, Pointer kindPointer, Pointer payloadPointer) {
        //Copy now: the strings are only valid during this call
        String kind = kindPointer.getString(0, StandardCharsets.UTF_8.name());
        String payloadJson = payloadPointer.getString(0, StandardCharsets.UTF_8.name());
        ThreadPoolExecutor executor = requestId == 0 ? notifications : requests;
        Runnable task = () -> dispatch(requestId, kind, payloadJson);
        try {
            if(executor == null) {
                throw new RejectedExecutionException("not started");
            }
            executor.execute(task);
        } catch(RejectedExecutionException e) {
            if(requestId == 0) {
                return;
            }
            //sign (refund/punish too), prove, fund_lock and approve must not fail a swap step as "busy"
            if(MUST_QUEUE.contains(kind)) {
                if(executor == null || !waitForRoom(task, executor)) {
                    answer(requestId, null, "The swap engine has stopped");
                }
                return;
            }
            log.info("Declined swap engine request " + kind + ": too many requests waiting");
            answer(requestId, null, "Ashigaru is busy; try again");
        }
    }

    private void dispatch(long requestId, String kind, String payloadJson) {
        SwapHost current = host;
        JsonElement parsed = JsonParser.parseString(payloadJson);
        JsonObject payload = parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
        if(requestId == 0) {
            if(current != null) {
                current.onNotification(kind, payload);
            }
            return;
        }

        if(current == null) {
            answer(requestId, null, "No swap host");
            return;
        }
        current.handle(kind, payload).whenComplete((result, error) -> {
            if(error != null) {
                log.info("Declined swap engine request " + kind + ": " + error.getMessage());
            }
            answer(requestId, result, error == null ? null : String.valueOf(error.getMessage()));
        });
    }

    private void answer(long requestId, JsonElement result, String error) {
        JsonObject answer = new JsonObject();
        if(error != null) {
            answer.addProperty("error", error);
        } else {
            answer.add("ok", result);
        }
        try {
            call(() -> library.as_respond(requestId, GSON.toJson(answer)));
        } catch(SwapEngineException e) {
            //Usually a request that already timed out on the engine side
            log.debug("Swap engine did not take the answer to request " + requestId, e);
        }
    }

    /** Quotes from the makers discovered so far. Discovery keeps running, so the list grows over time. */
    public List<Quote> listQuotes() throws SwapEngineException {
        JsonElement result = call(library::as_list_quotes);
        List<Quote> quotes = new ArrayList<>();
        for(JsonElement element : result.getAsJsonArray()) {
            JsonObject entry = element.getAsJsonObject();
            JsonObject quote = entry.getAsJsonObject("quote");
            quotes.add(new Quote(
                    entry.get("peer_id").getAsString(),
                    entry.get("multiaddr").getAsString(),
                    entry.has("version") && !entry.get("version").isJsonNull() ? entry.get("version").getAsString() : null,
                    quote.get("price").getAsLong(),
                    quote.get("min_quantity").getAsLong(),
                    quote.get("max_quantity").getAsLong(),
                    quote.get("refund_policy").toString()));
        }
        return quotes;
    }

    /** Starts a swap and returns its id. It then runs in the background, reporting to the host. */
    public String startSwap(Quote maker, long btcSats, long txLockFeeSats, String xmrAddress, String refundAddress)
            throws SwapEngineException {
        JsonObject request = new JsonObject();
        request.addProperty("peerId", maker.peerId());
        request.addProperty("multiaddr", maker.multiaddr());
        request.addProperty("btcSats", btcSats);
        request.addProperty("txLockFeeSats", txLockFeeSats);
        request.addProperty("xmrAddress", xmrAddress);
        request.addProperty("refundAddress", refundAddress);
        //What the user chose, kept with the swap: from 5.0.4 the engine stops a swap whose final terms give much less XMR than
        //this price implies, or that change the refund policy
        request.addProperty("quotedPriceSats", maker.priceSats());
        request.addProperty("antiSpamDepositRatio", maker.refundRatioText());
        return call(() -> library.as_start_swap(GSON.toJson(request))).getAsString();
    }

    /** Resumes every unfinished swap, e.g. after a restart. */
    public JsonArray resumeAll() throws SwapEngineException {
        return call(library::as_resume_all).getAsJsonArray();
    }

    public JsonArray listSwaps() throws SwapEngineException {
        return call(library::as_list_swaps).getAsJsonArray();
    }

    /** Asks every Monero node for its height through Tor: {node, ok, height | error} each, main node first */
    public JsonArray checkNodes() throws SwapEngineException {
        return call(library::as_check_nodes).getAsJsonArray();
    }

    /** Takes the BTC back after the cancel timelock. Blocks until the refund is published. */
    public String cancelAndRefund(String swapId) throws SwapEngineException {
        return call(() -> library.as_cancel_refund(swapId)).getAsString();
    }

    private JsonElement call(Supplier<Pointer> nativeCall) throws SwapEngineException {
        Pointer response = nativeCall.get();
        if(response == null) {
            throw new SwapEngineException("The swap engine returned nothing");
        }

        String json;
        try {
            json = response.getString(0, StandardCharsets.UTF_8.name());
        } finally {
            library.as_free_string(response);
        }

        JsonObject body = JsonParser.parseString(json).getAsJsonObject();
        if(body.has("error")) {
            throw new SwapEngineException(body.get("error").getAsString());
        }
        return body.get("ok");
    }

    /**
     * A maker's offer. Amounts are in satoshis; {@code priceSats} is the price of one XMR.
     * {@code refundPolicy} is the engine's JSON: FullRefund, or PartialRefund with the anti-spam
     * deposit ratio the maker may withhold.
     */
    public record Quote(String peerId, String multiaddr, String version, long priceSats, long minSats, long maxSats,
                        String refundPolicy) {
        /**
         * Makers older than this cannot complete a swap with eigenwallet 5. Version 5.0.1 made breaking protocol
         * changes ("both peers must upgrade to start a new swap": takers prove ownership of the lock's inputs, and
         * the cancel and refund transactions changed). A version 4 maker answers a swap request with "no protocols
         * could be agreed upon" and the setup fails after retrying for two minutes.
         */
        public static final String MIN_MAKER_VERSION = "5.0.0";

        /**
         * The first maker version this engine has not been checked against. eigenwallet changes its protocol at a
         * major version, so a maker at 6.0.0 or later is left out until Ashigaru's engine has moved to match.
         */
        public static final String FIRST_UNSUPPORTED_MAKER_VERSION = "6.0.0";

        /**
         * Offers this much cheaper than the market are left out. No honest maker sells XMR below the
         * market; such offers draw takers in and then refuse the swap, and none is on eigenwallet's
         * liquidity list.
         */
        public static final double MAX_BELOW_MARKET_PERCENT = 1.0;

        /** Share of the BTC the maker may keep as an anti-spam deposit if the swap is refunded: 0 for a full refund */
        public double refundRatio() {
            try {
                com.google.gson.JsonObject policy = com.google.gson.JsonParser.parseString(refundPolicy).getAsJsonObject();
                if(!"PartialRefund".equals(policy.get("type").getAsString())) {
                    return 0;
                }
                return policy.getAsJsonObject("content").get("anti_spam_deposit_ratio").getAsDouble();
            } catch(RuntimeException e) {
                //Unknown or unreadable terms rank last for refunds
                return 1;
            }
        }

        /**
         * The refund policy's anti-spam deposit ratio exactly as the maker sent it, as a decimal string: "0" for a full
         * refund. The engine takes it as a decimal, so it is not passed through a double. Throws when the terms cannot be
         * read, because a swap must not start on terms nobody can check.
         */
        public String refundRatioText() throws SwapEngineException {
            try {
                com.google.gson.JsonObject policy = com.google.gson.JsonParser.parseString(refundPolicy).getAsJsonObject();
                if("FullRefund".equals(policy.get("type").getAsString())) {
                    return "0";
                }
                if(!"PartialRefund".equals(policy.get("type").getAsString())) {
                    throw new IllegalArgumentException("unknown refund policy");
                }
                return policy.getAsJsonObject("content").get("anti_spam_deposit_ratio").getAsBigDecimal().toPlainString();
            } catch(RuntimeException e) {
                throw new SwapEngineException("This maker's refund terms could not be read, so no swap is started with it");
            }
        }

        /** True when the market price is known and this offer undercuts it by more than {@link #MAX_BELOW_MARKET_PERCENT} */
        public boolean isBelowMarket(Double marketBtcPerXmr) {
            return marketBtcPerXmr != null && XmrPrice.offerVersusMarket(priceSats, marketBtcPerXmr) > MAX_BELOW_MARKET_PERCENT;
        }

        /** Where the maker is, as eigenwallet's liquidity list shows it: host:port, or the start of its onion */
        public String provider() {
            String[] parts = multiaddr == null ? new String[0] : multiaddr.split("/");
            String host = null;
            String port = null;
            for(int i = 1; i + 1 < parts.length; i++) {
                switch(parts[i]) {
                    case "ip4", "dns", "dns4", "dns6", "dnsaddr" -> host = parts[i + 1];
                    case "ip6" -> host = "[" + parts[i + 1] + "]";
                    case "tcp" -> port = parts[i + 1];
                    case "onion3" -> {
                        String onion = parts[i + 1].split(":")[0];
                        return (onion.length() > 10 ? onion.substring(0, 10) + "…" : onion) + ".onion";
                    }
                    default -> {}
                }
            }
            if(host != null) {
                return port == null ? host : host + ":" + port;
            }
            return peerId.length() > 8 ? "…" + peerId.substring(peerId.length() - 8) : peerId;
        }

        /** True when the maker reports a version known not to work. An unknown version is given a chance, as in eigenwallet. */
        public boolean isIncompatible() {
            return isOutdated() || isTooNew();
        }

        /** True when the maker runs software older than this engine can swap with */
        public boolean isOutdated() {
            return version != null && !version.isBlank() && compareVersions(version, MIN_MAKER_VERSION) < 0;
        }

        /** True when the maker runs a newer protocol than this engine speaks, so a swap with it cannot be set up */
        public boolean isTooNew() {
            return version != null && !version.isBlank() && compareVersions(version, FIRST_UNSUPPORTED_MAKER_VERSION) >= 0;
        }

        /** Compares semantic versions; a pre-release (4.13.0-rc.1) comes before its release */
        static int compareVersions(String a, String b) {
            String[] partsA = a.trim().replaceFirst("^v", "").split("-", 2);
            String[] partsB = b.trim().replaceFirst("^v", "").split("-", 2);
            String[] numbersA = partsA[0].split("\\.");
            String[] numbersB = partsB[0].split("\\.");
            for(int i = 0; i < Math.max(numbersA.length, numbersB.length); i++) {
                int compared = Long.compare(number(numbersA, i), number(numbersB, i));
                if(compared != 0) {
                    return compared;
                }
            }
            if(partsA.length != partsB.length) {
                return partsA.length > partsB.length ? -1 : 1;
            }
            return partsA.length == 2 ? partsA[1].compareTo(partsB[1]) : 0;
        }

        private static long number(String[] numbers, int index) {
            try {
                return index < numbers.length ? Long.parseLong(numbers[index].replaceAll("\\D.*", "")) : 0;
            } catch(NumberFormatException e) {
                return 0;
            }
        }
    }
}
