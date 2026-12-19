package dev.fugu.proposal.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class JsonMiniTest {
    @Test
    void parsesNestingAtMaxDepth() {
        String array = "[".repeat(JsonMini.MAX_DEPTH) + "1" + "]".repeat(JsonMini.MAX_DEPTH);
        assertEquals(JsonMini.JsonValue.Kind.ARRAY, JsonMini.parse(array).kind());

        String object = "{\"a\":".repeat(JsonMini.MAX_DEPTH) + "1" + "}".repeat(JsonMini.MAX_DEPTH);
        assertEquals(JsonMini.JsonValue.Kind.OBJECT, JsonMini.parse(object).kind());
    }

    @Test
    void rejectsNestingBeyondMaxDepthWithIllegalArgument() {
        String array = "[".repeat(JsonMini.MAX_DEPTH + 1) + "1" + "]".repeat(JsonMini.MAX_DEPTH + 1);
        IllegalArgumentException arrayEx =
                assertThrows(IllegalArgumentException.class, () -> JsonMini.parse(array));
        assertEquals("json nesting too deep", arrayEx.getMessage());

        String object =
                "{\"a\":".repeat(JsonMini.MAX_DEPTH + 1) + "1" + "}".repeat(JsonMini.MAX_DEPTH + 1);
        IllegalArgumentException objectEx =
                assertThrows(IllegalArgumentException.class, () -> JsonMini.parse(object));
        assertEquals("json nesting too deep", objectEx.getMessage());
    }

    @Test
    void parsesMixedObjectArrayNestingAtMaxDepthAndRejectsBeyond() {
        // Alternate object/array containers so the total depth is what counts.
        assertEquals(
                JsonMini.JsonValue.Kind.OBJECT, JsonMini.parse(mixedNesting(JsonMini.MAX_DEPTH)).kind());

        IllegalArgumentException ex =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> JsonMini.parse(mixedNesting(JsonMini.MAX_DEPTH + 1)));
        assertEquals("json nesting too deep", ex.getMessage());
    }

    /** {@code depth} alternating containers (object at even levels), innermost value {@code 1}. */
    private static String mixedNesting(int depth) {
        StringBuilder sb = new StringBuilder();
        for (int level = 0; level < depth; level++) {
            sb.append(level % 2 == 0 ? "{\"a\":" : "[");
        }
        sb.append("1");
        for (int level = depth - 1; level >= 0; level--) {
            sb.append(level % 2 == 0 ? "}" : "]");
        }
        return sb.toString();
    }

    @Test
    void rejectsThousandDeepNestingWithoutStackOverflow() {
        String array = "[".repeat(1_000) + "1" + "]".repeat(1_000);
        assertThrows(IllegalArgumentException.class, () -> JsonMini.parse(array));

        String object = "{\"a\":".repeat(1_000) + "1" + "}".repeat(1_000);
        assertThrows(IllegalArgumentException.class, () -> JsonMini.parse(object));
    }

    @Test
    void parsesOrdinaryAggregateShapesV2V3V4() {
        String v2 =
                "{\"playerCount\":3,\"totalSupplyMinor\":400000,\"gini\":0.4,"
                        + "\"sourceVolumeMinor\":50000,\"sinkVolumeMinor\":10000,\"basketIndex\":1.0,"
                        + "\"catalog\":[{\"id\":\"minecraft:diamond\",\"p\":200.0,\"v\":3}]}";
        JsonMini.JsonValue v2Root = JsonMini.parse(v2);
        assertEquals(JsonMini.JsonValue.Kind.OBJECT, v2Root.kind());
        assertEquals(3.0, v2Root.get("playerCount").number(), 0);
        assertEquals(1, v2Root.get("catalog").array().size());

        String v3 =
                "{\"schemaVersion\":3,\"playerCount\":3,"
                        + "\"itemFlows\":[{\"id\":\"minecraft:diamond\",\"buyQty\":17,\"sellQty\":83,\"trades\":9}],"
                        + "\"catalog\":[{\"id\":\"minecraft:diamond\",\"p\":200.0,\"v\":1}]}";
        JsonMini.JsonValue v3Root = JsonMini.parse(v3);
        assertEquals(3.0, v3Root.get("schemaVersion").number(), 0);
        assertEquals(83.0, v3Root.get("itemFlows").array().get(0).get("sellQty").number(), 0);

        String v4 =
                "{\"schemaVersion\":4,\"playerCount\":3,"
                        + "\"itemFlows\":[{\"id\":\"minecraft:bone\",\"buyQty\":4,\"sellQty\":64,\"trades\":2}],"
                        + "\"itemHoldings\":[{\"id\":\"minecraft:bone\",\"players\":70,\"bags\":5,\"containers\":12,\"holders\":8}],"
                        + "\"catalog\":[{\"id\":\"minecraft:bone\",\"p\":2.0,\"v\":1}]}";
        JsonMini.JsonValue v4Root = JsonMini.parse(v4);
        assertEquals(4.0, v4Root.get("schemaVersion").number(), 0);
        assertEquals(70.0, v4Root.get("itemHoldings").array().get(0).get("players").number(), 0);
        assertTrue(v4Root.get("catalog").array().get(0).get("id").string().startsWith("minecraft:"));
    }

    @Test
    void stillParsesPrimitives() {
        assertEquals("text", JsonMini.parse("\"text\"").string());
        assertEquals(-12.5, JsonMini.parse("-12.5").number(), 0);
        assertEquals(JsonMini.JsonValue.Kind.NULL, JsonMini.parse("null").kind());
    }
}
