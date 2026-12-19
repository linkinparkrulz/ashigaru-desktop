package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.drongo.bip47.PaymentCode;

/** A wallet's PayNym was created or claimed in Tools, PayNym: the picture shown for its payment code is fetched again */
public class PayNymChangedEvent {
    private final PaymentCode paymentCode;

    public PayNymChangedEvent(PaymentCode paymentCode) {
        this.paymentCode = paymentCode;
    }

    public PaymentCode getPaymentCode() {
        return paymentCode;
    }
}
