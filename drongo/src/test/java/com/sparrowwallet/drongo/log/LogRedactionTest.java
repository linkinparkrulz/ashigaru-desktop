package com.sparrowwallet.drongo.log;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LogRedactionTest {
    private static final String TXID = "0ad8c9aa5d7e11b4f0c2a9e3b6d85f4c1a7e90b23d4c5f6a7b8c9d0e1f2a3b4c";

    @Test
    void swapAmountsAreRedactedInTheShapesTheEngineAndServiceWriteThem() {
        assertEquals("SwapSetupInflight: {\"btc_lock_amount\":[amount],\"btc_network_fee\":[amount]}",
                LogRedaction.redactAmounts("SwapSetupInflight: {\"btc_lock_amount\":373999,\"btc_network_fee\":1200}"));
        assertEquals("BobState { btc_amount: [amount], tx_lock_fee=[amount] }", LogRedaction.redactAmounts("BobState { btc_amount: 373999, tx_lock_fee=1200 }"));
        assertEquals("lock of [amount] is not [amount]", LogRedaction.redactAmounts("lock of Amount(373999) is not Amount(374000)"));
        assertEquals("this coin swaps [amount] now; the maker takes [amount] to [amount]",
                LogRedaction.redactAmounts("this coin swaps 0.00373999 BTC now; the maker takes 100000 sats to 1.5 XMR"));
        //A fee rate is not an amount, and neither is a version or a count
        assertEquals("fee rate 12 sat/vB, maker v3.1.0, 2 swaps", LogRedaction.redactAmounts("fee rate 12 sat/vB, maker v3.1.0, 2 swaps"));
        //And everything the general redaction covers
        assertEquals("lock [txid]", LogRedaction.redactAmounts("lock " + TXID));
    }

    @Test
    void theRestOfTheAppKeepsItsNumbers() {
        assertEquals("Fetched 3 blocks, fee 12, total 0.5 BTC", LogRedaction.redact("Fetched 3 blocks, fee 12, total 0.5 BTC"));
    }

    @Test
    void theAppenderRedactsMessagesAndStackTracesAndSwapAmountsOnlyInSwapLines() {
        LoggerContext context = new LoggerContext();
        RedactingMessageConverter message = new RedactingMessageConverter();
        RedactingThrowableConverter throwable = new RedactingThrowableConverter();
        throwable.setContext(context);
        throwable.start();

        Exception failure = new IllegalStateException("lock " + TXID + " pays 373999 sats", new RuntimeException("btc_lock_amount: 373999"));
        LoggingEvent swap = new LoggingEvent("x", context.getLogger("com.sparrowwallet.sparrow.swap.SwapService"), Level.ERROR,
                "Swap engine call failed for {}", failure, new Object[] {"\"btc_lock_amount\":373999"});
        assertEquals("Swap engine call failed for \"btc_lock_amount\":[amount]", message.convert(swap));
        String trace = throwable.convert(swap);
        assertTrue(trace.contains("lock [txid] pays [amount]"), trace);
        assertTrue(trace.contains("btc_lock_amount: [amount]"), trace);
        assertFalse(trace.contains("373999") || trace.contains(TXID), trace);
        assertTrue(trace.contains("at com.sparrowwallet.drongo.log.LogRedactionTest"), "the frames stay");

        LoggingEvent wallet = new LoggingEvent("x", context.getLogger("com.sparrowwallet.sparrow.wallet.Wallet"), Level.INFO,
                "Sent 0.5 BTC in " + TXID, null, null);
        assertEquals("Sent 0.5 BTC in [txid]", message.convert(wallet));
        assertFalse(RedactingMessageConverter.isSwapLogger("com.sparrowwallet.sparrow.swapper"));
    }

    @Test
    void bech32AndOnionsAreRedactedInEitherCase() {
        assertEquals("pay [address]", LogRedaction.redact("pay bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu"));
        assertEquals("pay [address]", LogRedaction.redact("pay BC1QCR8TE4KR609GCAWUTMRZA0J4XV80JY8Z306FYU"));
        assertEquals("pay [address]", LogRedaction.redact("pay TB1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KXPJZSX"));
        assertEquals("pay [address]", LogRedaction.redact("pay bcrt1qw508d6qejxtdg4y5r3zarvary0c5xw7kygt080"));
        assertEquals("pay [address]", LogRedaction.redact("pay tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"));
        String onion = "vww6ybal4bd7szmgncyruucpgfkqahzddi37ktceo3ah7ngmcopnpyyd";
        assertEquals("connect [onion]:50001", LogRedaction.redact("connect " + onion + ".onion:50001"));
        assertEquals("connect [onion]:50001", LogRedaction.redact("connect " + onion.toUpperCase(java.util.Locale.ROOT) + ".ONION:50001"));
        assertEquals("connect [onion]", LogRedaction.redact("connect " + onion + ".Onion"));
    }

    @Test
    void wifPrivateKeysAreRedacted() {
        //Well-known test keys from the Bitcoin wiki and BIP test vectors, never funded
        assertEquals("key [private key]", LogRedaction.redact("key 5HueCGU8rMjxEXxiPuD5BDku4MkFqeZyd4dZ1jvhTVqvbTLvyTJ"));
        assertEquals("key [private key]", LogRedaction.redact("key KwDiBf89QgGbjEhKnhXJuH7LrciVrZi3qYjgd9M7rFU73sVHnoWn"));
        assertEquals("key [private key]", LogRedaction.redact("key L1aW4aubDFB7yfras2S1mN3bqg9nwySY8nkoLmJebSLD5BWv3ENZ"));
        assertEquals("key [private key]", LogRedaction.redact("key cMahea7zqjxrtgAbB7LSGbcQUr1uX1ojuat9jZodMN87JcbXMTcA"));
        assertEquals("key [private key]", LogRedaction.redact("key 91gGn1HgSap6CbU12F6z3pJri26xzp7Ay1VW6NHCoEayNXwRpu2"));
    }

    @Test
    void testnetAndRegtestBase58AddressesAreRedacted() {
        assertEquals("to [address]", LogRedaction.redact("to mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn"));
        assertEquals("to [address]", LogRedaction.redact("to n3GNqMveyvaPvUbH469vDRadqpJMPc84JA"));
        assertEquals("to [address]", LogRedaction.redact("to 2MzQwSSnBHWHqSAqtTVQ6v47XtaisrJa1Vc"));
        //Mainnet still covered
        assertEquals("to [address]", LogRedaction.redact("to 1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2"));
        assertEquals("to [address]", LogRedaction.redact("to 3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy"));
    }

    @Test
    void ordinaryTextIsLeftAlone() {
        //Long identifiers starting with m, n or 2 and no digit, a version, a count and a path are not addresses or keys
        String line = "managingTheConnectionPoolOfServers ok, nonblockingSocketChannelProvider ready, v2.0.1, 25 peers, Keystore loaded";
        assertEquals(line, LogRedaction.redact(line));
        assertEquals("derive [path]", LogRedaction.redact("derive m/84'/0'/0'"));
    }
}
