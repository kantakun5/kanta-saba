package dev.fugu.api.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.AnonymousAggregateSnapshot.CatalogQuote;
import dev.fugu.api.economy.AnonymousAggregateSnapshot.ItemFlow;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class AnonymousAggregateSnapshotTest {
    @Test
    void schemaVersionIsThree() {
        assertEquals(3, AnonymousAggregateSnapshot.SCHEMA_VERSION);
    }

    @Test
    void toJsonKeepsV2FieldsAndAppendsItemFlows() {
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
                                new ItemFlow("minecraft:coal", 0L, 0L, 0L, 0L, 0L)));
        String json = snap.toJson();
        assertEquals(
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
                        + "]}",
                json);
        int flows = json.indexOf(",\"itemFlows\":");
        assertTrue(flows > 0);
        assertTrue(json.substring(0, flows).contains("\"operationCountByStatus\":{\"APPLIED\":2}"));
    }
}
