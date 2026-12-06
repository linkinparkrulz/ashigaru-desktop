package com.sparrowwallet.nightjar.http;

import com.google.common.net.HostAndPort;
import com.samourai.http.client.HttpUsage;
import com.samourai.http.client.IHttpClientService;
import com.samourai.whirlpool.client.utils.ClientUtils;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.ProxyConfiguration;
import org.eclipse.jetty.client.Socks4Proxy;
import org.eclipse.jetty.client.transport.HttpClientTransportOverHTTP;
import org.eclipse.jetty.io.ClientConnector;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.eclipse.jetty.util.thread.ScheduledExecutorScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@SuppressWarnings("UnstableApiUsage")
public class JavaHttpClientService implements IHttpClientService {
    private static final Logger log = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());
    private static final String WHIRLPOOL_HTTPCLIENT = "Whirlpool-HttpClient";

    private final Map<HttpUsage, JavaHttpClient> httpClients;
    private HostAndPort torProxy;
    private long requestTimeout = 30000;

    public JavaHttpClientService(HostAndPort torProxy) {
        this.httpClients = new ConcurrentHashMap<>();
        this.torProxy = torProxy;
    }

    public JavaHttpClientService(HostAndPort torProxy, long requestTimeout) {
        this.httpClients = new ConcurrentHashMap<>();
        this.torProxy = torProxy;
        this.requestTimeout = requestTimeout;
    }

    public HostAndPort getTorProxy() {
        return torProxy;
    }

    public void setTorProxy(HostAndPort torProxy) {
        this.torProxy = torProxy;
    }

    @Override
    public JavaHttpClient getHttpClient(HttpUsage httpUsage) {
        //Atomic: two threads asking at once for the same usage both get the one client, rather than one of them a second client that is never stopped
        return httpClients.computeIfAbsent(httpUsage, usage -> {
            if(log.isDebugEnabled()) {
                log.debug("+httpClient[" + usage + "]");
            }
            return computeHttpClient(usage);
        });
    }

    private JavaHttpClient computeHttpClient(HttpUsage httpUsage) {
        HttpClient httpClient = computeHttpClient(httpUsage, torProxy);
        return new JavaHttpClient(httpUsage, httpClient, requestTimeout);
    }

    public void changeIdentityRest() {
        for(JavaHttpClient httpClient : httpClients.values()) {
            // restart REST clients
            if(httpClient.getHttpUsage().isRest()) {
                httpClient.restart();
            }
        }
        // don't break non-REST connexions, it will be renewed on next connexion
    }

    public static HttpClient computeHttpClient(HttpUsage httpUsage, HostAndPort proxy) {
        return computeHttpClient(httpUsage, proxy, ClientUtils.USER_AGENT);
    }

    public static HttpClient computeHttpClient(HttpUsage httpUsage, HostAndPort proxy, String userAgent) {
        String name = WHIRLPOOL_HTTPCLIENT + "-" + httpUsage.toString();

        // we use jetty for proxy SOCKS support.
        // One selector thread: Jetty otherwise starts one per two CPU cores (5 on a 10-core Mac), and those threads are leased from
        // the pool below before any request runs. A handful of requests over Tor needs no more than one.
        ClientConnector connector = new ClientConnector();
        connector.setSelectors(1);
        connector.setSslContextFactory(newSslContextFactory());
        HttpClient jettyHttpClient = new HttpClient(new HttpClientTransportOverHTTP(connector));
        jettyHttpClient.setName(name);

        // Bound the Jetty thread pool: the default QueuedThreadPool creates min=8/max=200 threads
        // per HttpUsage per wallet, most of which sit idle over Tor. Threads are made only when needed
        // (min 1) and end after 30s idle; the max leaves room for the selector and reserved threads Jetty
        // leases up front, including the lease a failed start keeps across a restart (a cap of 6 failed
        // with "Insufficient configured threads" on machines with 6+ cores whenever Tor changed identity).
        QueuedThreadPool threadPool = new QueuedThreadPool(16, 1, 30_000);
        threadPool.setName(name);
        threadPool.setDaemon(true);
        jettyHttpClient.setExecutor(threadPool);
        jettyHttpClient.setScheduler(new ScheduledExecutorScheduler(name + "-scheduler", true));

        // prevent user-agent tracking
        jettyHttpClient.setUserAgentField(null);

        // proxy
        if(proxy != null) {
            ProxyConfiguration.Proxy jettyProxy = computeJettyProxy(proxy);
            jettyHttpClient.getProxyConfiguration().addProxy(jettyProxy);
        } else {
            if(log.isDebugEnabled()) {
                log.debug("+httpClient: no proxy");
            }
        }

        return jettyHttpClient;
    }

    /**
     * TLS for clearnet https: the JDK's default trust store, and the certificate must be for the host asked for (endpoint
     * identification "HTTPS", which Jetty also defaults to; set here so it can't be lost to a default changing). Over the SOCKS
     * proxy the TLS session is made with the destination host, not the proxy, so the name is checked against the real host.
     */
    static SslContextFactory.Client newSslContextFactory() {
        SslContextFactory.Client sslContextFactory = new SslContextFactory.Client(false);
        sslContextFactory.setEndpointIdentificationAlgorithm("HTTPS");
        return sslContextFactory;
    }

    /**
     * Tor's SOCKS port. Jetty's Socks4Proxy sends a host name as SOCKS4a (the proxy resolves it, nothing is looked up on this computer)
     * and only an IPv4 literal as plain SOCKS4.
     */
    public static ProxyConfiguration.Proxy computeJettyProxy(HostAndPort proxy) {
        return new Socks4Proxy(proxy.getHost(), proxy.getPort());
    }

    public void shutdown() {
        for(JavaHttpClient javaHttpClient : httpClients.values()) {
            javaHttpClient.stop();
        }

        httpClients.clear();
    }
}
