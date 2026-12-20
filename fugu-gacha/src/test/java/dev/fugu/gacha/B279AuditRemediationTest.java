package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-279 Fix-5 audit remediation tests: A-7 gokujo prepare-row enforcement in the fulfillment TX,
 * D-5 consumption business-completion / double-fulfill guard, the pity threshold boundary, the
 * NOT_FOUND unknown-freeze verdict, and the A-5 corrupt-session take/put preservation guards.
 */
class B279AuditRemediationTest {

    private static final long NOW = 1_700_000_000_000L;

    private static java.util.logging.Logger testLogger() {
        return java.util.logging.Logger.getLogger("B279AuditRemediationTest");
    }

    private static GachaLedgerDb openLedger(Path dir) {
        GachaLedgerDb db = new GachaLedgerDb(dir, testLogger());
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
        return db;
    }

    private static GachaLedgerDb.TicketConsumptionRow consumption(
            String attemptId, String playerUuid, String pullMode, String rarity) {
        return new GachaLedgerDb.TicketConsumptionRow(
                attemptId, playerUuid, pullMode, rarity, 1, 0, null, null, null, null, null, 0L,
                "RESERVED", NOW, NOW);
    }

    private static GachaLedgerDb.GokujoWinRow winRow(
            String claimId, String attemptId, String playerUuid, String prizeId, String prizeLabel) {
        return new GachaLedgerDb.GokujoWinRow(
                claimId, attemptId, playerUuid, "PlayerName", prizeId, prizeLabel, NOW, false, null,
                0L, null, NOW);
    }

    private static GachaLedgerDb.ConsumptionFulfillment fulfillment(
            String attemptId, GachaLedgerDb.GokujoWinRow win) {
        return new GachaLedgerDb.ConsumptionFulfillment(
                attemptId, 1, null, null, null, Map.of(), null, List.of(), win);
    }

    private static GachaLedgerDb.SessionRow sessionWithConsumption(
            String playerUuid, String consumptionAttemptId) {
        return new GachaLedgerDb.SessionRow(
                playerUuid,
                "session-" + consumptionAttemptId,
                1L,
                "CLASSIC",
                false,
                0L,
                null,
                null,
                consumptionAttemptId,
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
                NOW,
                NOW);
    }

    private static GachaLedgerDb.DeliveryEntitlementRow delivery(
            String deliveryId, String playerUuid, String attemptId, String parentId) {
        return new GachaLedgerDb.DeliveryEntitlementRow(
                deliveryId,
                "idem-" + deliveryId,
                attemptId,
                null,
                playerUuid,
                "SESSION",
                parentId,
                false,
                1,
                0,
                1,
                0,
                0,
                "PENDING_DELIVERY",
                1L,
                "dlv-" + deliveryId,
                "mark-" + deliveryId,
                null,
                null,
                null,
                null,
                null,
                null,
                "PENDING_DELIVERY",
                null,
                NOW,
                NOW);
    }

    // ---- (a) GOKUJO fulfillment requires a matching prepare row ----

    @Test
    void gokujoFulfillRequiresMatchingPrepareRow(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            String pid = UUID.randomUUID().toString();

            // Missing prepare row: refused and rolled back, no win row written.
            db.insertTicketConsumptionReserved(consumption("cons-missing", pid, "GOKUJO", "GOKUJO"));
            assertFalse(
                    db.fulfillConsumptionTx(
                            fulfillment(
                                    "cons-missing",
                                    winRow("claim-missing", "cons-missing", pid, "prize-1", "Prize 1"))),
                    "missing prepare row must refuse fulfillment");
            assertEquals("RESERVED", db.getTicketConsumption("cons-missing").orElseThrow().state());
            assertTrue(db.getGokujoWin("claim-missing").isEmpty());

            // Prepare row present but prize label mismatched against the win row: refused.
            db.insertTicketConsumptionReserved(consumption("cons-mismatch", pid, "GOKUJO", "GOKUJO"));
            db.upsertGokujoPrepareAttempt(
                    new GachaLedgerDb.GokujoPrepareRow(
                            "cons-mismatch", pid, true, "claim-mm", "prize-mm", "Prize MM", NOW, NOW));
            assertFalse(
                    db.fulfillConsumptionTx(
                            fulfillment(
                                    "cons-mismatch",
                                    winRow("claim-mm", "cons-mismatch", pid, "prize-mm", "Wrong Label"))),
                    "prepare/win mismatch must refuse fulfillment");
            assertEquals("RESERVED", db.getTicketConsumption("cons-mismatch").orElseThrow().state());
            assertTrue(db.getGokujoWin("claim-mm").isEmpty());

            // Prepare row for another player: refused.
            String otherPid = UUID.randomUUID().toString();
            db.insertTicketConsumptionReserved(consumption("cons-wrongplayer", pid, "GOKUJO", "GOKUJO"));
            db.upsertGokujoPrepareAttempt(
                    new GachaLedgerDb.GokujoPrepareRow(
                            "cons-wrongplayer", otherPid, true, "claim-wp", "prize-wp", "Prize WP",
                            NOW, NOW));
            assertFalse(
                    db.fulfillConsumptionTx(
                            fulfillment(
                                    "cons-wrongplayer",
                                    winRow("claim-wp", "cons-wrongplayer", pid, "prize-wp", "Prize WP"))),
                    "prepare row of another player must refuse fulfillment");
            assertEquals(
                    "RESERVED", db.getTicketConsumption("cons-wrongplayer").orElseThrow().state());

            // hit=1 prepare row with empty claim/prize fields: refused even if the win row
            // carries the same empty fields (equal-but-empty must not pass).
            db.insertTicketConsumptionReserved(consumption("cons-hit-empty", pid, "GOKUJO", "GOKUJO"));
            db.upsertGokujoPrepareAttempt(
                    new GachaLedgerDb.GokujoPrepareRow(
                            "cons-hit-empty", pid, true, "", "", "", NOW, NOW));
            assertFalse(
                    db.fulfillConsumptionTx(
                            fulfillment(
                                    "cons-hit-empty",
                                    winRow("", "cons-hit-empty", pid, "", ""))),
                    "hit=1 with empty prepare fields must refuse fulfillment");
            assertEquals(
                    "RESERVED", db.getTicketConsumption("cons-hit-empty").orElseThrow().state());
            assertTrue(db.getGokujoWin("").isEmpty());

            // Matching prepare row: fulfilled atomically with the win row.
            db.insertTicketConsumptionReserved(consumption("cons-ok", pid, "GOKUJO", "GOKUJO"));
            db.upsertGokujoPrepareAttempt(
                    new GachaLedgerDb.GokujoPrepareRow(
                            "cons-ok", pid, true, "claim-ok", "prize-ok", "Prize OK", NOW, NOW));
            assertTrue(
                    db.fulfillConsumptionTx(
                            fulfillment(
                                    "cons-ok",
                                    winRow("claim-ok", "cons-ok", pid, "prize-ok", "Prize OK"))),
                    "matching prepare row must allow fulfillment");
            assertEquals("FULFILLED", db.getTicketConsumption("cons-ok").orElseThrow().state());
            var win = db.getGokujoWin("claim-ok").orElseThrow();
            assertEquals("cons-ok", win.consumptionAttemptId());
            assertEquals(pid, win.playerUuid());
            assertEquals("prize-ok", win.prizeId());
            assertEquals("Prize OK", win.prizeLabel());
        } finally {
            db.close();
        }
    }

    // ---- (b) hit=0 prepare rows fulfill only with a null win ----

    @Test
    void gokujoMissPrepareRequiresNullWin(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            String pid = UUID.randomUUID().toString();

            db.insertTicketConsumptionReserved(consumption("cons-miss-ok", pid, "GOKUJO", "GOKUJO"));
            db.upsertGokujoPrepareAttempt(
                    new GachaLedgerDb.GokujoPrepareRow(
                            "cons-miss-ok", pid, false, "", "", "", NOW, NOW));
            assertTrue(
                    db.fulfillConsumptionTx(fulfillment("cons-miss-ok", null)),
                    "hit=0 with no win row must fulfill");
            assertEquals("FULFILLED", db.getTicketConsumption("cons-miss-ok").orElseThrow().state());

            db.insertTicketConsumptionReserved(consumption("cons-miss-bad", pid, "GOKUJO", "GOKUJO"));
            db.upsertGokujoPrepareAttempt(
                    new GachaLedgerDb.GokujoPrepareRow(
                            "cons-miss-bad", pid, false, "", "", "", NOW, NOW));
            assertFalse(
                    db.fulfillConsumptionTx(
                            fulfillment(
                                    "cons-miss-bad",
                                    winRow("claim-bad", "cons-miss-bad", pid, "prize-b", "Prize B"))),
                    "hit=0 with a win row must refuse fulfillment");
            assertEquals("RESERVED", db.getTicketConsumption("cons-miss-bad").orElseThrow().state());
            assertTrue(db.getGokujoWin("claim-bad").isEmpty());

            // hit=0 prepare row carrying stray claim/prize fields: refused even with no win row.
            db.insertTicketConsumptionReserved(consumption("cons-miss-dirty", pid, "GOKUJO", "GOKUJO"));
            db.upsertGokujoPrepareAttempt(
                    new GachaLedgerDb.GokujoPrepareRow(
                            "cons-miss-dirty", pid, false, "", "prize-dirty", "", NOW, NOW));
            assertFalse(
                    db.fulfillConsumptionTx(fulfillment("cons-miss-dirty", null)),
                    "hit=0 with non-empty prepare fields must refuse fulfillment");
            assertEquals(
                    "RESERVED", db.getTicketConsumption("cons-miss-dirty").orElseThrow().state());
        } finally {
            db.close();
        }
    }

    // ---- (c) consumption business completion + double-fulfill guard ----

    @Test
    void consumptionBusinessCompletionAndDoubleFulfillGuard(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            String pid = UUID.randomUUID().toString();

            assertFalse(db.hasConsumptionBusinessCompletion("cons-none"));
            assertFalse(db.hasConsumptionBusinessCompletion(null));

            db.upsertSession(sessionWithConsumption(pid, "cons-session"));
            assertTrue(
                    db.hasConsumptionBusinessCompletion("cons-session"),
                    "gacha_sessions.consumption_attempt_id links a business completion");

            db.insertDeliveryEntitlement(delivery("dlv-attempt", pid, "cons-delivery-attempt", null));
            assertTrue(
                    db.hasConsumptionBusinessCompletion("cons-delivery-attempt"),
                    "delivery_entitlements.attempt_id links a business completion");

            db.insertDeliveryEntitlement(delivery("dlv-parent", pid, null, "cons-delivery-parent"));
            assertTrue(
                    db.hasConsumptionBusinessCompletion("cons-delivery-parent"),
                    "delivery_entitlements.parent_attempt_or_session_id links a business completion");

            db.insertGokujoWin(winRow("claim-linked", "cons-win", pid, "prize-linked", "Prize L"));
            assertTrue(
                    db.hasConsumptionBusinessCompletion("cons-win"),
                    "gokujo_wins.consumption_attempt_id links a business completion");

            // Double-fulfill guard: a pre-existing linked session row refuses the TX and the
            // consumption stays RESERVED (rolled back, never marked FULFILLED).
            String pid2 = UUID.randomUUID().toString();
            db.insertTicketConsumptionReserved(
                    consumption("cons-double", pid2, "SINGLE_CLASSIC", "COMMON"));
            db.upsertSession(sessionWithConsumption(pid2, "cons-double"));
            assertFalse(
                    db.fulfillConsumptionTx(fulfillment("cons-double", null)),
                    "existing business completion must refuse a second fulfillment");
            assertEquals("RESERVED", db.getTicketConsumption("cons-double").orElseThrow().state());

            // Clean control: no linked business row, so fulfillment proceeds normally.
            String pid3 = UUID.randomUUID().toString();
            db.insertTicketConsumptionReserved(
                    consumption("cons-clean", pid3, "SINGLE_CLASSIC", "COMMON"));
            assertTrue(db.fulfillConsumptionTx(fulfillment("cons-clean", null)));
            assertEquals("FULFILLED", db.getTicketConsumption("cons-clean").orElseThrow().state());
        } finally {
            db.close();
        }
    }

    // ---- (d) pity boundary at threshold 50 (existing formula/values unchanged) ----

    @Test
    void pityBoundaryAtThresholdFifty(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            GachaPityStore pity = new GachaPityStore(dir.toFile(), testLogger(), 50);
            pity.bindLedger(db);
            UUID player = UUID.randomUUID();
            GachaTicketItems.Rarity rarity = GachaTicketItems.Rarity.COMMON;

            pity.set(player, rarity, 48);
            assertFalse(
                    pity.shouldForceUpside(player, rarity),
                    "streak 48: the next (49th) pull is not yet forced");

            pity.set(player, rarity, 49);
            assertTrue(
                    pity.shouldForceUpside(player, rarity),
                    "streak 49: the next (50th) pull is forced");

            pity.afterRoll(player, rarity, false);
            assertEquals(50, pity.get(player, rarity), "a non-upside roll at 49 advances to 50");

            // Ceiling: at streak 50 the next pull is still forced (get()+1 >= threshold) — the
            // forced upside continues until an upside roll resets the streak to 0 (below).
            assertTrue(
                    pity.shouldForceUpside(player, rarity),
                    "streak 50: forced upside continues at the ceiling");

            pity.afterRoll(player, rarity, true);
            assertEquals(0, pity.get(player, rarity), "an upside roll resets the streak to 0");
        } finally {
            db.close();
        }
    }

    // ---- (e) corrupt session: take/put internal guards preserve the ledger original ----

    @Test
    void corruptSessionTakeAndPutPreserveLedgerRow(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            UUID pid = UUID.randomUUID();

            // Unrebuildable row (no prize bytes, legacy pool version 0) -> corrupt marker on bind.
            db.upsertSession(sessionWithConsumption(pid.toString(), "cons-corrupt"));
            GachaSessionStore store =
                    new GachaSessionStore(dir.toFile(), testLogger(), session -> null);
            store.bindLedger(db);
            assertTrue(store.isCorruptSession(pid), "unrebuildable row must mark the player corrupt");

            // take() must refuse: returns null and leaves the ledger row untouched.
            assertNull(store.take(pid), "take() on a corrupt session must return null");
            var preserved = db.getSessionByPlayer(pid.toString()).orElseThrow();
            assertEquals("session-cons-corrupt", preserved.sessionId());
            assertEquals("STONE", preserved.materialName());

            // put() must refuse: the original row is not overwritten and no memory entry appears.
            store.put(
                    new GachaSessionStore.Session(
                            pid,
                            "COMMON",
                            9,
                            false,
                            false,
                            "DIRT",
                            "Overwrite",
                            "minecraft:sharpness",
                            null,
                            NOW,
                            false,
                            false,
                            false,
                            "session-overwrite",
                            "CLASSIC",
                            1L,
                            false));
            assertTrue(store.isCorruptSession(pid), "put() must not clear the corrupt marker");
            assertNull(store.get(pid), "put() on a corrupt session must not populate memory");
            preserved = db.getSessionByPlayer(pid.toString()).orElseThrow();
            assertEquals("session-cons-corrupt", preserved.sessionId());
            assertEquals("STONE", preserved.materialName());
        } finally {
            db.close();
        }
    }

    // ---- (f) NOT_FOUND verdict freezes unknown ----

    @Test
    void notFoundDecisionFreezesUnknown() {
        assertEquals(
                GachaLedgerDb.PendingChargeLookup.UNKNOWN_FREEZE,
                GachaRecoveryService.decisionForResult(CurrencyService.ChargeLookupResult.notFound())
                        .outcome());
    }
}
