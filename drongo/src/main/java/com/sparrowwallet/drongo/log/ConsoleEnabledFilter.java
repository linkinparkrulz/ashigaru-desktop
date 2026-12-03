package com.sparrowwallet.drongo.log;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.filter.Filter;
import ch.qos.logback.core.spi.FilterReply;

/**
 * The STDOUT appender stays silent unless {@value #PROPERTY} is true, so a normal run does not print
 * log lines to a terminal. Set {@code -Dashigaru.log.console=true}, or pass {@code --level DEBUG} or
 * {@code TRACE}, which turns the same property on at startup.
 */
public class ConsoleEnabledFilter extends Filter<ILoggingEvent> {
    public static final String PROPERTY = "ashigaru.log.console";

    @Override
    public FilterReply decide(ILoggingEvent event) {
        return Boolean.parseBoolean(System.getProperty(PROPERTY)) ? FilterReply.NEUTRAL : FilterReply.DENY;
    }
}
