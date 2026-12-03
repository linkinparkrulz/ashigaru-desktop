package com.sparrowwallet.nightjar.http;

import com.samourai.http.client.HttpUsage;
import com.samourai.http.client.JacksonHttpClient;
import com.samourai.wallet.api.backend.beans.HttpException;
import com.samourai.whirlpool.client.utils.ClientUtils;
import org.eclipse.jetty.client.ContentResponse;
import org.eclipse.jetty.client.FormRequestContent;
import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.StringRequestContent;
import org.eclipse.jetty.http.HttpMethod;
import org.eclipse.jetty.http.HttpStatus;
import org.eclipse.jetty.util.Fields;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

public class JavaHttpClient extends JacksonHttpClient {
    private Logger log = LoggerFactory.getLogger(MethodHandles.lookup().lookupClass());

    private final HttpUsage httpUsage;
    private final HttpClient httpClient;
    private final long requestTimeout;

    //Restarts, stops and starts are made one at a time: several requests failing together used to each stop and start the same Jetty client concurrently
    private final ReentrantLock lifecycleLock = new ReentrantLock();
    private volatile boolean stopped;

    public JavaHttpClient(HttpUsage httpUsage, HttpClient httpClient, long requestTimeout) {
        super();
        log = ClientUtils.prefixLogger(log, httpUsage.name());
        this.httpUsage = httpUsage;
        this.httpClient = httpClient;
        this.requestTimeout = requestTimeout;
    }

    @Override
    public void connect() throws Exception {
        if(httpClient.isRunning()) {
            return;
        }

        lifecycleLock.lock();
        try {
            if(!httpClient.isRunning()) {
                httpClient.start();
            }
        } finally {
            lifecycleLock.unlock();
        }
    }

    public void restart() {
        lifecycleLock.lock();
        try {
            doRestart();
        } finally {
            lifecycleLock.unlock();
        }
    }

    private void doRestart() {
        if(stopped) {
            //Stopped for good (the service shut down): restarting would only leak a running client
            return;
        }

        try {
            if(log.isDebugEnabled()) {
                log.debug("restart");
            }
            if(httpClient.isRunning()) {
                httpClient.stop();
            }
            httpClient.start();
        } catch(Exception e) {
            log.error("Error restarting client", e);
        }
    }

    public void stop() {
        lifecycleLock.lock();
        try {
            stopped = true;
            if(httpClient.isRunning()) {
                httpClient.stop();
                Executor executor = httpClient.getExecutor();
                if(executor instanceof QueuedThreadPool queuedThreadPool) {
                    queuedThreadPool.stop();
                }
            }
        } catch(Exception e) {
            log.error("Error stopping client", e);
        } finally {
            lifecycleLock.unlock();
        }
    }

    @Override
    protected String requestJsonGet(String urlStr, Map<String, String> headers, boolean async) throws Exception {
        log.debug("GET " + urlStr);
        Request req = computeHttpRequest(urlStr, HttpMethod.GET, headers);
        return makeRequest(req);
    }

    @Override
    protected String requestJsonPost(String urlStr, Map<String, String> headers, String jsonBody) throws Exception {
        log.debug("POST " + urlStr);
        Request req = computeHttpRequest(urlStr, HttpMethod.POST, headers);
        req.body(new StringRequestContent("application/json", jsonBody, StandardCharsets.UTF_8));
        return makeRequest(req);
    }

    @Override
    protected String requestJsonPostUrlEncoded(String urlStr, Map<String, String> headers, Map<String, String> body) throws Exception {
        log.debug("POST " + urlStr);
        Request req = computeHttpRequest(urlStr, HttpMethod.POST, headers);
        req.body(new FormRequestContent(computeBodyFields(body)));
        return makeRequest(req);
    }

    @Override
    public String postString(String urlStr, Map<String, String> headers, String contentType, String content) throws HttpException {
        try {
            return requestPostString(urlStr, headers, contentType, content);
        } catch (Exception e) {
            onRequestError(e);
            if (log.isDebugEnabled()) {
                log.error("postString failed: " + urlStr + ":" + e.getMessage());
            }
            if (!(e instanceof HttpException)) {
                e = new HttpException(e, null);
            }
            throw (HttpException) e;
        }
    }

    protected String requestPostString(String urlStr, Map<String, String> headers, String contentType, String content) throws Exception {
        log.debug("POST " + urlStr);
        Request req = computeHttpRequest(urlStr, HttpMethod.POST, headers);
        //As on Jetty 9: the given content type, or text/plain;charset=UTF-8 when there is none
        req.body(contentType != null ? new StringRequestContent(contentType, content, StandardCharsets.UTF_8) : new StringRequestContent(content));
        return makeRequest(req);
    }

    private Fields computeBodyFields(Map<String, String> body) {
        Fields fields = new Fields();
        for(Map.Entry<String, String> entry : body.entrySet()) {
            fields.put(entry.getKey(), entry.getValue());
        }
        return fields;
    }

    private String makeRequest(Request req) throws Exception {
        ContentResponse response = req.send();
        if(response.getStatus() != HttpStatus.OK_200 && response.getStatus() != HttpStatus.CREATED_201 && response.getStatus() != HttpStatus.ACCEPTED_202) {
            String responseBody = response.getContentAsString();
            if(log.isDebugEnabled()) {
                log.error("Http query failed: status=" + response.getStatus() + ", responseBody=" + responseBody);
            }
            throw new JavaHttpException(new Exception("Http query failed: status=" + response.getStatus()), responseBody, response.getStatus());
        }
        return response.getContentAsString();
    }

    /** A GET whose body is returned as bytes (an image), through the same proxy configuration as every other request of this client */
    public byte[] getBytes(String urlStr, Map<String, String> headers) throws Exception {
        log.debug("GET " + urlStr);
        Request req = computeHttpRequest(urlStr, HttpMethod.GET, headers);
        ContentResponse response = req.send();
        if(response.getStatus() != HttpStatus.OK_200) {
            throw new JavaHttpException(new Exception("Http query failed: status=" + response.getStatus()), null, response.getStatus());
        }
        return response.getContent();
    }

    public HttpClient getJettyHttpClient() throws Exception {
        connect();
        return httpClient;
    }

    private Request computeHttpRequest(String url, HttpMethod method, Map<String, String> headers)
            throws Exception {
        if(log.isDebugEnabled()) {
            String headersStr = headers != null ? " (" + headers.keySet() + ")" : "";
            log.debug("+" + method + ": " + url + headersStr);
        }
        Request req = getJettyHttpClient().newRequest(url);
        req.method(method);
        if(headers != null) {
            req.headers(fields -> {
                for(Map.Entry<String, String> entry : headers.entrySet()) {
                    fields.add(entry.getKey(), entry.getValue());
                }
            });
        }
        req.timeout(requestTimeout, TimeUnit.MILLISECONDS);
        return req;
    }

    @Override
    protected void onRequestError(Exception e) {
        super.onRequestError(e);
        //A restart already under way for another failed request serves this one too: requests failing together cause one restart, not one each
        if(lifecycleLock.tryLock()) {
            try {
                doRestart();
            } finally {
                lifecycleLock.unlock();
            }
        } else if(log.isDebugEnabled()) {
            log.debug("restart already in progress");
        }
    }

    public HttpUsage getHttpUsage() {
        return httpUsage;
    }
}
