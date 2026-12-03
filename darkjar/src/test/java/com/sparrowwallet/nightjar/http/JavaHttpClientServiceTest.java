package com.sparrowwallet.nightjar.http;

import com.google.common.net.HostAndPort;
import com.samourai.http.client.HttpUsage;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.ProxyConfiguration;
import org.eclipse.jetty.client.Socks4Proxy;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The client service in darkjar. The app's WhirlpoolHttpClientServiceTest covers many threads asking for one usage, and restart after
 * shutdown; these cover all usages at once, what shutdown leaves, and that a client through the Tor proxy hands it the host name.
 */
class JavaHttpClientServiceTest {
    @Test
    void manyThreadsAskingForEveryUsageAtOnceGetOneClientPerUsage() throws Exception {
        JavaHttpClientService service = new JavaHttpClientService((HostAndPort)null, 10_000);
        int threads = 32;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        Map<HttpUsage, Set<JavaHttpClient>> seen = new ConcurrentHashMap<>();
        try {
            List<Future<?>> futures = new ArrayList<>();
            for(int i = 0; i < threads; i++) {
                HttpUsage usage = HttpUsage.values()[i % HttpUsage.values().length];
                futures.add(executor.submit(() -> {
                    go.await();
                    JavaHttpClient client = service.getHttpClient(usage);
                    seen.computeIfAbsent(usage, u -> Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()))).add(client);
                    return null;
                }));
            }
            go.countDown();
            for(Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
            assertEquals(EnumSet.allOf(HttpUsage.class), seen.keySet());
            Set<JavaHttpClient> all = Collections.newSetFromMap(new IdentityHashMap<>());
            for(Map.Entry<HttpUsage, Set<JavaHttpClient>> entry : seen.entrySet()) {
                assertEquals(1, entry.getValue().size(), entry.getKey().toString());
                JavaHttpClient client = entry.getValue().iterator().next();
                assertEquals(entry.getKey(), client.getHttpUsage());
                all.add(client);
            }
            assertEquals(HttpUsage.values().length, all.size(), "a different client for each usage");
        } finally {
            executor.shutdownNow();
            service.shutdown();
        }
    }

    @Test
    void afterShutdownTheNextRequestGetsANewClient() {
        JavaHttpClientService service = new JavaHttpClientService((HostAndPort)null, 10_000);
        JavaHttpClient before = service.getHttpClient(HttpUsage.BACKEND);
        assertSame(before, service.getHttpClient(HttpUsage.BACKEND));
        service.shutdown();
        JavaHttpClient after = service.getHttpClient(HttpUsage.BACKEND);
        assertNotSame(before, after);
        service.shutdown();
    }

    @Test
    void aClientIsBuiltWithTheProxyItWasGivenAndNoUserAgent() {
        HttpClient proxied = JavaHttpClientService.computeHttpClient(HttpUsage.COORDINATOR_REST, HostAndPort.fromParts("127.0.0.1", 9050));
        List<ProxyConfiguration.Proxy> proxies = proxied.getProxyConfiguration().getProxies();
        assertEquals(1, proxies.size());
        assertTrue(proxies.get(0) instanceof Socks4Proxy);
        assertEquals("127.0.0.1", proxies.get(0).getAddress().getHost());
        assertEquals(9050, proxies.get(0).getAddress().getPort());
        assertNull(proxied.getUserAgentField(), "no user agent to track");

        HttpClient direct = JavaHttpClientService.computeHttpClient(HttpUsage.COORDINATOR_REST, null);
        assertTrue(direct.getProxyConfiguration().getProxies().isEmpty());

        //A tor proxy set on the service is used by the clients it makes from then on
        JavaHttpClientService service = new JavaHttpClientService((HostAndPort)null, 10_000);
        service.setTorProxy(HostAndPort.fromParts("127.0.0.1", 9150));
        assertEquals(HostAndPort.fromParts("127.0.0.1", 9150), service.getTorProxy());
        service.shutdown();
    }

    @Test
    void anOnionHostNameIsHandedToTheProxyNotResolvedLocally() throws Exception {
        //A fake SOCKS proxy that records the CONNECT request and refuses it
        String onion = "vtv4xpahijw5sok332gqbbdkqdxshzfwbgb5t2hfcrkalq3laj35udid.onion";
        try(ServerSocket proxy = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CompletableFuture<byte[]> request = CompletableFuture.supplyAsync(() -> {
                try(Socket socket = proxy.accept()) {
                    socket.setSoTimeout(10_000);
                    InputStream in = socket.getInputStream();
                    ByteArrayOutputStream read = new ByteArrayOutputStream();
                    int nuls = 0;
                    //SOCKS4A: VN CD PORT(2) IP(4) USERID NUL HOST NUL
                    while(read.size() < 8 || nuls < 2) {
                        int b = in.read();
                        if(b < 0) {
                            break;
                        }
                        read.write(b);
                        if(read.size() > 8 && b == 0) {
                            nuls++;
                        }
                    }
                    socket.getOutputStream().write(new byte[] {0, 0x5B, 0, 0, 0, 0, 0, 0});
                    return read.toByteArray();
                } catch(Exception e) {
                    throw new CompletionException(e);
                }
            });

            JavaHttpClientService service = new JavaHttpClientService(HostAndPort.fromParts("127.0.0.1", proxy.getLocalPort()), 10_000);
            try {
                JavaHttpClient client = service.getHttpClient(HttpUsage.COORDINATOR_REST);
                assertThrows(Exception.class, () -> client.getJson("http://" + onion + "/rest/pools", String.class, null));
                byte[] bytes = request.get(15, TimeUnit.SECONDS);
                assertEquals(4, bytes[0], "SOCKS version 4");
                assertEquals(1, bytes[1], "CONNECT");
                assertEquals(80, ((bytes[2] & 0xff) << 8) | (bytes[3] & 0xff));
                //0.0.0.x with x != 0 marks SOCKS4A: the proxy resolves the name
                assertEquals(0, bytes[4]);
                assertEquals(0, bytes[5]);
                assertEquals(0, bytes[6]);
                assertNotEquals(0, bytes[7]);
                String rest = new String(bytes, 8, bytes.length - 8, java.nio.charset.StandardCharsets.US_ASCII);
                assertTrue(rest.contains(onion), rest);
            } finally {
                service.shutdown();
            }
        }
    }
}
