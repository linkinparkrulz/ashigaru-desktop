package com.sparrowwallet.sparrow.whirlpool;

import com.google.common.net.HostAndPort;
import com.samourai.http.client.HttpUsage;
import com.sparrowwallet.nightjar.http.JavaHttpClient;
import com.sparrowwallet.nightjar.http.JavaHttpClientService;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * One HTTP client per usage, however many threads ask for it at once, and no restart of a client the service has shut down.
 * Jetty is internal to the darkjar module, so its running state is read by reflection.
 */
class WhirlpoolHttpClientServiceTest {
    private static boolean jettyRunning(JavaHttpClient client) throws Exception {
        Field field = JavaHttpClient.class.getDeclaredField("httpClient");
        field.setAccessible(true);
        Object jetty = field.get(client);
        return (Boolean)jetty.getClass().getMethod("isRunning").invoke(jetty);
    }

    @Test
    void concurrentCallersShareOneClient() throws Exception {
        JavaHttpClientService service = new JavaHttpClientService((HostAndPort)null, 10_000);
        int threads = 16;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        Set<JavaHttpClient> clients = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        try {
            Future<?>[] futures = new Future<?>[threads];
            for(int i = 0; i < threads; i++) {
                futures[i] = executor.submit(() -> {
                    go.await();
                    clients.add(service.getHttpClient(HttpUsage.COORDINATOR_REST));
                    return null;
                });
            }
            go.countDown();
            for(Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
            assertEquals(1, clients.size());
        } finally {
            executor.shutdownNow();
            service.shutdown();
        }
    }

    @Test
    void noRestartAfterShutdown() throws Exception {
        JavaHttpClientService service = new JavaHttpClientService((HostAndPort)null, 10_000);
        JavaHttpClient client = service.getHttpClient(HttpUsage.COORDINATOR_REST);
        client.connect();
        assertTrue(jettyRunning(client));

        client.restart();
        assertTrue(jettyRunning(client), "a live client restarts");

        service.shutdown();
        assertFalse(jettyRunning(client));
        //A request still in flight at shutdown that fails calls restart(): it must not bring the client (and its threads) back
        client.restart();
        assertFalse(jettyRunning(client));
    }

    @Test
    void concurrentRestartsLeaveTheClientRunning() throws Exception {
        JavaHttpClientService service = new JavaHttpClientService((HostAndPort)null, 10_000);
        JavaHttpClient client = service.getHttpClient(HttpUsage.COORDINATOR_REST);
        client.connect();
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            Future<?>[] futures = new Future<?>[8];
            for(int i = 0; i < futures.length; i++) {
                futures[i] = executor.submit(client::restart);
            }
            for(Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
            assertTrue(jettyRunning(client));
        } finally {
            executor.shutdownNow();
            service.shutdown();
        }
    }
}
