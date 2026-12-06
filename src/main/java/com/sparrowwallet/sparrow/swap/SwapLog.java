package com.sparrowwallet.sparrow.swap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The swap engine's in-app log, moved out of SwapService unchanged: the text the Swaps screen shows (time-stamped, the last 200,000
 * characters), the listeners told of each batch, and the redacted copy each line gets in the log file. The file lines stay under the
 * SwapService logger, so the log file and its configuration see the same logger name as before. SwapService still decides what is logged
 * and when, and batches the engine's own lines (LineBatch) as before.
 */
final class SwapLog {
    //SwapService's logger, not this class's: the log file names the logger on each line
    private static final Logger log = LoggerFactory.getLogger(SwapService.class);
    private static final int MAX_LOG_CHARS = 200_000;

    private final StringBuilder logText = new StringBuilder();
    private final List<Consumer<String>> logListeners = new CopyOnWriteArrayList<>();

    String text() {
        return logText.toString();
    }

    void addListener(Consumer<String> listener) {
        logListeners.add(listener);
    }

    void removeListener(Consumer<String> listener) {
        logListeners.remove(listener);
    }

    /** Several lines at once: added to the in-app log together, and the listeners are told once */
    void append(List<String> lines) {
        String time = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"));
        StringBuilder stamped = new StringBuilder();
        for(String line : lines) {
            stamped.append(time).append("  ").append(line).append(System.lineSeparator());
            //The in-app swap log keeps the line as it is; the file, which people send around, gets it redacted
            log.info(SwapService.forLogFile(line));
        }
        logText.append(stamped);
        if(logText.length() > MAX_LOG_CHARS) {
            logText.delete(0, logText.length() - MAX_LOG_CHARS);
        }
        String text = stamped.toString();
        logListeners.forEach(listener -> listener.accept(text));
    }
}
