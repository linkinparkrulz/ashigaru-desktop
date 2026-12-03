package com.sparrowwallet.nightjar.http;

import com.samourai.http.client.HttpUsage;
import org.eclipse.jetty.client.HttpClient;

import java.io.IOException;

/**
 * A client that is never started and refuses every request with the given reason. Every request and websocket of a {@link JavaHttpClient}
 * goes through {@link #getJettyHttpClient()} or {@link #connect()}, so nothing is sent. Used where a service is only reached over Tor and
 * there is no Tor proxy (Whirlpool's coordinator).
 */
public class RefusingHttpClient extends JavaHttpClient {
    private final String reason;

    public RefusingHttpClient(HttpUsage httpUsage, String reason) {
        super(httpUsage, new HttpClient(), 1000);
        this.reason = reason;
    }

    @Override
    public void connect() throws Exception {
        throw new IOException(reason);
    }

    @Override
    public HttpClient getJettyHttpClient() throws Exception {
        throw new IOException(reason);
    }

    @Override
    public void restart() {
        //Never started
    }

    @Override
    public void stop() {
        //Never started
    }
}
