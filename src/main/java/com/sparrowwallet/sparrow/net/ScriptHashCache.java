package com.sparrowwallet.sparrow.net;

import com.sparrowwallet.drongo.Utils;
import com.sparrowwallet.drongo.protocol.Sha256Hash;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Electrum script hashes by output script, moved out of ElectrumServer unchanged: a bounded cache, most recently used kept */
final class ScriptHashCache {
    private ScriptHashCache() {}

    /** Script hashes by output script, so a 1,000-address refresh does not hash and hex-encode the same scripts over and over */
    static final int MAX_CACHED_SCRIPT_HASHES = 50_000;

    private static final Map<ByteBuffer, String> scriptHashCache = Collections.synchronizedMap(
            new LinkedHashMap<>(1024, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<ByteBuffer, String> eldest) {
                    return size() > MAX_CACHED_SCRIPT_HASHES;
                }
            });

    /** How many script hashes are cached (for tests) */
    static int size() {
        return scriptHashCache.size();
    }

    /** The Electrum script hash of an output script: keyed on the script bytes alone, so the same script always gives the same hash */
    static String scriptHash(byte[] program) {
        ByteBuffer key = ByteBuffer.wrap(Arrays.copyOf(program, program.length));
        String cached = scriptHashCache.get(key);
        if(cached != null) {
            return cached;
        }

        byte[] hash = Sha256Hash.hash(program);
        byte[] reversed = Utils.reverseBytes(hash);
        String scriptHash = Utils.bytesToHex(reversed);
        scriptHashCache.put(key, scriptHash);
        return scriptHash;
    }
}
