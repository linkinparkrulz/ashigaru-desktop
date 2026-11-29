package com.sparrowwallet.sparrow.control;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PayNymAvatarTest {
    @Test
    void theRobotIsDecodedAtTheSizeItIsDrawnInScreenPixels() {
        assertEquals(30, PayNymAvatar.pixelSize(30, 1), "the wallet's avatar on an ordinary screen");
        assertEquals(60, PayNymAvatar.pixelSize(30, 2), "on a Retina or other HiDPI screen");
        assertEquals(80, PayNymAvatar.pixelSize(40, 2), "a transaction's avatar");
        assertEquals(60, PayNymAvatar.pixelSize(40, 1.5), "fractional scaling, rounded up");
        assertEquals(40, PayNymAvatar.pixelSize(40, 0), "never below the size itself");
        assertEquals(160, PayNymAvatar.pixelSize(40, 9), "nor above four times it");
    }
}
