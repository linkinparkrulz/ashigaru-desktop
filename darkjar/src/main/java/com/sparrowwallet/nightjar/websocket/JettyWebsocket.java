package com.sparrowwallet.nightjar.websocket;

import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;

import java.util.concurrent.TimeUnit;

@WebSocket
public class JettyWebsocket {
    private volatile Session session;

    @OnWebSocketOpen
    public void onConnect(Session session) {
        this.session = session;
    }

    @OnWebSocketClose
    public void onClose(int statusCode, String reason) {
        this.session = null;
    }

    public void sendMessage(String msg) {
        try {
            Callback.Completable sent = new Callback.Completable();
            session.sendText(msg, sent);
            sent.get(2, TimeUnit.SECONDS);
        } catch(Throwable t) {
            t.printStackTrace();
        }
    }
}
