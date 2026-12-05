package dev.fugu.core.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.AnonymousAggregateSnapshot;
import dev.fugu.api.economy.AnonymousAggregateSnapshot.ItemHolding;
import dev.fugu.api.economy.ItemHoldingsService;
import dev.fugu.core.FuguCore;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class ItemHoldingsCoreTest {
    private static final String PLAYER_KEY = "hk-player-1";
    private static final String OTHER_PLAYER = "hk-player-2";
    private static final String BAG_KEY = "hk-bag-1";
    private static final String CONTAINER_KEY = "hk-container-1";
    private static final String OLD_CONTAINER = "hk-container-old";
    private static final String OLD_PLAYER = "hk-player-old";
    private static final String HIDDEN_KEY = "hk-secret-hidden";

    @Test
    void migrationCreatesHoldingsTable() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            List<String> cols = new ArrayList<>();
            List<Integer> pk = new ArrayList<>();
            core.engine()
                    .submitAndJoin(
                            () -> {
                                try (Statement st = core.engine().connection().createStatement();
                                        ResultSet rs = st.executeQuery("PRAGMA table_info(item_holdings)")) {
                                    while (rs.next()) {
                                        cols.add(rs.getString("name"));
                                        assertEquals(1, rs.getInt("notnull"));
                                        pk.add(rs.getInt("pk"));
                                    }
                                }
                                return null;
                            });
            assertEquals(
                    List.of("holder_kind", "holder_key", "target_id", "quantity", "updated_at_utc"), cols);
            assertEquals(List.of(1, 2, 3, 0, 0), pk);
            String ddl =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery(
                                                                """
                                                                SELECT sql FROM sqlite_master
                                                                WHERE name = 'item_holdings'
                                                                """)) {
                                            assertTrue(rs.next());
                                            return rs.getString(1);
                                        }
                                    });
            String lower = ddl.toLowerCase(Locale.ROOT);
            assertTrue(lower.contains("strict"));
            assertTrue(lower.contains("'player'"));
            assertTrue(lower.contains("'bag'"));
            assertTrue(lower.contains("'container'"));
            assertTrue(lower.contains("quantity > 0"));
            int version =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery(
                                                                "SELECT MAX(version) FROM schema_history")) {
                                            assertTrue(rs.next());
                                            return rs.getInt(1);
                                        }
                                    });
            assertEquals(14, version);
            int indexes =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery(
                                                                """
                                                                SELECT COUNT(*) FROM sqlite_master
                                                                WHERE type = 'index'
                                                                  AND name = 'idx_item_holdings_updated_at'
                                                                """)) {
                                            assertTrue(rs.next());
                                            return rs.getInt(1);
                                        }
                                    });
            assertEquals(1, indexes);
            assertThrows(IllegalStateException.class, () -> insert(core, "chest", "k", "minecraft:bone", 1L, now()));
            assertThrows(IllegalStateException.class, () -> insert(core, "player", "k", "minecraft:bone", 0L, now()));
            assertEquals(0, rows(core).size());
        }
    }

    @Test
    void trackedIdsMatchCatalogAndRejectMutation() {
        try (FuguCore core = FuguCore.openInMemory()) {
            Set<String> ids = core.itemHoldings().trackedIds();
            Set<String> again = core.itemHoldings().trackedIds();
            assertTrue(ids.contains("minecraft:bone"));
            assertFalse(ids.contains("custom:not_catalog"));
            Set<String> fromOracle = new HashSet<>();
            for (var quote : core.priceOracle().listQuotes()) {
                fromOracle.add(quote.targetId());
            }
            assertEquals(fromOracle, ids);
            assertEquals(ids, again);
            assertThrows(UnsupportedOperationException.class, () -> ids.add("minecraft:dirt"));
        }
    }

    @Test
    void reportReplacesOldRowsAndDropsNonPositive() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ItemHoldingsService holdings = core.itemHoldings();
            holdings.report(
                    ItemHoldingsService.PLAYER,
                    PLAYER_KEY,
                    Map.of("minecraft:bone", 10L, "minecraft:bread", 4L));
            holdings.report(ItemHoldingsService.BAG, BAG_KEY, Map.of("minecraft:bone", 8L));
            flush(core);
            holdings.report(
                    ItemHoldingsService.PLAYER,
                    PLAYER_KEY,
                    Map.of("minecraft:bone", 3_000_000_000L));
            flush(core);
            assertEquals(
                    List.of(
                            row(ItemHoldingsService.BAG, BAG_KEY, "minecraft:bone", 8L),
                            row(ItemHoldingsService.PLAYER, PLAYER_KEY, "minecraft:bone", 3_000_000_000L)),
                    rows(core));

            Map<String, Long> mixed = new HashMap<>();
            mixed.put("minecraft:bone", 0L);
            mixed.put("minecraft:bread", 2L);
            mixed.put("minecraft:coal", -5L);
            mixed.put("minecraft:diamond", null);
            holdings.report(ItemHoldingsService.PLAYER, PLAYER_KEY, mixed);
            flush(core);
            assertEquals(
                    List.of(
                            row(ItemHoldingsService.BAG, BAG_KEY, "minecraft:bone", 8L),
                            row(ItemHoldingsService.PLAYER, PLAYER_KEY, "minecraft:bread", 2L)),
                    rows(core));
        }
    }

    @Test
    void emptyMapClearsHolder() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ItemHoldingsService holdings = core.itemHoldings();
            holdings.report(ItemHoldingsService.PLAYER, PLAYER_KEY, Map.of("minecraft:bone", 4L));
            holdings.report(ItemHoldingsService.BAG, BAG_KEY, Map.of("minecraft:bread", 1L));
            flush(core);
            holdings.report(ItemHoldingsService.PLAYER, PLAYER_KEY, Map.of());
            flush(core);
            assertEquals(List.of(row(ItemHoldingsService.BAG, BAG_KEY, "minecraft:bread", 1L)), rows(core));
        }
    }

    @Test
    void badKindIsRejectedWithoutThrowing() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ItemHoldingsService holdings = core.itemHoldings();
            holdings.report(ItemHoldingsService.PLAYER, PLAYER_KEY, Map.of("minecraft:bone", 4L));
            flush(core);
            Map<String, Long> bone = Map.of("minecraft:bone", 9L);
            holdings.report("chunk", PLAYER_KEY, bone);
            holdings.report(ItemHoldingsService.PLAYER, " ", bone);
            holdings.report(ItemHoldingsService.PLAYER, "k".repeat(ItemHoldingsCore.MAX_HOLDER_KEY_LENGTH + 1), bone);
            holdings.report(ItemHoldingsService.PLAYER, null, bone);
            holdings.report(null, PLAYER_KEY, bone);
            Map<String, Long> blankTarget = new HashMap<>();
            blankTarget.put(" ", 3L);
            holdings.report(ItemHoldingsService.PLAYER, PLAYER_KEY, blankTarget);
            holdings.report(ItemHoldingsService.PLAYER, PLAYER_KEY, null);
            flush(core);
            assertEquals(List.of(row(ItemHoldingsService.PLAYER, PLAYER_KEY, "minecraft:bone", 4L)), rows(core));

            holdings.report(
                    ItemHoldingsService.CONTAINER,
                    "k".repeat(ItemHoldingsCore.MAX_HOLDER_KEY_LENGTH),
                    Map.of("minecraft:stone", 1L));
            flush(core);
            assertEquals(2, rows(core).size());
        }
    }

    @Test
    void aggregateCountsThirtyDayTotalsAndOmitsHolderKeys() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ItemHoldingsService holdings = core.itemHoldings();
            holdings.report(ItemHoldingsService.PLAYER, PLAYER_KEY, Map.of("minecraft:bone", 64L));
            holdings.report(ItemHoldingsService.BAG, BAG_KEY, Map.of("minecraft:bone", 7L));
            holdings.report(ItemHoldingsService.CONTAINER, CONTAINER_KEY, Map.of("minecraft:bone", 2L));
            flush(core);
            insert(
                    core,
                    ItemHoldingsService.PLAYER,
                    OTHER_PLAYER,
                    "minecraft:bone",
                    5L,
                    Instant.now().minus(Duration.ofDays(29)).toString());
            insert(
                    core,
                    ItemHoldingsService.CONTAINER,
                    OLD_CONTAINER,
                    "minecraft:bone",
                    9L,
                    Instant.now().minus(Duration.ofDays(31)).toString());
            insert(
                    core,
                    ItemHoldingsService.PLAYER,
                    OLD_PLAYER,
                    "minecraft:bone",
                    100L,
                    Instant.now().minus(Duration.ofDays(31)).toString());
            insert(
                    core,
                    ItemHoldingsService.PLAYER,
                    HIDDEN_KEY,
                    "custom:not_catalog",
                    50L,
                    Instant.now().toString());

            AnonymousAggregateSnapshot snap = core.anonymousAggregates().snapshot("holdings");
            assertEquals(4, snap.schemaVersion());
            assertEquals(snap.catalog().size(), snap.itemFlows().size());
            assertEquals(snap.catalog().size(), snap.itemHoldings().size());
            for (int i = 0; i < snap.catalog().size(); i++) {
                assertEquals(snap.catalog().get(i).targetId(), snap.itemFlows().get(i).id());
                assertEquals(snap.catalog().get(i).targetId(), snap.itemHoldings().get(i).id());
            }
            ItemHolding bone = holding(snap, "minecraft:bone");
            assertEquals(69L, bone.players());
            assertEquals(7L, bone.bags());
            assertEquals(2L, bone.containers());
            assertEquals(4L, bone.holders());
            ItemHolding bread = holding(snap, "minecraft:bread");
            assertEquals(0L, bread.players());
            assertEquals(0L, bread.bags());
            assertEquals(0L, bread.containers());
            assertEquals(0L, bread.holders());
            assertTrue(snap.itemHoldings().stream().noneMatch(h -> "custom:not_catalog".equals(h.id())));

            String json = snap.toJson();
            assertTrue(json.startsWith("{\"schemaVersion\":4,"));
            int cut = json.indexOf(",\"itemHoldings\":");
            assertTrue(json.indexOf("\"itemFlows\":") < cut);
            String asV3 = "{\"schemaVersion\":3," + json.substring("{\"schemaVersion\":4,".length(), cut) + "}";
            assertFalse(asV3.contains("itemHoldings"));
            assertFalse(asV3.contains("\"players\""));
            assertFalse(asV3.contains("\"holders\""));
            assertTrue(
                    asV3.contains(
                            "\"id\":\"minecraft:bone\",\"buyQty\":0,\"sellQty\":0,\"buyMinor\":0,\"sellMinor\":0,\"trades\":0"));
            assertTrue(
                    json.contains(
                            "{\"id\":\"minecraft:bone\",\"players\":69,\"bags\":7,\"containers\":2,\"holders\":4}"));
            assertTrue(
                    json.contains(
                            "{\"id\":\"minecraft:bread\",\"players\":0,\"bags\":0,\"containers\":0,\"holders\":0}"));
            assertFalse(json.contains(PLAYER_KEY));
            assertFalse(json.contains(OTHER_PLAYER));
            assertFalse(json.contains(BAG_KEY));
            assertFalse(json.contains(CONTAINER_KEY));
            assertFalse(json.contains(OLD_CONTAINER));
            assertFalse(json.contains(OLD_PLAYER));
            assertFalse(json.contains(HIDDEN_KEY));
            assertFalse(json.contains("not_catalog"));
            assertFalse(json.contains("holder_key"));
        }
    }

    @Test
    void reportWritesFixedWidthUtcMillis() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            core.itemHoldings().report(ItemHoldingsService.PLAYER, PLAYER_KEY, Map.of("minecraft:bone", 3L));
            flush(core);
            String ts =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery(
                                                                "SELECT updated_at_utc FROM item_holdings LIMIT 1")) {
                                            assertTrue(rs.next());
                                            return rs.getString(1);
                                        }
                                    });
            assertTrue(
                    ts.matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z$"),
                    () -> "unexpected updated_at_utc: " + ts);
        }
    }

    private static ItemHolding holding(AnonymousAggregateSnapshot snap, String id) {
        return snap.itemHoldings().stream().filter(h -> id.equals(h.id())).findFirst().orElseThrow();
    }

    private static Stored row(String kind, String key, String targetId, long quantity) {
        return new Stored(kind, key, targetId, quantity);
    }

    private static List<Stored> rows(FuguCore core) throws Exception {
        return core.engine()
                .submitAndJoin(
                        () -> {
                            List<Stored> out = new ArrayList<>();
                            try (Statement st = core.engine().connection().createStatement();
                                    ResultSet rs =
                                            st.executeQuery(
                                                    """
                                                    SELECT holder_kind, holder_key, target_id, quantity
                                                    FROM item_holdings
                                                    ORDER BY holder_kind, holder_key, target_id
                                                    """)) {
                                while (rs.next()) {
                                    out.add(
                                            new Stored(
                                                    rs.getString(1),
                                                    rs.getString(2),
                                                    rs.getString(3),
                                                    rs.getLong(4)));
                                }
                            }
                            return out;
                        });
    }

    private static void flush(FuguCore core) throws Exception {
        core.engine().submitAndJoin(() -> null);
    }

    private static String now() {
        return Instant.now().toString();
    }

    private static void insert(
            FuguCore core, String kind, String key, String targetId, long quantity, String updatedAt)
            throws Exception {
        core.engine()
                .submitAndJoin(
                        () -> {
                            try (PreparedStatement ps =
                                    core.engine()
                                            .connection()
                                            .prepareStatement(
                                                    """
                                                    INSERT INTO item_holdings(
                                                      holder_kind, holder_key, target_id, quantity, updated_at_utc)
                                                    VALUES (?, ?, ?, ?, ?)
                                                    """)) {
                                ps.setString(1, kind);
                                ps.setString(2, key);
                                ps.setString(3, targetId);
                                ps.setLong(4, quantity);
                                ps.setString(5, updatedAt);
                                ps.executeUpdate();
                            }
                            return null;
                        });
    }

    private record Stored(String kind, String key, String targetId, long quantity) {}
}
