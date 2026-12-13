package dev.fugu.cooking.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class MiniJsonTest {

    @Test
    void deepNestingBeyondMaxDepthRejected() {
        String deep = "[".repeat(40) + "]".repeat(40);
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse(deep));
        String deepObject = "{\"a\":".repeat(40) + "1" + "}".repeat(40);
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse(deepObject));
        // Shallow nesting still parses.
        assertTrue(MiniJson.parse("[[[[1]]]]") instanceof java.util.List);
    }

    @Test
    void strictNumberGrammar() {
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":1e999}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":+1}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":.5}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":1.}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":01}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":-}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":1e}"));
        // Valid forms.
        Map<String, Object> ok = MiniJson.parseObject("{\"a\":-0,\"b\":1.5e3,\"c\":-12}");
        assertEquals(0L, MiniJson.getLong(ok, "a", -1L));
        assertEquals(1500.0, MiniJson.getDouble(ok, "b", -1.0));
        assertEquals(-12L, MiniJson.getLong(ok, "c", 0L));
    }

    @Test
    void integerPrecisionBeyond53BitPreserved() {
        Map<String, Object> map = MiniJson.parseObject("{\"a\":9007199254740993}");
        assertEquals(9007199254740993L, MiniJson.getLong(map, "a", 0L));
        assertTrue(map.get("a") instanceof Long, "parsed type=" + map.get("a").getClass());
    }

    @Test
    void fractionalAndNonFiniteRejectedByIntAccessors() {
        Map<String, Object> map = MiniJson.parseObject("{\"a\":1.9,\"b\":2.0}");
        assertEquals(77L, MiniJson.getLong(map, "a", 77L));
        assertEquals(77, MiniJson.getInt(map, "a", 77));
        assertEquals(2L, MiniJson.getLong(map, "b", 77L));
        assertEquals(1.9, MiniJson.getDouble(map, "a", 0.0));
    }

    @Test
    void unicodeEscapeStrictHexAndRawControlRejected() {
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":\"\\u+041\"}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":\"\\u-001\"}"));
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject("{\"a\":\"\\u00zz\"}"));
        Map<String, Object> ok = MiniJson.parseObject("{\"a\":\"\\u0041\\u00e9\"}");
        assertEquals("Aé", MiniJson.getString(ok, "a", ""));
        String rawControl = "{\"a\":\"x" + (char) 0x01 + "y\"}";
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject(rawControl));
        String rawNewline = "{\"a\":\"x\ny\"}";
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parseObject(rawNewline));
    }

    @Test
    void getStringNonStringReturnsFallback() {
        Map<String, Object> map = MiniJson.parseObject("{\"n\":123,\"b\":true,\"o\":{},\"arr\":[],\"s\":\"txt\"}");
        assertEquals("fallback", MiniJson.getString(map, "n", "fallback"));
        assertEquals("fallback", MiniJson.getString(map, "b", "fallback"));
        assertEquals("fallback", MiniJson.getString(map, "o", "fallback"));
        assertEquals("fallback", MiniJson.getString(map, "arr", "fallback"));
        assertEquals("txt", MiniJson.getString(map, "s", "fallback"));
        assertEquals("fallback", MiniJson.getString(map, "missing", "fallback"));
    }

    @Test
    void onlyRfc8259WhitespaceAccepted() {
        // Vertical tab (0x0B) and form feed are not JSON whitespace.
        assertThrows(IllegalArgumentException.class,
                () -> MiniJson.parseObject("{\"a\":1," + (char) 0x0B + "\"b\":2}"));
        assertThrows(IllegalArgumentException.class,
                () -> MiniJson.parseObject("{\"a\":1," + (char) 0x0C + "\"b\":2}"));
        Map<String, Object> ok = MiniJson.parseObject("{\t\"a\"\r\n: 1 }");
        assertEquals(1L, MiniJson.getLong(ok, "a", 0L));
    }

    @Test
    void stringifyRoundTripWithEscapes() {
        Map<String, Object> map = MiniJson.parseObject("{\"a\":\"x\\\"y\\\\z\\n\"}");
        assertEquals("x\"y\\z\n", MiniJson.getString(map, "a", ""));
        String encoded = MiniJson.stringify(map);
        assertEquals("x\"y\\z\n", MiniJson.getString(MiniJson.parseObject(encoded), "a", ""));
    }
}
