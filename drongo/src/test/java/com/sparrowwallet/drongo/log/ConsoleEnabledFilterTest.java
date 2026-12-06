package com.sparrowwallet.drongo.log;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.core.spi.FilterReply;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The console appender is silent unless {@code ashigaru.log.console} is true; the log file is not affected by this filter */
class ConsoleEnabledFilterTest {
    private String previous;

    @BeforeEach
    void remember() {
        previous = System.getProperty(ConsoleEnabledFilter.PROPERTY);
        System.clearProperty(ConsoleEnabledFilter.PROPERTY);
    }

    @AfterEach
    void restore() {
        if(previous == null) {
            System.clearProperty(ConsoleEnabledFilter.PROPERTY);
        } else {
            System.setProperty(ConsoleEnabledFilter.PROPERTY, previous);
        }
    }

    private static LoggingEvent event() {
        return new LoggingEvent("x", new LoggerContext().getLogger("test"), Level.INFO, "hello", null, null);
    }

    @Test
    void theConsoleIsSilentByDefault() {
        assertEquals("ashigaru.log.console", ConsoleEnabledFilter.PROPERTY);
        assertEquals(FilterReply.DENY, new ConsoleEnabledFilter().decide(event()));
    }

    @Test
    void onlyTrueTurnsTheConsoleOn() {
        ConsoleEnabledFilter filter = new ConsoleEnabledFilter();
        System.setProperty(ConsoleEnabledFilter.PROPERTY, "true");
        assertEquals(FilterReply.NEUTRAL, filter.decide(event()));
        System.setProperty(ConsoleEnabledFilter.PROPERTY, "TRUE");
        assertEquals(FilterReply.NEUTRAL, filter.decide(event()), "Boolean.parseBoolean ignores case");
        for(String off : new String[] {"false", "", "yes", "1", "on"}) {
            System.setProperty(ConsoleEnabledFilter.PROPERTY, off);
            assertEquals(FilterReply.DENY, filter.decide(event()), "'" + off + "' is not true");
        }
    }

    @Test
    void theFilterReadsThePropertyOnEveryEventSoLevelDebugCanTurnItOnAtRuntime() {
        ConsoleEnabledFilter filter = new ConsoleEnabledFilter();
        assertEquals(FilterReply.DENY, filter.decide(event()));
        System.setProperty(ConsoleEnabledFilter.PROPERTY, "true");
        assertEquals(FilterReply.NEUTRAL, filter.decide(event()));
        System.clearProperty(ConsoleEnabledFilter.PROPERTY);
        assertEquals(FilterReply.DENY, filter.decide(event()));
    }
}
