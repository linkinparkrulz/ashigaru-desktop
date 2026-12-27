package com.sparrowwallet.sparrow;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReconnectTest {
    @Test
    void aLastingConnectionIsReplacedAtOnceButNotOneTheServerDropsStraightAway() {
        assertEquals(javafx.util.Duration.ZERO, AppServices.reconnectDelay(Duration.ofMinutes(5)));
        assertEquals(javafx.util.Duration.ZERO, AppServices.reconnectDelay(Duration.ofSeconds(15)));
        assertEquals(javafx.util.Duration.seconds(14), AppServices.reconnectDelay(Duration.ofSeconds(1)));
    }
}
