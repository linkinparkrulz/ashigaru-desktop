package com.sparrowwallet.nightjar.stomp;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Edge cases of the T1 frame caps and parser, next to the code in darkjar. The app's JavaStompClientAllowlistTest covers one byte over
 * each cap and a client end to end; these cover the exact boundaries, byte (not char) counting, and the parse rules an attacker would lean on.
 */
class StompFrameLimitsTest {
    private static String frame(String headers, String body) {
        return "MESSAGE\n" + headers + "\n" + body + "\u0000";
    }

    @Test
    void theCapsFitInsideEachOther() {
        assertEquals(8 * 1024, StompFrame.MAX_HEADERS_BYTES);
        assertEquals(248 * 1024, StompFrame.MAX_BODY_BYTES);
        assertTrue(StompFrame.MAX_FRAME_BYTES > StompFrame.MAX_HEADERS_BYTES + StompFrame.MAX_BODY_BYTES);
        assertTrue(StompFrame.MAX_SOCKJS_TEXT_BYTES > StompFrame.MAX_FRAME_BYTES);
    }

    @Test
    void aBodyOfExactlyTheCapIsAcceptedAndOneByteMoreIsNot() {
        StompFrame ok = StompFrame.decode(frame("", "b".repeat(StompFrame.MAX_BODY_BYTES)));
        assertNotNull(ok);
        assertEquals(StompFrame.MAX_BODY_BYTES, ok.getBody().length());
        assertThrows(IllegalArgumentException.class, () -> StompFrame.decode(frame("", "b".repeat(StompFrame.MAX_BODY_BYTES + 1))));
    }

    @Test
    void sizesAreCountedInUtf8BytesNotCharacters() {
        //Half the cap in characters, but each is two bytes in UTF-8, plus one more: over the body cap
        String twoByte = "\u00e9".repeat(StompFrame.MAX_BODY_BYTES / 2 + 1);
        assertTrue(twoByte.length() < StompFrame.MAX_BODY_BYTES);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> StompFrame.decode(frame("", twoByte)));
        assertTrue(e.getMessage().contains("body exceeds"), e.getMessage());
        assertFalse(e.getMessage().contains("\u00e9"), "the payload is not echoed");
        //Four-byte characters (a surrogate pair each) in a header
        String emoji = "\uD83D\uDE00".repeat(StompFrame.MAX_HEADERS_BYTES / 4 + 1);
        assertThrows(IllegalArgumentException.class, () -> StompFrame.decode(frame("x:" + emoji + "\n", "{}")));
        assertEquals(4, StompFrame.utf8ByteLength("\uD83D\uDE00"));
        assertEquals(0, StompFrame.utf8ByteLength(null));
    }

    @Test
    void manySmallHeadersAddUpToTheHeaderCap() {
        StringBuilder headers = new StringBuilder();
        int i = 0;
        while(headers.length() <= StompFrame.MAX_HEADERS_BYTES) {
            headers.append("h").append(i++).append(":v\n");
        }
        assertThrows(IllegalArgumentException.class, () -> StompFrame.decode(frame(headers.toString(), "{}")));
    }

    @Test
    void theFrameCapIsCheckedBeforeAnyParsing() {
        //Not even a valid frame: still refused as too big, not as malformed
        String huge = "x".repeat(StompFrame.MAX_FRAME_BYTES + 1);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> StompFrame.decode(huge));
        assertTrue(e.getMessage().contains("frame exceeds"), e.getMessage());
        //A heartbeat stream that is too long is refused too
        assertThrows(IllegalArgumentException.class, () -> StompFrame.decode("\n".repeat(StompFrame.MAX_FRAME_BYTES + 1)));
    }

    @Test
    void malformedFramesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> StompFrame.decode("MESSAGE"), "no end to the command line");
        assertThrows(IllegalArgumentException.class, () -> StompFrame.decode("MESSAGE\nmessageType:x"), "headers never end");
        assertNull(StompFrame.decode(null));
        assertNull(StompFrame.decode(""));
        assertNull(StompFrame.decode("\r\n\n\r\n"));
    }

    @Test
    void theFirstOfARepeatedHeaderWinsSoALaterOneCannotOverrideTheType() {
        StompFrame decoded = StompFrame.decode(frame("messageType:first\nmessageType:second\n", "{}"));
        assertEquals("first", decoded.getHeader("messageType"));
        assertEquals(1, decoded.getHeaders().size());
    }

    @Test
    void escapedHeaderNamesAreUnescapedBeforeTheyAreCompared() {
        //"message\cType" is "message:Type" once unescaped, a different header from messageType
        StompFrame decoded = StompFrame.decode(frame("message\\cType:evil\nmessageType:ok\n", "{}"));
        assertEquals("ok", decoded.getHeader("messageType"));
        assertEquals("evil", decoded.getHeader("message:Type"));
    }

    @Test
    void connectFramesAreNotUnescapedAndUnknownEscapesAreKept() {
        StompFrame connected = StompFrame.decode("CONNECTED\nversion:1.2\nx:a\\cb\n\n\u0000");
        assertEquals("a\\cb", connected.getHeader("x"));
        StompFrame message = StompFrame.decode(frame("x:a\\tb\\\n", "{}"));
        assertEquals("a\\tb\\", message.getHeader("x"));
    }

    @Test
    void leadingHeartbeatsCrLfLinesAndAMissingNulAreTolerated() {
        StompFrame decoded = StompFrame.decode("\n\r\nMESSAGE\r\ndestination:/x\r\n\r\n{\"a\":1}");
        assertEquals("MESSAGE", decoded.getCommand());
        assertEquals("/x", decoded.getHeader("destination"));
        assertEquals("{\"a\":1}", decoded.getBody());
        //Anything after the NUL is not part of the body
        assertEquals("{}", StompFrame.decode(frame("", "{}") + "trailing").getBody());
        //A header line without a colon (or starting with one) is ignored
        assertTrue(StompFrame.decode(frame("nocolon\n:novalue\n", "{}")).getHeaders().isEmpty());
    }

    @Test
    void encodingRoundTripsEveryEscapeAndSkipsNullHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("k:ey", "v\\a\nl\rue:");
        headers.put("nullValue", null);
        StompFrame decoded = StompFrame.decode(new StompFrame("SEND", headers, null).encode());
        assertEquals("v\\a\nl\rue:", decoded.getHeader("k:ey"));
        assertFalse(decoded.getHeaders().containsKey("nullValue"));
        assertEquals("", decoded.getBody());
        assertThrows(UnsupportedOperationException.class, () -> decoded.getHeaders().put("a", "b"));
    }
}
