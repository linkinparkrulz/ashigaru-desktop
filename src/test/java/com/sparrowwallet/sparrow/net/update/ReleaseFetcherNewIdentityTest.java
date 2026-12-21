package com.sparrowwallet.sparrow.net.update;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** A check GitHub refuses (its hourly limit, shared by everyone on a Tor exit) is asked again on a new Tor identity */
class ReleaseFetcherNewIdentityTest {
    private static final String RELEASE = "{\"tag_name\":\"v2.1.0\",\"assets\":[]}";
    private static final String URL = ReleaseTrust.LATEST_RELEASE_URL;

    private final Runnable originalIdentity = ReleaseFetcher.newIdentity;
    private final java.util.function.LongConsumer originalPause = ReleaseFetcher.pause;
    private final java.util.function.BooleanSupplier originalOverTor = ReleaseFetcher.overTor;
    private final ReleaseFetcher.Fetch originalJson = ReleaseFetcher.latestJson;

    private final Deque<Object> answers = new ArrayDeque<>();
    private final List<String> events = new ArrayList<>();
    private boolean overTor = true;

    @BeforeEach
    void hooks() {
        ReleaseFetcher.newIdentity = () -> events.add("new identity");
        ReleaseFetcher.pause = millis -> events.add("wait " + millis);
        ReleaseFetcher.overTor = () -> overTor;
        ReleaseFetcher.latestJson = () -> {
            events.add("ask");
            Object answer = answers.removeFirst();
            if(answer instanceof IOException e) {
                throw e;
            }
            return (String)answer;
        };
    }

    @AfterEach
    void restore() {
        ReleaseFetcher.newIdentity = originalIdentity;
        ReleaseFetcher.pause = originalPause;
        ReleaseFetcher.overTor = originalOverTor;
        ReleaseFetcher.latestJson = originalJson;
    }

    @Test
    void anAnswerNeedsNoNewIdentity() throws IOException {
        answers.add(RELEASE);
        assertEquals("v2.1.0", ReleaseFetcher.fetchLatestRelease().tag());
        assertEquals(List.of("ask"), events);
    }

    @Test
    void a403IsAskedAgainOnANewIdentity() throws IOException {
        answers.add(new ReleaseFetcher.HttpStatusException(403, URL));
        answers.add(RELEASE);
        assertEquals("v2.1.0", ReleaseFetcher.fetchLatestRelease().tag());
        assertEquals(List.of("ask", "new identity", "wait 2000", "ask"), events);
    }

    @Test
    void a429TooAndTheSecondIdentityWaitsForTor() throws IOException {
        answers.add(new ReleaseFetcher.HttpStatusException(429, URL));
        answers.add(new ReleaseFetcher.HttpStatusException(403, URL));
        answers.add(RELEASE);
        assertEquals("v2.1.0", ReleaseFetcher.fetchLatestRelease().tag());
        assertEquals(List.of("ask", "new identity", "wait 2000", "ask", "new identity", "wait 10000", "ask"), events);
    }

    @Test
    void itGivesUpAfterTwoNewIdentities() {
        for(int i = 0; i < 3; i++) {
            answers.add(new ReleaseFetcher.HttpStatusException(403, URL));
        }
        IOException e = assertThrows(IOException.class, ReleaseFetcher::fetchLatestRelease);
        assertTrue(e.getMessage().startsWith("HTTP 403 for " + URL), e.getMessage());
        assertTrue(e.getMessage().contains("try again later"), e.getMessage());
        assertEquals(3, events.stream().filter("ask"::equals).count());
        assertEquals(2, events.stream().filter("new identity"::equals).count());
    }

    @Test
    void otherFailuresAreNotRetried() {
        answers.add(new ReleaseFetcher.HttpStatusException(404, URL));
        assertEquals(404, assertThrows(ReleaseFetcher.HttpStatusException.class, ReleaseFetcher::fetchLatestRelease).status());

        answers.add(new IOException("Connection timed out"));
        assertThrows(IOException.class, ReleaseFetcher::fetchLatestRelease);
        assertEquals(List.of("ask", "ask"), events);
    }

    @Test
    void withoutTorThereIsNoIdentityToChange() {
        overTor = false;
        answers.add(new ReleaseFetcher.HttpStatusException(403, URL));
        assertEquals(403, assertThrows(ReleaseFetcher.HttpStatusException.class, ReleaseFetcher::fetchLatestRelease).status());
        assertEquals(List.of("ask"), events);
    }

    @Test
    void bothPathsReportTheStatus() throws IOException {
        String source = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/sparrowwallet/sparrow/net/update/ReleaseFetcher.java"));
        assertTrue(source.contains("throw new HttpStatusException(response.status(), url)"), "through Tor");
        assertTrue(source.contains("throw new HttpStatusException(code, url)"), "without a proxy");
    }
}
