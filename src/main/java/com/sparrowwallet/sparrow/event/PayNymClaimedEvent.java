package com.sparrowwallet.sparrow.event;

import com.sparrowwallet.drongo.bip47.PaymentCode;

/** A wallet's PayNym was claimed in Tools, PayNym: the picture shown for its payment code is fetched again */
public class PayNymClaimedEvent {
    private final PaymentCode paymentCode;

    public PayNymClaimedEvent(PaymentCode paymentCode) {
        this.paymentCode = paymentCode;
    }

    public PaymentCode getPaymentCode() {
        return paymentCode;
    }
}
