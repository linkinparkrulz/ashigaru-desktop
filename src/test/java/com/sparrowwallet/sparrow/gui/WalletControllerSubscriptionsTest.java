package com.sparrowwallet.sparrow.gui;

import com.google.common.eventbus.Subscribe;
import com.sparrowwallet.sparrow.event.WhirlpoolMixEvent;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** T10b: the account view handles each event type in one place, so the event bus has no order to choose between two handlers */
class WalletControllerSubscriptionsTest {
    @Test
    void oneHandlerPerEventType() {
        Map<Class<?>, List<String>> handlers = new HashMap<>();
        for(Method method : AshigaruWalletController.class.getDeclaredMethods()) {
            if(method.isAnnotationPresent(Subscribe.class)) {
                assertEquals(1, method.getParameterCount(), method.getName());
                handlers.computeIfAbsent(method.getParameterTypes()[0], k -> new ArrayList<>()).add(method.getName());
            }
        }
        handlers.forEach((type, names) -> assertEquals(1, names.size(), type.getSimpleName() + " has " + names));
        assertEquals(List.of("whirlpoolMix"), handlers.get(WhirlpoolMixEvent.class));
    }
}
