package com.sparrowwallet.sparrow.swap;

import com.google.gson.JsonObject;
import com.sparrowwallet.sparrow.testutil.JavaFXTestSupport;
import javafx.application.Platform;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * T10d: pins what the swap log does, written and run against SwapService before its log buffer moved out (SwapLog), and run again after.
 * The in-app text (time stamps, order, the 200,000-character cap), what each listener is told and when, and the lines the log file gets
 * under the SwapService logger, in order. Also the route between onNotification and the log: quiet lines only to the file, the rest
 * batched to the JavaFX thread in order.
 */
class SwapServiceLogPinTest {
    private static final Pattern STAMP = Pattern.compile("\\d\\d:\\d\\d:\\d\\d");
    private static final String NL = System.lineSeparator();

    private SwapService service;
    private Object appender;
    private Object logger;

    /** A SwapService of its own, not the app's: no event bus, no engine */
    private static SwapService freshService() throws Exception {
        Constructor<SwapService> constructor = SwapService.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private void appendLogs(List<String> lines) throws Exception {
        Method method = SwapService.class.getDeclaredMethod("appendLogs", List.class);
        method.setAccessible(true);
        method.invoke(service, lines);
    }

    private void appendLog(String line) throws Exception {
        Method method = SwapService.class.getDeclaredMethod("appendLog", String.class);
        method.setAccessible(true);
        method.invoke(service, line);
    }

    /** The SwapService logger's lines, through a logback ListAppender found by reflection (logback is on the runtime classpath only) */
    @BeforeEach
    void captureTheLogFile() throws Exception {
        service = freshService();
        logger = LoggerFactory.getLogger("com.sparrowwallet.sparrow.swap.SwapService");
        Class<?> listAppender = Class.forName("ch.qos.logback.core.read.ListAppender");
        appender = listAppender.getDeclaredConstructor().newInstance();
        listAppender.getMethod("start").invoke(appender);
        logger.getClass().getMethod("addAppender", Class.forName("ch.qos.logback.core.Appender")).invoke(logger, appender);
    }

    @AfterEach
    void stopCapturing() throws Exception {
        logger.getClass().getMethod("detachAppender", Class.forName("ch.qos.logback.core.Appender")).invoke(logger, appender);
    }

    private List<String> fileLines() throws Exception {
        List<?> events = (List<?>)appender.getClass().getField("list").get(appender);
        List<String> lines = new ArrayList<>();
        for(Object event : new ArrayList<>(events)) {
            Class<?> type = Class.forName("ch.qos.logback.classic.spi.ILoggingEvent");
            assertEquals("com.sparrowwallet.sparrow.swap.SwapService", type.getMethod("getLoggerName").invoke(event));
            lines.add(type.getMethod("getLevel").invoke(event) + " " + type.getMethod("getFormattedMessage").invoke(event));
        }
        return lines;
    }

    private static void assertStamped(String text, String... lines) {
        String[] parts = text.split(Pattern.quote(NL), -1);
        assertEquals(lines.length + 1, parts.length, text);
        assertEquals("", parts[lines.length], "every line ends with the line separator");
        String time = null;
        for(int i = 0; i < lines.length; i++) {
            assertTrue(STAMP.matcher(parts[i].substring(0, 8)).matches(), parts[i]);
            if(time == null) time = parts[i].substring(0, 8);
            assertEquals(time, parts[i].substring(0, 8), "one time for the whole batch");
            assertEquals("  " + lines[i], parts[i].substring(8));
        }
    }

    @Test
    void aBatchIsStampedOnceAndListenersAreToldOncePerBatch() throws Exception {
        List<String> told = new ArrayList<>();
        Consumer<String> listener = told::add;
        service.addLogListener(listener);

        appendLogs(List.of("first", "second"));
        assertStamped(service.getLog(), "first", "second");
        assertEquals(1, told.size());
        assertEquals(service.getLog(), told.get(0));

        appendLog("third");
        assertEquals(2, told.size());
        assertStamped(told.get(1), "third");
        assertEquals(told.get(0) + told.get(1), service.getLog());

        service.removeLogListener(listener);
        appendLog("fourth");
        assertEquals(2, told.size());
        assertTrue(service.getLog().endsWith("  fourth" + NL));
    }

    @Test
    void theFileGetsEachLineRedactedUnderTheSwapServiceLogger() throws Exception {
        appendLogs(List.of("plain line", "Swap abc started for 0.01234567 BTC"));
        List<String> lines = fileLines();
        assertEquals(List.of("INFO " + SwapService.forLogFile("plain line"), "INFO " + SwapService.forLogFile("Swap abc started for 0.01234567 BTC")), lines);
        assertTrue(lines.get(0).startsWith("INFO Swap engine: "));
        //The in-app log keeps the line as it is
        assertTrue(service.getLog().contains("  Swap abc started for 0.01234567 BTC" + NL));
    }

    @Test
    void theInAppLogKeepsItsLast200000Characters() throws Exception {
        String big = "x".repeat(150_000);
        appendLog(big);
        appendLog("y".repeat(150_000));
        String log = service.getLog();
        assertEquals(200_000, log.length());
        assertTrue(log.endsWith("y".repeat(150_000) + NL));
        assertTrue(log.startsWith("x"), "cut from the front");
    }

    @Test
    void notificationsQuietLinesOnlyGoToTheFileAndTheRestReachTheLogInOrder() throws Exception {
        JavaFXTestSupport.ensureStarted();
        //The batch is one Platform.runLater. If that runs in the middle of the loop, its file lines land before the quiet
        //line and the order assertion fails. Hold the JavaFX thread until the loop has finished, which is what "written at
        //once, before the batch" means.
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Platform.runLater(() -> {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch(InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(entered.await(10, TimeUnit.SECONDS), "the JavaFX thread did not reach the hold");
        List<String> told = new ArrayList<>();
        try {
            service.addLogListener(told::add);
            for(int i = 0; i < 5; i++) {
                JsonObject payload = new JsonObject();
                payload.addProperty("message", "line " + i);
                if(i == 2) payload.addProperty("quiet", true);
                if(i == 3) payload.addProperty("level", "WARN");
                service.onNotification("log", payload);
            }
            List<String> early = fileLines();
            String quiet = "INFO " + SwapService.forLogFile("line 2");
            assertTrue(early.contains(quiet), early.toString());
            assertEquals(-1, early.indexOf("INFO " + SwapService.forLogFile("line 0")),
                    "the batch waits for the JavaFX thread; the quiet line does not: " + early);
            assertFalse(service.getLog().contains("line 0"));
        } finally {
            release.countDown();
        }
        //The batch reaches the JavaFX thread; wait for it
        for(int i = 0; i < 100 && !service.getLog().contains("line 4"); i++) {
            JavaFXTestSupport.runAndWait(() -> {});
        }
        String log = service.getLog();
        assertFalse(log.contains("line 2"), "a quiet line is not in the app's log");
        String[] lines = log.split(Pattern.quote(NL));
        List<String> texts = new ArrayList<>();
        for(String line : lines) texts.add(line.substring(10));
        assertEquals(List.of("line 0", "line 1", "WARN line 3", "line 4"), texts);
        assertEquals(String.join("", told), log);

        List<String> file = fileLines();
        assertTrue(file.contains("INFO " + SwapService.forLogFile("line 2")), file.toString());
        assertTrue(file.indexOf("INFO " + SwapService.forLogFile("line 2")) < file.indexOf("INFO " + SwapService.forLogFile("line 0")),
                "the quiet line is written at once, on the calling thread, before the batch: " + file);
    }
}
