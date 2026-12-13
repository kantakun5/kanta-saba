package dev.fugu.tv.core.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TvStrictJsonTest {
    @Test
    void parsesAndSerializesRoundTrip() {
        Map<String, Object> root = TvStrictJson.parseObject(
                "{\"b\":1,\"a\":[true,null,\"x\\n😀\"],\"c\":-12.5e2}");
        assertEquals(1L, root.get("b"));
        assertEquals(-1250.0d, (Double) root.get("c"), 0.0d);
        String written = TvStrictJson.stringify(root);
        assertEquals(root, TvStrictJson.parseObject(written));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("z", List.of(1L, "two", false));
        out.put("n", null);
        assertEquals("{\"z\":[1,\"two\",false],\"n\":null}", TvStrictJson.stringify(out));
        assertEquals(out, TvStrictJson.parseObject(TvStrictJson.stringify(out)));
    }

    @Test
    void rejectsDuplicateKeysTrailingGarbageAndBadNumbers() {
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("{\"a\":1,\"a\":2}"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("{\"a\":1} garbage"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("{\"a\":1}{}"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("01"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("NaN"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("Infinity"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("1e9999"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("[1,]"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("{a:1}"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("'single'"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("\"unterminated"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("\"bad\\xescape\""));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("\"\\ud83d lone\""));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse("\"raw\nnewline\""));
    }

    @Test
    void rejectsMalformedUtf8AndRejectsNonFiniteOnWrite() {
        byte[] malformed = {(byte) 0xC3, (byte) 0x28};
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parseUtf8(malformed));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.stringify(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.stringify(Double.POSITIVE_INFINITY));
        assertEquals("42", TvStrictJson.stringify(42L));
        assertTrue(TvStrictJson.decodeStrictUtf8("héllo".getBytes(StandardCharsets.UTF_8)).equals("héllo"));
    }

    @Test
    void enforcesDepthTotalElementsStringKeysAndArrayLimits() {
        String deep17 = "[".repeat(17) + "]".repeat(17);
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse(deep17));
        String deep16 = "[".repeat(16) + "]".repeat(16);
        TvStrictJson.parse(deep16); // depth 16 accepted

        String longString = "\"" + "a".repeat(4097) + "\"";
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse(longString));
        TvStrictJson.parse("\"" + "a".repeat(4096) + "\"");

        StringBuilder array129 = new StringBuilder("[");
        for (int i = 0; i < 129; i++) {
            if (i > 0) {
                array129.append(',');
            }
            array129.append('0');
        }
        array129.append(']');
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse(array129.toString()));

        StringBuilder keys129 = new StringBuilder("{");
        for (int i = 0; i < 129; i++) {
            if (i > 0) {
                keys129.append(',');
            }
            keys129.append("\"k").append(i).append("\":0");
        }
        keys129.append('}');
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse(keys129.toString()));

        // Total elements: root array plus its elements. 8 arrays of 128 numbers = 1032 values.
        StringBuilder many = new StringBuilder("[");
        boolean first = true;
        for (int a = 0; a < 8; a++) {
            if (!first) {
                many.append(',');
            }
            first = false;
            many.append('[');
            for (int i = 0; i < 128; i++) {
                if (i > 0) {
                    many.append(',');
                }
                many.append('0');
            }
            many.append(']');
        }
        many.append(']');
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse(many.toString()));
    }

    @Test
    void documentParsingRaisesOnlyTheTotalCeilingForOfflineFiles() {
        StringBuilder many = new StringBuilder("[");
        for (int a = 0; a < 12; a++) {
            if (a > 0) {
                many.append(',');
            }
            many.append('[');
            for (int i = 0; i < 100; i++) {
                if (i > 0) {
                    many.append(',');
                }
                many.append('0');
            }
            many.append(']');
        }
        many.append(']');
        // Wire-payload parsing still enforces the 1,024 total-value ceiling...
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parse(many.toString()));
        // ...while offline document parsing (contract/resourcepack files) accepts it.
        TvStrictJson.parseDocument(many.toString());
        // Every other strict rule still applies to documents.
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parseDocument("{\"a\":1,\"a\":2}"));
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.parseDocument("[1] trailing"));
        assertThrows(IllegalArgumentException.class,
                () -> TvStrictJson.parseDocumentUtf8(new byte[] {(byte) 0xC3, (byte) 0x28}));
    }

    @Test
    void integerRepresentationStaysLongAndRequireLongRejectsLongMaxPlusOne() {
        // Integer-form numbers within long range are preserved as Long exactly.
        Object max = TvStrictJson.parse("9223372036854775807");
        assertTrue(max instanceof Long, "Long.MAX_VALUE must stay a Long but was " + max.getClass());
        assertEquals(Long.MAX_VALUE, TvStrictJson.requireLong(
                TvStrictJson.parseObject("{\"v\":9223372036854775807}"), "v"));
        assertEquals(Long.MIN_VALUE, TvStrictJson.requireLong(
                TvStrictJson.parseObject("{\"v\":-9223372036854775808}"), "v"));
        // An integral double converts only when exactly representable.
        assertEquals(1000L, TvStrictJson.requireLong(TvStrictJson.parseObject("{\"v\":1e3}"), "v"));
        assertThrows(IllegalArgumentException.class,
                () -> TvStrictJson.requireLong(TvStrictJson.parseObject("{\"v\":1.5}"), "v"));
        // 9223372036854775808 == Long.MAX_VALUE + 1 must be rejected, not saturated.
        assertThrows(IllegalArgumentException.class,
                () -> TvStrictJson.requireLong(TvStrictJson.parseObject("{\"v\":9223372036854775808}"), "v"));
        assertThrows(IllegalArgumentException.class,
                () -> TvStrictJson.requireLong(TvStrictJson.parseObject("{\"v\":9223372036854775808.0}"), "v"));
    }

    @Test
    void exactKeysHelperRejectsUnknownFields() {
        Map<String, Object> map = TvStrictJson.parseObject("{\"a\":1,\"secret\":2}");
        assertThrows(IllegalArgumentException.class, () -> TvStrictJson.requireExactKeys(map, "a"));
        TvStrictJson.requireExactKeys(map, "a", "secret");
    }
}
