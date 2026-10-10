package dev.fugu.api.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.AnonymousAggregateSnapshot.CatalogQuote;
import dev.fugu.api.economy.AnonymousAggregateSnapshot.ItemFlow;
import dev.fugu.api.economy.AnonymousAggregateSnapshot.ItemHolding;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class AnonymousAggregateSnapshotTest {
    private static final String V3_JSON =
            "{\"schemaVersion\":3,\"deploymentId\":\"dep\",\"currencyId\":\"fugu_coin\","
                    + "\"generatedEpochSec\":100,\"periodStartEpochSec\":14,\"periodEndEpochSec\":100,"
                    + "\"playerCount\":1,\"totalSupplyMinor\":2,\"gini\":0.0,\"balanceP50Minor\":3,"
                    + "\"balanceP90Minor\":4,\"sourceVolumeMinor\":5,\"sinkVolumeMinor\":6,"
                    + "\"transferVolumeMinor\":7,\"basketIndex\":1.0,"
                    + "\"catalog\":[{\"id\":\"minecraft:bread\",\"p\":3.0,\"v\":0}],"
                    + "\"holdVolumeByReason\":{\"sign_shop_sell\":10},"
                    + "\"operationCountByStatus\":{\"APPLIED\":2},"
                    + "\"itemFlows\":["
                    + "{\"id\":\"minecraft:bread\",\"buyQty\":1,\"sellQty\":2,\"buyMinor\":30,\"sellMinor\":40,\"trades\":3},"
                    + "{\"id\":\"minecraft:coal\",\"buyQty\":0,\"sellQty\":0,\"buyMinor\":0,\"sellMinor\":0,\"trades\":0}"
                    + "]}";

    @Test
    void schemaVersionIsFour() {
        assertEquals(4, AnonymousAggregateSnapshot.SCHEMA_VERSION);
    }

    @Test
    void toJsonKeepsV3FieldsAndAppendsItemHoldings() {
        Map<String, Long> holds = new LinkedHashMap<>();
        holds.put("sign_shop_sell", 10L);
        Map<String, Integer> ops = new LinkedHashMap<>();
        ops.put("APPLIED", 2);
        AnonymousAggregateSnapshot snap =
                new AnonymousAggregateSnapshot(
                        AnonymousAggregateSnapshot.SCHEMA_VERSION,
                        "dep",
                        "fugu_coin",
                        100L,
                        14L,
                        100L,
                        1,
                        2L,
                        0.0,
                        3L,
                        4L,
                        5L,
                        6L,
                        7L,
                        1.0,
                        List.of(new CatalogQuote("minecraft:bread", 3.0, 0L)),
                        holds,
                        ops,
                        List.of(
                                new ItemFlow("minecraft:bread", 1L, 2L, 30L, 40L, 3L),
                                new ItemFlow("minecraft:coal", 0L, 0L, 0L, 0L, 0L)),
                        List.of(
                                new ItemHolding("minecraft:bread", 64L, 0L, 2L, 2L),
                                new ItemHolding("minecraft:coal", 0L, 0L, 0L, 0L)));
        String json = snap.toJson();
        int cut = json.indexOf(",\"itemHoldings\":");
        assertTrue(cut > json.indexOf("\"itemFlows\":"));
        String prefix = json.substring(0, cut) + "}";
        String asV3 = "{\"schemaVersion\":3," + prefix.substring("{\"schemaVersion\":4,".length());
        assertEquals(V3_JSON, asV3);
        assertEquals(
                ",\"itemHoldings\":["
                        + "{\"id\":\"minecraft:bread\",\"players\":64,\"bags\":0,\"containers\":2,\"holders\":2},"
                        + "{\"id\":\"minecraft:coal\",\"players\":0,\"bags\":0,\"containers\":0,\"holders\":0}"
                        + "]}",
                json.substring(cut));
        assertFalse(asV3.contains("\"players\""));
        assertFalse(asV3.contains("itemHoldings"));
    }
}
