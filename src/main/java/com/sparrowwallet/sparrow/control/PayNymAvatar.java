package com.sparrowwallet.sparrow.control;

import com.sparrowwallet.drongo.bip47.PaymentCode;
import com.sparrowwallet.sparrow.AppServices;
import com.sparrowwallet.sparrow.EventManager;
import com.sparrowwallet.sparrow.event.PayNymImageLoadedEvent;
import com.sparrowwallet.sparrow.io.Config;
import com.sparrowwallet.sparrow.paynym.PayNymService;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.concurrent.Service;
import javafx.concurrent.Task;
import javafx.scene.image.Image;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.ImagePattern;
import javafx.scene.shape.Circle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.Proxy;
import java.net.URL;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

public class PayNymAvatar extends StackPane {
    private static final Logger log = LoggerFactory.getLogger(PayNymAvatar.class);

    private final ObjectProperty<PaymentCode> paymentCodeProperty = new SimpleObjectProperty<>(null);

    private boolean forceLoad = false;

    /** The robots as paynym.rs sent them, by payment code, so each is fetched once whatever sizes it is drawn at */
    private static final Map<String, byte[]> paymentCodeBytes = Collections.synchronizedMap(new HashMap<>());
    /** The robots decoded at the sizes they are drawn at, by payment code and size in screen pixels */
    private static final Map<String, Image> paymentCodeCache = Collections.synchronizedMap(new HashMap<>());
    private static final Map<String, Object> paymentCodeLoading = Collections.synchronizedMap(new HashMap<>());
    /** The size the event carries, for the wallet's icon, which is made from it */
    private static final int EVENT_SIZE = 150;

    /**
     * Drops what was fetched for a payment code, so the next avatar for it asks paynym.rs again: after a claim the directory
     * has a picture for a code it may have had none for.
     */
    public static void forget(PaymentCode paymentCode) {
        String code = paymentCode.toString();
        paymentCodeBytes.remove(code);
        synchronized(paymentCodeCache) {
            paymentCodeCache.keySet().removeIf(key -> key.startsWith(code + "@"));
        }
    }

    public PayNymAvatar() {
        super();

        paymentCodeProperty.addListener((observable, oldValue, paymentCode) -> {
            if(paymentCode == null) {
                getChildren().clear();
            } else if((forceLoad || Config.get().isUsePayNym()) && (oldValue == null || !oldValue.toString().equals(paymentCode.toString()))) {
                int pixels = pixelSize(getAvatarSize(), renderScale());
                String cacheId = getCacheId(paymentCode, pixels);
                byte[] fetched = paymentCodeBytes.get(paymentCode.toString());
                if(paymentCodeCache.containsKey(cacheId)) {
                    setImage(paymentCodeCache.get(cacheId));
                } else if(fetched != null) {
                    setImage(decode(paymentCode, fetched, pixels));
                } else if(AppServices.isConnected()) {
                    PayNymAvatarService payNymAvatarService = new PayNymAvatarService(paymentCode, pixels);
                    payNymAvatarService.setOnRunning(runningEvent -> {
                        getChildren().clear();
                    });
                    payNymAvatarService.setOnSucceeded(successEvent -> {
                        setImage(payNymAvatarService.getValue());
                    });
                    payNymAvatarService.setOnFailed(failedEvent -> {
                        log.debug("Error loading PayNym avatar", failedEvent.getSource().getException());
                    });
                    payNymAvatarService.start();
                }
            }
        });
    }

    private void setImage(Image image) {
        getChildren().clear();
        double radius = getAvatarSize() / 2;
        Circle circle = new Circle(0, 0, radius);
        circle.setFill(new ImagePattern(image));
        widthProperty().addListener((obs, o, n) -> circle.setRadius(getAvatarSize() / 2));
        heightProperty().addListener((obs, o, n) -> circle.setRadius(getAvatarSize() / 2));
        getChildren().add(circle);
    }

    private double getAvatarSize() {
        double width = getWidth() > 0 ? getWidth() : getPrefWidth();
        double height = getHeight() > 0 ? getHeight() : getPrefHeight();
        double size = Math.min(width, height);
        return size > 0 ? size : 30;
    }

    public PaymentCode getPaymentCode() {
        return paymentCodeProperty.get();
    }

    public ObjectProperty<PaymentCode> paymentCodeProperty() {
        return paymentCodeProperty;
    }

    public void setPaymentCode(PaymentCode paymentCode) {
        this.paymentCodeProperty.set(paymentCode);
    }

    public void setPaymentCode(com.samourai.wallet.bip47.rpc.PaymentCode paymentCode) {
        setPaymentCode(PaymentCode.fromString(paymentCode.toString()));
    }

    public void clearPaymentCode() {
        this.paymentCodeProperty.set(null);
    }

    /**
     * When set, the avatar is fetched even if the global {@code usePayNym} preference is off.
     * Used where the avatar is explicitly requested (e.g. the transaction card). Still requires
     * a connection and routes through the app proxy.
     */
    public void setForceLoad(boolean forceLoad) {
        this.forceLoad = forceLoad;
    }

    private static String getCacheId(PaymentCode paymentCode, int pixels) {
        return paymentCode + "@" + pixels;
    }

    /**
     * How many of the screen's pixels an avatar this wide covers: its width at the sharpest display scale attached (2 on a Retina or other
     * HiDPI screen). The robot is decoded at exactly that, so it is drawn pixel for pixel. Decoded larger and left for the circle's fill to
     * shrink, it was resampled without averaging and looked rough.
     */
    static int pixelSize(double size, double scale) {
        return (int)Math.ceil(size * Math.max(1, Math.min(scale, 4)));
    }

    private static double renderScale() {
        try {
            return javafx.stage.Screen.getScreens().stream().mapToDouble(javafx.stage.Screen::getOutputScaleX).max().orElse(1);
        } catch(Exception e) {
            return 1;
        }
    }

    /** The robot at this size in screen pixels, smoothly scaled from what paynym.rs sent; kept for the next avatar of that size */
    private static Image decode(PaymentCode paymentCode, byte[] bytes, int pixels) {
        Image image = new Image(new java.io.ByteArrayInputStream(bytes), pixels, pixels, true, true);
        paymentCodeCache.put(getCacheId(paymentCode, pixels), image);
        return image;
    }

    private static class PayNymAvatarService extends Service<Image> {
        private final PaymentCode paymentCode;
        private final int pixels;

        public PayNymAvatarService(PaymentCode paymentCode, int pixels) {
            this.paymentCode = paymentCode;
            this.pixels = pixels;
        }

        @Override
        protected Task<Image> createTask() {
            return new Task<>() {
                @Override
                protected Image call() throws Exception {
                    String paymentCodeStr = paymentCode.toString();

                    //One fetch per payment code: another avatar waiting on the same robot decodes it at its own size once it is in
                    Object lock = paymentCodeLoading.get(paymentCodeStr);
                    if(lock != null) {
                        synchronized(lock) {
                            byte[] fetched = paymentCodeBytes.get(paymentCodeStr);
                            if(fetched != null) {
                                return decode(paymentCode, fetched, pixels);
                            }
                        }
                    } else {
                        lock = new Object();
                        paymentCodeLoading.put(paymentCodeStr, lock);
                    }

                    synchronized(lock) {
                        //Only through Tor, at the directory's onion address: offline or without a Tor proxy there is no avatar
                        com.sparrowwallet.sparrow.net.TorOnly.require("PayNym avatar");
                        String url = PayNymService.HOST_URL + "/" + paymentCodeStr + "/avatar";

                        if(log.isDebugEnabled()) {
                            log.debug("Requesting PayNym avatar from " + url);
                        }

                        //Through the shared client's SOCKS4a proxy, so the onion name is never looked up here
                        try {
                            byte[] bytes = AppServices.getHttpClientService().requestBytes(url, java.util.Map.of());
                            Image image = decode(paymentCode, bytes, pixels);
                            paymentCodeBytes.put(paymentCodeStr, bytes);
                            Image forEvent = new Image(new java.io.ByteArrayInputStream(bytes), EVENT_SIZE, EVENT_SIZE, true, true);
                            Platform.runLater(() -> EventManager.get().post(new PayNymImageLoadedEvent(paymentCode, forEvent)));
                            return image;
                        } catch(Exception e) {
                            log.debug("Error loading PayNym avatar", e);
                            throw e;
                        } finally {
                            lock.notifyAll();
                        }
                    }
                }
            };
        }
    }
}
