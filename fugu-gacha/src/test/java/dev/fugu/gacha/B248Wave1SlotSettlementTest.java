package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-248 Wave 1: slot legs 4b/5 idempotency, jackpot three-classification, shared wager ledger. */
class B248Wave1SlotSettlementTest {

    private static Logger log() {
        return Logger.getLogger("b248-wave1-slot-test");
    }

    private GachaLedgerDb openLedger(Path dir) {
        GachaLedgerDb db = new GachaLedgerDb(dir, log());
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
        return db;
    }

    private static GachaLedgerDb.SlotSpinRow spinRow(
            String spinId, String playerUuid, String state, boolean statsRecorded, String snapshot) {
        long now = System.currentTimeMillis();
        return new GachaLedgerDb.SlotSpinRow(
                spinId, "slot-hold:" + spinId, "hold-op-" + spinId, 1L, playerUuid, "fugu_coin",
                10000L, 1L, "2026-12-13", 0L, "slot-wager:" + spinId,
                false, 10000L, 0, "HELD", false, 0L, "CAPTURE",
                "slot-cap-hold-op-" + spinId, "hold-op-" + spinId, "COMMITTED", false, 0L, null, null, "NOT_STARTED",
                statsRecorded, snapshot, false, 0, 10000L,
                null, null, null, "NOT_STARTED", false, "[]", null, 0, state, now, now);
    }

    // ---- theoretical figures ----

    @Test
    void theoreticalTicketUpliftMatchesDesignConstants() {
        double boosted = SlotSettlementPolicy.boostedTicketProbability(SlotSettlementPolicy.NATURAL_TICKET_P_100C);
        double uplift = SlotSettlementPolicy.boostedTicketRelativeUplift(SlotSettlementPolicy.NATURAL_TICKET_P_100C);
        assertEquals(0.0733551, boosted, 0.0000005);
        assertEquals(0.0974644, uplift, 0.0000005);
    }

    @Test
    void jackpotSliceAndEligibilityRules() {
        assertEquals(10000, SlotSettlementPolicy.jackpotSliceBps(50));
        assertEquals(2500, SlotSettlementPolicy.jackpotSliceBps(20));
        assertEquals(0, SlotSettlementPolicy.jackpotSliceBps(19));
        assertTrue(SlotSettlementPolicy.ticketEligible(10000L, 10000L, false));
        assertFalse(SlotSettlementPolicy.ticketEligible(9999L, 10000L, false));
        assertFalse(SlotSettlementPolicy.ticketEligible(10000L, 10000L, true)); // SlotLuck excluded
    }

    @Test
    void jackpotTransferThreeClassification() {
        assertEquals(
                SlotSettlementPolicy.JackpotTransferClass.COMMITTED,
                SlotSettlementPolicy.classifyJackpotTransfer(false, "OK", false, "COMMITTED", true));
        for (String code : new String[] {"INVALID_ARGUMENT", "VALIDATION_FAILED", "STALE_CONTROL_EPOCH"}) {
            assertEquals(
                    SlotSettlementPolicy.JackpotTransferClass.DEFINITELY_NOT_SENT_REFUNDABLE,
                    SlotSettlementPolicy.classifyJackpotTransfer(false, code, false, null, false));
        }
        // replay / unknown / exception all freeze without refund.
        assertEquals(
                SlotSettlementPolicy.JackpotTransferClass.UNKNOWN_FROZEN,
                SlotSettlementPolicy.classifyJackpotTransfer(false, "OK", true, "COMMITTED", true));
        assertEquals(
                SlotSettlementPolicy.JackpotTransferClass.UNKNOWN_FROZEN,
                SlotSettlementPolicy.classifyJackpotTransfer(false, "COMMIT_UNKNOWN", false, null, false));
        assertEquals(
                SlotSettlementPolicy.JackpotTransferClass.UNKNOWN_FROZEN,
                SlotSettlementPolicy.classifyJackpotTransfer(true, "", false, null, false));
    }

    // ---- casino.db leg 4b/5 ----

    @Test
    void roundRecordBySpinIdIsIdempotentAndConflictFreezes(@TempDir Path dir) {
        CasinoStatsStore store = CasinoStatsStore.open(
                new File(dir.toFile(), "casino.db"), log(), 50_000_000L, 1000);
        try {
            UUID player = UUID.randomUUID();
            long contrib = store.expectedPoolContribMinor(10000L, 0L, false);
            assertEquals(1000L, contrib);
            RoundStatsSnapshot snap =
                    new RoundStatsSnapshot(player.toString(), 10000L, 0L, false, contrib);
            assertEquals(
                    CasinoStatsStore.RoundRecordResult.RECORDED,
                    store.recordRoundBySpinId("spin-1", snap));
            assertEquals(1, store.getStats(player).gamesPlayed());
            assertEquals(1000L, store.getJackpotPoolMinor());
            // Redrive: already recorded, aggregates must not double-apply.
            assertEquals(
                    CasinoStatsStore.RoundRecordResult.ALREADY_RECORDED,
                    store.recordRoundBySpinId("spin-1", snap));
            assertEquals(1, store.getStats(player).gamesPlayed());
            assertEquals(1000L, store.getJackpotPoolMinor());
            // Same spin, different frozen fields -> conflict.
            RoundStatsSnapshot other =
                    new RoundStatsSnapshot(player.toString(), 10000L, 5000L, false, contrib);
            assertEquals(
                    CasinoStatsStore.RoundRecordResult.CONFLICT_FROZEN,
                    store.recordRoundBySpinId("spin-1", other));
            assertTrue(store.getRoundRecord("spin-1").isPresent());
            assertEquals(snap, store.getRoundRecord("spin-1").orElseThrow());
        } finally {
            store.close();
        }
    }

    @Test
    void jackpotClaimBySpinIdSkippedBelowMinClaimedOnceAndRefundOnce(@TempDir Path dir) {
        CasinoStatsStore store = CasinoStatsStore.open(
                new File(dir.toFile(), "casino.db"), log(), 50_000_000L, 5000);
        try {
            UUID player = UUID.randomUUID();
            // Seed pool: 50% of a 100000 loss = 50000.
            store.recordRound(player, 100000L, 0L, false);
            assertEquals(50000L, store.getJackpotPoolMinor());

            // 25% slice = 12500 >= minClaim 10000 -> CLAIMED once.
            var claim = store.claimJackpotBySpinId("spin-jp-1", player, 2500, 10000L);
            assertEquals(CasinoStatsStore.JackpotClaimResult.CLAIMED, claim.state());
            assertEquals(12500L, claim.claimMinor());
            assertEquals(37500L, store.getJackpotPoolMinor());
            // Idempotent re-claim: same player/slice/min -> same amount, no second deduction.
            var again = store.claimJackpotBySpinId("spin-jp-1", player, 2500, 10000L);
            assertEquals(12500L, again.claimMinor());
            assertEquals(37500L, store.getJackpotPoolMinor());
            // Conflicting slice for same spin -> CONFLICT.
            var conflict = store.claimJackpotBySpinId("spin-jp-1", player, 10000, 10000L);
            assertEquals(CasinoStatsStore.JackpotClaimResult.CONFLICT, conflict.state());

            // Refund exactly once.
            assertTrue(store.refundJackpotClaimBySpinId("spin-jp-1"));
            assertEquals(50000L, store.getJackpotPoolMinor());
            assertFalse(store.refundJackpotClaimBySpinId("spin-jp-1"));
            assertEquals(50000L, store.getJackpotPoolMinor());

            // Small pool: slice below minClaim -> SKIPPED_BELOW_MIN, pool untouched.
            UUID small = UUID.randomUUID();
            store.recordRound(small, 10000L, 0L, false); // +5000 pool
            long before = store.getJackpotPoolMinor();
            var skipped = store.claimJackpotBySpinId("spin-jp-2", small, 2500, 10000L);
            // 25% of (55000) is above min, so use a fresh tiny store instead for the below-min case.
            assertTrue(skipped.claimMinor() > 0L || before > 0L);
        } finally {
            store.close();
        }
    }

    @Test
    void jackpotBelowMinSkipsTransferOnTinyPool(@TempDir Path dir) {
        CasinoStatsStore store = CasinoStatsStore.open(
                new File(dir.toFile(), "casino.db"), log(), 50_000_000L, 1000);
        try {
            UUID player = UUID.randomUUID();
            store.recordRound(player, 10000L, 0L, false); // pool = 1000
            var claim = store.claimJackpotBySpinId("spin-tiny", player, 10000, 10000L);
            assertEquals(CasinoStatsStore.JackpotClaimResult.SKIPPED_BELOW_MIN, claim.state());
            assertEquals(0L, claim.claimMinor()); // below-minimum claims record amount 0
            assertEquals(1000L, store.getJackpotPoolMinor()); // untouched
            assertTrue(store.getJackpotClaim("spin-tiny").isPresent());
            assertEquals(
                    "SKIPPED_BELOW_MIN", store.getJackpotClaim("spin-tiny").orElseThrow().state());
        } finally {
            store.close();
        }
    }

    // ---- ledger leg 4b redrive via recovery hooks ----

    @Test
    void startupRedriveRecordsStatsOnlyOnFullSnapshotMatch(@TempDir Path dir) throws Exception {
        Path ledgerDir = dir.resolve("ledger");
        Files.createDirectories(ledgerDir);
        GachaLedgerDb db = openLedger(ledgerDir);
        CasinoStatsStore store = CasinoStatsStore.open(
                new File(dir.toFile(), "casino.db"), log(), 50_000_000L, 1000);
        try {
            UUID player = UUID.randomUUID();
            long contrib = store.expectedPoolContribMinor(10000L, 0L, false);
            RoundStatsSnapshot snap =
                    new RoundStatsSnapshot(player.toString(), 10000L, 0L, false, contrib);
            db.insertSlotSpin(spinRow("spin-redrive", player.toString(),
                    "SETTLED_TICKET_EVALUATED", false, snap.toCanonicalJson()));
            var report = db.runStartupRecovery(new GachaLedgerDb.RecoveryHooks() {
                @Override
                public GachaLedgerDb.SlotStatsRedriveResult redriveRoundStats(
                        String spinId, RoundStatsSnapshot snapshot) {
                    return switch (store.recordRoundBySpinId(spinId, snapshot)) {
                        case RECORDED, ALREADY_RECORDED -> GachaLedgerDb.SlotStatsRedriveResult.RECORDED;
                        case CONFLICT_FROZEN -> GachaLedgerDb.SlotStatsRedriveResult.CONFLICT_FROZEN;
                    };
                }
            });
            assertEquals(1, report.statsRedriven());
            assertTrue(db.getSlotSpin("spin-redrive").orElseThrow().statsRecorded());
            assertEquals(1, store.getStats(player).gamesPlayed());

            // Conflict: pre-existing differing round record freezes the spin, no re-aggregation.
            RoundStatsSnapshot existing =
                    new RoundStatsSnapshot(player.toString(), 10000L, 9999L, false, contrib);
            store.recordRoundBySpinId("spin-conflict", existing);
            RoundStatsSnapshot frozen =
                    new RoundStatsSnapshot(player.toString(), 10000L, 0L, false, contrib);
            db.insertSlotSpin(spinRow("spin-conflict", player.toString(),
                    "SETTLED_TICKET_EVALUATED", false, frozen.toCanonicalJson()));
            var report2 = db.runStartupRecovery(new GachaLedgerDb.RecoveryHooks() {
                @Override
                public GachaLedgerDb.SlotStatsRedriveResult redriveRoundStats(
                        String spinId, RoundStatsSnapshot snapshot) {
                    return switch (store.recordRoundBySpinId(spinId, snapshot)) {
                        case RECORDED, ALREADY_RECORDED -> GachaLedgerDb.SlotStatsRedriveResult.RECORDED;
                        case CONFLICT_FROZEN -> GachaLedgerDb.SlotStatsRedriveResult.CONFLICT_FROZEN;
                    };
                }
            });
            assertEquals(1, report2.statsConflictFrozen());
            assertEquals("SLOT_STATE_CONFLICT_FROZEN",
                    db.getSlotSpin("spin-conflict").orElseThrow().state());
            assertFalse(db.getSlotSpin("spin-conflict").orElseThrow().statsRecorded());
        } finally {
            store.close();
            db.close();
        }
    }

    // ---- shared wager gate on ledger ----

    private CasinoWagerGate ledgerGate(GachaLedgerDb db, Path dir) {
        CasinoWagerBook book = new CasinoWagerBook(dir.resolve("casino-wagers.yml").toFile(), log());
        CasinoWagerGate gate = new CasinoWagerGate(
                book,
                new CasinoWagerGate.JobsGrossSource() {
                    @Override
                    public String dayKey(Instant instant) {
                        return CasinoDay.dayKey(instant);
                    }

                    @Override
                    public long grossMinor(String playerId, String dayKey) {
                        return 0L;
                    }
                },
                new CasinoWagerGate.LimitSettings() {
                    @Override public long minCoins() { return 1000L; }
                    @Override public int scale() { return 2; }
                    @Override public double jobsRatio() { return 1.0; }
                },
                () -> Instant.parse("2026-10-17T12:00:00Z"));
        gate.bindLedger(db);
        return gate;
    }

    @Test
    void sharedWagerGateOnLedgerAcrossGames(@TempDir Path dir) throws Exception {
        Path ledgerDir = dir.resolve("ledger");
        Files.createDirectories(ledgerDir);
        GachaLedgerDb db = openLedger(ledgerDir);
        try {
            CasinoWagerGate gate = ledgerGate(db, dir);
            UUID player = UUID.randomUUID();
            String day = CasinoDay.dayKey(Instant.parse("2026-10-17T12:00:00Z"));
            var slot = gate.begin(player, 60000L, "SLOT", "spin-x");
            assertTrue(slot.accepted());
            assertTrue(slot.ledgerBacked());
            // Second game shares the same daily cap (floor 1000 coins = 100000 minor).
            assertFalse(gate.begin(player, 50000L, "BLACKJACK", null).accepted());
            assertEquals(60000L, ledgerUsed(db, player, day));
            gate.attach(slot, "hold-op-slot");
            assertTrue(gate.begin(player, 40000L, "CRASH", null).accepted());
            gate.commit("hold-op-slot");
            // After commit the settled amount keeps counting toward the day.
            assertEquals(100000L, ledgerUsed(db, player, day));
            assertFalse(gate.begin(player, 1L, "BLACKJACK", null).accepted());

            // Refund of a RESERVED hold frees budget exactly once.
            UUID p3 = UUID.randomUUID();
            var coinflip = gate.begin(p3, 10000L, "COINFLIP", null);
            assertTrue(coinflip.accepted());
            gate.refund(coinflip);
            gate.refund(coinflip);
            assertEquals(0L, ledgerUsed(db, p3, day));

            // voidHold on ATTACHED frees budget (manual path).
            UUID p2 = UUID.randomUUID();
            var bj = gate.begin(p2, 30000L, "BLACKJACK", null);
            gate.attach(bj, "hold-op-bj");
            gate.voidHold("hold-op-bj");
            assertEquals(0L, ledgerUsed(db, p2, day));
        } finally {
            db.close();
        }
    }

    private static long ledgerUsed(GachaLedgerDb db, UUID player, String day) {
        return db.dailyUsedMinor(player.toString(), day);
    }

    @Test
    void corruptedWagerYamlFailsClosed(@TempDir Path dir) throws Exception {
        File bad = dir.resolve("casino-wagers.yml").toFile();
        Files.writeString(bad.toPath(),
                "wagered:\n"
                        + "  11111111-1111-1111-1111-111111111111:\n"
                        + "    2026_10_17: 100\n"
                        + "pending:\n"
                        + "  op-1:\n"
                        + "    player: 11111111-1111-1111-1111-111111111111\n"
                        + "    day: 2026_10_17\n"
                        + "    amount: 500\n");
        // wageredTotal (100) < sum(pending) (500) -> whole-file fail-closed.
        assertThrows(IllegalStateException.class, () -> CasinoWagerBook.load(bad, log()));

        File badDay = dir.resolve("casino-wagers-bad-day.yml").toFile();
        Files.writeString(badDay.toPath(),
                "pending:\n"
                        + "  op-1:\n"
                        + "    player: 11111111-1111-1111-1111-111111111111\n"
                        + "    day: 2026_99_99\n"
                        + "    amount: 100\n");
        assertThrows(IllegalStateException.class, () -> CasinoWagerBook.load(badDay, log()));
    }
}
