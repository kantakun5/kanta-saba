package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.gacha.ledger.GachaLedgerExportTool;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-248 Phase 3 fix-lane regressions: pity/RCON grammar, session+shop authority, TX atomicity, admin TXs. */
class B248Phase3FixTest {

    private static Logger log() {
        return Logger.getLogger("b248-phase3-test");
    }

    private GachaLedgerDb openLedger(Path dir) throws Exception {
        Files.createDirectories(dir);
        GachaLedgerDb db = new GachaLedgerDb(dir, log());
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
        return db;
    }

    private static GachaLedgerDb.PaymentAttemptRow paymentRow(
            String attemptId, String playerUuid, String actionKind, String state,
            String sessionId, Long sessionVersion) {
        long now = System.currentTimeMillis();
        return new GachaLedgerDb.PaymentAttemptRow(
                attemptId, playerUuid, actionKind, "fugu_coin", 10000L, "2026-12-13", 1, 10000,
                sessionId, sessionVersion, "fp-" + attemptId,
                "charge-key-" + attemptId, "gacha_common", "hash", 1L, "[]",
                "op-1", "COMMITTED", false, "{}",
                null, null, null, null, null, null, null, null, null,
                state, now, now);
    }

    private static GachaLedgerDb.SessionRow sessionRow(
            String playerUuid, String sessionId, long version, String origin, String paymentAttemptId) {
        long now = System.currentTimeMillis();
        return new GachaLedgerDb.SessionRow(
                playerUuid, sessionId, version, origin, "LEGACY_CLASSIC".equals(origin), 0L,
                paymentAttemptId, null, null, false, true, false, false, null, null, 0L, null,
                "COMMON", 3, false, "COAL", "unbreaking", "unbreaking", now, now);
    }

    private static GachaLedgerDb.SlotSpinRow spinRow(
            String spinId, String playerUuid, String state, String holdState, String holdSettleState,
            String winState, String jackpotState) {
        long now = System.currentTimeMillis();
        return new GachaLedgerDb.SlotSpinRow(
                spinId, "slot-hold:" + spinId, null, 1L, playerUuid, "fugu_coin",
                10000L, 1L, "2026-12-13", 0L, "slot-wager:" + spinId,
                false, 10000L, 0, holdState, false, 0L, "CAPTURE",
                "slot-cap-" + spinId, null, holdSettleState, false, 0L, null, null, winState,
                false, null, false, 0, 10000L,
                null, null, null, jackpotState, false, "[]", null, 0, state, now, now);
    }

    /** Settled, stats-recorded, jackpot-required spin row for startup 3d tests. */
    private static GachaLedgerDb.SlotSpinRow settledJackpotSpinRow(
            String spinId, String playerUuid, String jackpotState) {
        long now = System.currentTimeMillis();
        return new GachaLedgerDb.SlotSpinRow(
                spinId, "slot-hold:" + spinId, null, 1L, playerUuid, "fugu_coin",
                10000L, 1L, "2026-12-13", 0L, "slot-wager:" + spinId,
                false, 10000L, 0, "HELD", true, 20000L, "CAPTURE",
                "slot-cap-" + spinId, null, "COMMITTED", true, 20000L, "slot-win-" + spinId,
                null, "COMMITTED", true, "{}", true, 2500, 10000L,
                50000L, "slot-jackpot:" + spinId, null, jackpotState, false, "[]", null, 0,
                "SETTLED_TICKET_EVALUATED", now, now);
    }

    /** Zero-cost payment row (amount 0, FULFILLED_ZERO_COST) for single-TX tests. */
    private static GachaLedgerDb.PaymentAttemptRow zeroPaymentRow(
            String attemptId, String playerUuid, String actionKind, String sessionId) {
        long now = System.currentTimeMillis();
        return new GachaLedgerDb.PaymentAttemptRow(
                attemptId, playerUuid, actionKind, "fugu_coin", 0L, "2026-12-13", 1, 0,
                sessionId, sessionId == null ? null : 0L, "fp-" + attemptId,
                "charge-key-" + attemptId, "gacha_common", "", 0L, "[]",
                null, null, null, null,
                null, null, null, null, null, null, null, null, null,
                "FULFILLED_ZERO_COST", now, now);
    }

    // ---- item 11: upside pity fires on the 50th pull ----

    @Test
    void pityFiresOnFiftiethPull(@TempDir Path dir) {
        GachaPityStore store = new GachaPityStore(dir.toFile(), log(), 50);
        UUID pid = UUID.randomUUID();
        store.set(pid, GachaTicketItems.Rarity.COMMON, 48);
        assertFalse(store.shouldForceUpside(pid, GachaTicketItems.Rarity.COMMON));
        store.set(pid, GachaTicketItems.Rarity.COMMON, 49);
        assertTrue(store.shouldForceUpside(pid, GachaTicketItems.Rarity.COMMON));
    }

    // ---- item 1: strict UUID resolution ----

    @Test
    void strictUuidResolutionRequires36CharForm() {
        UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        assertEquals(id, GachaCommand.resolveTargetUuid(id.toString()).orElseThrow());
        assertEquals(id, GachaCommand.resolveTargetUuid(id.toString().toUpperCase()).orElseThrow());
        // Short/loose UUID spellings must not be accepted as UUIDs (treated as names -> unresolved).
        assertTrue(GachaCommand.resolveTargetUuid("1-1-1-1-1").isEmpty());
        assertTrue(GachaCommand.resolveTargetUuid("123e4567e89b12d3a456426614174000").isEmpty());
    }

    // ---- item 4/5/6: session+shop authority, payment fulfillment TX, refund reserve TX ----

    @Test
    void paymentFulfillmentTxCommitsBusinessRowsAtomically(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            GachaLedgerDb.PaymentAttemptRow pay =
                    paymentRow("attempt-1", pid.toString(), "TICKET_BUY",
                            "CHARGE_CONFIRMED_PENDING_FULFILL", null, null);
            db.insertPaymentAttempt(pay);
            var shopRow = new GachaLedgerDb.TicketShopDailyRow(
                    pid.toString(), "2026-12-13", 3, "attempt-1", System.currentTimeMillis());
            long now = System.currentTimeMillis();
            var delivery = new GachaLedgerDb.DeliveryEntitlementRow(
                    "del-1", "ticket-buy:attempt-1", null, "attempt-1", "TICKET_BUY", "attempt-1",
                    false, 3, 0, 3, 0, 0, null, 0L, null, null, null, null, null, null, null,
                    new byte[] {1}, "PENDING_DELIVERY", "", now, now);
            assertTrue(db.fulfillPaymentAttemptTx(new GachaLedgerDb.PaymentFulfillment(
                    "attempt-1", null, null, null, null, null, null, null, shopRow, List.of(delivery))));
            assertEquals("FULFILLED", db.getPaymentAttempt("attempt-1").orElseThrow().state());
            assertEquals(3, db.getTicketShopBought(pid.toString(), "2026-12-13"));
            assertEquals("attempt-1",
                    db.getDeliveryEntitlement("del-1").orElseThrow().paymentAttemptId());
            // Owner backfilled at insert time from the payment parent (legacy-arity row).
            assertEquals(pid.toString(),
                    db.getDeliveryEntitlement("del-1").orElseThrow().playerUuid());
        } finally {
            db.close();
        }
    }

    @Test
    void paymentFulfillmentCasFailureRollsBackEverything(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            db.insertPaymentAttempt(paymentRow("attempt-2", pid.toString(), "REROLL_ITEM",
                    "CHARGE_CONFIRMED_PENDING_FULFILL", "sess-1", 0L));
            db.upsertSession(sessionRow(pid.toString(), "sess-1", 0L, "CLASSIC", null));
            // CAS update expects version 0 -> row carries version 5: must reject, nothing changes.
            var badNext = sessionRow(pid.toString(), "sess-1", 5L, "CLASSIC", null);
            assertFalse(db.fulfillPaymentAttemptTx(new GachaLedgerDb.PaymentFulfillment(
                    "attempt-2", null, badNext, null, null, null, null, null, null, List.of())));
            assertEquals("CHARGE_CONFIRMED_PENDING_FULFILL",
                    db.getPaymentAttempt("attempt-2").orElseThrow().state());
            assertEquals(0L, db.getSessionByPlayer(pid.toString()).orElseThrow().version());
        } finally {
            db.close();
        }
    }

    @Test
    void consumptionFulfillmentTxMarksFulfilledPitySessionAndAck(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            long now = System.currentTimeMillis();
            db.insertTicketConsumptionReserved(new GachaLedgerDb.TicketConsumptionRow(
                    "cons-1", pid.toString(), "BATCH_MULTI", "COMMON", 2, 0, "fp", null,
                    "cons-1:consume", null, null, 0L, "RESERVED", now, now));
            db.insertCompanionRequestPending(new GachaLedgerDb.CompanionRequestRow(
                    pid.toString(), "req-12345678", 1L, 1L, "OPEN_MULTI", "fp", "cons-1",
                    "PENDING", "", now, now));
            var sess = sessionRow(pid.toString(), "sess-c", 0L, "COMPANION", null);
            assertTrue(db.fulfillConsumptionTx(new GachaLedgerDb.ConsumptionFulfillment(
                    "cons-1", 2, "after", "/tmp/x.dat", "sha",
                    Map.of("COMMON", 7), sess, List.of(), null)));
            var tc = db.getTicketConsumption("cons-1").orElseThrow();
            assertEquals("FULFILLED", tc.state());
            assertEquals(2, tc.verifiedConsumed());
            assertEquals(7, db.getUpsideStreak(pid, "COMMON"));
            assertTrue(db.getSessionByPlayer(pid.toString()).isPresent());
            assertEquals("OK", db.getCompanionRequest(pid.toString(), "req-12345678")
                    .orElseThrow().ackStatus());
        } finally {
            db.close();
        }
    }

    @Test
    void refundReserveAndResultTx(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            db.insertPaymentAttempt(paymentRow("attempt-r", pid.toString(), "COIN_CLASSIC",
                    "CHARGE_CONFIRMED_UNFULFILLED_FROZEN", null, null));
            long seq = db.reserveRefundTx("attempt-r", "gacha-refund:k1", "hash", 3L,
                    db.currentBootGeneration(), "admin", "evidence note");
            assertEquals(1L, seq);
            var mid = db.getPaymentAttempt("attempt-r").orElseThrow();
            assertEquals("REFUND_PENDING", mid.state());
            assertEquals("gacha-refund:k1", mid.refundIdemKey());
            assertEquals(1, db.listRefundHistory("attempt-r").size());
            assertTrue(db.recordRefundResultTx("attempt-r", seq, "REFUNDED", "op-r", "OK", false,
                    "{}", db.currentBootGeneration()));
            var done = db.getPaymentAttempt("attempt-r").orElseThrow();
            assertEquals("REFUNDED", done.state());
            assertEquals("REFUNDED", done.refundStatus());
            assertEquals("op-r", done.refundOpId());
            // Second reserve after a confirmed refund must be rejected by the guard.
            assertEquals(-1L, db.reserveRefundTx("attempt-r", "gacha-refund:k2", "hash2", 3L,
                    db.currentBootGeneration(), "admin", "again"));
        } finally {
            db.close();
        }
    }

    // ---- item 6: startup 3a contradiction isolation + NOT_STARTED order ----

    @Test
    void startupRecoveryContradictionAndNotStartedOrder(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            db.insertPaymentAttempt(paymentRow("attempt-x", pid.toString(), "COIN_CLASSIC",
                    "CHARGE_CONFIRMED_PENDING_FULFILL", null, null));
            db.upsertSession(sessionRow(pid.toString(), "sess-x", 0L, "CLASSIC", "attempt-x"));
            db.insertPaymentAttempt(paymentRow("attempt-y", UUID.randomUUID().toString(),
                    "COIN_CLASSIC", "CHARGE_CONFIRMED_PENDING_FULFILL", null, null));
            // NOT_STARTED spin + RESERVED wager: cancellation must win over the RESERVED freeze.
            String spinId = "spin-ns-1";
            db.insertSlotSpin(spinRow(spinId, pid.toString(), "PRE_HOLD", "NOT_STARTED",
                    "NOT_STARTED", "NOT_STARTED", "NOT_STARTED"));
            long now = System.currentTimeMillis();
            assertTrue(db.tryBeginWagerHold(new GachaLedgerDb.WagerHoldRow(
                    "slot-wager:" + spinId, null, spinId, pid.toString(), "2026-12-13", 10000L,
                    "SLOT", "RESERVED", now, now), 1_000_000L));
            db.runStartupRecovery();
            assertEquals("LEDGER_CONTRADICTION_FROZEN",
                    db.getPaymentAttempt("attempt-x").orElseThrow().state());
            assertEquals("CHARGE_CONFIRMED_UNFULFILLED_FROZEN",
                    db.getPaymentAttempt("attempt-y").orElseThrow().state());
            assertEquals("NOT_STARTED_CANCELLED",
                    db.getSlotSpin(spinId).orElseThrow().state());
            assertTrue(db.getWagerHoldByReservation("slot-wager:" + spinId).isEmpty());
        } finally {
            db.close();
        }
    }

    // ---- item 9: admin single-TX operations ----

    @Test
    void adminResolveMarkRejectedReleaseAndMarkSpinTx(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            db.insertPaymentAttempt(paymentRow("attempt-ok", pid.toString(), "COIN_CLASSIC",
                    "CHARGE_CONFIRMED_PENDING_FULFILL", null, null));
            assertEquals(GachaLedgerDb.ResolveFulfilledResult.CHARGE_MISMATCH,
                    db.resolveFulfilledTx("attempt-ok", "wrong-op", "admin", "ev"));
            assertEquals(GachaLedgerDb.ResolveFulfilledResult.OK,
                    db.resolveFulfilledTx("attempt-ok", "op-1", "admin", "ev"));
            assertEquals("FULFILLED", db.getPaymentAttempt("attempt-ok").orElseThrow().state());

            db.insertPaymentAttempt(paymentRow("attempt-biz", pid.toString(), "COIN_CLASSIC",
                    "CHARGE_CONFIRMED_PENDING_FULFILL", null, null));
            db.upsertSession(sessionRow(pid.toString(), "sess-b", 0L, "CLASSIC", "attempt-biz"));
            assertEquals(GachaLedgerDb.ResolveFulfilledResult.BUSINESS_EXISTS,
                    db.resolveFulfilledTx("attempt-biz", "op-1", "admin", "ev"));

            // Design 7.5 (P1-2): REFUND_UNKNOWN_FROZEN can never be released by mark-rejected.
            db.insertPaymentAttempt(paymentRow("attempt-rej", pid.toString(), "COIN_CLASSIC",
                    "REFUND_UNKNOWN_FROZEN", null, null));
            assertFalse(db.markRejectedTx("attempt-rej", "admin", "core proves no charge"));
            assertEquals("REFUND_UNKNOWN_FROZEN",
                    db.getPaymentAttempt("attempt-rej").orElseThrow().state());

            // Positive control: CHARGE_UNKNOWN_FROZEN with no refund history may be rejected.
            db.insertPaymentAttempt(paymentRow("attempt-rej-ok", pid.toString(), "COIN_CLASSIC",
                    "CHARGE_UNKNOWN_FROZEN", null, null));
            assertTrue(db.markRejectedTx("attempt-rej-ok", "admin", "core proves no charge"));
            assertEquals("CHARGE_REJECTED_DEFINITIVE",
                    db.getPaymentAttempt("attempt-rej-ok").orElseThrow().state());

            // Negative control: any started refund (history row) blocks the manual reject even
            // when the payment state itself would otherwise be releasable.
            db.insertPaymentAttempt(paymentRow("attempt-rej-hist", pid.toString(), "COIN_CLASSIC",
                    "CHARGE_UNKNOWN_FROZEN", null, null));
            long histNow = System.currentTimeMillis();
            db.insertRefundHistory(new GachaLedgerDb.RefundHistoryRow(
                    "attempt-rej-hist", 1L, "gacha-refund:hist-1", pid.toString(), 10000L,
                    "fugu_coin", "gacha_refund", "hash", 1L, "[]", "fp-hist", 1L, histNow));
            assertFalse(db.markRejectedTx("attempt-rej-hist", "admin", "core proves no charge"));
            assertEquals("CHARGE_UNKNOWN_FROZEN",
                    db.getPaymentAttempt("attempt-rej-hist").orElseThrow().state());

            db.insertPaymentAttempt(paymentRow("attempt-contra", pid.toString(), "COIN_CLASSIC",
                    "LEDGER_CONTRADICTION_FROZEN", null, null));
            assertFalse(db.markRejectedTx("attempt-contra", "admin", "ev"));

            String spinId = "spin-rel-1";
            db.insertSlotSpin(spinRow(spinId, pid.toString(), "PRE_HOLD", "STARTED",
                    "NOT_STARTED", "NOT_STARTED", "NOT_STARTED"));
            long now = System.currentTimeMillis();
            assertTrue(db.tryBeginWagerHold(new GachaLedgerDb.WagerHoldRow(
                    "slot-wager:" + spinId, null, spinId, pid.toString(), "2026-12-13", 10000L,
                    "SLOT", "WAGER_RESERVATION_FROZEN", now, now), 1_000_000L));
            assertTrue(db.releaseHoldTx("slot-wager:" + spinId, "admin", "core not held"));
            assertTrue(db.getWagerHoldByReservation("slot-wager:" + spinId).isEmpty());
            assertEquals("ADMIN_RESOLVED_RELEASED",
                    db.getSlotSpin(spinId).orElseThrow().state());

            db.insertSlotSpin(spinRow("spin-frozen", pid.toString(), "HOLD_SETTLE_UNKNOWN_FROZEN",
                    "HELD", "STARTED", "NOT_STARTED", "JACKPOT_UNKNOWN_FROZEN"));
            assertTrue(db.markSpinResolvedTx("spin-frozen", "admin", "core db checked"));
            var resolved = db.getSlotSpin("spin-frozen").orElseThrow();
            assertEquals("ADMIN_RESOLVED", resolved.state());
            assertEquals("ADMIN_RESOLVED", resolved.jackpotState());
        } finally {
            db.close();
        }
    }

    // ---- item 10: slot pity TX semantics ----

    @Test
    void slotPityTxBelowMinSlotLuckAnd35th(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            GachaDropPityService svc =
                    new GachaDropPityService(null, db, null, GachaDropPityPolicy.defaults());
            UUID pid = UUID.randomUUID();
            // Below minimum: naturals grant nothing, streak untouched.
            var below = svc.evaluateSlotTx(null, pid, "spin-below", false, false,
                    List.of("COMMON"), 5000L, 0);
            assertTrue(below.grantedRarities().isEmpty());
            assertEquals(0, db.getMissStreak(pid, GachaDropPitySource.SLOT));
            // SlotLuck: naturals only, streak untouched.
            var luck = svc.evaluateSlotTx(null, pid, "spin-luck", true, true,
                    List.of("COMMON"), 10000L, 0);
            assertEquals(List.of("COMMON"), luck.grantedRarities());
            assertEquals(0, db.getMissStreak(pid, GachaDropPitySource.SLOT));
            // 35th eligible spin fires pity.
            db.setMissStreak(pid, GachaDropPitySource.SLOT, 34, 0L);
            var hit = svc.evaluateSlotTx(null, pid, "spin-35", true, false,
                    List.of(), 10000L, 34);
            assertTrue(hit.pityTriggered());
            assertEquals(1, hit.grantedRarities().size());
            assertEquals(0, db.getMissStreak(pid, GachaDropPitySource.SLOT));
            // Streak snapshot mismatch rejects.
            UUID pid2 = UUID.randomUUID();
            db.setMissStreak(pid2, GachaDropPitySource.SLOT, 5, 0L);
            assertThrows(IllegalStateException.class,
                    () -> svc.evaluateSlotTx(null, pid2, "spin-mm", true, false,
                            List.of(), 10000L, 3));
            assertEquals(5, db.getMissStreak(pid2, GachaDropPitySource.SLOT));
        } finally {
            db.close();
        }
    }

    // ---- item 10: casino.db frozen pool contribution + TRANSFERRED marking ----

    @Test
    void roundRecordUsesFrozenPoolContribution(@TempDir Path dir) throws Exception {
        CasinoStatsStore store = CasinoStatsStore.open(
                new File(dir.toFile(), "casino.db"), log(), 50_000_000L, 1000);
        try {
            UUID player = UUID.randomUUID();
            // Frozen contrib 777 differs from the recomputed 1000 (10% of 10000 loss).
            var snap = new RoundStatsSnapshot(player.toString(), 10000L, 0L, false, 777L);
            assertEquals(CasinoStatsStore.RoundRecordResult.RECORDED,
                    store.recordRoundBySpinId("spin-frozen-contrib", snap));
            assertEquals(777L, store.getJackpotPoolMinor());
            assertEquals(CasinoStatsStore.RoundRecordResult.ALREADY_RECORDED,
                    store.recordRoundBySpinId("spin-frozen-contrib", snap));
            assertEquals(777L, store.getJackpotPoolMinor());
            assertEquals(1, store.getStats(player).gamesPlayed());

            store.recordRound(player, 1000000L, 0L, false); // pool += 100000
            var claim = store.claimJackpotBySpinId("spin-jp-x", player, 2500, 10000L);
            assertEquals(CasinoStatsStore.JackpotClaimResult.CLAIMED, claim.state());
            assertTrue(store.markJackpotClaimTransferred("spin-jp-x", "op-jp-1"));
            var rec = store.getJackpotClaim("spin-jp-x").orElseThrow();
            assertEquals("TRANSFERRED", rec.state());
            assertEquals("op-jp-1", rec.opId());
        } finally {
            store.close();
        }
    }

    // ---- item 16: wire decode core validation ----

    @Test
    void snapshotDecodeRejectsOutOfRangeCore() {
        var badThreshold = new GachaWireCodec.GachaSnapshot(
                false, 1, 0, 0, 2, 10000, 10000, 0, 0, 0, 5, 0,
                false, false, List.of(), "COMMON", "IDLE", "COMMON",
                false, false, false, List.of(), List.of(), false, 1, 2, 3, "");
        assertThrows(IllegalArgumentException.class,
                () -> GachaWireCodec.decodeSnapshotS2C(GachaWireCodec.encodeSnapshotS2C(badThreshold)));
        var badReroll = new GachaWireCodec.GachaSnapshot(
                false, 1, 0, 0, 2, 10000, 10000, 0, 50, 0, 5, 0,
                false, false, List.of(), "COMMON", "IDLE", "COMMON",
                false, false, false, List.of(), List.of(), false, -5, 2, 3, "");
        assertThrows(IllegalArgumentException.class,
                () -> GachaWireCodec.decodeSnapshotS2C(GachaWireCodec.encodeSnapshotS2C(badReroll)));
    }

    // ---- item 16: broken config YAML fails closed untouched ----

    @Test
    void brokenConfigYamlFailsClosedUntouched(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("config.yml");
        String broken = "pity-threshold: [unclosed\n  bad: : :\n";
        Files.writeString(config, broken);
        var result = GachaConfigMigration.migrateFile(config.toFile(), false);
        assertTrue(result.isFailClosed());
        assertEquals(broken, Files.readString(config));
    }

    // ---- item 15/16: ticket candidate namespace scan + marker top-level only ----

    private static ItemStack fakeStackWithKeys(Set<NamespacedKey> keys) {
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                B248Phase3FixTest.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKeys" -> new HashSet<>(keys);
                    case "has" -> keys.contains(args[0]);
                    case "get" -> null;
                    default -> null;
                });
        ItemMeta meta = (ItemMeta) Proxy.newProxyInstance(
                B248Phase3FixTest.class.getClassLoader(),
                new Class<?>[] {ItemMeta.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPersistentDataContainer" -> pdc;
                    default -> false;
                });
        return new ItemStack() {
            @Override
            public Material getType() {
                return Material.PAPER;
            }

            @Override
            public boolean hasItemMeta() {
                return true;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }
        };
    }

    @Test
    void ticketCandidateScansTicketLikeKeysInBothNamespaces() {
        var fugugachaKey = fakeStackWithKeys(Set.of(
                new NamespacedKey("fugugacha", "gacha_ticket_state")));
        assertTrue(GachaTicketPdc.isTicketCandidate(fugugachaKey));
        var fuguKey = fakeStackWithKeys(Set.of(
                new NamespacedKey("fugu", "custom_gacha_ticket_flag")));
        assertTrue(GachaTicketPdc.isTicketCandidate(fuguKey));
        var other = fakeStackWithKeys(Set.of(
                new NamespacedKey("fugu", "something_else")));
        assertFalse(GachaTicketPdc.isTicketCandidate(other));
    }

    @Test
    void markerExtractionIsTopLevelOnly() {
        var top = new SlotFingerprintSpec.CompoundVal(Map.of(
                "BukkitValues", new SlotFingerprintSpec.CompoundVal(Map.of(
                        PlayerdataNbtVerifier.MARKER_PDC_KEY,
                        new SlotFingerprintSpec.StringVal("op-1:consume")))));
        assertEquals("op-1:consume", PlayerdataNbtVerifier.extractMarker(top));
        var nested = new SlotFingerprintSpec.CompoundVal(Map.of(
                "Inventory", new SlotFingerprintSpec.CompoundVal(Map.of(
                        "BukkitValues", new SlotFingerprintSpec.CompoundVal(Map.of(
                                PlayerdataNbtVerifier.MARKER_PDC_KEY,
                                new SlotFingerprintSpec.StringVal("nested:consume")))))));
        assertEquals("", PlayerdataNbtVerifier.extractMarker(nested));
    }

    // ---- item 14: chest world policy ----

    @Test
    void chestWorldAllowlistSemantics() {
        var defaults = GachaDropPityPolicy.defaults();
        assertTrue(defaults.chestWorldAllowed("world"));
        assertFalse(defaults.chestWorldAllowed("fugu_raid_1"));
        assertFalse(defaults.chestWorldAllowed("world2"));
        var empty = new GachaDropPityPolicy(
                true, true, true, true, false, true, true,
                10, 10, 10, 35, 0L, List.of());
        assertFalse(empty.chestWorldAllowed("world"));
        var raidListed = new GachaDropPityPolicy(
                true, true, true, true, false, true, true,
                10, 10, 10, 35, 0L, List.of("fugu_hunt_2", "world"));
        assertFalse(raidListed.chestWorldAllowed("fugu_hunt_2"));
        assertTrue(raidListed.chestWorldAllowed("world"));
    }

    // ---- item 4: session store ledger roundtrip ----

    @Test
    void sessionStoreLedgerRoundtrip(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            GachaSessionStore store = new GachaSessionStore(
                    dir.resolve("data").toFile(), log(), session -> null);
            store.bindLedger(db);
            var session = new GachaSessionStore.Session(
                    pid, "COMMON", 3, false, false, "COAL", "unbreaking", "unbreaking", null,
                    1700000000000L, true, false, false,
                    "sess-rt", "COMPANION", 3L, false);
            store.put(session);
            var row = db.getSessionByPlayer(pid.toString()).orElseThrow();
            assertEquals("sess-rt", row.sessionId());
            assertEquals("COMPANION", row.origin());
            assertEquals(3L, row.version());
            assertFalse(row.legacyLocked());
            assertNotNull(store.get(pid));
            store.take(pid);
            assertTrue(db.getSessionByPlayer(pid.toString()).isEmpty());
        } finally {
            db.close();
        }
    }

    // ---- R2 P1-1: startup 3d casino-claim -> jackpot_state mapping ----

    @Test
    void startupRecoveryMapsCasinoJackpotStates(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pidClaimed = UUID.randomUUID();
            UUID pidTransferred = UUID.randomUUID();
            UUID pidMissing = UUID.randomUUID();
            db.insertSlotSpin(settledJackpotSpinRow("spin-map-claimed", pidClaimed.toString(), "STARTED"));
            db.insertSlotSpin(settledJackpotSpinRow("spin-map-transferred", pidTransferred.toString(), "STARTED"));
            db.insertSlotSpin(settledJackpotSpinRow("spin-map-missing", pidMissing.toString(), "STARTED"));
            // Direct correspondence-table checks (design 5.4).
            assertEquals("JACKPOT_UNKNOWN_FROZEN", GachaLedgerDb.mapCasinoJackpotClaimState("CLAIMED"));
            assertEquals("COMMITTED", GachaLedgerDb.mapCasinoJackpotClaimState("TRANSFERRED"));
            assertEquals("SKIPPED_BELOW_MIN", GachaLedgerDb.mapCasinoJackpotClaimState("SKIPPED_BELOW_MIN"));
            assertEquals("REFUNDED", GachaLedgerDb.mapCasinoJackpotClaimState("REFUNDED"));
            assertEquals("JACKPOT_UNKNOWN_FROZEN", GachaLedgerDb.mapCasinoJackpotClaimState("CONFLICT"));
            assertEquals("JACKPOT_UNKNOWN_FROZEN", GachaLedgerDb.mapCasinoJackpotClaimState(null));
            // Hook returns RAW casino.db states (pre-fix plugin behaviour): the ledger must map.
            GachaLedgerDb.RecoveryHooks hooks =
                    new GachaLedgerDb.RecoveryHooks() {
                        @Override
                        public GachaLedgerDb.JackpotReconcileResult reconcileJackpot(
                                String spinId, GachaLedgerDb.SlotSpinRow row) {
                            return switch (spinId) {
                                case "spin-map-claimed" ->
                                        new GachaLedgerDb.JackpotReconcileResult("CLAIMED", null, 50000L);
                                case "spin-map-transferred" ->
                                        new GachaLedgerDb.JackpotReconcileResult("TRANSFERRED", "op-t", 50000L);
                                default -> GachaLedgerDb.JackpotReconcileResult.unknownFrozen();
                            };
                        }
                    };
            db.runStartupRecovery(hooks);
            assertEquals("JACKPOT_UNKNOWN_FROZEN",
                    db.getSlotSpin("spin-map-claimed").orElseThrow().jackpotState());
            assertEquals("COMMITTED",
                    db.getSlotSpin("spin-map-transferred").orElseThrow().jackpotState());
            assertEquals("JACKPOT_UNKNOWN_FROZEN",
                    db.getSlotSpin("spin-map-missing").orElseThrow().jackpotState());
            // State-set consistency: frozen blocks, committed does not, admin resolve unblocks.
            assertTrue(db.hasUnresolvedSlotSpin(pidClaimed));
            assertFalse(db.hasUnresolvedSlotSpin(pidTransferred));
            assertTrue(db.markSpinResolvedTx("spin-map-claimed", "admin", "casino claim checked"));
            assertEquals("ADMIN_RESOLVED",
                    db.getSlotSpin("spin-map-claimed").orElseThrow().jackpotState());
            assertFalse(db.hasUnresolvedSlotSpin(pidClaimed) && "JACKPOT_UNKNOWN_FROZEN".equals(
                    db.getSlotSpin("spin-map-claimed").orElseThrow().jackpotState()));
            // ExportTool consistency: frozen (missing) and ADMIN_RESOLVED (claimed) spins are
            // both disallowed for downgrade export; only the COMMITTED spin is allowed.
            long disallowed =
                    db.inTransaction(conn -> GachaLedgerExportTool.countDisallowedSlotSpins(conn));
            assertEquals(2L, disallowed);
        } finally {
            db.close();
        }
    }

    // ---- R2 P1-3: delivery owner column (SLOT offline + CONFIRM_SESSION after delete) ----

    @Test
    void slotAndConfirmSessionDeliveriesResolveDirectOwner(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            long now = System.currentTimeMillis();
            db.insertSlotSpin(spinRow("spin-del-1", pid.toString(), "SETTLED_TICKET_EVALUATED",
                    "HELD", "COMMITTED", "COMMITTED", "NOT_STARTED"));
            // SLOT ticket: parent = spinId, payment = null (invisible offline before the fix).
            db.insertDeliveryEntitlement(new GachaLedgerDb.DeliveryEntitlementRow(
                    "del-slot", "spin-del-1:1", "spin-del-1", null, pid.toString(),
                    "SLOT", "spin-del-1", false,
                    3, 0, 3, 0, 0, null, 0L, null, null, null, null, null, null, null,
                    new byte[] {1}, "PENDING_DELIVERY", "", now, now));
            assertTrue(db.listPendingDeliveries(pid.toString()).stream()
                    .anyMatch(d -> d.deliveryId().equals("del-slot")));
            assertEquals(pid.toString(),
                    db.getDeliveryEntitlement("del-slot").orElseThrow().playerUuid());
            assertEquals(pid, db.resolveDeliveryOwnerUuid("del-slot").orElseThrow());

            // CONFIRM_SESSION: session row is deleted by confirm; owner must still resolve.
            db.upsertSession(sessionRow(pid.toString(), "sess-del-1", 0L, "COMPANION", null));
            db.insertDeliveryEntitlement(new GachaLedgerDb.DeliveryEntitlementRow(
                    "del-conf", "confirm:sess-del-1", null, null, pid.toString(),
                    "SESSION", "sess-del-1", false,
                    1, 0, 1, 0, 0, null, 0L, null, null, null, null, null, null, null,
                    new byte[] {2}, "PENDING_DELIVERY", "", now, now));
            assertTrue(db.deleteSession(pid.toString()));
            assertTrue(db.listPendingDeliveries(pid.toString()).stream()
                    .anyMatch(d -> d.deliveryId().equals("del-conf")));
            assertEquals(pid, db.resolveDeliveryOwnerUuid("del-conf").orElseThrow());

            // Legacy fallback: owner column empty at insert (spin row appears afterwards);
            // listing/resolution must fall back to the indirect slot-spin parent linkage.
            UUID pid2 = UUID.randomUUID();
            db.insertDeliveryEntitlement(new GachaLedgerDb.DeliveryEntitlementRow(
                    "del-legacy", "spin-legacy:1", "spin-legacy", null,
                    "SLOT", "spin-legacy", false,
                    3, 0, 3, 0, 0, null, 0L, null, null, null, null, null, null, null,
                    new byte[] {3}, "PENDING_DELIVERY", "", now, now));
            assertEquals("", db.getDeliveryEntitlement("del-legacy").orElseThrow().playerUuid());
            db.insertSlotSpin(spinRow("spin-legacy", pid2.toString(), "SETTLED_TICKET_EVALUATED",
                    "HELD", "COMMITTED", "COMMITTED", "NOT_STARTED"));
            assertTrue(db.listPendingDeliveries(pid2.toString()).stream()
                    .anyMatch(d -> d.deliveryId().equals("del-legacy")));
            assertEquals(pid2, db.resolveDeliveryOwnerUuid("del-legacy").orElseThrow());
        } finally {
            db.close();
        }
    }

    // ---- R2 P2-5: zero-cost single-TX completion ----

    @Test
    void zeroCostSingleTxCommitsPaymentCompanionAndBusiness(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            long now = System.currentTimeMillis();
            var pay = zeroPaymentRow("attempt-zero", pid.toString(), "COIN_COMPANION_NEW", "sess-zero");
            var companion = new GachaLedgerDb.CompanionRequestRow(
                    pid.toString(), "req-zero-1", 1L, 1L, "PULL_COIN", "fp",
                    pay.chargeIdemKey(), "PENDING", "", now, now);
            var session = sessionRow(pid.toString(), "sess-zero", 0L, "COMPANION", "attempt-zero");
            var fulfillment = new GachaLedgerDb.PaymentFulfillment(
                    "attempt-zero", session, null, null, null, pid, "COMMON", 1, null, List.of());
            assertTrue(db.insertZeroCostPaymentTx(pay, companion, fulfillment));
            assertEquals("FULFILLED_ZERO_COST",
                    db.getPaymentAttempt("attempt-zero").orElseThrow().state());
            assertTrue(db.getSessionByPlayer(pid.toString()).isPresent());
            assertEquals("OK", db.getCompanionRequest(pid.toString(), "req-zero-1")
                    .orElseThrow().ackStatus());

            // All-or-nothing: a business-guard failure (ticket-shop cap) must persist NOTHING.
            UUID pid2 = UUID.randomUUID();
            var pay2 = zeroPaymentRow("attempt-zero-2", pid2.toString(), "TICKET_BUY", null);
            var companion2 = new GachaLedgerDb.CompanionRequestRow(
                    pid2.toString(), "req-zero-2", 1L, 1L, "BUY_TICKET", "fp",
                    pay2.chargeIdemKey(), "PENDING", "", now, now);
            var shopIdentity = new GachaLedgerDb.TicketShopDailyRow(
                    pid2.toString(), "2026-12-13", 0, "attempt-zero-2", now);
            var badFulfillment = new GachaLedgerDb.PaymentFulfillment(
                    "attempt-zero-2", sessionRow(pid2.toString(), "sess-zero-2", 0L, "COMPANION", null),
                    null, null, null, null, null, null, shopIdentity, List.of(), 99, 5);
            assertFalse(db.insertZeroCostPaymentTx(pay2, companion2, badFulfillment));
            assertTrue(db.getPaymentAttempt("attempt-zero-2").isEmpty());
            assertTrue(db.getSessionByPlayer(pid2.toString()).isEmpty());
            assertTrue(db.getCompanionRequest(pid2.toString(), "req-zero-2").isEmpty());
            assertEquals(0, db.getTicketShopBought(pid2.toString(), "2026-12-13"));
        } finally {
            db.close();
        }
    }

    // ---- R2 P2-6: ticket_shop_daily increment + cap inside the fulfillment TX ----

    @Test
    void ticketShopDailyIncrementAndCapInsideTx(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            long now = System.currentTimeMillis();
            db.upsertTicketShopDaily(new GachaLedgerDb.TicketShopDailyRow(
                    pid.toString(), "2026-12-13", 8, "prev-attempt", now));
            db.insertPaymentAttempt(paymentRow("attempt-shopcap", pid.toString(), "TICKET_BUY",
                    "CHARGE_CONFIRMED_PENDING_FULFILL", null, null));
            var identity = new GachaLedgerDb.TicketShopDailyRow(
                    pid.toString(), "2026-12-13", 0, "attempt-shopcap", now);
            // 8 + 3 > cap 10 inside TX: rejected, nothing changes (absolute-value bug guard).
            assertFalse(db.fulfillPaymentAttemptTx(new GachaLedgerDb.PaymentFulfillment(
                    "attempt-shopcap", null, null, null, null, null, null, null,
                    identity, List.of(), 3, 10)));
            assertEquals(8, db.getTicketShopBought(pid.toString(), "2026-12-13"));
            assertEquals("CHARGE_CONFIRMED_PENDING_FULFILL",
                    db.getPaymentAttempt("attempt-shopcap").orElseThrow().state());
            // 8 + 2 <= cap 10: TX-internal addition lands exactly on the cap.
            assertTrue(db.fulfillPaymentAttemptTx(new GachaLedgerDb.PaymentFulfillment(
                    "attempt-shopcap", null, null, null, null, null, null, null,
                    identity, List.of(), 2, 10)));
            assertEquals(10, db.getTicketShopBought(pid.toString(), "2026-12-13"));
            assertEquals("FULFILLED",
                    db.getPaymentAttempt("attempt-shopcap").orElseThrow().state());
        } finally {
            db.close();
        }
    }

    // ---- R2 P2-4: leg-5 casino-first ordering gate ----

    @Test
    void jackpotLeg5CommitsCasinoBeforeLedger(@TempDir Path dir) throws Exception {
        CasinoStatsStore store = CasinoStatsStore.open(
                new File(dir.toFile(), "casino.db"), log(), 50_000_000L, 1000);
        try {
            UUID pid = UUID.randomUUID();
            store.recordRound(pid, 1000000L, 0L, false); // pool += 100000 (10% contrib)
            assertEquals(CasinoStatsStore.JackpotClaimResult.CLAIMED,
                    store.claimJackpotBySpinId("spin-leg5", pid, 2500, 10000L).state());
            // Casino failure (unknown spin): ledger callback must NOT run -> never COMMITTED.
            boolean[] ran = {false};
            assertFalse(SlotService.commitJackpotToCasinoFirst(
                    store, "spin-missing", "op-x", pid, 12345L, () -> ran[0] = true));
            assertFalse(ran[0]);
            // Success: inside the callback casino.db is already TRANSFERRED (order proof).
            String[] stateInside = {null};
            assertTrue(SlotService.commitJackpotToCasinoFirst(
                    store, "spin-leg5", "op-leg5", pid, 99999L,
                    () -> {
                        ran[0] = true;
                        stateInside[0] = store.getJackpotClaim("spin-leg5").orElseThrow().state();
                    }));
            assertTrue(ran[0]);
            assertEquals("TRANSFERRED", stateInside[0]);
            assertEquals("TRANSFERRED", store.getJackpotClaim("spin-leg5").orElseThrow().state());
            assertEquals(99999L, store.getStats(pid).bestPayoutMinor());
        } finally {
            store.close();
        }
    }

    // ---- R2 P2-8: export step-5 resume + archive SHA verification ----

    @Test
    void exportResumeStep5CompletesWhenArchiveShaMatches(@TempDir Path dir) throws Exception {
        Path pluginDir = stageExportResumeFixture(dir.resolve("ok"), false);
        assertEquals(GachaLedgerExportTool.EXIT_OK,
                GachaLedgerExportTool.run(pluginDir, false,
                        GachaLedgerExportTool.defaultItemBytesDecoder()));
        assertTrue(Files.isRegularFile(pluginDir.resolve("pity.yml")));
        var current = GachaLedgerTransitionManifest.loadCurrent(pluginDir).orElseThrow();
        assertEquals(GachaLedgerTransitionManifest.STATUS_EXPORTED_FOR_DOWNGRADE, current.status());
        assertEquals(7L, current.transitionEpoch());
    }

    @Test
    void exportResumeStep5RejectsTamperedArchive(@TempDir Path dir) throws Exception {
        Path pluginDir = stageExportResumeFixture(dir.resolve("tampered"), true);
        assertEquals(GachaLedgerExportTool.EXIT_FAIL_CLOSED,
                GachaLedgerExportTool.run(pluginDir, false,
                        GachaLedgerExportTool.defaultItemBytesDecoder()));
        // Nothing was placed live and no current manifest was confirmed.
        assertFalse(Files.isRegularFile(pluginDir.resolve("pity.yml")));
        assertTrue(GachaLedgerTransitionManifest.loadCurrent(pluginDir).isEmpty());
    }

    /** Waiting generation + archived DB, live DB absent (step-5 crash residue). Epoch fixed 7. */
    private static Path stageExportResumeFixture(Path pluginDir, boolean tamperArchive)
            throws Exception {
        Files.createDirectories(pluginDir);
        long epoch = 7L;
        Path waiting = pluginDir.resolve("ledger-export-waiting-" + epoch);
        Files.createDirectories(waiting);
        Map<String, String> yamlSha = new java.util.LinkedHashMap<>();
        for (String name : GachaLedgerTransitionManifest.LEGACY_YAML_FILES) {
            Path file = waiting.resolve(name);
            Files.writeString(file, "exported-" + name + "\n");
            yamlSha.put(name, GachaLedgerTransitionManifest.sha256Hex(file));
        }
        Path archived = pluginDir.resolve("gacha-ledger.db.epoch" + epoch + ".archived");
        Files.writeString(archived, "archived-db-bytes-v1");
        String archivedSha = GachaLedgerTransitionManifest.sha256Hex(archived);
        if (tamperArchive) {
            Files.writeString(archived, "archived-db-bytes-TAMPERED");
        }
        var evidence = Map.of("gacha-ledger.db.sha256", archivedSha);
        var pending = new GachaLedgerTransitionManifest.Manifest(
                GachaLedgerTransitionManifest.STATUS_EXPORT_PENDING, epoch,
                System.currentTimeMillis(), yamlSha, evidence);
        GachaLedgerTransitionManifest.writeAtomic(
                waiting.resolve("ledger-transition-manifest.pending.json"), pending);
        assertFalse(Files.isRegularFile(pluginDir.resolve("gacha-ledger.db")));
        return pluginDir;
    }

    // ---- Gate 3 real-device legacy YAML: pending "{}" husk + nested chest claims ----

    private static final String SLOT2_PLAYER = "9091e7a4-c1ca-44df-b9eb-88a4fff28da7";
    private static final String SLOT2_WORLD = "038478c4-c366-44fe-936a-0649cf3e2f63";

    private static boolean passesPriority1(Path dir, String name) {
        return new GachaLedgerYamlMigration(log()).passesPriority1(dir.resolve(name).toFile());
    }

    private static String slot2NestedChestClaims() {
        return SLOT2_PLAYER + ":\n"
                + "  " + SLOT2_WORLD + ":\n"
                + "    '-2448':\n"
                + "      '154':\n"
                + "        '-5069': true\n";
    }

    private static String slot2FlatChestClaims() {
        return "claims:\n"
                + "  " + SLOT2_PLAYER + "_" + SLOT2_WORLD + "_42388_93_233084: true\n";
    }

    @Test
    void pendingEmptySectionHuskPassesButBogusKeysRejected(@TempDir Path dir) throws Exception {
        // Exact slot-2 shape: GachaPendingStore leaves "<uuid>: {}" after full delivery.
        Files.writeString(dir.resolve("pending-prizes.yml"), SLOT2_PLAYER + ": {}\n");
        assertTrue(passesPriority1(dir, "pending-prizes.yml"));
        // Non-empty unexpected key still fails closed.
        Files.writeString(dir.resolve("pending-prizes.yml"), SLOT2_PLAYER + ":\n  bogus: 123\n");
        assertFalse(passesPriority1(dir, "pending-prizes.yml"));
        // Non-ItemStack pending entry still fails closed.
        Files.writeString(
                dir.resolve("pending-prizes.yml"),
                SLOT2_PLAYER + ":\n  items:\n    - not-an-itemstack\n");
        assertFalse(passesPriority1(dir, "pending-prizes.yml"));
        // Non-UUID top-level key still fails closed.
        Files.writeString(dir.resolve("pending-prizes.yml"), "not-a-uuid: {}\n");
        assertFalse(passesPriority1(dir, "pending-prizes.yml"));
    }

    @Test
    void chestClaimsNestedAndFlatBothPassButBadCoordsRejected(@TempDir Path dir) throws Exception {
        String nested = slot2NestedChestClaims();
        String flat = slot2FlatChestClaims();
        Files.writeString(dir.resolve("chest-claims.yml"), nested + flat);
        assertTrue(passesPriority1(dir, "chest-claims.yml"));
        Files.writeString(dir.resolve("chest-claims.yml"), nested);
        assertTrue(passesPriority1(dir, "chest-claims.yml"));
        Files.writeString(dir.resolve("chest-claims.yml"), flat);
        assertTrue(passesPriority1(dir, "chest-claims.yml"));
        // Bad (non-integer) nested coordinate still fails closed.
        Files.writeString(
                dir.resolve("chest-claims.yml"),
                SLOT2_PLAYER + ":\n  " + SLOT2_WORLD + ":\n    'abc':\n      '1':\n        '2': true\n");
        assertFalse(passesPriority1(dir, "chest-claims.yml"));
        // Non-boolean nested leaf still fails closed.
        Files.writeString(
                dir.resolve("chest-claims.yml"),
                SLOT2_PLAYER + ":\n  " + SLOT2_WORLD
                        + ":\n    '1':\n      '2':\n        '3': 'not-a-bool'\n");
        assertFalse(passesPriority1(dir, "chest-claims.yml"));
        // Non-UUID nested world key still fails closed.
        Files.writeString(
                dir.resolve("chest-claims.yml"),
                SLOT2_PLAYER + ":\n  not-a-world:\n    '1':\n      '2':\n        '3': true\n");
        assertFalse(passesPriority1(dir, "chest-claims.yml"));
        // Empty nested branch (rollback husk) carries no claims and passes.
        Files.writeString(
                dir.resolve("chest-claims.yml"),
                SLOT2_PLAYER + ":\n  " + SLOT2_WORLD + ":\n    '1': {}\n");
        assertTrue(passesPriority1(dir, "chest-claims.yml"));
    }

    @Test
    void slot2LegacyYamlMigratesHuskAndBothChestClaimShapes(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("pending-prizes.yml"), SLOT2_PLAYER + ": {}\n");
        Files.writeString(
                dir.resolve("chest-claims.yml"), slot2NestedChestClaims() + slot2FlatChestClaims());
        GachaLedgerYamlMigration migration = new GachaLedgerYamlMigration(log());
        GachaLedgerDb db = new GachaLedgerDb(dir, log());
        try {
            var result = db.startupInitialize(migration.probe(dir), migration.callback(), false);
            assertEquals(GachaLedgerDb.StartupStep.STEP3_YAML_MIGRATED, result.step());
            // Nested-form claim migrated.
            assertTrue(db.hasChestClaim(
                    UUID.fromString(SLOT2_PLAYER), UUID.fromString(SLOT2_WORLD), -2448, 154, -5069));
            // Flat "claims:" claim migrated.
            assertTrue(db.hasChestClaim(
                    UUID.fromString(SLOT2_PLAYER), UUID.fromString(SLOT2_WORLD), 42388, 93, 233084));
            // Legacy files renamed aside after the committed migration; DB exists.
            assertTrue(Files.isRegularFile(dir.resolve("pending-prizes.yml.epoch1.migrated.bak")));
            assertTrue(Files.isRegularFile(dir.resolve("chest-claims.yml.epoch1.migrated.bak")));
            assertTrue(Files.isRegularFile(dir.resolve(GachaLedgerDb.DB_FILE_NAME)));
        } finally {
            db.close();
        }
    }

    @Test
    void otherLegacyFilesAcceptEmptyHusksButRejectIncomplete(@TempDir Path dir) throws Exception {
        String uuid = SLOT2_PLAYER;
        Files.writeString(dir.resolve("pity.yml"), uuid + ": {}\n");
        assertTrue(passesPriority1(dir, "pity.yml"));
        Files.writeString(dir.resolve("ticket-shop.yml"), uuid + ": {}\n");
        assertTrue(passesPriority1(dir, "ticket-shop.yml"));
        Files.writeString(dir.resolve("sessions.yml"), uuid + ": {}\n");
        assertTrue(passesPriority1(dir, "sessions.yml"));
        // Non-empty but incomplete session still fails closed.
        Files.writeString(dir.resolve("sessions.yml"), uuid + ":\n  ticketRarity: COMMON\n");
        assertFalse(passesPriority1(dir, "sessions.yml"));
        Files.writeString(dir.resolve("gokujo-wins.yml"), "claims: {}\n");
        assertTrue(passesPriority1(dir, "gokujo-wins.yml"));
        Files.writeString(dir.resolve("gokujo-wins.yml"), "claims:\n  abc12345: {}\n");
        assertTrue(passesPriority1(dir, "gokujo-wins.yml"));
        // Non-empty gokujo claim missing prize fields still fails closed.
        Files.writeString(
                dir.resolve("gokujo-wins.yml"), "claims:\n  abc12345:\n    playerId: " + uuid + "\n");
        assertFalse(passesPriority1(dir, "gokujo-wins.yml"));
        Files.writeString(dir.resolve("casino-wagers.yml"), "pending:\n  op-1: {}\n");
        assertTrue(passesPriority1(dir, "casino-wagers.yml"));
        // Non-empty casino pending row missing amount/day still fails closed.
        Files.writeString(
                dir.resolve("casino-wagers.yml"), "pending:\n  op-1:\n    player: " + uuid + "\n");
        assertFalse(passesPriority1(dir, "casino-wagers.yml"));
    }

    @Test
    void emptyHuskSectionsMigrateAsAbsent(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("sessions.yml"), SLOT2_PLAYER + ": {}\n");
        Files.writeString(
                dir.resolve("gokujo-wins.yml"),
                "claims:\n"
                        + "  abc12345: {}\n"
                        + "  def67890:\n"
                        + "    playerId: " + SLOT2_PLAYER + "\n"
                        + "    playerName: tester\n"
                        + "    prizeId: prize-1\n"
                        + "    prizeLabel: Prize One\n"
                        + "    createdAtMs: 1700000000000\n");
        Files.writeString(dir.resolve("casino-wagers.yml"), "pending:\n  op-1: {}\n");
        GachaLedgerYamlMigration migration = new GachaLedgerYamlMigration(log());
        GachaLedgerDb db = new GachaLedgerDb(dir, log());
        try {
            var result = db.startupInitialize(migration.probe(dir), migration.callback(), false);
            assertEquals(GachaLedgerDb.StartupStep.STEP3_YAML_MIGRATED, result.step());
            // Empty husks insert no bogus rows; the real gokujo claim migrates exactly once.
            assertTrue(db.getSessionByPlayer(SLOT2_PLAYER).isEmpty());
            assertEquals(1, db.listGokujoWins().size());
            assertEquals("def67890", db.listGokujoWins().get(0).claimId());
            assertEquals(1700000000000L, db.listGokujoWins().get(0).createdAtMs());
        } finally {
            db.close();
        }
    }

    @Test
    void priority1FailureNamesFileInWarningAndException(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("pending-prizes.yml"), "not-a-uuid: {}\n");
        Logger warnLogger = Logger.getLogger("b248-phase3-yaml-failure");
        List<String> messages = new ArrayList<>();
        Handler handler =
                new Handler() {
                    @Override
                    public void publish(LogRecord record) {
                        messages.add(record.getMessage());
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                };
        handler.setLevel(Level.ALL);
        warnLogger.addHandler(handler);
        warnLogger.setLevel(Level.ALL);
        try {
            GachaLedgerYamlMigration migration = new GachaLedgerYamlMigration(warnLogger);
            GachaLedgerDb db = new GachaLedgerDb(dir, warnLogger);
            var ex =
                    assertThrows(
                            GachaLedgerDb.StartupFailClosedException.class,
                            () ->
                                    db.startupInitialize(
                                            migration.probe(dir), migration.callback(), false));
            assertTrue(ex.getMessage().contains("pending-prizes.yml"), ex.getMessage());
            assertFalse(Files.exists(dir.resolve(GachaLedgerDb.DB_FILE_NAME)));
            assertTrue(
                    messages.stream()
                            .anyMatch(
                                    m -> m.contains("pending-prizes.yml") && m.contains("reason")),
                    messages.toString());
        } finally {
            warnLogger.removeHandler(handler);
        }
    }

    // ---- drop-pity boolean reads must honour JAR defaults (real-device regression) ----

    @Test
    void dropPityFromConfigHonoursBundledDefaults() throws Exception {
        YamlConfiguration defaults;
        try (InputStream in = Objects.requireNonNull(
                        B248Phase3FixTest.class.getResourceAsStream("/config.yml"),
                        "bundled /config.yml on test classpath");
                InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            defaults = YamlConfiguration.loadConfiguration(reader);
        }
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.setDefaults(defaults);
        // Server config omits drop-pity entirely (existing prod/slot-2 config.yml): the bundled
        // cast-net-enabled=true must win over the fail-closed fallback false (2-arg getBoolean
        // would ignore defaults and return the fallback), while chest stays disabled.
        assertTrue(GachaDropPityPolicy.fromConfig(cfg).castNetEnabled());
        assertFalse(GachaDropPityPolicy.fromConfig(cfg).chestEnabled());
        // An explicit server value overrides the bundled default.
        cfg.set("drop-pity.fishing.cast-net-enabled", false);
        assertFalse(GachaDropPityPolicy.fromConfig(cfg).castNetEnabled());
    }

    @Test
    void dropPityFromConfigWithoutDefaultsStaysFailClosed() {
        // No defaults attached: cast-net falls back to false (fail-closed), like defaults().
        assertFalse(GachaDropPityPolicy.fromConfig(new YamlConfiguration()).castNetEnabled());
        assertFalse(GachaDropPityPolicy.defaults().castNetEnabled());
    }

    // ---- Gate 3 P0 regression: SPIN lock must be released on every terminal path ----

    private static SlotService.PendingSpin pendingSpin(UUID pid, String spinId) {
        return new SlotService.PendingSpin(
                pid,
                10_000L,
                new OperationId("hold-" + spinId),
                SlotMath.roll(10_000L),
                null,
                false,
                spinId,
                "slot-wager:" + spinId,
                null);
    }

    @Test
    void finishPendingReleasesSpinLockOnNormalCompletion() {
        SlotService service = new SlotService();
        UUID pid = UUID.randomUUID();
        assertFalse(service.isSpinInFlight(pid));
        assertTrue(service.tryAcquireLock(pid, "SPIN"));
        assertTrue(service.isSpinInFlight(pid));
        // While in flight, a second spin cannot acquire the lock.
        assertFalse(service.tryAcquireLock(pid, "SPIN"));
        var pending = pendingSpin(pid, "spin-normal-1");
        assertNull(service.registerPending(pending));
        // Normal completion (presentLedgerSettled) funnels through finishPending.
        assertTrue(service.finishPending(pending));
        assertFalse(service.isSpinInFlight(pid));
        assertFalse(service.isSpinning(pid));
        // Second consecutive spin can acquire the lock again.
        assertTrue(service.tryAcquireLock(pid, "SPIN"));
        service.releaseLock(pid, "SPIN");
    }

    @Test
    void finishPendingReleasesSpinLockOnFailurePath() {
        SlotService service = new SlotService();
        UUID pid = UUID.randomUUID();
        // Failure terminal paths (leg2/leg3/leg4 freeze, generation abort, runOnMain
        // delivery failure) all funnel through finishPending with the pending registered.
        assertTrue(service.tryAcquireLock(pid, "SPIN"));
        var pending = pendingSpin(pid, "spin-failure-1");
        assertNull(service.registerPending(pending));
        assertTrue(service.finishPending(pending));
        assertFalse(service.isSpinInFlight(pid));
        assertTrue(service.tryAcquireLock(pid, "SPIN"));
        service.releaseLock(pid, "SPIN");

        // Pre-pending failure (hold failure / session conflict in afterHoldLedger, where no
        // PendingSpin exists yet) releases the lock-only entry directly.
        assertTrue(service.tryAcquireLock(pid, "SPIN"));
        assertTrue(service.isSpinInFlight(pid));
        service.releaseLock(pid, "SPIN");
        assertFalse(service.isSpinInFlight(pid));
        assertTrue(service.tryAcquireLock(pid, "SPIN"));
        service.releaseLock(pid, "SPIN");
    }

    // ---- RCON pity set: /gacha pity set <player|uuid> <rarity> <count> ----

    private static String pitySetTargeted(boolean admin, GachaLedgerDb db, String... args) {
        return GachaCommand.executePitySetTargeted(admin, () -> db, () -> 50, "CONSOLE", args);
    }

    private static List<String> pitySetAuditRows(GachaLedgerDb db) {
        return db.inTransaction(
                conn -> {
                    List<String> rows = new ArrayList<>();
                    try (var ps =
                                    conn.prepareStatement(
                                            "SELECT actor, command_action, target_table, target_id, "
                                                    + "prev_state, next_state, evidence_note "
                                                    + "FROM admin_reconcile_audit WHERE command_action='pity-set' "
                                                    + "ORDER BY created_ms, audit_id");
                            var rs = ps.executeQuery()) {
                        while (rs.next()) {
                            rows.add(
                                    rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getString(3)
                                            + "|" + rs.getString(4) + "|" + rs.getString(5) + "|"
                                            + rs.getString(6) + "|" + rs.getString(7));
                        }
                    }
                    return rows;
                });
    }

    @Test
    void pitySetTargetedSuccessWritesUpsideStreakAndAudit(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            String line = pitySetTargeted(true, db, "pity", "set", pid.toString(), "RARE", "7");
            assertEquals("OK pity-set " + pid + " RARE=7/50", line);
            assertTrue(line.matches("^OK pity-set .*"), line);
            assertEquals(7, db.getUpsideStreak(pid, "RARE"));
            assertEquals(
                    List.of("CONSOLE|pity-set|gacha_upside_pity|" + pid + "/RARE||7|rcon"),
                    pitySetAuditRows(db));
            // Lowercase rarity spelling resolves to the same enum row (overwrite + second audit).
            String line2 = pitySetTargeted(true, db, "pity", "set", pid.toString(), "rare", "0");
            assertEquals("OK pity-set " + pid + " RARE=0/50", line2);
            assertEquals(0, db.getUpsideStreak(pid, "RARE"));
            assertEquals(2, pitySetAuditRows(db).size());
        } finally {
            db.close();
        }
    }

    @Test
    void pitySetTargetedRejectsBadCountsRaritiesAndArity(@TempDir Path dir) throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            String u = pid.toString();
            // Arity: the targeted form requires exactly pity/set/<target>/<rarity>/<count>.
            assertEquals(
                    "ERR INVALID_COUNT usage: pity set <player|uuid> <rarity> <count>",
                    pitySetTargeted(true, db, "pity", "set", u, "RARE"));
            assertEquals(
                    "ERR INVALID_COUNT usage: pity set <player|uuid> <rarity> <count>",
                    pitySetTargeted(true, db, "pity", "set", u, "RARE", "1", "extra"));
            // Unknown rarity and GOKUJO both map to INVALID_SOURCE, ahead of target/count checks.
            assertEquals(
                    "ERR INVALID_SOURCE unknown rarity: NOPE",
                    pitySetTargeted(true, db, "pity", "set", "no-such-player-zzz", "NOPE", "-1"));
            assertEquals(
                    "ERR INVALID_SOURCE unknown rarity: GOKUJO",
                    pitySetTargeted(true, db, "pity", "set", u, "GOKUJO", "1"));
            assertEquals(
                    "ERR INVALID_SOURCE unknown rarity: gokujo",
                    pitySetTargeted(true, db, "pity", "set", u, "gokujo", "1"));
            // Count parse and range checks.
            assertEquals(
                    "ERR INVALID_COUNT count is not an integer: abc",
                    pitySetTargeted(true, db, "pity", "set", u, "RARE", "abc"));
            assertEquals(
                    "ERR NEGATIVE_COUNT count=-1",
                    pitySetTargeted(true, db, "pity", "set", u, "RARE", "-1"));
            assertEquals(
                    "ERR INVALID_COUNT count>10000: 10001",
                    pitySetTargeted(true, db, "pity", "set", u, "RARE", "10001"));
            // Nothing was written by any rejection above.
            assertEquals(0, db.getUpsideStreak(pid, "RARE"));
            assertTrue(pitySetAuditRows(db).isEmpty());
            // Boundary: 10000 is accepted.
            assertEquals(
                    "OK pity-set " + pid + " RARE=10000/50",
                    pitySetTargeted(true, db, "pity", "set", u, "RARE", "10000"));
            assertEquals(10000, db.getUpsideStreak(pid, "RARE"));
        } finally {
            db.close();
        }
    }

    @Test
    void pitySetTargetedRejectsPermissionUnknownPlayerAndFrozenLedger(@TempDir Path dir)
            throws Exception {
        GachaLedgerDb db = openLedger(dir.resolve("ledger"));
        try {
            UUID pid = UUID.randomUUID();
            String u = pid.toString();
            // Permission is checked first, ahead of arity/rarity/target/count validation.
            assertEquals(
                    "ERR PERMISSION_DENIED fugu.gacha.admin required",
                    pitySetTargeted(false, db, "pity", "set", u, "RARE", "3"));
            assertEquals(
                    "ERR PERMISSION_DENIED fugu.gacha.admin required",
                    pitySetTargeted(false, db, "pity", "set", "no-such-player-zzz", "NOPE", "-1"));
            // Unknown player (a name resolving nowhere) precedes count parsing.
            assertEquals(
                    "ERR UNKNOWN_PLAYER unknown player: definitely-not-a-player-zzz",
                    pitySetTargeted(
                            true, db, "pity", "set", "definitely-not-a-player-zzz", "RARE", "-1"));
            // Ledger unavailable (supplier yields null) is a structured LEDGER_FROZEN, not an NPE.
            assertEquals(
                    "ERR LEDGER_FROZEN ledger unavailable",
                    GachaCommand.executePitySetTargeted(
                            true,
                            () -> null,
                            () -> 50,
                            "CONSOLE",
                            new String[] {"pity", "set", u, "RARE", "3"}));
            // Frozen target: a non-terminal payment for the target blocks the set.
            db.insertPaymentAttempt(paymentRow(
                    "attempt-pity-frozen", u, "COIN_CLASSIC",
                    "CHARGE_CONFIRMED_PENDING_FULFILL", null, null));
            assertTrue(db.hasNonTerminalPayment(pid));
            assertEquals(
                    "ERR LEDGER_FROZEN target has unresolved/frozen ledger state",
                    pitySetTargeted(true, db, "pity", "set", u, "RARE", "3"));
            assertEquals(0, db.getUpsideStreak(pid, "RARE"));
            assertTrue(pitySetAuditRows(db).isEmpty());
        } finally {
            db.close();
        }
    }

    @Test
    void pitySetTargetedRoutingPreservesLegacyPlayerForm() {
        java.lang.reflect.InvocationHandler handler =
                (proxy, method, args) -> {
                    if ("getName".equals(method.getName())) {
                        return "tester";
                    }
                    if ("isOp".equals(method.getName())) {
                        return true;
                    }
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) return false;
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    if (rt == double.class) return 0.0d;
                    if (rt == float.class) return 0.0f;
                    return null;
                };
        Player player =
                (Player)
                        Proxy.newProxyInstance(
                                B248Phase3FixTest.class.getClassLoader(),
                                new Class<?>[] {Player.class},
                                handler);
        CommandSender console =
                (CommandSender)
                        Proxy.newProxyInstance(
                                B248Phase3FixTest.class.getClassLoader(),
                                new Class<?>[] {CommandSender.class},
                                handler);
        UUID pid = UUID.randomUUID();
        // Legacy player form (4 args) and the bare display stay on the player path.
        assertFalse(GachaCommand.isPitySetTargetedForm(player, new String[] {"pity"}));
        assertFalse(
                GachaCommand.isPitySetTargetedForm(
                        player, new String[] {"pity", "set", "RARE", "3"}));
        assertFalse(
                GachaCommand.isPitySetTargetedForm(
                        player, new String[] {"pity", "set", "RARE", "3", "extra", "more"}));
        // A player using the full 5-arg targeted form routes to the structured response.
        assertTrue(
                GachaCommand.isPitySetTargetedForm(
                        player, new String[] {"pity", "set", pid.toString(), "RARE", "3"}));
        // Console routes every "set" arity here (the core then validates permission/arity).
        assertTrue(
                GachaCommand.isPitySetTargetedForm(console, new String[] {"pity", "set"}));
        assertTrue(
                GachaCommand.isPitySetTargetedForm(
                        console, new String[] {"pity", "set", "RARE", "3"}));
        assertTrue(
                GachaCommand.isPitySetTargetedForm(
                        console, new String[] {"pity", "SET", pid.toString(), "RARE", "3"}));
        // Non-set console invocations keep the legacy player-only message path.
        assertFalse(GachaCommand.isPitySetTargetedForm(console, new String[] {"pity"}));
        assertFalse(
                GachaCommand.isPitySetTargetedForm(
                        console, new String[] {"pity", "drop", "set", "x", "CHEST", "1"}));
    }

    @Test
    void staleFinishPendingCannotFreeLaterSpinLock() {
        SlotService service = new SlotService();
        UUID pid = UUID.randomUUID();
        assertTrue(service.tryAcquireLock(pid, "SPIN"));
        var first = pendingSpin(pid, "spin-stale-1");
        assertNull(service.registerPending(first));
        assertTrue(service.finishPending(first));
        // Second spin starts and registers its own pending.
        assertTrue(service.tryAcquireLock(pid, "SPIN"));
        var second = pendingSpin(pid, "spin-stale-2");
        assertNull(service.registerPending(second));
        // A duplicate completion for the first spin must not free the second spin's lock.
        assertFalse(service.finishPending(first));
        assertTrue(service.isSpinInFlight(pid));
        assertFalse(service.tryAcquireLock(pid, "SPIN"));
        assertTrue(service.finishPending(second));
        assertFalse(service.isSpinInFlight(pid));
        assertTrue(service.tryAcquireLock(pid, "SPIN"));
        service.releaseLock(pid, "SPIN");
    }
}
