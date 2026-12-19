package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.OperationStatus;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-279 Lane S2 tests: schema v1-&gt;v2 migration, D-1 history/codex ledger reads, B-3 pending
 * counts, D-5 Core-lookup/recovery/refulfill wiring, A-5 discard-corrupt-session command,
 * A-6/D-8 startup validation, and the login-recovery listener seam. S1 entry points
 * (refulfill / recover-on-join / session refresh) are exercised through injected callbacks.
 */
class B279S2LedgerBridgeRecoveryTest {

    private static java.util.logging.Logger testLogger() {
        return java.util.logging.Logger.getLogger("B279S2LedgerBridgeRecoveryTest");
    }

    private static GachaLedgerDb openLedger(Path dir) {
        GachaLedgerDb db = new GachaLedgerDb(dir, testLogger());
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
        return db;
    }

    // ---- schema v1 -> v2 migration (B-279 §3.4/F) ----

    @Test
    void v1DatabaseMigratesToV2PreservingRows(@TempDir Path dir) throws Exception {
        UUID player = UUID.randomUUID();
        String playerId = player.toString();
        long now = 1_700_000_000_000L;
        Path dbFile = dir.resolve(GachaLedgerDb.DB_FILE_NAME);
        try (Connection c = GachaLedgerDb.openConnection(dbFile);
                Statement st = c.createStatement()) {
            st.execute(GachaLedgerDb.DDL_SCHEMA_META);
            st.execute(GachaLedgerDb.DDL_TICKET_CONSUMPTIONS);
            // v1 gacha_sessions: every v2 column except prize_pool_version.
            st.execute(
                    """
                    CREATE TABLE gacha_sessions (
                        player_uuid TEXT PRIMARY KEY,
                        session_id TEXT UNIQUE,
                        version INTEGER NOT NULL DEFAULT 0,
                        origin TEXT NOT NULL,
                        legacy_locked INTEGER NOT NULL DEFAULT 0,
                        screen_gen INTEGER NOT NULL DEFAULT 0,
                        payment_attempt_id TEXT,
                        last_reroll_payment_attempt_id TEXT,
                        consumption_attempt_id TEXT,
                        pity_forced INTEGER NOT NULL DEFAULT 0,
                        revealed INTEGER NOT NULL DEFAULT 0,
                        reroll_used INTEGER NOT NULL DEFAULT 0,
                        free_spin INTEGER NOT NULL DEFAULT 0,
                        free_spin_state TEXT,
                        parent_attempt_or_session_id TEXT,
                        config_generation INTEGER NOT NULL DEFAULT 0,
                        prize_bytes BLOB,
                        ticket_rarity TEXT,
                        level INTEGER NOT NULL DEFAULT 0,
                        upside INTEGER NOT NULL DEFAULT 0,
                        material_name TEXT,
                        enchant_label TEXT,
                        enchant_key TEXT,
                        created_at_ms INTEGER NOT NULL DEFAULT 0,
                        updated_ms INTEGER NOT NULL DEFAULT 0
                    )""");
            try (PreparedStatement ps =
                    c.prepareStatement("INSERT INTO schema_meta(key, value) VALUES(?, ?)")) {
                ps.setString(1, "schema_version");
                ps.setString(2, "1");
                ps.executeUpdate();
                ps.setString(1, "transition_epoch");
                ps.setString(2, "1");
                ps.executeUpdate();
            }
            try (PreparedStatement ps =
                    c.prepareStatement(
                            "INSERT INTO gacha_sessions(player_uuid, session_id, version, origin, "
                                    + "ticket_rarity, level, material_name, enchant_key, created_at_ms, updated_ms) "
                                    + "VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, playerId);
                ps.setString(2, "session-v1");
                ps.setLong(3, 3L);
                ps.setString(4, "CLASSIC");
                ps.setString(5, "COMMON");
                ps.setInt(6, 5);
                ps.setString(7, "DIAMOND_SWORD");
                ps.setString(8, "minecraft:sharpness");
                ps.setLong(9, now);
                ps.setLong(10, now);
                ps.executeUpdate();
            }
            try (PreparedStatement ps =
                    c.prepareStatement(
                            "INSERT INTO ticket_consumptions(attempt_id, player_uuid, pull_mode, requested_count, "
                                    + "state, created_ms, updated_ms) VALUES(?,?,?,?,?,?,?)")) {
                ps.setString(1, "attempt-v1");
                ps.setString(2, playerId);
                ps.setString(3, "SINGLE_CLASSIC");
                ps.setInt(4, 1);
                ps.setString(5, "FULFILLED");
                ps.setLong(6, now);
                ps.setLong(7, now);
                ps.executeUpdate();
            }
        }

        GachaLedgerDb db = new GachaLedgerDb(dir, testLogger());
        try {
            var result = db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
            assertEquals(GachaLedgerDb.StartupStep.STEP2_EXISTING, result.step());
            assertEquals("2", db.getMeta("schema_version").orElseThrow());
            assertEquals(2, GachaLedgerDb.SCHEMA_VERSION);
            assertTrue(db.hasAllTables(), "v2 tables must exist after migration");
            assertEquals(21, GachaLedgerDb.TABLE_NAMES.size());

            var session = db.getSessionByPlayer(playerId).orElseThrow();
            assertEquals("session-v1", session.sessionId());
            assertEquals("COMMON", session.ticketRarity());
            assertEquals(0, session.prizePoolVersion(), "legacy rows keep unversioned pool 0");

            String consumptionKept =
                    db.inTransaction(
                            conn -> {
                                try (PreparedStatement ps =
                                        conn.prepareStatement(
                                                "SELECT state FROM ticket_consumptions WHERE attempt_id=?")) {
                                    ps.setString(1, "attempt-v1");
                                    try (var rs = ps.executeQuery()) {
                                        return rs.next() ? rs.getString(1) : null;
                                    }
                                }
                            });
            assertEquals("FULFILLED", consumptionKept);
        } finally {
            db.close();
        }
    }

    // ---- D-1 history retention + codex aggregation ----

    @Test
    void pullHistoryPrunesTo300AndAggregatesDistinctOwned(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            UUID player = UUID.randomUUID();
            String pid = player.toString();
            long base = 1_700_000_000_000L;
            db.inTransaction(
                    conn -> {
                        for (int i = 0; i < 305; i++) {
                            GachaLedgerDb.insertPullHistoryLocked(
                                    conn,
                                    new GachaLedgerDb.PullHistoryRow(
                                            "hist-" + i,
                                            pid,
                                            base + i,
                                            "TICKET",
                                            "COMMON",
                                            "DIAMOND_SWORD",
                                            "ダイヤモンドの剣",
                                            "minecraft:sharpness",
                                            "鋭利",
                                            5,
                                            "COMMON",
                                            false,
                                            false,
                                            false,
                                            false,
                                            ""));
                        }
                        return null;
                    });
            assertEquals(300, db.countPullHistory(pid));
            List<GachaLedgerDb.PullHistoryRow> recent = db.listRecentPullHistory(pid);
            assertEquals(30, recent.size());
            assertEquals("hist-304", recent.get(0).historyId(), "newest first");

            UUID other = UUID.randomUUID();
            db.insertPullHistory(
                    historyRow("a", other, base, "COMMON", "DIAMOND_SWORD", "minecraft:sharpness"));
            db.insertPullHistory(
                    historyRow("b", other, base + 1, "COMMON", "DIAMOND_SWORD", "minecraft:sharpness"));
            db.insertPullHistory(
                    historyRow("c", other, base + 2, "COMMON", "DIAMOND_SWORD", "minecraft:power"));
            db.insertPullHistory(
                    historyRow("d", other, base + 3, "RARE", "IRON_SWORD", "minecraft:sharpness"));
            Map<String, Integer> owned = db.countDistinctOwnedByRarity(other.toString());
            assertEquals(Integer.valueOf(2), owned.get("COMMON"), "duplicate material x enchant counts once");
            assertEquals(Integer.valueOf(1), owned.get("RARE"));

            db.insertGokujoWin(
                    new GachaLedgerDb.GokujoWinRow(
                            "claim-a", "cons-a", other.toString(), "Someone", "prize-a", "Prize A",
                            base, false, null, 0L, null, base));
            db.insertGokujoWin(
                    new GachaLedgerDb.GokujoWinRow(
                            "claim-b", "cons-b", other.toString(), "Someone", "prize-b", "Prize B",
                            base + 1, false, null, 0L, null, base + 1));
            assertEquals(
                    Set.of("prize-a", "prize-b"), db.listWonGokujoPrizeIds(other.toString()));
            assertEquals(
                    Set.of("Prize A", "Prize B"), db.listWonGokujoPrizeLabels(other.toString()));
            assertTrue(db.listWonGokujoPrizeIds(player.toString()).isEmpty());
        } finally {
            db.close();
        }
    }

    private static GachaLedgerDb.PullHistoryRow historyRow(
            String id, UUID player, long createdMs, String rarity, String material, String enchantKey) {
        return new GachaLedgerDb.PullHistoryRow(
                id,
                player.toString(),
                createdMs,
                "TICKET",
                rarity,
                material,
                "item",
                enchantKey,
                "enchant",
                1,
                rarity,
                false,
                false,
                false,
                false,
                "");
    }

    // ---- B-3 pending deliveries ----

    @Test
    void countPendingDeliveriesUsesLedgerStates(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            UUID player = UUID.randomUUID();
            long now = System.currentTimeMillis();
            db.insertDeliveryEntitlement(
                    deliveryRow("d1", player, null, "PENDING_DELIVERY", now));
            db.insertDeliveryEntitlement(
                    deliveryRow("d2", player, null, "DELIVERY_UNKNOWN_FROZEN", now));
            db.insertDeliveryEntitlement(
                    deliveryRow("d3", player, null, "DELIVERED_INVENTORY_VERIFIED", now));
            db.insertDeliveryEntitlement(
                    deliveryRow("d4", UUID.randomUUID(), null, "PENDING_DELIVERY", now));

            assertEquals(2, db.countPendingDeliveries(player));
            assertEquals(
                    1,
                    db.countClaimableDeliveries(player),
                    "B-03: only PENDING_DELIVERY is claimable; DELIVERY_UNKNOWN_FROZEN is not");
            assertEquals(
                    2,
                    GachaCompanionBridge.pendingCountFor(db, player, () -> 99),
                    "open ledger wins over the legacy fallback");
            assertEquals(
                    99,
                    GachaCompanionBridge.pendingCountFor(null, player, () -> 99),
                    "closed ledger falls back to the legacy store");
        } finally {
            db.close();
        }
    }

    @Test
    void claimNoticeDistinguishesFrozenResidueFromInventoryShortage() {
        // B-03: only frozen residue remains -> operator-confirmation guidance, never inventory.
        String frozenOnly = GachaCompanionBridge.claimNotice(0, 0L, 2L, 2L);
        assertTrue(frozenOnly.contains("運営確認待ち"), frozenOnly);
        assertFalse(frozenOnly.contains("インベントリ"), frozenOnly);
        // Claimable rows remain -> the inventory wording is correct here.
        String shortage = GachaCompanionBridge.claimNotice(0, 3L, 0L, 0L);
        assertTrue(shortage.contains("インベントリの空きが足りません"), shortage);
        assertTrue(shortage.contains("3 件"), shortage);
        // Claimed some, frozen residue predates the claim -> both facts are reported.
        String claimed = GachaCompanionBridge.claimNotice(2, 0L, 1L, 1L);
        assertTrue(claimed.contains("2 件を受け取りました"), claimed);
        assertTrue(claimed.contains("運営確認待ち"), claimed);
        // Nothing pending at all.
        assertEquals("未受取はありません", GachaCompanionBridge.claimNotice(0, 0L, 0L, 0L));
        // C-05: history presence requires both an open ledger and a successful read.
        assertTrue(GachaCompanionBridge.resolveHistoryPresent(true, false));
        assertFalse(GachaCompanionBridge.resolveHistoryPresent(true, true));
        assertFalse(GachaCompanionBridge.resolveHistoryPresent(false, false));
    }

    @Test
    void gokujoCodexCountsOnlyHitRows(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            UUID player = UUID.randomUUID();
            long base = 1_700_000_000_000L;
            // Miss rows use PAPER / NETHER_STAR placeholders and must never count as owned.
            db.insertPullHistory(gokujoHistoryRow("g-miss-1", player, base, "PAPER", false));
            db.insertPullHistory(gokujoHistoryRow("g-miss-2", player, base + 1, "NETHER_STAR", false));
            db.insertPullHistory(gokujoHistoryRow("g-hit-1", player, base + 2, "DIAMOND", true));
            db.insertPullHistory(gokujoHistoryRow("g-hit-2", player, base + 3, "DIAMOND", true));
            db.insertPullHistory(gokujoHistoryRow("g-hit-3", player, base + 4, "EMERALD_BLOCK", true));
            Map<String, Integer> owned = db.countDistinctOwnedByRarity(player.toString());
            assertEquals(
                    Integer.valueOf(2),
                    owned.get("GOKUJO"),
                    "distinct hit materials only (DIAMOND x2 collapses, EMERALD_BLOCK adds one)");
        } finally {
            db.close();
        }
    }

    private static GachaLedgerDb.PullHistoryRow gokujoHistoryRow(
            String id, UUID player, long createdMs, String material, boolean hit) {
        return new GachaLedgerDb.PullHistoryRow(
                id,
                player.toString(),
                createdMs,
                "GOKUJO",
                "GOKUJO",
                material,
                "item",
                "",
                "",
                0,
                "GOKUJO",
                false,
                false,
                false,
                hit,
                hit ? "Prize" : "");
    }

    private static GachaLedgerDb.DeliveryEntitlementRow deliveryRow(
            String id, UUID player, String paymentAttemptId, String state, long now) {
        return new GachaLedgerDb.DeliveryEntitlementRow(
                "delivery-" + id,
                "idem-" + id,
                null,
                paymentAttemptId,
                player.toString(),
                "SESSION",
                null,
                false,
                1,
                0,
                1,
                0,
                0,
                "PENDING_DELIVERY",
                1L,
                "dlv-" + id,
                "mark-" + id,
                null,
                null,
                null,
                null,
                null,
                null,
                state,
                null,
                now,
                now);
    }

    // ---- Bridge pure helpers (D-1/B-8) ----

    @Test
    void bridgeHistoryBandAndCodexHelpers() {
        GachaLedgerDb.PullHistoryRow row =
                new GachaLedgerDb.PullHistoryRow(
                        "h1",
                        "player-1",
                        123L,
                        "COIN",
                        "RARE",
                        "IRON_SWORD",
                        "鉄の剣",
                        "minecraft:sharpness",
                        "鋭利",
                        null,
                        "RARE",
                        true,
                        false,
                        true,
                        false,
                        "");
        var entries = GachaCompanionBridge.toHistoryEntries(List.of(row));
        assertEquals(1, entries.size());
        assertEquals(0, entries.get(0).enchantLevel(), "nullable level maps to 0 on the wire");
        assertTrue(entries.get(0).upside());
        assertTrue(entries.get(0).freeSpin());
        assertEquals("鉄の剣", entries.get(0).itemNameJa());
        assertTrue(GachaCompanionBridge.toHistoryEntries(null).isEmpty());

        GachaLevelBands bands = new GachaLevelBands(90, 10, 2048);
        var hints = GachaCompanionBridge.toBandHints(bands);
        assertEquals(11, hints.size());
        var common = hints.stream().filter(h -> h.rarity().equals("COMMON")).findFirst().orElseThrow();
        assertEquals(1, common.mainMin());
        assertEquals(9, common.mainMax());
        assertEquals(10, common.upsideMin());
        assertEquals(10, common.upsideMax());
        var morimori =
                hints.stream().filter(h -> h.rarity().equals("MORIMORI")).findFirst().orElseThrow();
        assertEquals(1851, morimori.upsideMin());
        assertEquals(2048, morimori.upsideMax(), "upside max clamps to enchant max level");

        var recent =
                List.of(
                        new GachaWireCodec.HistoryEntry(
                                "GOKUJO", "", "", 0, "", "GOKUJO", 1L, false, false, false, "Prize B"));
        var codex =
                GachaCompanionBridge.buildCodexEntries(
                        bands,
                        Map.of("COMMON", 3),
                        List.of(
                                new GokujoPrizePool.Prize("prize-a", "Prize A", 1),
                                new GokujoPrizePool.Prize("prize-b", "Prize B", 1)),
                        Set.of("prize-a"),
                        Set.of(),
                        recent);
        assertEquals(13, codex.size(), "11 rarity rows + 2 gokujo prize rows");
        var commonRow = codex.stream().filter(c -> c.rarity().equals("COMMON")).findFirst().orElseThrow();
        assertEquals(3, commonRow.ownedCount());
        assertEquals("コモン", commonRow.labelJa(), "rarity label is stripped of legacy color codes");
        var gokujoRows =
                codex.stream().filter(c -> !c.gokujoPrizeId().isEmpty()).toList();
        assertEquals(2, gokujoRows.size());
        assertTrue(gokujoRows.get(0).won(), "won via gokujo_wins prize id");
        assertTrue(gokujoRows.get(1).won(), "won via history gokujo label");

        assertTrue(GachaCompanionBridge.BalanceResult.ok(500).ok());
        assertEquals(500, GachaCompanionBridge.BalanceResult.ok(500).amountMinor());
        assertEquals(0, GachaCompanionBridge.BalanceResult.ok(-5).amountMinor());
        assertFalse(GachaCompanionBridge.BalanceResult.unavailable().ok());
    }

    // ---- D-5 Core lookup mapping + phases ----

    @Test
    void pendingChargeDecisionMapping() {
        assertEquals(
                GachaLedgerDb.PendingChargeLookup.CONFIRMED_COMMITTED,
                GachaRecoveryService.decisionForResult(
                                CurrencyService.ChargeLookupResult.found(
                                        new OperationId("op-1"), OperationStatus.COMMITTED))
                        .outcome());
        assertEquals(
                "op-1",
                GachaRecoveryService.decisionForResult(
                                CurrencyService.ChargeLookupResult.found(
                                        new OperationId("op-1"), OperationStatus.COMMITTED))
                        .chargeOpId());
        assertEquals(
                GachaLedgerDb.PendingChargeLookup.UNKNOWN_FREEZE,
                GachaRecoveryService.decisionForResult(
                                CurrencyService.ChargeLookupResult.found(
                                        new OperationId("op-2"), OperationStatus.HELD))
                        .outcome(),
                "FOUND without COMMITTED never confirms");
        assertEquals(
                GachaLedgerDb.PendingChargeLookup.UNKNOWN_FREEZE,
                GachaRecoveryService.decisionForResult(
                                new CurrencyService.ChargeLookupResult(
                                        CurrencyService.ChargeLookupResult.Status.FOUND,
                                        java.util.Optional.empty(),
                                        java.util.Optional.empty()))
                        .outcome());
        assertEquals(
                GachaLedgerDb.PendingChargeLookup.UNKNOWN_FREEZE,
                GachaRecoveryService.decisionForResult(
                                CurrencyService.ChargeLookupResult.notFound())
                        .outcome(),
                "Fix-5: NOT_FOUND only proves absence at lookup time, so it freezes unknown");
        assertEquals(
                GachaLedgerDb.PendingChargeLookup.PAYLOAD_MISMATCH,
                GachaRecoveryService.decisionForResult(
                                CurrencyService.ChargeLookupResult.payloadMismatch())
                        .outcome());
        assertEquals(
                GachaLedgerDb.PendingChargeLookup.UNKNOWN_FREEZE,
                GachaRecoveryService.decisionForResult(
                                CurrencyService.ChargeLookupResult.unsupported())
                        .outcome());
        assertEquals(
                GachaLedgerDb.PendingChargeLookup.UNKNOWN_FREEZE,
                GachaRecoveryService.decisionForResult(CurrencyService.ChargeLookupResult.error())
                        .outcome());
        assertEquals(
                GachaLedgerDb.PendingChargeLookup.UNKNOWN_FREEZE,
                GachaRecoveryService.decisionForResult(null).outcome());
    }

    @Test
    void pendingChargeLookupPhaseAppliesFiveWayTransitions(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            UUID player = UUID.randomUUID();
            String pid = player.toString();
            long now = System.currentTimeMillis();
            db.insertPaymentAttempt(paymentRow("pay-found", pid, "idem-found", "PENDING_CHARGE", now));
            db.insertPaymentAttempt(paymentRow("pay-missing", pid, "idem-missing", "PENDING_CHARGE", now + 1));
            db.insertPaymentAttempt(paymentRow("pay-mismatch", pid, "idem-mismatch", "PENDING_CHARGE", now + 2));
            db.insertPaymentAttempt(paymentRow("pay-unsupported", pid, "idem-unsupported", "PENDING_CHARGE", now + 3));

            Map<String, CurrencyService.ChargeLookupResult> verdicts =
                    Map.of(
                            "idem-found",
                                    CurrencyService.ChargeLookupResult.found(
                                            new OperationId("op-found"), OperationStatus.COMMITTED),
                            "idem-missing", CurrencyService.ChargeLookupResult.notFound(),
                            "idem-mismatch", CurrencyService.ChargeLookupResult.payloadMismatch(),
                            "idem-unsupported", CurrencyService.ChargeLookupResult.unsupported());
            List<CurrencyService.ChargeLookupRequest> requests = new ArrayList<>();
            GachaRecoveryService service =
                    new GachaRecoveryService(
                            db,
                            request -> {
                                requests.add(request);
                                return CompletableFuture.completedFuture(
                                        verdicts.getOrDefault(
                                                request.idempotencyKey().value(),
                                                CurrencyService.ChargeLookupResult.error()));
                            },
                            Duration.ofSeconds(3),
                            testLogger());

            var report = service.runPendingChargeLookupPhase();
            assertEquals(4, report.scanned());
            assertEquals(1, report.confirmed());
            assertEquals(0, report.rejected(), "Fix-5: NOT_FOUND never auto-rejects");
            assertEquals(1, report.contradiction());
            assertEquals(2, report.unknownFrozen(), "NOT_FOUND and UNSUPPORTED both freeze unknown");
            assertEquals(4, report.lookedUp(), "all rows enqueued well within the shared deadline");
            assertEquals(0, report.deadlineExceeded());
            assertEquals(4, requests.size());

            var foundRequest =
                    requests.stream()
                            .filter(r -> r.idempotencyKey().value().equals("idem-found"))
                            .findFirst()
                            .orElseThrow();
            assertEquals("system:sink", foundRequest.sinkAccountId());
            assertEquals("fugu_coin", foundRequest.currencyId());
            assertEquals(pid, foundRequest.playerId().value());
            assertEquals("gacha_common", foundRequest.reason());
            assertEquals(10000L, foundRequest.amountMinor());

            var found = db.getPaymentAttempt("pay-found").orElseThrow();
            assertEquals("CHARGE_CONFIRMED_PENDING_FULFILL", found.state());
            assertEquals("op-found", found.chargeOpId());
            assertEquals(
                    "PENDING_CHARGE",
                    db.getPaymentAttempt("pay-missing").orElseThrow().state(),
                    "Fix-5: NOT_FOUND leaves the row for stage3a's CHARGE_UNKNOWN_FROZEN freeze");
            assertEquals(
                    "LEDGER_CONTRADICTION_FROZEN",
                    db.getPaymentAttempt("pay-mismatch").orElseThrow().state());
            assertEquals(
                    "PENDING_CHARGE", db.getPaymentAttempt("pay-unsupported").orElseThrow().state());

            // Startup recovery consults the hook again pre-stage3a; the cache must keep the Core
            // call count at one per attempt, stage3a freezes the remainder and converts the
            // confirmed residue (no business completion) to UNFULFILLED_FROZEN.
            db.runStartupRecovery(service.asRecoveryHooks());
            assertEquals(4, requests.size(), "cached decisions must not re-query Core");
            assertEquals(
                    "CHARGE_UNKNOWN_FROZEN", db.getPaymentAttempt("pay-unsupported").orElseThrow().state());
            assertEquals(
                    "CHARGE_UNKNOWN_FROZEN",
                    db.getPaymentAttempt("pay-missing").orElseThrow().state(),
                    "Fix-5: NOT_FOUND row freezes as CHARGE_UNKNOWN_FROZEN in stage3a");
            assertEquals(
                    "CHARGE_CONFIRMED_UNFULFILLED_FROZEN",
                    db.getPaymentAttempt("pay-found").orElseThrow().state());
        } finally {
            db.close();
        }
    }

    @Test
    void pendingChargeLookupTimeoutFreezesUnknown(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            UUID player = UUID.randomUUID();
            long now = System.currentTimeMillis();
            db.insertPaymentAttempt(
                    paymentRow("pay-slow", player.toString(), "idem-slow", "PENDING_CHARGE", now));
            AtomicInteger calls = new AtomicInteger();
            GachaRecoveryService service =
                    new GachaRecoveryService(
                            db,
                            request -> {
                                calls.incrementAndGet();
                                return new CompletableFuture<>();
                            },
                            Duration.ofMillis(50),
                            testLogger());
            var report = service.runPendingChargeLookupPhase();
            assertEquals(1, report.unknownFrozen());
            assertEquals(
                    "PENDING_CHARGE", db.getPaymentAttempt("pay-slow").orElseThrow().state());

            db.runStartupRecovery(service.asRecoveryHooks());
            assertEquals(1, calls.get(), "timeout verdict is cached for the second consult");
            assertEquals(
                    "CHARGE_UNKNOWN_FROZEN", db.getPaymentAttempt("pay-slow").orElseThrow().state());
        } finally {
            db.close();
        }
    }

    /**
     * B-01: one service-wide deadline. The first Core lookup advances the injected clock past
     * the total budget, so rows 2..N must freeze WITHOUT any further Core enqueue (never
     * budget-per-row), and the recovery-hook consult afterwards shares the same deadline/cache.
     */
    @Test
    void pendingChargeLookupStopsEnqueueingAfterSharedDeadline(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            UUID player = UUID.randomUUID();
            String pid = player.toString();
            long now = System.currentTimeMillis();
            db.insertPaymentAttempt(paymentRow("pay-dl-1", pid, "idem-dl-1", "PENDING_CHARGE", now));
            db.insertPaymentAttempt(paymentRow("pay-dl-2", pid, "idem-dl-2", "PENDING_CHARGE", now + 1));
            db.insertPaymentAttempt(paymentRow("pay-dl-3", pid, "idem-dl-3", "PENDING_CHARGE", now + 2));

            AtomicLong nano = new AtomicLong(1_000_000_000L);
            AtomicInteger calls = new AtomicInteger();
            GachaRecoveryService service =
                    new GachaRecoveryService(
                            db,
                            request -> {
                                calls.incrementAndGet();
                                // Simulate the first lookup consuming the whole 3s budget.
                                nano.addAndGet(Duration.ofSeconds(3).toNanos() + 1L);
                                return CompletableFuture.completedFuture(
                                        CurrencyService.ChargeLookupResult.notFound());
                            },
                            Duration.ofSeconds(3),
                            testLogger(),
                            nano::get);

            var report = service.runPendingChargeLookupPhase();
            assertEquals(3, report.scanned());
            assertEquals(0, report.rejected(), "Fix-5: the NOT_FOUND verdict never auto-rejects");
            assertEquals(
                    3,
                    report.unknownFrozen(),
                    "the looked-up NOT_FOUND row and the deadline-exceeded rows all keep UNKNOWN_FREEZE");
            assertEquals(1, report.lookedUp());
            assertEquals(2, report.deadlineExceeded());
            assertEquals(1, calls.get(), "no Core lookup may be enqueued past the shared deadline");
            assertEquals(
                    "PENDING_CHARGE", db.getPaymentAttempt("pay-dl-1").orElseThrow().state());
            assertEquals("PENDING_CHARGE", db.getPaymentAttempt("pay-dl-2").orElseThrow().state());
            assertEquals("PENDING_CHARGE", db.getPaymentAttempt("pay-dl-3").orElseThrow().state());

            // The RecoveryHooks path consults the same service: cached verdicts, still no calls,
            // and stage3a applies the legacy freeze to the deadline-exceeded rows.
            db.runStartupRecovery(service.asRecoveryHooks());
            assertEquals(1, calls.get(), "recovery hook must share the deadline/cache");
            assertEquals(
                    "CHARGE_UNKNOWN_FROZEN", db.getPaymentAttempt("pay-dl-2").orElseThrow().state());
            assertEquals(
                    "CHARGE_UNKNOWN_FROZEN", db.getPaymentAttempt("pay-dl-3").orElseThrow().state());
            assertEquals(
                    "CHARGE_UNKNOWN_FROZEN",
                    db.getPaymentAttempt("pay-dl-1").orElseThrow().state(),
                    "Fix-5: NOT_FOUND row also freezes as CHARGE_UNKNOWN_FROZEN in stage3a");
        } finally {
            db.close();
        }
    }

    @Test
    void refulfillSkipsCompletedAndSurvivesCallbackFailure(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            UUID player = UUID.randomUUID();
            String pid = player.toString();
            long now = System.currentTimeMillis();
            // Fix-5: Phase-2 candidates need CHARGE_CONFIRMED_UNFULFILLED_FROZEN plus a recorded
            // COMMITTED charge operation and an allow-listed action kind.
            db.insertPaymentAttempt(
                    confirmedPaymentRow(
                            "pay-u1", pid, "idem-u1", "CHARGE_CONFIRMED_UNFULFILLED_FROZEN", now,
                            "COIN_CLASSIC", "op-u1", "COMMITTED"));
            db.insertPaymentAttempt(
                    confirmedPaymentRow(
                            "pay-u2", pid, "idem-u2", "CHARGE_CONFIRMED_UNFULFILLED_FROZEN", now + 1,
                            "COIN_CLASSIC", "op-u2", "COMMITTED"));
            db.insertPaymentAttempt(
                    confirmedPaymentRow(
                            "pay-u3", pid, "idem-u3", "CHARGE_CONFIRMED_UNFULFILLED_FROZEN", now + 2,
                            "COIN_CLASSIC", "op-u3", "COMMITTED"));
            db.insertPaymentAttempt(
                    confirmedPaymentRow(
                            "pay-u4", pid, "idem-u4", "CHARGE_CONFIRMED_UNFULFILLED_FROZEN", now + 3,
                            "COIN_CLASSIC", "op-u4", "COMMITTED"));
            db.insertPaymentAttempt(
                    paymentRow("pay-frozen", pid, "idem-frozen", "CHARGE_UNKNOWN_FROZEN", now + 4));
            db.insertPaymentAttempt(
                    confirmedPaymentRow(
                            "pay-disallowed", pid, "idem-disallowed",
                            "CHARGE_CONFIRMED_UNFULFILLED_FROZEN", now + 5,
                            "OPEN_TICKET", "op-disallowed", "COMMITTED"));
            db.insertPaymentAttempt(
                    confirmedPaymentRow(
                            "pay-noop", pid, "idem-noop",
                            "CHARGE_CONFIRMED_UNFULFILLED_FROZEN", now + 6,
                            "COIN_CLASSIC", null, "COMMITTED"));
            db.insertPaymentAttempt(
                    confirmedPaymentRow(
                            "pay-held", pid, "idem-held",
                            "CHARGE_CONFIRMED_UNFULFILLED_FROZEN", now + 7,
                            "COIN_CLASSIC", "op-held", "HELD"));
            db.insertPaymentAttempt(
                    confirmedPaymentRow(
                            "pay-pending", pid, "idem-pending",
                            "CHARGE_CONFIRMED_PENDING_FULFILL", now + 8,
                            "COIN_CLASSIC", "op-pending", "COMMITTED"));
            // pay-u2 has a business-completion row (session bound to the payment attempt).
            db.upsertSession(sessionRow(pid, "pay-u2", now));

            GachaRecoveryService service =
                    new GachaRecoveryService(
                            db,
                            request ->
                                    CompletableFuture.completedFuture(
                                            CurrencyService.ChargeLookupResult.unsupported()),
                            Duration.ofSeconds(3),
                            testLogger());
            List<String> attempted = new ArrayList<>();
            int succeeded =
                    service.refulfillConfirmedAttempts(
                            attemptId -> {
                                attempted.add(attemptId);
                                if (attemptId.equals("pay-u1")) {
                                    throw new IllegalStateException("stub refulfill failure");
                                }
                                // B-09: only a true return counts as fulfilled; pay-u4 reports
                                // not-fulfilled and must be counted separately from success.
                                return attemptId.equals("pay-u3");
                            });
            assertEquals(
                    List.of("pay-u1", "pay-u3", "pay-u4"),
                    attempted,
                    "completed, frozen, non-COMMITTED, missing-op, disallowed-kind and "
                            + "PENDING_FULFILL rows are all skipped");
            assertEquals(1, succeeded, "only the attempt returning true counts as fulfilled");
            assertEquals(
                    "CHARGE_CONFIRMED_UNFULFILLED_FROZEN",
                    db.getPaymentAttempt("pay-u1").orElseThrow().state(),
                    "failed refulfill keeps the frozen state");
            assertEquals(
                    "CHARGE_CONFIRMED_UNFULFILLED_FROZEN",
                    db.getPaymentAttempt("pay-disallowed").orElseThrow().state(),
                    "disallowed action_kind keeps its frozen state");
            assertEquals(
                    "CHARGE_CONFIRMED_UNFULFILLED_FROZEN",
                    db.getPaymentAttempt("pay-noop").orElseThrow().state(),
                    "missing charge_op_id keeps its frozen state");
            assertEquals(
                    "CHARGE_CONFIRMED_UNFULFILLED_FROZEN",
                    db.getPaymentAttempt("pay-held").orElseThrow().state(),
                    "non-COMMITTED charge keeps its frozen state");
            assertEquals(
                    "CHARGE_CONFIRMED_PENDING_FULFILL",
                    db.getPaymentAttempt("pay-pending").orElseThrow().state(),
                    "PENDING_FULFILL residue is not a Phase-2 candidate");
        } finally {
            db.close();
        }
    }

    private static GachaLedgerDb.PaymentAttemptRow paymentRow(
            String attemptId, String playerId, String idemKey, String state, long now) {
        String legs =
                "[{\"account\":\""
                        + playerId
                        + "\",\"delta\":-10000},{\"account\":\"system:sink\",\"delta\":10000}]";
        return new GachaLedgerDb.PaymentAttemptRow(
                attemptId,
                playerId,
                "COIN_CLASSIC",
                "fugu_coin",
                10000L,
                "2026-12-19",
                1,
                10000,
                null,
                null,
                "fp-" + attemptId,
                idemKey,
                "gacha_common",
                "hash-" + attemptId,
                1L,
                legs,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                state,
                now,
                now);
    }

    /** Fix-5 refulfill fixture: {@link #paymentRow} plus explicit action kind / charge evidence. */
    private static GachaLedgerDb.PaymentAttemptRow confirmedPaymentRow(
            String attemptId,
            String playerId,
            String idemKey,
            String state,
            long now,
            String actionKind,
            String chargeOpId,
            String chargeStatus) {
        var base = paymentRow(attemptId, playerId, idemKey, state, now);
        return new GachaLedgerDb.PaymentAttemptRow(
                base.attemptId(),
                base.playerUuid(),
                actionKind,
                base.currencyId(),
                base.amountMinor(),
                base.periodId(),
                base.ticketQty(),
                base.unitPriceMinor(),
                base.sessionId(),
                base.sessionVersion(),
                base.businessFingerprint(),
                base.chargeIdemKey(),
                base.chargeCoreReason(),
                base.chargeCorePayloadHash(),
                base.chargeControlEpoch(),
                base.chargeExpectedLegsJson(),
                chargeOpId,
                chargeStatus,
                base.chargeReplay(),
                base.chargeEvidenceJson(),
                base.refundIdemKey(),
                base.refundCoreReason(),
                base.refundCorePayloadHash(),
                base.refundControlEpoch(),
                base.refundExpectedLegsJson(),
                base.refundOpId(),
                base.refundStatus(),
                base.refundReplay(),
                base.refundEvidenceJson(),
                base.state(),
                base.createdMs(),
                base.updatedMs());
    }

    private static GachaLedgerDb.SessionRow sessionRow(String playerId, String paymentAttemptId, long now) {
        return new GachaLedgerDb.SessionRow(
                playerId,
                "session-" + playerId,
                1L,
                "CLASSIC",
                false,
                0L,
                paymentAttemptId,
                null,
                null,
                false,
                false,
                false,
                false,
                null,
                null,
                0L,
                null,
                "COMMON",
                1,
                false,
                "STONE",
                "Enchant",
                "minecraft:sharpness",
                now,
                now);
    }

    // ---- A-01 demote rollback (Fix-1 contract) ----

    @Test
    void demoteConfirmedPendingFulfillToFrozenGuardsCompletionAndState(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            long now = System.currentTimeMillis();
            String pid = UUID.randomUUID().toString();
            db.insertPaymentAttempt(
                    paymentRow("pay-demote", pid, "idem-demote", "CHARGE_CONFIRMED_PENDING_FULFILL", now));
            assertTrue(db.demoteConfirmedPendingFulfillToFrozen("pay-demote"));
            assertEquals(
                    "CHARGE_CONFIRMED_UNFULFILLED_FROZEN",
                    db.getPaymentAttempt("pay-demote").orElseThrow().state());
            assertFalse(
                    db.demoteConfirmedPendingFulfillToFrozen("pay-demote"),
                    "second demote is a state mismatch and must be a no-op");

            // A completion row means the fulfillment actually landed: never demote it.
            String pid2 = UUID.randomUUID().toString();
            db.insertPaymentAttempt(
                    paymentRow("pay-completed", pid2, "idem-completed", "CHARGE_CONFIRMED_PENDING_FULFILL", now));
            db.upsertSession(sessionRow(pid2, "pay-completed", now));
            assertFalse(db.demoteConfirmedPendingFulfillToFrozen("pay-completed"));
            assertEquals(
                    "CHARGE_CONFIRMED_PENDING_FULFILL",
                    db.getPaymentAttempt("pay-completed").orElseThrow().state());

            db.insertPaymentAttempt(
                    paymentRow("pay-other", pid, "idem-other", "CHARGE_UNKNOWN_FROZEN", now));
            assertFalse(db.demoteConfirmedPendingFulfillToFrozen("pay-other"));
            assertEquals(
                    "CHARGE_UNKNOWN_FROZEN", db.getPaymentAttempt("pay-other").orElseThrow().state());
            assertFalse(db.demoteConfirmedPendingFulfillToFrozen("pay-nope"));
            assertFalse(db.demoteConfirmedPendingFulfillToFrozen(null));
            assertFalse(db.demoteConfirmedPendingFulfillToFrozen("  "));
        } finally {
            db.close();
        }
    }

    // ---- A-5 discard-corrupt-session command ----

    @Test
    void discardCorruptSessionCommandContract(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            UUID target = UUID.randomUUID();
            long now = System.currentTimeMillis();
            db.upsertSession(sessionRow(target.toString(), null, now));
            AtomicInteger refreshes = new AtomicInteger();

            // B-02: a healthy (non-corrupt) session must be refused and left untouched.
            String refused =
                    GachaCommand.executeDiscardCorruptSession(
                            true,
                            () -> db,
                            uuid -> false,
                            refreshes::incrementAndGet,
                            "CONSOLE",
                            new String[] {
                                "admin",
                                "ledger",
                                "discard-corrupt-session",
                                target.toString(),
                                "evidence",
                                "note"
                            },
                            testLogger());
            assertTrue(
                    refused.startsWith("ERR INVALID_STATE_OR_CAS"),
                    "healthy session must not be discardable: " + refused);
            assertTrue(
                    db.getSessionByPlayer(target.toString()).isPresent(),
                    "refused discard must keep the session row");
            assertEquals(0, refreshes.get(), "refused discard must not refresh the session store");

            // Fix-5 (A-5): even a verified corrupt session is refused — the original row and
            // related ledger rows are preserved and the session store is never refreshed.
            var sessionBefore = db.getSessionByPlayer(target.toString()).orElseThrow();
            db.insertPaymentAttempt(
                    paymentRow("pay-keep", target.toString(), "idem-keep", "CHARGE_UNKNOWN_FROZEN", now));
            String refusedCorrupt =
                    GachaCommand.executeDiscardCorruptSession(
                            true,
                            () -> db,
                            uuid -> uuid.equals(target),
                            refreshes::incrementAndGet,
                            "CONSOLE",
                            new String[] {
                                "admin",
                                "ledger",
                                "discard-corrupt-session",
                                target.toString(),
                                "evidence",
                                "note"
                            },
                            testLogger());
            assertTrue(
                    refusedCorrupt.startsWith("ERR INVALID_STATE_OR_CAS"),
                    "corrupt session deletion must be refused: " + refusedCorrupt);
            assertTrue(
                    refusedCorrupt.contains("corrupt session deletion disabled"),
                    refusedCorrupt);
            assertEquals(0, refreshes.get(), "refused discard must not refresh the session store");
            assertEquals(
                    sessionBefore,
                    db.getSessionByPlayer(target.toString()).orElseThrow(),
                    "original corrupt session row must be preserved unchanged");
            assertEquals(
                    "CHARGE_UNKNOWN_FROZEN",
                    db.getPaymentAttempt("pay-keep").orElseThrow().state(),
                    "related payment rows must be preserved unchanged");

            assertTrue(
                    GachaCommand.executeDiscardCorruptSession(
                                    true,
                                    () -> db,
                                    uuid -> true,
                                    () -> {},
                                    "CONSOLE",
                                    new String[] {
                                        "admin", "ledger", "discard-corrupt-session", target.toString()
                                    },
                                    testLogger())
                            .startsWith("ERR EMPTY_EVIDENCE"),
                    "missing evidence must be EMPTY_EVIDENCE");
            assertTrue(
                    GachaCommand.executeDiscardCorruptSession(
                                    false,
                                    () -> db,
                                    uuid -> true,
                                    () -> {},
                                    "CONSOLE",
                                    new String[] {
                                        "admin",
                                        "ledger",
                                        "discard-corrupt-session",
                                        target.toString(),
                                        "evidence"
                                    },
                                    testLogger())
                            .startsWith("ERR PERMISSION_DENIED"));
            assertTrue(
                    GachaCommand.executeDiscardCorruptSession(
                                    true,
                                    () -> db,
                                    uuid -> true,
                                    () -> {},
                                    "CONSOLE",
                                    new String[] {
                                        "admin", "ledger", "discard-corrupt-session", target.toString(), "e"
                                    },
                                    testLogger())
                            .startsWith("ERR INVALID_STATE_OR_CAS"),
                    "repeated discard attempts must keep being refused (row preserved)");
        } finally {
            db.close();
        }
    }

    // ---- A-6/D-8 startup validation ----

    @Test
    void startupConfigValidationRejectsInvalidValues() {
        assertDoesNotThrow(() -> FuguGachaPlugin.validateStartupConfig(validConfig()));

        YamlConfiguration freeSpin = validConfig();
        freeSpin.set("free-spin-chance-percent", 100.1);
        assertThrows(
                IllegalArgumentException.class, () -> FuguGachaPlugin.validateStartupConfig(freeSpin));

        YamlConfiguration nanFreeSpin = validConfig();
        nanFreeSpin.set("free-spin-chance-percent", Double.NaN);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(nanFreeSpin));

        YamlConfiguration mainWeight = validConfig();
        mainWeight.set("level-band-main-weight", 0);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(mainWeight));

        YamlConfiguration upsideWeight = validConfig();
        upsideWeight.set("level-band-upside-weight", 0);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(upsideWeight));

        YamlConfiguration winChance = validConfig();
        winChance.set("gokujo.win-chance-percent", 101.0);
        assertThrows(
                IllegalArgumentException.class, () -> FuguGachaPlugin.validateStartupConfig(winChance));

        YamlConfiguration emptyPrizes = validConfig();
        emptyPrizes.set("gokujo.prizes", List.of());
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(emptyPrizes));

        YamlConfiguration zeroWeight = validConfig();
        zeroWeight.set(
                "gokujo.prizes", List.of(Map.of("id", "p1", "label", "Prize 1", "weight", 0)));
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(zeroWeight));

        YamlConfiguration negativeReroll = validConfig();
        negativeReroll.set("reroll-cost-dirt-item-minor", -1L);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(negativeReroll));

        // B-04: enchant-max-level must be >= 1 (design §3.5).
        YamlConfiguration enchantMaxZero = validConfig();
        enchantMaxZero.set("enchant-max-level", 0);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(enchantMaxZero));

        YamlConfiguration enchantMaxNegative = validConfig();
        enchantMaxNegative.set("enchant-max-level", -7);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(enchantMaxNegative));

        // B-04: non-integer level-band weights are rejected, never truncated into validity.
        YamlConfiguration fractionalMainWeight = validConfig();
        fractionalMainWeight.set("level-band-main-weight", 90.5);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(fractionalMainWeight));

        YamlConfiguration fractionalUpsideWeight = validConfig();
        fractionalUpsideWeight.set("level-band-upside-weight", 10.25);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(fractionalUpsideWeight));

        // B-04: gokujo win chance must be a finite 0..100 value.
        YamlConfiguration nanWinChance = validConfig();
        nanWinChance.set("gokujo.win-chance-percent", Double.NaN);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(nanWinChance));

        YamlConfiguration infiniteWinChance = validConfig();
        infiniteWinChance.set("gokujo.win-chance-percent", Double.POSITIVE_INFINITY);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(infiniteWinChance));

        // B-04: reroll baselines that overflow int / the FULL sum are rejected at startup
        // (each baseline alone fits an int in the second case, but FULL x max multiplier does not).
        YamlConfiguration hugeReroll = validConfig();
        hugeReroll.set("reroll-cost-dirt-item-minor", Long.MAX_VALUE);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(hugeReroll));

        YamlConfiguration overflowingFull = validConfig();
        overflowingFull.set("reroll-cost-dirt-item-minor", 100_000_000L);
        overflowingFull.set("reroll-cost-dirt-enchant-minor", 100_000_000L);
        overflowingFull.set("reroll-cost-dirt-level-minor", 100_000_000L);
        assertThrows(
                IllegalArgumentException.class,
                () -> FuguGachaPlugin.validateStartupConfig(overflowingFull));
    }

    private static YamlConfiguration validConfig() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("free-spin-chance-percent", 3.0);
        config.set("level-band-main-weight", 90);
        config.set("level-band-upside-weight", 10);
        config.set("enchant-max-level", 2048);
        config.set("gokujo.win-chance-percent", 0.0001);
        config.set("gokujo.prizes", List.of(Map.of("id", "p1", "label", "Prize 1", "weight", 1)));
        config.set("reroll-cost-dirt-item-minor", 150000L);
        config.set("reroll-cost-dirt-enchant-minor", 100000L);
        config.set("reroll-cost-dirt-level-minor", 100000L);
        return config;
    }

    // ---- D-5 login recovery listener seam ----

    @Test
    void loginRecoveryListenerDelegatesAndSwallows() {
        List<UUID> seen = new ArrayList<>();
        GachaLoginRecoveryListener listener =
                new GachaLoginRecoveryListener(seen::add, testLogger());
        UUID player = UUID.randomUUID();
        listener.recoverFor(player);
        listener.recoverFor(null);
        assertEquals(List.of(player), seen);

        GachaLoginRecoveryListener failing =
                new GachaLoginRecoveryListener(
                        id -> {
                            throw new IllegalStateException("stub recovery failure");
                        },
                        testLogger());
        assertDoesNotThrow(() -> failing.recoverFor(player));
    }
}
