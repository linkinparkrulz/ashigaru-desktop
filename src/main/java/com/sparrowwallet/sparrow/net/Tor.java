package com.sparrowwallet.sparrow.net;

import com.google.common.net.HostAndPort;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.TorDiedEvent;
import com.sparrowwallet.sparrow.event.TorStatusEvent;
import com.sparrowwallet.sparrow.io.IOUtils;
import com.sparrowwallet.sparrow.io.Storage;
import io.matthewnelson.kmp.tor.resource.exec.tor.ResourceLoaderTorExec;
import io.matthewnelson.kmp.tor.runtime.Action;
import io.matthewnelson.kmp.tor.runtime.RuntimeEvent;
import io.matthewnelson.kmp.tor.runtime.TorRuntime;
import io.matthewnelson.kmp.tor.runtime.core.OnEvent;
import io.matthewnelson.kmp.tor.runtime.core.TorEvent;
import io.matthewnelson.kmp.tor.runtime.core.config.TorOption;
import io.matthewnelson.kmp.tor.runtime.core.ctrl.TorCmd;
import io.matthewnelson.kmp.tor.runtime.core.net.IPSocketAddress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

public class Tor {
    private static final Logger log = LoggerFactory.getLogger(Tor.class);

    public static final String TOR_DIR = "tor";
    public static final String WORK_DIR = "work";
    public static final String CACHE_DIR = "cache";
    //Where kmp-tor 1.x unpacked its Tor 0.4.7 binaries, which the network no longer accepts
    public static final String OLD_INSTALL_DIR = ".kmptor";
    public static final String TOR_ADDRESS_SUFFIX = ".onion";

    private static Tor tor;

    //kmp-tor keeps one TorRuntime per work directory, and building another for the same directory
    //hands back the first along with the observers it was built with. So the runtime is built once,
    //and stopping and starting Tor stops and starts its daemon.
    private static TorRuntime runtime;
    private static volatile IPSocketAddress socksAddress;
    //Set while the daemon is being stopped on purpose, so its listener going away is not taken for a death
    private static volatile boolean stopRequested;
    //Whether the daemon this build carries may compile its proof-of-work solver, read from the daemon once
    private static volatile Boolean daemonMayCompile;
    //What the running daemon said when asked, for the diagnostics block and the log. Never read from a file:
    //kmp-tor hands Tor its configuration on stdin (--torrc-file -), so nothing on disk shows what it was given.
    //Two fields so the version and proof-of-work replies can arrive in either order without tearing the other line.
    private static volatile String daemonVersionFacts = "Tor:      not asked yet";
    private static volatile String daemonPowFacts = "Tor PoW:  not asked yet";
    private static final byte[] JIT_ENTITLEMENT = "com.apple.security.cs.allow-jit".getBytes(StandardCharsets.ISO_8859_1);
    static final int SHIPPED_DAEMON_SCAN_BUFFER = 8192;

    private final TorRuntime instance;

    public Tor() {
        this.instance = getRuntime();
    }

    private static synchronized TorRuntime getRuntime() {
        if(runtime == null) {
            runtime = createRuntime();
        }

        return runtime;
    }

    private static TorRuntime createRuntime() {
        File torDir = new File(Storage.getSparrowHome(), TOR_DIR);
        File workDir = new File(torDir, WORK_DIR);
        File cacheDir = new File(torDir, CACHE_DIR);
        File oldInstallDir = new File(workDir, OLD_INSTALL_DIR);
        if(oldInstallDir.exists()) {
            IOUtils.deleteDirectory(oldInstallDir);
        }

        TorRuntime.Environment env = TorRuntime.Environment.Builder(workDir, cacheDir, ResourceLoaderTorExec::getOrCreate);
        env.debug = log.isDebugEnabled();

        return TorRuntime.Builder(env, b -> {
            for(RuntimeEvent<?> event : RuntimeEvent.entries()) {
                if(event instanceof RuntimeEvent.ERROR) {
                    b.observerStatic((RuntimeEvent.ERROR)event, OnEvent.Executor.Immediate.INSTANCE, data -> {
                        log.error("Tor error", data);
                        EventManager.get().post(new TorStatusEvent(data.getMessage()));
                    });
                } else if(event instanceof RuntimeEvent.LOG.WARN) {
                    b.observerStatic((RuntimeEvent.LOG.WARN)event, OnEvent.Executor.Immediate.INSTANCE, data -> {
                        log.warn(data.toString());
                        EventManager.get().post(new TorStatusEvent(data.toString()));
                    });
                } else if(event instanceof RuntimeEvent.LOG.INFO) {
                    b.observerStatic((RuntimeEvent.LOG.INFO)event, OnEvent.Executor.Immediate.INSTANCE, data -> {
                        log.info(data.toString());
                        EventManager.get().post(new TorStatusEvent(data.toString()));
                    });
                } else if(event instanceof RuntimeEvent.LOG.DEBUG) {
                    b.observerStatic((RuntimeEvent.LOG.DEBUG)event, OnEvent.Executor.Immediate.INSTANCE, data -> {
                        if(log.isDebugEnabled()) {
                            log.debug(data.toString());
                        }
                    });
                }
            }

            //Tor's own log lines, including the "Bootstrapped n%" notices the splash screen shows
            b.observerStatic(TorEvent.NOTICE.INSTANCE, OnEvent.Executor.Immediate.INSTANCE, data -> {
                log.info(data);
                EventManager.get().post(new TorStatusEvent(data));
            });
            b.observerStatic(TorEvent.WARN.INSTANCE, OnEvent.Executor.Immediate.INSTANCE, data -> {
                log.warn(data);
                EventManager.get().post(new TorStatusEvent(data));
            });
            b.observerStatic(TorEvent.ERR.INSTANCE, OnEvent.Executor.Immediate.INSTANCE, data -> {
                log.error(data);
                EventManager.get().post(new TorStatusEvent(data));
            });

            b.observerStatic(RuntimeEvent.LISTENERS.INSTANCE, OnEvent.Executor.Immediate.INSTANCE, listeners -> {
                boolean wasListening = socksAddress != null;
                socksAddress = listeners.socks.isEmpty() ? null : listeners.socks.iterator().next();
                log.info("Tor socks listener: " + (socksAddress == null ? "gone" : socksAddress));
                if(socksAddress == null) {
                    daemonVersionFacts = "Tor:      no daemon running";
                    daemonPowFacts = "Tor PoW:  not known while Tor is down";
                } else {
                    askDaemon();
                }
                //A daemon that dies takes its listener with it and says nothing else. Nothing noticed, so
                //Ashigaru stayed offline ("Tor socks proxy is not yet instantiated") until Tor was restarted by hand.
                if(wasListening && socksAddress == null && !stopRequested) {
                    log.warn("Tor stopped by itself");
                    EventManager.get().post(new TorDiedEvent());
                }
            });

            //Tor stopped dead on a Mac seconds after the swap engine began dialling makers' onion services.
            //Those can ask for a proof of work, which Tor solves fastest with code it compiles while running.
            //macOS lets only a hardened-runtime binary that carries allow-jit allocate executable memory, and
            //the daemon kmp-tor ships does not. The build signs it with this app's entitlements where it can
            //(signTorDaemon in build.gradle); when the daemon in use carries that signature, Tor's own default
            //is the right answer. When it does not, as in a development run, ask for the interpreted solver.
            if(isMac() && !daemonCanCompileProofOfWork()) {
                b.config((config, environment) -> config.put(TorOption.CompiledProofOfWorkHash.asSetting(setting -> setting.disable())));
            }

            //A Tor that dies without a word leaves only this to say when and how
            b.observerStatic(RuntimeEvent.STATE.INSTANCE, OnEvent.Executor.Immediate.INSTANCE, state -> {
                log.info("Tor state: " + state);
            });

            b.required(TorEvent.ERR.INSTANCE);
            b.required(TorEvent.WARN.INSTANCE);
        });
    }

    /** Where Tor keeps its state, and the lock a second Tor cannot take while another holds it */
    static File getDataDir() {
        return new File(new File(new File(Storage.getSparrowHome(), TOR_DIR), WORK_DIR), "data");
    }

    /**
     * Stops any Tor still running on our data directory. kmp-tor can lose a daemon that hangs (one
     * spun at several cores and stopped answering its control port): it then treats it as stopped,
     * and the next daemon exits at once because it cannot lock the data directory. Call before
     * starting a daemon, off the JavaFX thread; it waits up to ten seconds per stray.
     */
    public static void killStrayDaemons() {
        File dataDir = getDataDir();
        long self = ProcessHandle.current().pid();
        ProcessHandle.allProcesses()
                .filter(process -> process.pid() != self)
                .filter(process -> process.info().arguments().map(args -> holdsDataDir(Arrays.asList(args), dataDir)).orElse(false))
                .forEach(process -> {
                    log.warn("Stopping a Tor process (pid " + process.pid() + ") still running on " + dataDir + ", so a new one can start");
                    process.destroy();
                    try {
                        process.onExit().get(5, TimeUnit.SECONDS);
                    } catch(Exception e) {
                        //A hung Tor can ignore SIGTERM
                        log.warn("Tor process " + process.pid() + " did not stop, killing it");
                        process.destroyForcibly();
                        try {
                            process.onExit().get(5, TimeUnit.SECONDS);
                        } catch(Exception ex) {
                            log.error("Could not stop Tor process " + process.pid(), ex);
                        }
                    }
                });
    }

    /** True when these command line arguments start a Tor on this data directory */
    static boolean holdsDataDir(List<String> args, File dataDir) {
        int index = args.indexOf("--DataDirectory");
        if(index < 0 || index + 1 >= args.size()) {
            return false;
        }
        String path = args.get(index + 1);
        return new File(path).getAbsoluteFile().equals(dataDir.getAbsoluteFile());
    }

    /**
     * Asks the running daemon for its version, its pid and the proof-of-work setting it actually has, over the
     * control connection, and keeps the answer for {@link #diagnostics()} and the log. On macOS Ashigaru asks for
     * interpreted proof of work unless the daemon carries the entitlement that lets it compile one; a Java callback
     * saying so does not show that the daemon took it, and this does. Called when the daemon's listener comes up,
     * before anything is dialled through it.
     */
    private static void askDaemon() {
        TorRuntime asked = runtime;
        if(asked == null) {
            return;
        }

        asked.enqueue(new TorCmd.Info.Get("version", "process/pid"), throwable -> {
            log.warn("Could not ask Tor for its version and pid", throwable);
        }, info -> {
            String pid = info.get("process/pid");
            String executable = pid == null ? null : executableOf(pid);
            String text = "Tor:      version " + info.get("version") + ", pid " + pid + (executable == null ? "" : ", " + executable);
            daemonVersionFacts = text;
            log.info("Tor daemon: " + text);
        });

        asked.enqueue(new TorCmd.Config.Get(TorOption.CompiledProofOfWorkHash.INSTANCE), throwable -> {
            log.warn("Could not ask Tor for CompiledProofOfWorkHash", throwable);
        }, entries -> {
            boolean mayCompile = !isMac() || daemonCanCompileProofOfWork();
            String setting = describeProofOfWork(entries.stream().map(entry -> entry.setting + (entry.isDefault ? " (default)" : " (set)")).toList(), mayCompile);
            daemonPowFacts = "Tor PoW:  " + setting;
            log.info("Tor daemon: " + setting);
        });
    }

    /** Words for the answer to GETCONF CompiledProofOfWorkHash, with what Ashigaru asked for on this system */
    static String describeProofOfWork(List<String> answers, boolean mayCompile) {
        String got = answers.isEmpty() ? "no answer" : String.join(", ", answers);
        return "CompiledProofOfWorkHash=" + got + "; Ashigaru asks for " + (mayCompile ? "Tor's default on this system" : "0 (interpreted) on this system");
    }

    /**
     * True when the Tor daemon this build carries is signed so macOS lets it allocate executable memory, which is
     * what its compiled proof-of-work solver needs. The build signs the daemon where it can; a development build
     * carries the one kmp-tor ships, hardened-runtime signed with no entitlements, so this stays false there. That
     * shipped copy is the one that runs: kmp-tor unpacks it over any older daemon in the work directory on the first
     * extraction of every run.
     */
    static boolean daemonCanCompileProofOfWork() {
        Boolean known = daemonMayCompile;
        if(known == null) {
            known = readShippedDaemon();
            daemonMayCompile = known;
        }
        return known;
    }

    /** True when the daemon kmp-tor ships is signed with the entitlement, or false when it cannot be read */
    private static boolean readShippedDaemon() {
        String arch = System.getProperty("os.arch", "").contains("aarch64") ? "aarch64" : "x86_64";
        String path = "io/matthewnelson/kmp/tor/resource/exec/tor/native/macos/" + arch + "/tor.gz";
        //A class loader search is not subject to the module system's resource encapsulation, so this finds the
        //resource in the kmp-tor module whether the app runs from a classpath or from a jlink image
        try(InputStream in = Tor.class.getClassLoader().getResourceAsStream(path)) {
            if(in == null) {
                log.warn("Could not read the Tor daemon at " + path + " to see whether it may compile its proof of work");
                return false;
            }
            try(GZIPInputStream gzip = new GZIPInputStream(in)) {
                return containsNeedle(gzip, JIT_ENTITLEMENT);
            }
        } catch(IOException e) {
            log.warn("Could not read the Tor daemon at " + path + " to see whether it may compile its proof of work", e);
            return false;
        }
    }

    /** True when these bytes are a Mach-O binary signed with the entitlement macOS requires to run compiled code */
    static boolean carriesJitEntitlement(byte[] daemon) {
        if(daemon == null) {
            return false;
        }
        try {
            //The entitlements travel inside the signature the binary carries, so they are in its bytes
            return containsNeedle(new ByteArrayInputStream(daemon), JIT_ENTITLEMENT);
        } catch(IOException e) {
            return false;
        }
    }

    /** Stream-scans for needle with a rolling overlap so the whole daemon is never held in memory */
    static boolean containsNeedle(InputStream in, byte[] needle) throws IOException {
        if(needle.length == 0) {
            return true;
        }
        byte[] buf = new byte[SHIPPED_DAEMON_SCAN_BUFFER + needle.length - 1];
        int hold = 0;
        int read;
        while((read = in.read(buf, hold, buf.length - hold)) > 0) {
            int total = hold + read;
            if(indexOf(buf, total, needle) >= 0) {
                return true;
            }
            int keep = Math.min(needle.length - 1, total);
            System.arraycopy(buf, total - keep, buf, 0, keep);
            hold = keep;
        }
        return false;
    }

    private static int indexOf(byte[] haystack, int length, byte[] needle) {
        outer:
        for(int i = 0; i <= length - needle.length; i++) {
            for(int j = 0; j < needle.length; j++) {
                if(haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static String executableOf(String pid) {
        try {
            return ProcessHandle.of(Long.parseLong(pid.trim())).flatMap(process -> process.info().command()).map(command -> new File(command).getName()).orElse(null);
        } catch(NumberFormatException e) {
            return null;
        }
    }

    /** What the running Tor said when last asked, for the diagnostics block */
    public static String diagnostics() {
        return daemonVersionFacts + "\n" + daemonPowFacts + "\n";
    }

    public static Tor getDefault() {
        return Tor.tor;
    }

    public static void setDefault(Tor tor) {
        Tor.tor = tor;
    }

    public TorRuntime getTorRuntime() {
        return instance;
    }

    /**
     * Stops the daemon, calling onStopped once it has stopped or failed to.
     */
    public void stop(Runnable onStopped) {
        stopRequested = true;
        instance.enqueue(Action.StopDaemon, throwable -> {
            log.warn("Error stopping Tor daemon", throwable);
            onStopped.run();
        }, unit -> onStopped.run());
    }

    public void changeIdentity() {
        instance.enqueue(TorCmd.Signal.NewNym.INSTANCE, throwable -> {
            log.warn("Failed to signal newnym", throwable);
        }, success -> {
            log.info("Signalled newnym for new Tor circuit");
        });
    }

    public Proxy getProxy() {
        IPSocketAddress address = socksAddress;
        if(address == null) {
            throw new IllegalStateException("Tor socks proxy is not yet instantiated");
        }

        return new Proxy(Proxy.Type.SOCKS, new InetSocketAddress(address.address.value, address.port.value));
    }

    public HostAndPort getProxyHostAndPort() {
        IPSocketAddress address = socksAddress;
        if(address == null) {
            throw new IllegalStateException("Tor socks proxy is not yet instantiated");
        }

        return HostAndPort.fromParts(address.address.value, address.port.value);
    }

    /** Called when a daemon is about to be started: from here on, its listener going away is a death */
    static void expectRunning() {
        stopRequested = false;
    }

    private static boolean isMac() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    /** Where Tor's socks proxy listens, or null while the daemon is starting or has stopped */
    public HostAndPort findProxyHostAndPort() {
        IPSocketAddress address = socksAddress;
        return address == null ? null : HostAndPort.fromParts(address.address.value, address.port.value);
    }

    public static boolean isRunningExternally() {
        try(ServerSocket ignored = new ServerSocket(9050, 1, InetAddress.getLoopbackAddress())) {
            return false;
        } catch(IOException e) {
            return true;
        }
    }
}
