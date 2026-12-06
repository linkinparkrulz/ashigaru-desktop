package com.sparrowwallet.drongo.protocol;

import com.sparrowwallet.drongo.Utils;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** Base58 carries every legacy address and WIF key; the checksum is what stops a mistyped one being used */
class Base58Test {
    @Test
    void knownVectors() {
        assertEquals("", Base58.encode(new byte[0]));
        assertEquals("2NEpo7TZRRrLZSi2U", Base58.encode("Hello World!".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("USm3fpXnKG5EUBx2ndxBDMPVciP5hGey2Jh4NDv6gmeo1LkMeiKrLJUUBk6Z",
                Base58.encode("The quick brown fox jumps over the lazy dog.".getBytes(StandardCharsets.US_ASCII)));
        assertEquals("1", Base58.encode(new byte[] {0}));
        assertEquals("11233QC4", Base58.encode(Utils.hexToBytes("0000287fb4cd")));
        assertEquals("2g", Base58.encode(Utils.hexToBytes("61")));
        assertEquals("a3gV", Base58.encode(Utils.hexToBytes("626262")));
    }

    @Test
    void leadingZeroBytesAreOnesAndComeBack() {
        for(int zeros = 0; zeros < 6; zeros++) {
            byte[] data = new byte[zeros + 3];
            data[zeros] = 1;
            data[zeros + 1] = (byte)0xff;
            data[zeros + 2] = 7;
            String encoded = Base58.encode(data);
            assertEquals("1".repeat(zeros), encoded.substring(0, zeros));
            assertNotEquals('1', encoded.charAt(zeros), "no more ones than zero bytes");
            assertArrayEquals(data, Base58.decode(encoded));
        }
        assertArrayEquals(new byte[] {0, 0, 0}, Base58.decode("111"));
        assertArrayEquals(new byte[0], Base58.decode(""));
    }

    @Test
    void randomBytesRoundTrip() {
        Random random = new Random(58);
        for(int i = 0; i < 300; i++) {
            byte[] data = new byte[random.nextInt(80)];
            random.nextBytes(data);
            assertArrayEquals(data, Base58.decode(Base58.encode(data)), Utils.bytesToHex(data));
        }
    }

    @Test
    void charactersOutsideTheAlphabetAreRefused() {
        //0, O, I and l are left out of the alphabet so they cannot be mistaken for 1, I, l and 0
        for(String bad : new String[] {"0", "O", "I", "l", "abc+", "ab c", "é", "\u0000", "12/3"}) {
            assertThrows(ProtocolException.class, () -> Base58.decode(bad), bad);
        }
    }

    @Test
    void aCheckedStringRoundTripsAndAnyChangeIsCaught() {
        byte[] hash = Utils.hexToBytes("77bff20c60e522dfaa3350c39b030a5d004e839a");
        String address = Base58.encodeChecked(0, hash);
        assertEquals('1', address.charAt(0));
        byte[] payload = Base58.decodeChecked(address);
        assertEquals(21, payload.length);
        assertEquals(0, payload[0]);
        assertArrayEquals(hash, java.util.Arrays.copyOfRange(payload, 1, 21));

        //Every single-character substitution in the string is detected
        char[] chars = address.toCharArray();
        for(int i = 0; i < chars.length; i++) {
            char original = chars[i];
            chars[i] = original == 'z' ? 'y' : (char)(original == '9' ? 'A' : (original == 'Z' ? 'a' : original + 1));
            if(new String(Base58.ALPHABET).indexOf(chars[i]) >= 0) {
                String changed = new String(chars);
                assertThrows(ProtocolException.class, () -> Base58.decodeChecked(changed), changed);
            }
            chars[i] = original;
        }
    }

    @Test
    void checkedEncodingWithoutAVersionAndTheVersionRange() {
        byte[] data = {1, 2, 3, 4, 5};
        assertArrayEquals(data, Base58.decodeChecked(Base58.encodeChecked(data)));
        assertEquals(Base58.encodeChecked(new byte[] {(byte)0x80, 1, 2}), Base58.encodeChecked(0x80, new byte[] {1, 2}));
        assertThrows(IllegalArgumentException.class, () -> Base58.encodeChecked(-1, data));
        assertThrows(IllegalArgumentException.class, () -> Base58.encodeChecked(256, data));
        assertDoesNotThrow(() -> Base58.encodeChecked(255, data));
    }

    @Test
    void aCheckedStringTooShortForItsChecksumIsRefused() {
        assertThrows(ProtocolException.class, () -> Base58.decodeChecked(""));
        assertThrows(ProtocolException.class, () -> Base58.decodeChecked("2g"));
        assertThrows(ProtocolException.class, () -> Base58.decodeChecked("111"));
        //Four bytes is only a checksum over nothing, and a wrong one
        assertThrows(ProtocolException.class, () -> Base58.decodeChecked(Base58.encode(new byte[] {1, 2, 3, 4})));
        assertArrayEquals(new byte[0], Base58.decodeChecked(Base58.encodeChecked(new byte[0])));
    }

    @Test
    void decodeToBigIntegerIsUnsigned() {
        assertEquals(java.math.BigInteger.valueOf(0x626262), Base58.decodeToBigInteger("a3gV"));
        assertEquals(java.math.BigInteger.valueOf(255), Base58.decodeToBigInteger(Base58.encode(new byte[] {(byte)0xff})));
    }
}
