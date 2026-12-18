package dev.fugu.core.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.AnonymousAggregateSnapshot;
import dev.fugu.api.economy.AnonymousAggregateSnapshot.ItemFlow;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.ItemTradeVolume;
import dev.fugu.core.FuguCore;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

final class ItemTradeLogCoreTest {
    @Test
    void migrationCreatesTableWithoutPlayerColumn() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            List<String> cols =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        List<String> names = new ArrayList<>();
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs = st.executeQuery("PRAGMA table_info(item_trade_log)")) {
                                            while (rs.next()) {
                                                names.add(rs.getString("name"));
                                            }
                                        }
                                        return names;
                                    });
            assertEquals(
                    List.of(
                            "id",
                            "target_id",
                            "channel",
                            "direction",
                            "quantity",
                            "amount_minor",
                            "created_at_utc"),
                    cols);
            String ddl =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery(
                                                                """
                                                                SELECT sql FROM sqlite_master
                                                                WHERE name = 'item_trade_log'
                                                                """)) {
                                            assertTrue(rs.next());
                                            return rs.getString(1);
                                        }
                                    });
            String lower = ddl.toLowerCase(Locale.ROOT);
            assertFalse(lower.contains("player"));
            assertFalse(lower.contains("uuid"));
            assertFalse(lower.contains("shop_id"));
            assertFalse(lower.contains("villager_id"));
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
            assertEquals(15, version);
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
                                                                  AND name = 'idx_item_trade_log_created_at'
                                                                """)) {
                                            assertTrue(rs.next());
                                            return rs.getInt(1);
                                        }
                                    });
            assertEquals(1, indexes);
        }
    }

    @Test
    void recordRejectsBadRowsWithoutThrowing() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ItemTradeLogService log = core.itemTradeLog();
            log.record(" ", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.BUY, 1, 1);
            log.record("minecraft:bread", "auction", ItemTradeLogService.BUY, 1, 1);
            log.record("minecraft:bread", ItemTradeLogService.SERVER_SHOP, "hold", 1, 1);
            log.record("minecraft:bread", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.BUY, 0, 1);
            log.record("minecraft:bread", ItemTradeLogService.SIGN_SHOP, ItemTradeLogService.SELL, 1, -1);
            core.engine().submitAndJoin(() -> null);
            assertEquals(0, countRows(core));
        }
    }

    @Test
    void sevenDayFlowsIncludeZerosAndDropOldOrUncataloguedRows() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            insert(
                    core,
                    "minecraft:blaze_rod",
                    ItemTradeLogService.VILLAGER,
                    ItemTradeLogService.BUY,
                    100,
                    9_999L,
                    Instant.now().minus(Duration.ofDays(8)).toString());
            insert(
                    core,
                    "minecraft:bread",
                    ItemTradeLogService.SERVER_SHOP,
                    ItemTradeLogService.BUY,
                    5,
                    500L,
                    Instant.now().minus(Duration.ofDays(6)).toString());
            ItemTradeLogService log = core.itemTradeLog();
            log.record(
                    "minecraft:diamond",
                    ItemTradeLogService.SIGN_SHOP,
                    ItemTradeLogService.SELL,
                    2,
                    80L);
            log.record("custom:not_catalog", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.BUY, 9, 9L);
            log.record("minecraft:blaze_rod", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.BUY, 3, 120L);
            log.record("minecraft:blaze_rod", ItemTradeLogService.VILLAGER, ItemTradeLogService.BUY, 1, 30L);
            log.record("minecraft:blaze_rod", ItemTradeLogService.SIGN_SHOP, ItemTradeLogService.SELL, 4, 40L);
            log.record("minecraft:bread", ItemTradeLogService.VILLAGER, ItemTradeLogService.BUY, 1, 0L);

            AnonymousAggregateSnapshot snap = core.anonymousAggregates().snapshot("flows");
            assertEquals(8, countRows(core));
            assertEquals(snap.catalog().size(), snap.itemFlows().size());
            for (int i = 0; i < snap.catalog().size(); i++) {
                assertEquals(snap.catalog().get(i).targetId(), snap.itemFlows().get(i).id());
            }
            assertTrue(snap.itemFlows().stream().noneMatch(f -> "custom:not_catalog".equals(f.id())));
            assertTrue(
                    snap.itemFlows().stream()
                            .anyMatch(
                                    f ->
                                            f.buyQty() == 0
                                                    && f.sellQty() == 0
                                                    && f.buyMinor() == 0
                                                    && f.sellMinor() == 0
                                                    && f.trades() == 0));

            ItemFlow blaze = flow(snap, "minecraft:blaze_rod");
            assertEquals(4L, blaze.buyQty());
            assertEquals(4L, blaze.sellQty());
            assertEquals(150L, blaze.buyMinor());
            assertEquals(40L, blaze.sellMinor());
            assertEquals(3L, blaze.trades());

            ItemFlow bread = flow(snap, "minecraft:bread");
            assertEquals(6L, bread.buyQty());
            assertEquals(0L, bread.sellQty());
            assertEquals(500L, bread.buyMinor());
            assertEquals(0L, bread.sellMinor());
            assertEquals(2L, bread.trades());

            ItemFlow diamond = flow(snap, "minecraft:diamond");
            assertEquals(0L, diamond.buyQty());
            assertEquals(2L, diamond.sellQty());
            assertEquals(0L, diamond.buyMinor());
            assertEquals(80L, diamond.sellMinor());
            assertEquals(1L, diamond.trades());

            String stored =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (PreparedStatement ps =
                                                core.engine()
                                                        .connection()
                                                        .prepareStatement(
                                                                """
                                                                SELECT channel, direction, quantity, amount_minor
                                                                FROM item_trade_log
                                                                WHERE target_id = 'minecraft:diamond'
                                                                """)) {
                                            try (ResultSet rs = ps.executeQuery()) {
                                                assertTrue(rs.next());
                                                return rs.getString(1)
                                                        + " "
                                                        + rs.getString(2)
                                                        + " "
                                                        + rs.getInt(3)
                                                        + " "
                                                        + rs.getLong(4);
                                            }
                                        }
                                    });
            assertEquals("sign_shop sell 2 80", stored);

            String json = snap.toJson();
            assertTrue(json.startsWith("{\"schemaVersion\":4,"));
            assertTrue(json.indexOf("\"itemFlows\":") < json.indexOf("\"itemHoldings\":"));
            assertTrue(json.contains("\"playerCount\":"));
            assertTrue(json.contains("\"totalSupplyMinor\":"));
            assertTrue(json.contains("\"gini\":"));
            assertTrue(json.contains("\"sourceVolumeMinor\":"));
            assertTrue(json.contains("\"sinkVolumeMinor\":"));
            assertTrue(json.contains("\"basketIndex\":"));
            assertTrue(json.indexOf("\"catalog\":") < json.indexOf("\"itemFlows\":"));
            assertTrue(json.contains("\"id\":\"minecraft:blaze_rod\",\"buyQty\":4,\"sellQty\":4,\"buyMinor\":150,\"sellMinor\":40,\"trades\":3"));
        }
    }

    @Test
    void volumeBetweenSumsBothDirectionsInsideTheWindow() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            insert(core, "minecraft:bread", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.SELL, 1, 500L, "2026-10-18T00:00:00Z");
            insert(core, "minecraft:bread", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.SELL, 2, 250L, "2026-10-18T01:00:00Z");
            insert(core, "minecraft:bread", ItemTradeLogService.SIGN_SHOP, ItemTradeLogService.BUY, 1, 150L, "2026-10-18T01:10:00Z");
            insert(core, "minecraft:iron_ingot", ItemTradeLogService.MINION, ItemTradeLogService.SELL, 4, 1_000L, "2026-10-18T01:20:00Z");
            insert(core, "minecraft:carrot", ItemTradeLogService.SIGN_SHOP, ItemTradeLogService.BUY, 3, 80L, "2026-10-18T01:30:00Z");
            insert(core, "minecraft:wheat", ItemTradeLogService.VILLAGER, ItemTradeLogService.BUY, 1, 0L, "2026-10-18T01:40:00Z");
            insert(core, "custom:not_catalog", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.SELL, 1, 40L, "2026-10-18T01:50:00Z");
            insert(core, "minecraft:stick", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.SELL, 1, 100L, "2026-10-18T02:00:00Z");

            ItemTradeLogService log = core.itemTradeLog();
            assertEquals(
                    List.of(),
                    log.volumeBetween(Instant.parse("2026-10-18T02:00:00Z"), Instant.parse("2026-10-18T01:00:00Z")));
            assertEquals(
                    List.of(),
                    log.volumeBetween(Instant.parse("2026-10-18T01:00:00Z"), Instant.parse("2026-10-18T01:00:00Z")));
            assertEquals(
                    List.of(
                            new ItemTradeVolume("custom:not_catalog", 40L),
                            new ItemTradeVolume("minecraft:bread", 400L),
                            new ItemTradeVolume("minecraft:carrot", 80L),
                            new ItemTradeVolume("minecraft:iron_ingot", 1_000L)),
                    log.volumeBetween(Instant.parse("2026-10-18T00:30:00Z"), Instant.parse("2026-10-18T02:00:00Z")));
        }
    }

    @Test
    void recordIsReadableOnTheNextWindow() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            Instant start = Instant.now().minusSeconds(2);
            ItemTradeLogService log = core.itemTradeLog();
            log.record("minecraft:bread", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.SELL, 2, 250L);
            core.engine().submitAndJoin(() -> null);
            assertEquals(
                    List.of(new ItemTradeVolume("minecraft:bread", 250L)),
                    log.volumeBetween(start, Instant.now().plusSeconds(5)));
        }
    }

    @Test
    void writesFixedWidthUtcMillisAndHandlesSubSecondBoundary() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ItemTradeLogService log = core.itemTradeLog();
            log.record("minecraft:bread", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.SELL, 1, 50L);
            String storedTs =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery(
                                                                "SELECT created_at_utc FROM item_trade_log LIMIT 1")) {
                                            assertTrue(rs.next());
                                            return rs.getString(1);
                                        }
                                    });
            assertTrue(
                    storedTs.matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z$"),
                    () -> "unexpected timestamp format: " + storedTs);

            insert(
                    core,
                    "minecraft:diamond",
                    ItemTradeLogService.SERVER_SHOP,
                    ItemTradeLogService.BUY,
                    1,
                    100L,
                    "2026-12-05T00:00:00.500Z");
            insert(
                    core,
                    "minecraft:emerald",
                    ItemTradeLogService.SERVER_SHOP,
                    ItemTradeLogService.BUY,
                    1,
                    200L,
                    "2026-12-05T00:00:01.500Z");
            assertEquals(
                    List.of(new ItemTradeVolume("minecraft:diamond", 100L)),
                    log.volumeBetween(
                            Instant.parse("2026-12-05T00:00:00Z"),
                            Instant.parse("2026-12-05T00:00:01Z")));
        }
    }

    @Test
    void doesNotInsertNonCatalogTargetIntoPriceOracleDirty() throws Exception {
        try (FuguCore core = FuguCore.openInMemory()) {
            ItemTradeLogService log = core.itemTradeLog();
            log.record("custom:not_in_catalog", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.BUY, 1, 50L);
            log.record("minecraft:bread", ItemTradeLogService.SERVER_SHOP, ItemTradeLogService.BUY, 1, 300L);
            core.engine().submitAndJoin(() -> null);

            List<String> dirtyIds =
                    core.engine()
                            .submitAndJoin(
                                    () -> {
                                        List<String> ids = new ArrayList<>();
                                        try (Statement st = core.engine().connection().createStatement();
                                                ResultSet rs =
                                                        st.executeQuery(
                                                                "SELECT target_id FROM price_oracle_dirty ORDER BY target_id")) {
                                            while (rs.next()) {
                                                ids.add(rs.getString(1));
                                            }
                                        }
                                        return ids;
                                    });
            assertEquals(List.of("minecraft:bread"), dirtyIds);
        }
    }

    private static ItemFlow flow(AnonymousAggregateSnapshot snap, String id) {
        return snap.itemFlows().stream().filter(f -> id.equals(f.id())).findFirst().orElseThrow();
    }

    private static int countRows(FuguCore core) throws Exception {
        return core.engine()
                .submitAndJoin(
                        () -> {
                            try (Statement st = core.engine().connection().createStatement();
                                    ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM item_trade_log")) {
                                assertTrue(rs.next());
                                return rs.getInt(1);
                            }
                        });
    }

    private static void insert(
            FuguCore core,
            String targetId,
            String channel,
            String direction,
            int quantity,
            long amountMinor,
            String createdAt)
            throws Exception {
        core.engine()
                .submitAndJoin(
                        () -> {
                            try (PreparedStatement ps =
                                    core.engine()
                                            .connection()
                                            .prepareStatement(
                                                    """
                                                    INSERT INTO item_trade_log(
                                                      target_id, channel, direction, quantity, amount_minor, created_at_utc)
                                                    VALUES (?, ?, ?, ?, ?, ?)
                                                    """)) {
                                ps.setString(1, targetId);
                                ps.setString(2, channel);
                                ps.setString(3, direction);
                                ps.setInt(4, quantity);
                                ps.setLong(5, amountMinor);
                                ps.setString(6, createdAt);
                                ps.executeUpdate();
                            }
                            return null;
                        });
    }
}
