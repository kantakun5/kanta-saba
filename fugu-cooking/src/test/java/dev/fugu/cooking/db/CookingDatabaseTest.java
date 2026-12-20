package dev.fugu.cooking.db;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.UtensilType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CookingDatabaseTest {
    @TempDir
    Path temp;

    @Test
    void roundtripAllSevenTablesAcrossCloseAndReopen() throws Exception {
        Path dbPath = temp.resolve("cooking.db");
        UUID p1 = UUID.randomUUID();
        long now = 1_700_000_000_000L;

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            assertTrue(db.integrityCheck());
            assertEquals("wal", db.journalMode().toLowerCase());

            // 1. cook_dex
            CookingDatabase.DexEntry dex1 = db.recordCook(p1, "fugu_sashimi", 2, now);
            assertEquals(2, dex1.bestStars());
            assertEquals(1, dex1.cookCount());
            CookingDatabase.DexEntry dex2 = db.recordCook(p1, "fugu_sashimi", 3, now + 5000);
            assertEquals(3, dex2.bestStars());
            assertEquals(2, dex2.cookCount());
            assertEquals(now, dex2.firstCookedAtMs());

            // 2. cook_profile
            CookingDatabase.ProfileRow prof = db.addXpAndUpdateRank(p1, 650L, now);
            assertEquals(650L, prof.xp());
            assertEquals(4, prof.rankLevel());
            db.setMinigameEnabled(p1, false, now + 100);
            db.markMilestoneClaimed(p1, "dex_10", "伝説の三ツ星シェフ", now + 200);
            assertTrue(db.tryClaimDailyBonusDay(p1, "2026-12-06", now + 300));
            assertFalse(db.tryClaimDailyBonusDay(p1, "2026-12-06", now + 400));

            // 3. placed_feasts (with P1-5 persisted buffs, satiety, bizarre, aiComment)
            db.insertFeast(new CookingDatabase.PlacedFeastRow(
                    "feast-1", "world", 10, 65, -20, 90.0f, p1.toString(), "Chef",
                    "fugu_nabe_party", "ふぐ鍋パーティー", 3, 6, 6,
                    "feast_fugu_nabe_party_full", "Taro釣獲 80.0cm トラフグ", "OVERWORLD",
                    "", List.of(p1.toString()), now,
                    List.of(BuffSpec.withSatiety("REGENERATION", 0, 518), BuffSpec.potion("FIRE_RESISTANCE", 0, 276)),
                    true, false, "極上の香り"));
            db.updateFeastServings("feast-1", 3, List.of(p1.toString(), "other-uuid"));

            // 4. placed_skillets
            db.insertSkillet(new CookingDatabase.PlacedSkilletRow(
                    "skillet-1", "world", 12, 64, -20, 0.0f, p1.toString(), now));

            // 5. planted_crops
            db.insertCrop(new CookingDatabase.PlantedCropRow(
                    "crop-1", "world", 15, 64, -22, "rice", 0, p1.toString(), now, now + 180_000L));
            db.updateCropStage("crop-1", 2, now + 360_000L);

            // 6. ai_recipes
            db.insertAiRecipeIfAbsent(new AiRecipeRecord(
                    "ai:abcdef012345",
                    DishStation.CAULDRON,
                    List.of("ing:rice", "ing:onion"),
                    "特製オニオン粥",
                    "ほっとする味わい",
                    4,
                    AiVesselType.DONABE,
                    false,
                    List.of(BuffSpec.potion("REGENERATION", 0, 240)),
                    p1.toString(),
                    "Chef",
                    1,
                    now,
                    false,
                    true));
            db.incrementAiCookCount("ai:abcdef012345");

            // 7. ai_daily_usage
            assertTrue(db.tryConsumeAiQuota(p1, "2026-12-06", now, 10_000L, 30).allowed());

            // 8. pending_deliveries (P1-3)
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "deliv-1", p1.toString(), "seasoning", "gold_leaf", 1, 500L, now));
            assertFalse(db.isClosed());
        }

        // Reopen and verify full persistence
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            assertTrue(reopened.integrityCheck());
            CookingDatabase.DexEntry dex = reopened.getDexEntry(p1, "fugu_sashimi").orElseThrow();
            assertEquals(3, dex.bestStars());
            assertEquals(2, dex.cookCount());

            CookingDatabase.ProfileRow prof = reopened.getOrCreateProfile(p1, now);
            assertFalse(prof.minigameEnabled());
            assertTrue(prof.hasClaimedMilestone("dex_10"));
            assertEquals("伝説の三ツ星シェフ", prof.title());

            CookingDatabase.PlacedFeastRow feast = reopened.findFeast("feast-1").orElseThrow();
            assertEquals(3, feast.servingsLeft());
            assertEquals(2, feast.eaters().size());
            assertEquals(2, feast.buffs().size());
            assertEquals(518, feast.buffs().get(0).durationSeconds());
            assertTrue(feast.satiety());
            assertFalse(feast.bizarre());
            assertEquals("極上の香り", feast.aiComment());

            assertTrue(reopened.findSkillet("skillet-1").isPresent());
            CookingDatabase.PlantedCropRow crop = reopened.findCrop("crop-1").orElseThrow();
            assertEquals(2, crop.stage());

            AiRecipeRecord ai = reopened.findAiRecipe("ai:abcdef012345").orElseThrow();
            assertEquals(2, ai.timesCooked());
            assertEquals("特製オニオン粥", ai.displayName());
            assertEquals(1, ai.buffs().size());

            CookingDatabase.AiDailyUsageRow usage = reopened.getAiUsage(p1, "2026-12-06").orElseThrow();
            assertEquals(1, usage.count());

            List<CookingDatabase.PendingDeliveryRow> pending = reopened.listPendingDeliveries(p1);
            assertEquals(1, pending.size());
            assertEquals("gold_leaf", pending.get(0).itemId());
            assertTrue(reopened.deletePendingDelivery("deliv-1"));
            assertTrue(reopened.listPendingDeliveries(p1).isEmpty());
            reopened.close();
            assertTrue(reopened.isClosed());
        }
    }

    @Test
    void placedStationsCrudAndCountOwnedByType() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        long now = 1_700_000_100_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("stations.db"))) {
            db.insertPlacedStation(new CookingDatabase.PlacedStationRow(
                    "st-1", DishStation.SKILLET, "world", 1, 64, 1, 0.0f, owner.toString(), now));
            db.insertPlacedStation(new CookingDatabase.PlacedStationRow(
                    "st-2", UtensilType.IRON_SKILLET, "world", 2, 64, 1, 90.0f, owner.toString(), now + 1));
            db.insertPlacedStation(new CookingDatabase.PlacedStationRow(
                    "st-3", UtensilType.STONE_OVEN, "world", 3, 64, 1, 0.0f, owner.toString(), now + 2));
            db.insertPlacedStation(new CookingDatabase.PlacedStationRow(
                    "st-4", DishStation.SMOKER_HEARTH, "world", 4, 64, 1, 0.0f, other.toString(), now + 3));

            CookingDatabase.PlacedStationRow found = db.findPlacedStation("st-1").orElseThrow();
            assertEquals("SKILLET", found.stationType());
            assertEquals(java.util.Optional.of(DishStation.SKILLET), found.station());
            assertEquals(owner.toString(), found.ownerUuid());
            // Utensil overload stores the station name, not the utensil id.
            assertEquals("SKILLET", db.findPlacedStation("st-2").orElseThrow().stationType());
            assertEquals("STONE_OVEN", db.findPlacedStation("st-3").orElseThrow().stationType());
            assertTrue(db.findPlacedStationAt("world", 3, 64, 1).isPresent());
            assertTrue(db.findPlacedStationAt("world", 99, 64, 1).isEmpty());
            assertTrue(db.findPlacedStation("missing").isEmpty());

            assertEquals(3, db.listPlacedStationsByOwner(owner).size());
            assertEquals(4, db.listAllPlacedStations().size());
            assertEquals(3, db.countPlacedStationsByOwner(owner));

            assertEquals(2, db.countOwnedByType(owner, "SKILLET"));
            assertEquals(2, db.countOwnedByType(owner, DishStation.SKILLET));
            assertEquals(2, db.countOwnedByType(owner, UtensilType.IRON_SKILLET));
            assertEquals(1, db.countOwnedByType(owner, UtensilType.STONE_OVEN));
            assertEquals(1, db.countOwnedByType(owner, DishStation.STONE_OVEN));
            assertEquals(0, db.countOwnedByType(owner, DishStation.CAFE_COUNTER));
            assertEquals(1, db.countOwnedByType(other, DishStation.SMOKER_HEARTH));

            assertTrue(db.deletePlacedStation("st-1"));
            assertFalse(db.deletePlacedStation("st-1"));
            assertTrue(db.findPlacedStation("st-1").isEmpty());
            assertEquals(1, db.countOwnedByType(owner, DishStation.SKILLET));
        }
    }

    @Test
    void smokerJobsCrudAndFastForward() throws Exception {
        UUID owner = UUID.randomUUID();
        long now = 1_700_000_200_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("smokers.db"))) {
            db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                    "station-1", owner.toString(), "Chef", "[\"ing:rice\"]", "[]", "{}", 3, now));
            db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                    "station-2", owner.toString(), "Chef", "[\"ing:rice\"]", "[\"seasoning:secret_dashi\"]", "{}", 1, now + 10_000L));

            CookingDatabase.SmokerJobRow job = db.findSmokerJob("station-1").orElseThrow();
            assertEquals(now, job.startedAtMs());
            assertEquals(3, job.rankLevel());
            assertEquals(2, db.listSmokerJobsByOwner(owner).size());
            assertEquals(2, db.listAllSmokerJobs().size());
            assertTrue(db.findSmokerJob("missing").isEmpty());

            // Admin fast-forward rolls every started_at_ms backwards by deltaMs.
            assertEquals(2, db.fastForwardAll(60_000L));
            assertEquals(now - 60_000L, db.findSmokerJob("station-1").orElseThrow().startedAtMs());
            assertEquals(now + 10_000L - 60_000L, db.findSmokerJob("station-2").orElseThrow().startedAtMs());

            // Upsert on the same station replaces the snapshot instead of duplicating.
            db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                    "station-1", owner.toString(), "Chef2", "[]", "[]", "{}", 5, now + 99_000L));
            CookingDatabase.SmokerJobRow replaced = db.findSmokerJob("station-1").orElseThrow();
            assertEquals(5, replaced.rankLevel());
            assertEquals("Chef2", replaced.ownerName());
            assertEquals(2, db.listAllSmokerJobs().size());

            assertTrue(db.deleteSmokerJob("station-1"));
            assertFalse(db.deleteSmokerJob("station-1"));
            assertTrue(db.findSmokerJob("station-1").isEmpty());
            assertEquals(1, db.listAllSmokerJobs().size());
        }
    }

    @Test
    void pendingRefundsCrudInsertListFilterAndDelete() throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        long now = 1_700_000_300_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("refunds.db"))) {
            db.insertPendingRefund(new CookingDatabase.PendingRefundRow(
                    "cook-refund-ai_overflow-aaa", p1.toString(), 100L, "cooking_ai_overflow_refund", now));
            // Convenience overload.
            db.insertPendingRefund("cook-refund-ai_overflow-bbb", p2, 100L, "cooking_ai_overflow_refund", now + 1);
            // Duplicate key is ignored (INSERT OR IGNORE), preserving durability semantics.
            db.insertPendingRefund(new CookingDatabase.PendingRefundRow(
                    "cook-refund-ai_overflow-aaa", p1.toString(), 999L, "duplicate", now + 2));

            List<CookingDatabase.PendingRefundRow> all = db.listAllPendingRefunds();
            assertEquals(2, all.size());
            assertEquals(100L, all.get(0).coins(), "first insert wins for a duplicate key");
            assertEquals(2, db.listPendingRefunds().size(), "alias matches listAllPendingRefunds");

            assertEquals(1, db.listPendingRefundsForPlayer(p1).size());
            assertEquals(1, db.listForPlayer(p1).size(), "alias matches listPendingRefundsForPlayer");
            assertEquals("cook-refund-ai_overflow-aaa", db.listForPlayer(p1).get(0).idempotencyKey());
            assertEquals(1, db.listPendingRefundsForPlayer(p2).size());
            assertTrue(db.listPendingRefundsForPlayer(UUID.randomUUID()).isEmpty());

            assertTrue(db.deletePendingRefund("cook-refund-ai_overflow-aaa"));
            assertFalse(db.deletePendingRefund("cook-refund-ai_overflow-aaa"));
            assertEquals(1, db.listAllPendingRefunds().size());
            assertTrue(db.listPendingRefundsForPlayer(p1).isEmpty());
        }
    }

    @Test
    void deleteStationAndSmokerJobDeletesBothAtomicallyAndPersists() throws Exception {
        UUID owner = UUID.randomUUID();
        long now = 1_700_000_600_000L;
        Path dbPath = temp.resolve("delete-station.db");
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPlacedStation(new CookingDatabase.PlacedStationRow(
                    "smoker-del", DishStation.SMOKER_HEARTH, "world", 7, 64, 7, 0.0f, owner.toString(), now));
            db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                    "smoker-del", owner.toString(), "Chef", "[\"ing:rice\"]", "[]", "{}", 3, now + 1));
            // Neighbouring station/job must survive.
            db.insertPlacedStation(new CookingDatabase.PlacedStationRow(
                    "smoker-keep", DishStation.SMOKER_HEARTH, "world", 8, 64, 7, 0.0f, owner.toString(), now));
            db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                    "smoker-keep", owner.toString(), "Chef", "[\"ing:rice\"]", "[]", "{}", 2, now + 2));

            db.deleteStationAndSmokerJob("smoker-del");
            assertTrue(db.findPlacedStation("smoker-del").isEmpty(), "station row deleted");
            assertTrue(db.findSmokerJob("smoker-del").isEmpty(), "smoker job deleted in same transaction");
            assertTrue(db.findPlacedStation("smoker-keep").isPresent(), "other station untouched");
            assertTrue(db.findSmokerJob("smoker-keep").isPresent(), "other smoker job untouched");

            // Deleting a missing id reports false (0-row contract), not an error.
            assertFalse(db.deleteStationAndSmokerJob("smoker-del"));
        }
        // Commit is durable across reopen: no stale job can resurrect the ingredients.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            assertTrue(reopened.findPlacedStation("smoker-del").isEmpty());
            assertTrue(reopened.findSmokerJob("smoker-del").isEmpty());
            assertTrue(reopened.findPlacedStation("smoker-keep").isPresent());
            assertTrue(reopened.findSmokerJob("smoker-keep").isPresent());
        }
    }

    @Test
    void tryReservePaidOverflowReservesAtomicallyAndReleaseRestoresConditionally() throws Exception {
        UUID player = UUID.randomUUID();
        String day = "2026-12-12";
        long t0 = 1_700_001_000_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("reserve.db"))) {
            // No existing row: first reservation wins and stamps last_used without counting.
            CookingDatabase.PaidOverflowReservation first =
                    db.tryReservePaidOverflow(player, day, t0, 10_000L);
            assertTrue(first.reserved());
            assertEquals(0L, first.previousLastUsedMs());
            assertEquals(0L, first.cooldownRemainingMs());
            CookingDatabase.AiDailyUsageRow usage = db.getAiUsage(player, day).orElseThrow();
            assertEquals(0, usage.count(), "reservation alone does not consume the daily count");
            assertEquals(t0, usage.lastUsedMs());

            // Parallel second reservation inside the cooldown is rejected atomically.
            CookingDatabase.PaidOverflowReservation second =
                    db.tryReservePaidOverflow(player, day, t0 + 1_000L, 10_000L);
            assertFalse(second.reserved());
            assertEquals(t0, second.previousLastUsedMs());
            assertEquals(9_000L, second.cooldownRemainingMs());
            assertEquals(t0, db.getAiUsage(player, day).orElseThrow().lastUsedMs(), "denial updates nothing");

            // Release with a stale expected value must not clobber the live reservation.
            db.releasePaidOverflowReservation(player, day, t0 - 1L, 0L);
            assertEquals(t0, db.getAiUsage(player, day).orElseThrow().lastUsedMs());

            // Release with the live reservation restores the previous timestamp.
            db.releasePaidOverflowReservation(player, day, t0, 0L);
            assertEquals(0L, db.getAiUsage(player, day).orElseThrow().lastUsedMs());

            // Existing paid usage: reservation preserves count, stamps last_used; release restores it.
            db.recordPaidAiUsage(player, day, t0);
            assertEquals(1, db.getAiUsage(player, day).orElseThrow().count());
            CookingDatabase.PaidOverflowReservation deniedEarly =
                    db.tryReservePaidOverflow(player, day, t0 + 5_000L, 10_000L);
            assertFalse(deniedEarly.reserved());
            assertEquals(5_000L, deniedEarly.cooldownRemainingMs());
            CookingDatabase.PaidOverflowReservation afterCd =
                    db.tryReservePaidOverflow(player, day, t0 + 10_000L, 10_000L);
            assertTrue(afterCd.reserved(), "exactly at cooldown boundary reserves");
            assertEquals(t0, afterCd.previousLastUsedMs());
            CookingDatabase.AiDailyUsageRow reservedUsage = db.getAiUsage(player, day).orElseThrow();
            assertEquals(1, reservedUsage.count(), "count unchanged by reservation");
            assertEquals(t0 + 10_000L, reservedUsage.lastUsedMs());
            db.releasePaidOverflowReservation(player, day, t0 + 10_000L, t0);
            CookingDatabase.AiDailyUsageRow released = db.getAiUsage(player, day).orElseThrow();
            assertEquals(1, released.count());
            assertEquals(t0, released.lastUsedMs(), "release restores previous last_used");
        }
    }

    @Test
    void pendingAiChargesCrudInsertListFilterAndDelete() throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        long now = 1_700_001_100_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("pending-charges.db"))) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    "cook-sink-ai_overflow-aaa", "cook-refund-ai_overflow-aaa",
                    p1.toString(), 100L, "cooking_ai_overflow_refund", now));
            db.insertPendingAiCharge(
                    "cook-sink-ai_overflow-bbb", "cook-refund-ai_overflow-bbb",
                    p2, 100L, "cooking_ai_overflow_refund", now + 1);
            // Duplicate charge key is ignored (INSERT OR IGNORE), first row wins.
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    "cook-sink-ai_overflow-aaa", "cook-refund-ai_overflow-other",
                    p1.toString(), 999L, "duplicate", now + 2));

            List<CookingDatabase.PendingAiChargeRow> all = db.listAllPendingAiCharges();
            assertEquals(2, all.size());
            assertEquals("cook-sink-ai_overflow-aaa", all.get(0).chargeKey());
            assertEquals("cook-refund-ai_overflow-aaa", all.get(0).refundKey());
            assertEquals(p1.toString(), all.get(0).playerUuid());
            assertEquals(100L, all.get(0).coins(), "first insert wins for a duplicate key");
            assertEquals("cooking_ai_overflow_refund", all.get(0).reason());
            assertEquals(now, all.get(0).createdAtMs());
            assertEquals(2, db.listPendingAiCharges().size(), "alias matches listAllPendingAiCharges");

            assertEquals(1, db.listPendingAiChargesForPlayer(p1).size());
            assertEquals("cook-refund-ai_overflow-aaa",
                    db.listPendingAiChargesForPlayer(p1).get(0).refundKey());
            assertEquals(1, db.listPendingAiChargesForPlayer(p2).size());
            assertTrue(db.listPendingAiChargesForPlayer(UUID.randomUUID()).isEmpty());

            assertTrue(db.deletePendingAiCharge("cook-sink-ai_overflow-aaa"));
            assertFalse(db.deletePendingAiCharge("cook-sink-ai_overflow-aaa"));
            assertEquals(1, db.listAllPendingAiCharges().size());
            assertTrue(db.listPendingAiChargesForPlayer(p1).isEmpty());
        }
    }

    @Test
    void migratesLegacyPlacedFeastsSchemaWithoutBuffColumns() throws Exception {
        Path legacyDb = temp.resolve("legacy.db");
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
             java.sql.Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE placed_feasts(
                      id TEXT PRIMARY KEY, world TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,
                      yaw REAL NOT NULL, owner_uuid TEXT NOT NULL, owner_name TEXT NOT NULL, dish_id TEXT NOT NULL,
                      display_name TEXT NOT NULL, stars INTEGER NOT NULL, servings_left INTEGER NOT NULL, max_servings INTEGER NOT NULL,
                      vessel_key TEXT NOT NULL, fish_credit TEXT NOT NULL, fish_habitat TEXT NOT NULL,
                      ai_combo_hash TEXT NOT NULL, eaters_json TEXT NOT NULL, placed_at INTEGER NOT NULL)
                    """);
            st.execute("""
                    INSERT INTO placed_feasts VALUES(
                      'old-1', 'world', 1, 64, 1, 0.0, 'u1', 'Chef', 'demon_king_feast', '魔王の大皿',
                      3, 6, 6, '', '', '', '', '[]', 1000)
                    """);
        }
        // Dot監査 4482520f rationale: this raw-JDBC fixture predates the operation journal
        // (existing DB, no ops journal/marker), so startup correctly ops-degrades as
        // missing-journal; this test pins only schema migration + DB reads below.
        try (CookingDatabase migrated = new CookingDatabase(legacyDb)) {
            assertTrue(migrated.operationJournal().isDegraded());
            CookingDatabase.PlacedFeastRow row = migrated.findFeast("old-1").orElseThrow();
            assertTrue(row.buffs().isEmpty());
            assertFalse(row.satiety());
            assertFalse(row.bizarre());
            assertEquals("", row.aiComment());
        }
    }

    @Test
    void migratesLegacyCookProfileSchemaWithoutJournalColumns() throws Exception {
        Path legacyDb = temp.resolve("legacy-profile.db");
        UUID legacyPlayer = UUID.randomUUID();
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
             java.sql.Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE cook_profile(
                      player_uuid TEXT PRIMARY KEY, xp INTEGER NOT NULL, rank_level INTEGER NOT NULL,
                      minigame_enabled INTEGER NOT NULL, claimed_milestones TEXT NOT NULL,
                      title TEXT NOT NULL, daily_bonus_day TEXT NOT NULL, updated_at INTEGER NOT NULL)
                    """);
            st.execute("INSERT INTO cook_profile VALUES('"
                    + legacyPlayer + "', 650, 4, 1, 'dex_10', '', '', 1000)");
        }
        // Dot監査 4482520f rationale: pre-operation-journal DB fixture (see placed-feasts
        // migration above) — ops-degraded by design; assertions cover DB migration only.
        try (CookingDatabase migrated = new CookingDatabase(legacyDb)) {
            assertTrue(migrated.operationJournal().isDegraded());
            CookingDatabase.ProfileRow profile = migrated.getOrCreateProfile(legacyPlayer, 2_000L);
            assertEquals(650L, profile.xp(), "legacy xp preserved through migration");
            assertEquals(0, profile.threeStarCooks(), "new column defaults to 0");
            assertEquals(0, profile.feastGuestsServed(), "new column defaults to 0");
            assertTrue(profile.masteredStations().isEmpty(), "new column defaults to empty");
            assertTrue(profile.hasClaimedMilestone("dex_10"));

            CookingDatabase.ProfileRow after = migrated.recordThreeStarCook(legacyPlayer, DishStation.CAULDRON, 3_000L);
            assertEquals(1, after.threeStarCooks());
            assertEquals(Set.of("CAULDRON"), after.masteredStations());
        }
    }

    @Test
    void compactTmpSiblingTraceAloneDegradesMissingOpsJournalWithoutRecreatingIt() throws Exception {
        // Dot 受付c2181385 (P2): DurabilityJournal compaction writes
        // cooking-durability-journal.jsonl.compact.tmp (not ...jsonl.tmp). With no DB, no
        // ops journal and no legacy journal, that lone trace is history evidence: startup
        // must degrade the ops journal as missing-journal instead of proving a true first
        // run, and must not recreate an empty ops journal.
        Path dir = temp.resolve("compact-tmp-only");
        Files.createDirectories(dir);
        Path dbPath = dir.resolve("cooking.db");
        Path opsPath = dir.resolve(CookingOperationJournal.FILE_NAME);
        Path compactTmp = dir.resolve("cooking-durability-journal.jsonl.compact.tmp");
        Files.writeString(compactTmp, "partial-compact\n", StandardCharsets.UTF_8);
        assertFalse(Files.exists(dbPath));
        assertFalse(Files.exists(opsPath));
        assertFalse(Files.exists(dir.resolve("cooking-durability-journal.jsonl")));

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            assertTrue(db.operationJournal().isDegraded());
            assertEquals("missing-journal", db.operationJournal().issue());
            assertTrue(db.isOperationLifecycleBlocked());
            assertFalse(Files.exists(opsPath),
                    "missing-journal degrade must not recreate an empty ops journal");
            assertEquals("partial-compact\n", Files.readString(compactTmp, StandardCharsets.UTF_8),
                    "the compaction trace itself is left untouched while blocked");
        }
    }

    @Test
    void chefJournalCountersTitlesAndPaidAiUsage() throws Exception {
        UUID player = UUID.randomUUID();
        long now = 1_700_000_400_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("journal.db"))) {
            // recordThreeStarCook: repeats on one station do not duplicate the mastered set.
            db.recordThreeStarCook(player, DishStation.CAULDRON, now);
            CookingDatabase.ProfileRow twice = db.recordThreeStarCook(player, DishStation.CAULDRON, now + 1);
            assertEquals(2, twice.threeStarCooks());
            assertEquals(Set.of("CAULDRON"), twice.masteredStations());
            CookingDatabase.ProfileRow third = db.recordThreeStarCook(player, DishStation.SKILLET, now + 2);
            assertEquals(3, third.threeStarCooks());
            assertEquals(Set.of("CAULDRON", "SKILLET"), third.masteredStations());
            assertTrue(third.hasMasteredStation(DishStation.SKILLET));
            assertFalse(third.hasMasteredStation(DishStation.STONE_OVEN));

            assertEquals(1, db.incrementFeastGuestsServed(player, now + 3).feastGuestsServed());
            assertEquals(2, db.incrementFeastGuestsServed(player, now + 4).feastGuestsServed());

            CookingDatabase.ProfileRow titled = db.setActiveTitle(player, "丁寧な仕事人", now + 5);
            assertEquals("丁寧な仕事人", titled.title());
            assertEquals("六道具の匠", db.setTitle(player, "六道具の匠", now + 6).title());

            CookingDatabase.AiDailyUsageRow paid = db.recordPaidAiUsage(player, "2026-12-06", now + 7);
            assertEquals(1, paid.count());
            CookingDatabase.AiDailyUsageRow paid2 = db.recordPaidAiUsage(player, "2026-12-06", now + 8);
            assertEquals(2, paid2.count());
            assertEquals(now + 8, paid2.lastUsedMs());
            assertEquals(1, db.recordPaidAiUsage(player, "2026-12-07", now + 9).count());
            assertEquals(0, db.getAiUsage(UUID.randomUUID(), "2026-12-06").map(r -> r.count()).orElse(0));
        }
    }

    @Test
    void countAiDiscoveriesExcludesBizarreRecipes() throws Exception {
        UUID discoverer = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        long now = 1_700_000_500_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("discoveries.db"))) {
            insertAiRecipe(db, "ai:000000000001", discoverer, false, "Chef", now);
            insertAiRecipe(db, "ai:000000000002", discoverer, false, "Chef", now + 1);
            insertAiRecipe(db, "ai:000000000003", discoverer, true, "Chef", now + 2);
            insertAiRecipe(db, "ai:000000000004", other, false, "Other", now + 3);

            assertEquals(2, db.countAiDiscoveriesByPlayer(discoverer), "bizarre discovery excluded");
            assertEquals(1, db.countAiDiscoveriesByPlayer(other));
            assertEquals(0, db.countAiDiscoveriesByPlayer(UUID.randomUUID()));
        }
    }

    @Test
    void deleteStationAndSmokerJobRollsBackFirstDeleteOnSecondStatementSqlFailure() throws Exception {
        UUID owner = UUID.randomUUID();
        long now = 1_700_002_000_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("tx-sql-fail.db"))) {
            insertStationAndJob(db, "tx-sql", owner, now);

            // Real-connection fault injection: the 2nd DELETE (placed_stations) aborts.
            executeSql(db, "CREATE TRIGGER fail_station_delete BEFORE DELETE ON placed_stations "
                    + "BEGIN SELECT RAISE(ABORT, 'injected delete failure'); END");
            assertThrows(SQLException.class, () -> db.deleteStationAndSmokerJob("tx-sql"));
            assertTrue(db.findPlacedStation("tx-sql").isPresent(), "station row survives");
            assertTrue(db.findSmokerJob("tx-sql").isPresent(),
                    "1st DELETE (smoker job) was truly rolled back");

            // autoCommit was restored: the next DB operation works normally.
            insertStationAndJob(db, "tx-after", owner, now + 1);
            assertTrue(db.findPlacedStation("tx-after").isPresent());

            executeSql(db, "DROP TRIGGER IF EXISTS fail_station_delete");
            assertTrue(db.deleteStationAndSmokerJob("tx-sql"), "delete succeeds once fault clears");
            assertTrue(db.findPlacedStation("tx-sql").isEmpty());
            assertTrue(db.findSmokerJob("tx-sql").isEmpty());
        }
    }

    @Test
    void removeStationAndJobToOutboxRollsBackEverythingOnSecondStatementSqlFailure() throws Exception {
        UUID owner = UUID.randomUUID();
        long now = 1_700_002_100_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("tx-outbox-sql-fail.db"))) {
            insertStationAndJob(db, "tx-outbox", owner, now);
            executeSql(db, "CREATE TRIGGER fail_station_delete_ob BEFORE DELETE ON placed_stations "
                    + "BEGIN SELECT RAISE(ABORT, 'injected delete failure'); END");
            List<CookingDatabase.OutboxEntry> entries = List.of(
                    new CookingDatabase.OutboxEntry(owner, "utensil", "iron_skillet", 1));
            assertThrows(SQLException.class,
                    () -> db.removeStationAndJobToOutbox("tx-outbox", entries, now));
            assertTrue(db.findPlacedStation("tx-outbox").isPresent(), "station survives");
            assertTrue(db.findSmokerJob("tx-outbox").isPresent(), "job delete rolled back");
            assertTrue(db.listPendingDeliveries(owner).isEmpty(), "no outbox rows written");

            executeSql(db, "DROP TRIGGER IF EXISTS fail_station_delete_ob");
            CookingDatabase.OutboxCommitResult res =
                    db.removeStationAndJobToOutbox("tx-outbox", entries, now);
            assertTrue(res.committed());
            assertEquals(1, res.deliveryIds().size());
            assertTrue(db.findPlacedStation("tx-outbox").isEmpty());
            assertEquals(1, db.listPendingDeliveries(owner).size());
        }
    }

    @Test
    void singleTxRollsBackOnRuntimeExceptionFromTxHookAndRestoresAutoCommit() throws Exception {
        UUID owner = UUID.randomUUID();
        long now = 1_700_002_200_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("tx-runtime-fail.db"))) {
            insertStationAndJob(db, "tx-rt", owner, now);
            db.setTxHookForTest(() -> {
                throw new IllegalStateException("injected runtime failure");
            });

            assertThrows(IllegalStateException.class, () -> db.deleteStationAndSmokerJob("tx-rt"));
            assertTrue(db.findPlacedStation("tx-rt").isPresent());
            assertTrue(db.findSmokerJob("tx-rt").isPresent(), "1st DELETE rolled back on RuntimeException");

            assertThrows(IllegalStateException.class, () -> db.cancelSmokerJobToOutbox(
                    "tx-rt",
                    List.of(new CookingDatabase.OutboxEntry(owner, "custom", "thing", 1)),
                    now));
            assertTrue(db.findSmokerJob("tx-rt").isPresent(), "job delete rolled back on RuntimeException");
            assertTrue(db.listPendingDeliveries(owner).isEmpty(), "no outbox rows written");

            // autoCommit restored: subsequent operations succeed immediately.
            db.setTxHookForTest(null);
            insertStationAndJob(db, "tx-rt-after", owner, now + 1);
            assertTrue(db.findPlacedStation("tx-rt-after").isPresent());
            assertTrue(db.deleteStationAndSmokerJob("tx-rt"));
            assertTrue(db.findSmokerJob("tx-rt").isEmpty());
        }
    }

    @Test
    void outboxCancelClaimAndRemoveCommitJobDeletionAndEntriesAtomically() throws Exception {
        UUID owner = UUID.randomUUID();
        long now = 1_700_002_300_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("outbox-happy.db"))) {
            insertStationAndJob(db, "ob-1", owner, now);

            // cancel: job deleted, both refund entries land in pending_deliveries.
            CookingDatabase.OutboxCommitResult cancelled = db.cancelSmokerJobToOutbox("ob-1", List.of(
                    new CookingDatabase.OutboxEntry(owner, "item_b64", "item_b64:AAA", 1),
                    new CookingDatabase.OutboxEntry(owner, "seasoning", "gold_leaf", 2)), now);
            assertTrue(cancelled.committed());
            assertEquals(2, cancelled.deliveryIds().size());
            assertNotEquals(cancelled.deliveryIds().get(0), cancelled.deliveryIds().get(1));
            assertTrue(db.findSmokerJob("ob-1").isEmpty(), "job deleted by cancel");
            assertTrue(db.findPlacedStation("ob-1").isPresent(), "station itself remains");
            List<CookingDatabase.PendingDeliveryRow> afterCancel = db.listPendingDeliveries(owner);
            assertEquals(2, afterCancel.size());
            assertEquals(List.of("item_b64:AAA", "gold_leaf"),
                    afterCancel.stream().map(CookingDatabase.PendingDeliveryRow::itemId).toList());
            CookingDatabase.PendingDeliveryRow first =
                    db.findPendingDelivery(cancelled.deliveryIds().get(0)).orElseThrow();
            assertEquals(owner.toString(), first.playerUuid());
            assertEquals(0, first.deliveredCount());

            // claim: job deleted, finished result lands in pending_deliveries.
            db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                    "ob-1", owner.toString(), "Chef", "[\"ing:rice\"]", "[]", "{}", 3, now + 10));
            CookingDatabase.OutboxCommitResult claimed = db.claimSmokerJobToOutbox("ob-1",
                    new CookingDatabase.OutboxEntry(owner, "custom", "finished_dish", 1), now + 11);
            assertTrue(claimed.committed());
            assertEquals(1, claimed.deliveryIds().size());
            assertTrue(db.findSmokerJob("ob-1").isEmpty());
            assertEquals(3, db.listPendingDeliveries(owner).size());

            // claim with a null result still commits the job deletion, with an empty outbox.
            db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                    "ob-1", owner.toString(), "Chef", "[]", "[]", "{}", 1, now + 20));
            CookingDatabase.OutboxCommitResult claimedNull =
                    db.claimSmokerJobToOutbox("ob-1", null, now + 21);
            assertTrue(claimedNull.committed());
            assertTrue(claimedNull.deliveryIds().isEmpty());
            assertTrue(db.findSmokerJob("ob-1").isEmpty());
            assertEquals(3, db.listPendingDeliveries(owner).size());

            // remove: station + job deleted together with the utensil-return entry.
            db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                    "ob-1", owner.toString(), "Chef", "[\"ing:rice\"]", "[]", "{}", 2, now + 30));
            CookingDatabase.OutboxCommitResult removed = db.removeStationAndJobToOutbox("ob-1", List.of(
                    new CookingDatabase.OutboxEntry(owner, "item_b64", "item_b64:BBB", 1),
                    new CookingDatabase.OutboxEntry(owner, "utensil", "smoker_hearth", 1)), now + 31);
            assertTrue(removed.committed());
            assertEquals(2, removed.deliveryIds().size());
            assertTrue(db.findPlacedStation("ob-1").isEmpty(), "station deleted by remove");
            assertTrue(db.findSmokerJob("ob-1").isEmpty(), "job deleted by remove");
            assertEquals(5, db.listPendingDeliveries(owner).size());
        }
    }

    @Test
    void outboxAndDeleteZeroRowContractsWriteNothing() throws Exception {
        UUID player = UUID.randomUUID();
        long now = 1_700_002_400_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("outbox-zero.db"))) {
            CookingDatabase.OutboxEntry entry =
                    new CookingDatabase.OutboxEntry(player, "custom", "thing", 1);
            assertFalse(db.cancelSmokerJobToOutbox("missing", List.of(entry), now).committed());
            assertFalse(db.claimSmokerJobToOutbox("missing", entry, now).committed());
            assertFalse(db.removeStationAndJobToOutbox("missing", List.of(entry), now).committed());
            assertFalse(db.deleteStationAndSmokerJob("missing"));
            assertTrue(db.listPendingDeliveries(player).isEmpty(), "0-row paths write no pending rows");
            assertTrue(db.listAllSmokerJobs().isEmpty());
            assertTrue(db.listAllPlacedStations().isEmpty());

            // Station without a job: remove still commits (station affected > 0).
            db.insertPlacedStation(new CookingDatabase.PlacedStationRow(
                    "station-only", DishStation.SKILLET, "world", 1, 64, 1, 0.0f, player.toString(), now));
            assertTrue(db.removeStationAndJobToOutbox("station-only", List.of(entry), now).committed());
            assertTrue(db.findPlacedStation("station-only").isEmpty());
            assertEquals(1, db.listPendingDeliveries(player).size());
        }
    }

    @Test
    void pendingDeliveryProgressIsMonotonicAndFindableByNumericId() throws Exception {
        UUID player = UUID.randomUUID();
        long now = 1_700_002_500_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("progress.db"))) {
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "777001", player.toString(), "custom", "thing", 5, 0L, now));
            assertEquals(0, db.findPendingDelivery(777_001L).orElseThrow().deliveredCount());

            assertTrue(db.updatePendingDeliveryProgress(777_001L, 2));
            assertEquals(2, db.findPendingDelivery(777_001L).orElseThrow().deliveredCount());
            assertTrue(db.updatePendingDeliveryProgress(777_001L, 1), "smaller update still matches the row");
            assertEquals(2, db.findPendingDelivery(777_001L).orElseThrow().deliveredCount(),
                    "MAX() keeps progress monotonic");
            assertFalse(db.updatePendingDeliveryProgress(424_242L, 1), "missing id updates nothing");
            assertTrue(db.findPendingDelivery(424_242L).isEmpty());
            assertEquals(2, db.listPendingDeliveries(player).get(0).deliveredCount());
        }
    }

    @Test
    void durabilityJournalSurvivesRestartSkipsCorruptLinesAndTracksResolution() throws Exception {
        Path journalPath = temp.resolve("nested/dir/cooking-durability-journal.jsonl");
        UUID player = UUID.randomUUID();
        long now = 1_700_002_600_000L;

        DurabilityJournal journal = new DurabilityJournal(journalPath);
        assertTrue(Files.isDirectory(journalPath.getParent()), "parent directory auto-created");
        journal.appendDeliveryProgress(42L, 1);
        journal.appendDeliveryProgress(42L, 3);
        journal.appendDeliveryProgress(42L, 2);
        journal.appendDeliveryCompleted(42L);
        journal.appendDeliveryCompleted(43L);
        CookingDatabase.PendingAiChargeRow charge = new CookingDatabase.PendingAiChargeRow(
                "cook-sink-ai_overflow-x", "cook-refund-ai_overflow-x",
                player.toString(), 100L, "cooking_ai_overflow_refund", now);
        assertTrue(journal.appendPendingAiCharge(charge));
        // Duplicate append of the same charge key is deduplicated (no second entity line).
        assertTrue(journal.appendPendingAiCharge(charge));
        assertEquals(1, journal.readUnresolvedAiCharges().size());
        // Clean-journal resolution succeeds and is fsynced before memory changes (B-271 §3.2).
        assertTrue(journal.markAiChargeResolved("cook-sink-ai_overflow-x"));
        assertTrue(journal.readUnresolvedAiCharges().isEmpty());

        CookingDatabase.PendingRefundRow refund = new CookingDatabase.PendingRefundRow(
                "cook-refund-ai_overflow-y", player.toString(), 100L,
                "cooking_ai_overflow_refund", now + 1);
        assertTrue(journal.appendPendingRefund(refund));

        // Corrupt lines must be skipped with a warning and readable lines stay readable,
        // but the load is incomplete from here on (B-271 fail-closed generation freeze).
        Files.writeString(journalPath, "GARBAGE\tNaN\tzzz\nDELIVERY_PROG\tNaN\t1\n{\"broken\"\n",
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);

        DurabilityJournal reopened = new DurabilityJournal(journalPath);
        assertEquals(journalPath.toAbsolutePath(), reopened.journalPath());
        assertTrue(reopened.isLoadIncomplete(), "corrupt lines mark the load incomplete");
        assertEquals(3, reopened.readDeliveryProgress().get(42L), "max progress wins across restart");
        assertEquals(Set.of(42L, 43L), reopened.readCompletedDeliveryIds());
        assertTrue(reopened.readUnresolvedAiCharges().isEmpty(), "resolved charge stays resolved");
        assertEquals(List.of(refund), reopened.readUnresolvedRefunds());

        // B-271 revised contract (supersedes the pre-B-271 expectation that a resolution
        // marker could still be appended after corrupt lines): while corrupt lines exist,
        // the resolution stamp is refused, memory stays unresolved, and nothing is written.
        assertFalse(reopened.markRefundResolved("cook-refund-ai_overflow-y"),
                "resolution markers are refused while the journal load is incomplete");
        assertEquals(List.of(refund), reopened.readUnresolvedRefunds(),
                "a refused resolution must not change unresolved memory");
        DurabilityJournal reopenedAgain = new DurabilityJournal(journalPath);
        assertTrue(reopenedAgain.isLoadIncomplete());
        assertEquals(List.of(refund), reopenedAgain.readUnresolvedRefunds(),
                "the refused resolution was never persisted");
    }

    @Test
    void migratesLegacyPendingDeliveriesSchemaWithoutDeliveredCount() throws Exception {
        Path legacyDb = temp.resolve("legacy-pending.db");
        UUID player = UUID.randomUUID();
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
             Statement st = conn.createStatement()) {
            st.execute("""
                    CREATE TABLE pending_deliveries(
                      id TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, item_kind TEXT NOT NULL,
                      item_id TEXT NOT NULL, amount INTEGER NOT NULL, coins_paid INTEGER NOT NULL,
                      created_at INTEGER NOT NULL)
                    """);
            st.execute("INSERT INTO pending_deliveries VALUES('legacy-1', '" + player
                    + "', 'custom', 'thing', 3, 0, 1000)");
        }
        // Dot監査 4482520f rationale: pre-operation-journal DB fixture (see placed-feasts
        // migration above) — ops-degraded by design; assertions cover DB migration only.
        try (CookingDatabase migrated = new CookingDatabase(legacyDb)) {
            assertTrue(migrated.operationJournal().isDegraded());
            List<CookingDatabase.PendingDeliveryRow> rows = migrated.listPendingDeliveries(player);
            assertEquals(1, rows.size());
            assertEquals("legacy-1", rows.get(0).id());
            assertEquals(0, rows.get(0).deliveredCount(), "migrated column defaults to 0");
            migrated.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "legacy-2", player.toString(), "custom", "thing2", 1, 0L, 2_000L, 1));
            assertTrue(migrated.findPendingDelivery(0L).isEmpty(),
                    "non-numeric legacy ids simply do not match numeric lookups");
            assertEquals(2, migrated.listPendingDeliveries(player).size());
            assertEquals(1, migrated.listPendingDeliveries(player).get(1).deliveredCount());
        }
    }

    @Test
    void pendingDeliveryProgressAndJournalSupportUuidStringIds() throws Exception {
        UUID player = UUID.randomUUID();
        String uuidId = UUID.randomUUID().toString();
        long now = 1_700_002_700_000L;
        Path journalPath;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("uuid-progress.db"))) {
            // Shop-purchase rows carry UUID-string ids in the TEXT id column.
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    uuidId, player.toString(), "item_b64", "item_b64:AAA", 3, 0L, now));
            assertTrue(db.updatePendingDeliveryProgress(uuidId, 2));
            assertEquals(2, db.findPendingDelivery(uuidId).orElseThrow().deliveredCount());
            assertTrue(db.updatePendingDeliveryProgress(uuidId, 1));
            assertEquals(2, db.findPendingDelivery(uuidId).orElseThrow().deliveredCount(),
                    "String-id progress stays monotonic");
            assertFalse(db.updatePendingDeliveryProgress(UUID.randomUUID().toString(), 1));
            assertEquals(2, db.listPendingDeliveries(player).get(0).deliveredCount());

            DurabilityJournal journal = db.durabilityJournal();
            journalPath = journal.journalPath();
            journal.appendDeliveryProgress(uuidId, 2);
            journal.appendDeliveryProgress(uuidId, 1);
            journal.appendDeliveryCompleted(uuidId);
            journal.appendDeliveryProgress("weird\tid\nwith-breaks", 5);
            journal.appendDeliveryProgress(99L, 4);
        }

        DurabilityJournal reopened = new DurabilityJournal(journalPath);
        assertEquals(2, reopened.readDeliveryProgressByKey().get(uuidId),
                "UUID-string progress survives restart");
        assertTrue(reopened.readCompletedDeliveryKeys().contains(uuidId));
        assertEquals(5, reopened.readDeliveryProgressByKey().get("weird\tid\nwith-breaks"),
                "escaping round-trips arbitrary string keys");
        // Long views expose only numeric keys, keeping the previous contract intact.
        assertEquals(java.util.Map.of(99L, 4), reopened.readDeliveryProgress());
        assertTrue(reopened.readCompletedDeliveryIds().isEmpty());
    }

    @Test
    void outboxIdsAreStrictlyMonotonicEvenAfterPendingDeliveriesAreEmptied() throws Exception {
        UUID owner = UUID.randomUUID();
        long now = 1_700_002_800_000L;
        Path dbPath = temp.resolve("outbox-seq.db");
        long firstId;
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            insertStationAndJob(db, "seq-station", owner, now);
            CookingDatabase.OutboxCommitResult first = db.cancelSmokerJobToOutbox("seq-station", List.of(
                    new CookingDatabase.OutboxEntry(owner, "custom", "thing", 1)), now);
            assertTrue(first.committed());
            firstId = first.deliveryIds().get(0);

            // Delivery completes: journal records DELIVERY_DONE, row deleted, table empty again.
            // The old MAX(id)-only allocation would now reissue id 1 and collide with the journal.
            db.durabilityJournal().appendDeliveryCompleted(firstId);
            assertTrue(db.deletePendingDelivery(String.valueOf(firstId)));
            assertTrue(db.listPendingDeliveries(owner).isEmpty(), "pending_deliveries emptied");

            // Next allocation must strictly increase instead of reusing the completed id.
            db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                    "seq-station", owner.toString(), "Chef", "[]", "[]", "{}", 1, now + 10));
            CookingDatabase.OutboxCommitResult second = db.claimSmokerJobToOutbox("seq-station",
                    new CookingDatabase.OutboxEntry(owner, "custom", "thing2", 1), now + 11);
            assertTrue(second.committed());
            long secondId = second.deliveryIds().get(0);
            assertTrue(secondId > firstId,
                    "completed id " + firstId + " must never be reissued, got " + secondId);
            assertTrue(db.deletePendingDelivery(String.valueOf(secondId)));
        }
        // The persisted sequence also keeps ids increasing across a reopen.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            insertStationAndJob(reopened, "seq-station-2", owner, now + 20);
            CookingDatabase.OutboxCommitResult third = reopened.removeStationAndJobToOutbox(
                    "seq-station-2",
                    List.of(new CookingDatabase.OutboxEntry(owner, "utensil", "smoker_hearth", 1)),
                    now + 21);
            assertTrue(third.committed());
            assertTrue(third.deliveryIds().get(0) > firstId + 1,
                    "ids keep increasing across reopen, got " + third.deliveryIds().get(0));
        }
    }

    @Test
    void durabilityJournalIncrementalReloadAvoidsFullReparseAndPicksUpExternalAppends() throws Exception {
        Path journalPath = temp.resolve("incremental/cooking-durability-journal.jsonl");
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        journal.appendDeliveryProgress(1001L, 1);
        journal.appendDeliveryCompleted(1002L);
        journal.appendDeliveryProgress(1003L, 2);

        // Own appends advanced the consumed offset: repeated reads must not re-read the file.
        long readsAfterAppends = journal.fileReadCountForTest();
        assertEquals(2, journal.readDeliveryProgress().get(1003L));
        journal.readDeliveryProgressByKey();
        journal.readCompletedDeliveryKeys();
        journal.readCompletedDeliveryIds();
        journal.readUnresolvedAiCharges();
        journal.readUnresolvedRefunds();
        assertEquals(1003L, journal.maxNumericDeliveryId());
        assertEquals(1003L, journal.maxNumericDeliveryId(), "maxNumericDeliveryId is O(1) on a stable file");
        assertEquals(readsAfterAppends, journal.fileReadCountForTest(),
                "unchanged journal must short-circuit with zero disk reads");

        // An external append is picked up by reading only the new tail, exactly once.
        Files.writeString(journalPath, "DELIVERY_PROG\t2001\t4\nDELIVERY_DONE\t2002\nHIGH_WATER\t1999\n",
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
        long readsBeforeExternal = journal.fileReadCountForTest();
        assertEquals(4, journal.readDeliveryProgress().get(2001L), "external tail line applied");
        assertTrue(journal.readCompletedDeliveryKeys().contains("2002"));
        assertEquals(2002L, journal.maxNumericDeliveryId(), "DELIVERY_DONE 2002 beats HIGH_WATER 1999");
        assertEquals(readsBeforeExternal + 1, journal.fileReadCountForTest(),
                "external append costs exactly one incremental read");
        journal.readDeliveryProgress();
        journal.maxNumericDeliveryId();
        assertEquals(readsBeforeExternal + 1, journal.fileReadCountForTest(),
                "already-consumed tail is not re-read");

        // A bare HIGH_WATER line alone raises the monotonic mark.
        Files.writeString(journalPath, "HIGH_WATER\t3000\n",
                StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
        assertEquals(3000L, journal.maxNumericDeliveryId(), "HIGH_WATER advances the mark on its own");
    }

    @Test
    void durabilityJournalCompactionBoundsHistoryWhilePreservingActiveReplayAndHighWater() throws Exception {
        Path dbPath = temp.resolve("compact.db");
        UUID player = UUID.randomUUID();
        long now = 1_700_003_000_000L;
        Path journalPath;
        long sizeBefore;
        int trackedBefore;
        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            DurabilityJournal journal = db.durabilityJournal();
            journalPath = journal.journalPath();
            // Keep auto-compaction out of the setup phase; it is exercised explicitly below.
            db.setJournalCompactThresholdForTest(Integer.MAX_VALUE);

            // 300 completed deliveries whose DB rows are then deleted.
            for (int i = 1; i <= 300; i++) {
                db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                        String.valueOf(i), player.toString(), "custom", "thing-" + i, 1, 0L, now + i));
                journal.appendDeliveryProgress(i, 1);
                journal.appendDeliveryCompleted(i);
            }
            for (int i = 1; i <= 300; i++) {
                assertTrue(db.deletePendingDelivery(String.valueOf(i)));
            }
            // One completed delivery whose DB row survives (failed DELETE): replay guard must stay.
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "301", player.toString(), "custom", "thing-301", 1, 0L, now + 301));
            journal.appendDeliveryProgress(301L, 1);
            journal.appendDeliveryCompleted(301L);

            // 30 resolved AI charges / refunds (DB rows deleted too) + 1 unresolved of each.
            for (int i = 0; i < 30; i++) {
                CookingDatabase.PendingAiChargeRow resolvedCharge = new CookingDatabase.PendingAiChargeRow(
                        "charge-resolved-" + i, "refund-for-charge-" + i,
                        player.toString(), 100L, "cooking_ai_overflow_refund", now + 1000 + i);
                db.insertPendingAiCharge(resolvedCharge);
                journal.appendPendingAiCharge(resolvedCharge);
                journal.markAiChargeResolved(resolvedCharge.chargeKey());
                assertTrue(db.deletePendingAiCharge(resolvedCharge.chargeKey()));

                CookingDatabase.PendingRefundRow resolvedRefund = new CookingDatabase.PendingRefundRow(
                        "refund-resolved-" + i, player.toString(), 100L,
                        "cooking_ai_overflow_refund", now + 2000 + i);
                db.insertPendingRefund(resolvedRefund);
                journal.appendPendingRefund(resolvedRefund);
                journal.markRefundResolved(resolvedRefund.idempotencyKey());
                assertTrue(db.deletePendingRefund(resolvedRefund.idempotencyKey()));
            }
            CookingDatabase.PendingAiChargeRow keepCharge = new CookingDatabase.PendingAiChargeRow(
                    "charge-keep", "refund-keep", player.toString(), 50L,
                    "cooking_ai_overflow_refund", now + 3000);
            db.insertPendingAiCharge(keepCharge);
            journal.appendPendingAiCharge(keepCharge);
            CookingDatabase.PendingRefundRow keepRefund = new CookingDatabase.PendingRefundRow(
                    "refund-keep", player.toString(), 50L, "cooking_ai_overflow_refund", now + 3001);
            db.insertPendingRefund(keepRefund);
            journal.appendPendingRefund(keepRefund);

            assertEquals(301L, journal.maxNumericDeliveryId());
            sizeBefore = Files.size(journalPath);
            trackedBefore = journal.trackedEntryCount();
            assertTrue(trackedBefore > 600, "setup should hold unbounded history, tracked=" + trackedBefore);

            // Manual compaction bounds both the file and the in-memory mirror.
            assertTrue(db.compactDurabilityJournal(), "manual compaction succeeds");
            long sizeAfter = Files.size(journalPath);
            int trackedAfter = journal.trackedEntryCount();
            assertTrue(sizeAfter < sizeBefore / 2,
                    "file shrinks drastically: " + sizeBefore + " -> " + sizeAfter);
            assertTrue(trackedAfter < trackedBefore / 2,
                    "memory shrinks drastically: " + trackedBefore + " -> " + trackedAfter);
            assertTrue(journal.readCompletedDeliveryKeys().contains("301"),
                    "DB-surviving completed delivery keeps its replay guard");
            assertFalse(journal.readCompletedDeliveryKeys().contains("42"),
                    "DB-deleted completed delivery is compacted away");
            assertEquals(List.of(keepCharge), journal.readUnresolvedAiCharges(),
                    "unresolved charge survives, resolved charges are gone");
            assertEquals(List.of(keepRefund), journal.readUnresolvedRefunds(),
                    "unresolved refund survives, resolved refunds are gone");
            assertEquals(301L, journal.maxNumericDeliveryId(), "high-water mark is never decreased");
            assertTrue(Files.readString(journalPath, StandardCharsets.UTF_8).contains("HIGH_WATER\t301"),
                    "compacted file starts from the persisted high-water mark");
        }

        // Reopen (startup compaction is idempotent): active replay + unresolved rows survive.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            DurabilityJournal journal = reopened.durabilityJournal();
            assertTrue(journal.readCompletedDeliveryKeys().contains("301"),
                    "replay guard survives reopen while the DB row exists");
            assertFalse(journal.readCompletedDeliveryKeys().contains("7"));
            assertEquals(1, journal.readUnresolvedAiCharges().size());
            assertEquals("charge-keep", journal.readUnresolvedAiCharges().get(0).chargeKey());
            assertEquals(1, journal.readUnresolvedRefunds().size());
            assertEquals("refund-keep", journal.readUnresolvedRefunds().get(0).idempotencyKey());
            assertEquals(301L, journal.maxNumericDeliveryId());

            // Threshold-driven auto-compaction on the next successful delete.
            reopened.setJournalCompactThresholdForTest(4);
            assertTrue(reopened.deletePendingDelivery("301"));
            assertTrue(reopened.listPendingDeliveries(player).isEmpty(), "pending_deliveries emptied");
            assertFalse(journal.readCompletedDeliveryKeys().contains("301"),
                    "auto-compaction drops the now-deleted completed delivery");
            assertEquals(301L, journal.maxNumericDeliveryId(), "HIGH_WATER retained by auto-compaction");
        }

        // Empty pending_deliveries + reopen: the high-water mark still blocks id reuse.
        try (CookingDatabase reopenedEmpty = new CookingDatabase(dbPath)) {
            DurabilityJournal journal = reopenedEmpty.durabilityJournal();
            assertTrue(reopenedEmpty.listPendingDeliveries(player).isEmpty());
            assertEquals(301L, journal.maxNumericDeliveryId(),
                    "HIGH_WATER survives with pending_deliveries empty across reopen");
            assertEquals(1, journal.readUnresolvedAiCharges().size(),
                    "unresolved charge survives repeated compaction");
            insertStationAndJob(reopenedEmpty, "seq-after-compact", player, now + 9000);
            CookingDatabase.OutboxCommitResult allocated = reopenedEmpty.claimSmokerJobToOutbox(
                    "seq-after-compact",
                    new CookingDatabase.OutboxEntry(player, "custom", "thing-after", 1),
                    now + 9001);
            assertTrue(allocated.committed());
            assertTrue(allocated.deliveryIds().get(0) > 301L,
                    "next outbox id must never reuse a compacted id, got " + allocated.deliveryIds().get(0));
        }
    }

    @Test
    void insertPendingDeliveriesAtomicRollsBackPrefixOnTriggerAndRuntimeFailureAndIsIdempotent() throws Exception {
        UUID player = UUID.randomUUID();
        long now = 1_700_003_100_000L;
        String batchKey = "batch-refund-1";
        List<CookingDatabase.OutboxEntry> entries = List.of(
                new CookingDatabase.OutboxEntry(player, "custom", "itemA", 1),
                new CookingDatabase.OutboxEntry(player, "custom", "itemB", 2));
        try (CookingDatabase db = new CookingDatabase(temp.resolve("atomic-batch.db"))) {
            // Empty/null batches commit nothing; blank batch keys are rejected.
            assertTrue(db.insertPendingDeliveriesAtomic(batchKey, null, now).committed());
            assertTrue(db.insertPendingDeliveriesAtomic(batchKey, List.of(), now).deliveryIds().isEmpty());
            assertThrows(IllegalArgumentException.class,
                    () -> db.insertPendingDeliveriesAtomic(" ", entries, now));
            assertThrows(IllegalArgumentException.class,
                    () -> db.insertPendingDeliveriesAtomic(null, entries, now));
            assertTrue(db.listPendingDeliveries(player).isEmpty());

            // Real SQLite trigger aborts only the 2nd insert (itemB): itemA must roll back,
            // and repeated failures must never accumulate a prefix.
            executeSql(db, "CREATE TRIGGER fail_item_b BEFORE INSERT ON pending_deliveries "
                    + "WHEN NEW.item_id = 'itemB' BEGIN SELECT RAISE(ABORT, 'injected itemB failure'); END");
            assertThrows(SQLException.class, () -> db.insertPendingDeliveriesAtomic(batchKey, entries, now));
            assertTrue(db.listPendingDeliveries(player).isEmpty(), "prefix itemA rolled back with itemB failure");
            assertThrows(SQLException.class, () -> db.insertPendingDeliveriesAtomic(batchKey, entries, now));
            assertThrows(SQLException.class, () -> db.insertPendingDeliveriesAtomic(batchKey, entries, now));
            assertTrue(db.listPendingDeliveries(player).isEmpty(), "repeated failures never grow the prefix");
            executeSql(db, "DROP TRIGGER IF EXISTS fail_item_b");

            // RuntimeException from the TxHook before the 2nd entry also rolls back fully.
            db.setTxHookForTest(() -> {
                throw new IllegalStateException("injected runtime failure");
            });
            assertThrows(IllegalStateException.class,
                    () -> db.insertPendingDeliveriesAtomic(batchKey, entries, now));
            assertTrue(db.listPendingDeliveries(player).isEmpty(), "runtime failure rolled back the prefix");
            db.setTxHookForTest(null);

            // With faults cleared (autoCommit restored) the same batch commits both entries.
            CookingDatabase.AtomicPendingBatchResult committed =
                    db.insertPendingDeliveriesAtomic(batchKey, entries, now);
            assertTrue(committed.committed());
            assertEquals(List.of(batchKey + ":0", batchKey + ":1"), committed.deliveryIds());
            assertEquals(2, db.listPendingDeliveries(player).size());
            assertEquals("itemA", db.findPendingDelivery(batchKey + ":0").orElseThrow().itemId());
            assertEquals("itemB", db.findPendingDelivery(batchKey + ":1").orElseThrow().itemId());
            assertEquals(2, db.findPendingDelivery(batchKey + ":1").orElseThrow().amount());

            // Re-running the same batchKey is idempotent: stable ids, no duplicates.
            CookingDatabase.AtomicPendingBatchResult rerun =
                    db.insertPendingDeliveriesAtomic(batchKey, entries, now + 1);
            assertTrue(rerun.committed());
            assertEquals(committed.deliveryIds(), rerun.deliveryIds());
            assertEquals(2, db.listPendingDeliveries(player).size(),
                    "same batchKey must not duplicate rows");
        }
    }

    @Test
    void pendingDeliveryJournalFallbackSurvivesStartupCompactionAndDeliversOnce() throws Exception {
        Path dbPath = temp.resolve("journal-fallback.db");
        UUID player = UUID.randomUUID();
        long now = 1_700_003_200_000L;
        String batchKey = "batch-journal-fallback-1";
        List<CookingDatabase.OutboxEntry> entries = List.of(
                new CookingDatabase.OutboxEntry(player, "custom", "itemA", 1),
                new CookingDatabase.OutboxEntry(player, "custom", "itemB", 2));
        List<String> warnings = new ArrayList<>();

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            // Real SQLite trigger aborts only the 2nd insert (itemB), as in the atomic test.
            executeSql(db, "CREATE TRIGGER fail_item_b BEFORE INSERT ON pending_deliveries "
                    + "WHEN NEW.item_id = 'itemB' BEGIN SELECT RAISE(ABORT, 'injected itemB failure'); END");

            assertTrue(db.persistPendingDeliveriesAtomicWithJournalFallback(
                    batchKey, entries, now, message -> warnings.add(message)),
                    "journal fallback must persist the batch when SQLite rolls back");
            assertFalse(warnings.isEmpty(), "SQLite failure must be reported via warnLogger");

            // SQLite rolled the whole transaction back: no prefix row survives in the DB file.
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.dbFile());
                 Statement st = conn.createStatement();
                 java.sql.ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM pending_deliveries")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1), "SQLite must hold 0 rows after rollback");
            }

            // Both rows are visible via the merged (SQLite + journal fallback) views.
            List<CookingDatabase.PendingDeliveryRow> rows = db.listPendingDeliveries(player);
            assertEquals(2, rows.size(), "both fallback rows must be listed");
            assertEquals(batchKey + ":0", rows.get(0).id());
            assertEquals("itemA", rows.get(0).itemId());
            assertEquals(batchKey + ":1", rows.get(1).id());
            assertEquals("itemB", rows.get(1).itemId());
            assertEquals(2, rows.get(1).amount());
            assertEquals("itemA", db.findPendingDelivery(batchKey + ":0").orElseThrow().itemId());
            assertEquals("itemB", db.findPendingDelivery(batchKey + ":1").orElseThrow().itemId());

            // Retrying the same batchKey is idempotent against the journal fallback too.
            assertTrue(db.persistPendingDeliveriesAtomicWithJournalFallback(
                    batchKey, entries, now, message -> warnings.add(message)));
            assertEquals(2, db.listPendingDeliveries(player).size(),
                    "same batchKey must not duplicate fallback rows");

            executeSql(db, "DROP TRIGGER IF EXISTS fail_item_b");
        }

        // Reopen: the constructor runs compactDurabilityJournalSafe() (startup compaction).
        // Journal-only fallback rows must survive it with no loss.
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            List<CookingDatabase.PendingDeliveryRow> rows = reopened.listPendingDeliveries(player);
            assertEquals(2, rows.size(), "fallback rows must survive startup compaction");
            assertEquals(batchKey + ":0", rows.get(0).id());
            assertEquals("itemA", rows.get(0).itemId());
            assertEquals(1, rows.get(0).amount());
            assertEquals(now, rows.get(0).createdAtMs());
            assertEquals(batchKey + ":1", rows.get(1).id());
            assertEquals("itemB", rows.get(1).itemId());
            assertEquals(2, rows.get(1).amount());
            assertEquals(player.toString(), rows.get(0).playerUuid());
            assertEquals("itemA", reopened.findPendingDelivery(batchKey + ":0").orElseThrow().itemId());
            assertEquals("itemB", reopened.findPendingDelivery(batchKey + ":1").orElseThrow().itemId());

            // Deliver exactly once: completion mark, then delete answers true from the
            // completed journal-only fallback (no SQLite row exists), and only once.
            DurabilityJournal journal = reopened.durabilityJournal();
            for (CookingDatabase.PendingDeliveryRow row : rows) {
                journal.appendDeliveryCompleted(row.id());
            }
            for (CookingDatabase.PendingDeliveryRow row : rows) {
                assertTrue(reopened.deletePendingDelivery(row.id()),
                        "completed fallback delete must answer true: " + row.id());
            }
            assertTrue(reopened.listPendingDeliveries(player).isEmpty());
            assertFalse(reopened.deletePendingDelivery(batchKey + ":0"),
                    "second delete of a consumed fallback must answer false");

            assertTrue(reopened.compactDurabilityJournal(), "manual compaction succeeds");
            assertTrue(reopened.listPendingDeliveries(player).isEmpty());
        }

        // After re-compaction and another reopen the fallback history is cleaned up.
        try (CookingDatabase reopenedAgain = new CookingDatabase(dbPath)) {
            assertTrue(reopenedAgain.listPendingDeliveries(player).isEmpty(),
                    "fallback rows must be cleaned up after completion + compaction");
            assertTrue(reopenedAgain.findPendingDelivery(batchKey + ":0").isEmpty());
            assertTrue(reopenedAgain.findPendingDelivery(batchKey + ":1").isEmpty());
            assertFalse(reopenedAgain.deletePendingDelivery(batchKey + ":0"));
        }
    }

    @Test
    void pendingDeliveryJournalFallbackReturnsFalseWhenJournalDiskWriteFails() throws Exception {
        // Point the journal at a directory so FileChannel.open(CREATE, APPEND) fails reliably.
        Path journalPath = temp.resolve("blocked-journal");
        Files.createDirectories(journalPath);
        DurabilityJournal journal = new DurabilityJournal(journalPath);
        UUID player = UUID.randomUUID();
        long now = 1_700_003_300_000L;
        CookingDatabase.PendingDeliveryRow row = new CookingDatabase.PendingDeliveryRow(
                "fallback-blocked:0", player.toString(), "custom", "itemBlocked", 3, 0L, now);

        assertFalse(journal.appendPendingDeliveryFallbackBatch(List.of(row)),
                "disk write failure must be reported as false, never silently accepted");
        assertFalse(journal.appendPendingDeliveryFallback(row),
                "single-row variant must also report the disk write failure");
        assertTrue(journal.readPendingDeliveryFallbacks(player).isEmpty(),
                "unpersisted row must not be registered in the in-memory fallback mirror");
        assertTrue(journal.readPendingDeliveryFallbackById(row.id()).isEmpty(),
                "unpersisted row must not be readable by id");
    }

    @Test
    void deliveryProgressAndCompletedReturnFalseAndDoNotPolluteMemoryWhenJournalWriteFails() throws Exception {
        // R5-P1-1: point the journal at a directory so the real write+fsync fails.
        Path journalPath = temp.resolve("blocked-journal-progress-done");
        Files.createDirectories(journalPath);
        DurabilityJournal journal = new DurabilityJournal(journalPath);

        // PROGRESS (String and long variants): false, and no in-memory pollution.
        assertFalse(journal.appendDeliveryProgress("988001", 1),
                "PROGRESS disk fsync failure must be reported as false");
        assertFalse(journal.appendDeliveryProgress(988001L, 2),
                "long PROGRESS variant must also report the disk fsync failure as false");
        assertTrue(journal.readDeliveryProgressByKey().isEmpty(),
                "failed PROGRESS must not pollute the in-memory progress mirror");
        assertEquals(0, journal.readDeliveryProgressByKey().getOrDefault("988001", 0));

        // DONE (String and long variants): false, and no in-memory pollution.
        assertFalse(journal.appendDeliveryCompleted("988002"),
                "DONE disk fsync failure must be reported as false");
        assertFalse(journal.appendDeliveryCompleted(988002L),
                "long DONE variant must also report the disk fsync failure as false");
        assertTrue(journal.readCompletedDeliveryKeys().isEmpty(),
                "failed DONE must not pollute the in-memory completed mirror");
        assertFalse(journal.readCompletedDeliveryKeys().contains("988002"));

        // High-water mark must not be advanced by any failed append.
        assertEquals(0L, journal.maxNumericDeliveryId(),
                "failed PROGRESS/DONE appends must not advance maxNumericDeliveryId");
    }

    @Test
    void incompleteJournalBlocksPendingDeletesProgressAndCompaction() throws Exception {
        // B-271 §8.3/§8.7: with a corrupt (incomplete) journal generation the DB store
        // neither deletes/confirms pending rows nor updates progress mirrors; startup
        // compaction is refused and the original journal bytes stay untouched.
        Path dbDir = temp.resolve("incomplete-deletes");
        Files.createDirectories(dbDir);
        Path journalPath = dbDir.resolve("cooking-durability-journal.jsonl");
        Files.writeString(journalPath, "UNKNOWN_TYPE\tfoo\n", StandardCharsets.UTF_8);
        byte[] journalBefore = Files.readAllBytes(journalPath);
        UUID player = UUID.randomUUID();
        long now = 1_700_001_000_000L;

        try (CookingDatabase db = new CookingDatabase(dbDir.resolve("cooking.db"))) {
            assertTrue(db.durabilityJournal().isLoadIncomplete());
            db.insertPendingDelivery(new CookingDatabase.PendingDeliveryRow(
                    "row-keep", player.toString(), "custom", "thing", 1, 0L, now));
            db.insertPendingRefund(new CookingDatabase.PendingRefundRow(
                    "cook-refund-keep", player.toString(), 100L, "reason", now));
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    "cook-sink-keep", "cook-refund-keep", player.toString(), 100L, "reason", now));

            assertFalse(db.deletePendingDelivery("row-keep"), "delivery delete refused while incomplete");
            assertFalse(db.updatePendingDeliveryProgress("row-keep", 1), "progress mirror refused");
            assertFalse(db.deletePendingRefund("cook-refund-keep"), "refund delete refused");
            assertFalse(db.deletePendingAiCharge("cook-sink-keep"), "charge delete refused");
            assertFalse(db.compactDurabilityJournal(), "compaction refused while incomplete");

            assertTrue(db.findPendingDelivery("row-keep").isPresent());
            assertEquals(0, db.findPendingDelivery("row-keep").orElseThrow().deliveredCount());
            assertEquals(1, db.listAllPendingRefunds().size());
            assertEquals(1, db.listAllPendingAiCharges().size());
            assertArrayEquals(journalBefore, Files.readAllBytes(journalPath));
        }
    }

    @Test
    void deleteFeastDeletesWhenHealthyAndRefusesWhileLifecycleBlocked() throws Exception {
        // B-271 (Dot監査 c2181385): startup/periodic/direct feast-row deletion must be
        // refused while the operation lifecycle is blocked — the DELETE is never
        // prepared and the row survives verbatim; healthy deletes keep working.
        UUID owner = UUID.randomUUID();
        long now = 1_700_003_400_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("feast-delete-blocked.db"))) {
            db.insertFeast(new CookingDatabase.PlacedFeastRow(
                    "feast-drop", "world", 10, 65, -20, 90.0f, owner.toString(), "Chef",
                    "fugu_nabe_party", "ふぐ鍋パーティー", 3, 6, 6,
                    "feast_fugu_nabe_party_full", "", "OVERWORLD",
                    "", List.of(), now, List.of(), false, false, ""));
            db.insertFeast(new CookingDatabase.PlacedFeastRow(
                    "feast-keep", "world", 11, 65, -20, 90.0f, owner.toString(), "Chef",
                    "fugu_nabe_party", "ふぐ鍋パーティー", 3, 6, 6,
                    "feast_fugu_nabe_party_full", "", "OVERWORLD",
                    "", List.of(), now, List.of(), false, false, ""));

            assertFalse(db.isOperationLifecycleBlocked());
            assertTrue(db.deleteFeast("feast-drop"), "healthy delete removes the row");
            assertTrue(db.findFeast("feast-drop").isEmpty());
            assertFalse(db.deleteFeast("feast-drop"), "healthy delete of a missing row answers false");

            db.operationJournal().degradeWithReason("test-blocked");
            assertTrue(db.isOperationLifecycleBlocked());
            assertFalse(db.deleteFeast("feast-keep"),
                    "blocked delete must refuse before executing DELETE");
            CookingDatabase.PlacedFeastRow kept = db.findFeast("feast-keep").orElseThrow();
            assertEquals(6, kept.servingsLeft(), "blocked delete leaves the row untouched");
            assertEquals(1, db.listAllFeasts().size(), "only the healthy-deleted row is gone");
        }
    }

    @Test
    void tryUpdateAndTryInsertFeastReportRefusalsWhileLifecycleBlocked() throws Exception {
        // B-271 (受付244d64ef): the feast DB boundaries must report application truth —
        // healthy writes land, missing rows answer false, and while the operation
        // lifecycle is blocked no feast row is inserted/updated/deleted at all.
        UUID owner = UUID.randomUUID();
        long now = 1_700_003_500_000L;
        try (CookingDatabase db = new CookingDatabase(temp.resolve("feast-boundaries.db"))) {
            CookingDatabase.PlacedFeastRow row = new CookingDatabase.PlacedFeastRow(
                    "feast-boundary", "world", 10, 65, -20, 90.0f, owner.toString(), "Chef",
                    "fugu_nabe_party", "ふぐ鍋パーティー", 3, 6, 6,
                    "feast_fugu_nabe_party_full", "", "OVERWORLD",
                    "", List.of(), now, List.of(), false, false, "");
            assertTrue(db.tryInsertFeast(row), "healthy insert reports applied");
            assertThrows(SQLException.class, () -> db.tryInsertFeast(row),
                    "duplicate primary key surfaces as SQLException");
            assertTrue(db.tryUpdateFeastServings("feast-boundary", 4, List.of(owner.toString())),
                    "healthy servings update reports applied");
            assertEquals(4, db.findFeast("feast-boundary").orElseThrow().servingsLeft());
            assertFalse(db.tryUpdateFeastServings("feast-missing", 1, List.of()),
                    "missing row updates nothing and answers false");
            assertTrue(db.updatePlacedFeastVisualId("feast-boundary", "visual-v1"));
            assertEquals("visual-v1", db.findFeast("feast-boundary").orElseThrow().visualId());

            db.operationJournal().degradeWithReason("test-blocked");
            assertTrue(db.isOperationLifecycleBlocked());
            assertFalse(db.tryUpdateFeastServings("feast-boundary", 1, List.of()),
                    "blocked servings update refuses before touching the row");
            CookingDatabase.PlacedFeastRow kept = db.findFeast("feast-boundary").orElseThrow();
            assertEquals(4, kept.servingsLeft(), "blocked update leaves servings untouched");
            assertEquals(List.of(owner.toString()), kept.eaters(), "blocked update leaves eaters untouched");

            CookingDatabase.PlacedFeastRow blockedRow = new CookingDatabase.PlacedFeastRow(
                    "feast-blocked-insert", "world", 11, 65, -20, 90.0f, owner.toString(), "Chef",
                    "fugu_nabe_party", "ふぐ鍋パーティー", 3, 6, 6,
                    "feast_fugu_nabe_party_full", "", "OVERWORLD",
                    "", List.of(), now, List.of(), false, false, "");
            assertFalse(db.tryInsertFeast(blockedRow), "blocked insert refuses");
            db.insertFeast(blockedRow);
            assertTrue(db.findFeast("feast-blocked-insert").isEmpty(),
                    "void insertFeast delegates to the same refusing boundary");

            assertFalse(db.updatePlacedFeastVisualId("feast-boundary", ""),
                    "blocked visual-id update refuses");
            assertEquals("visual-v1", db.findFeast("feast-boundary").orElseThrow().visualId(),
                    "blocked visual-id update leaves the row untouched");
            assertFalse(db.deleteFeast("feast-boundary"), "blocked delete keeps refusing");
            assertTrue(db.findFeast("feast-boundary").isPresent());
        }
    }

    private static void insertStationAndJob(CookingDatabase db, String stationId, UUID owner, long now)
            throws Exception {
        db.insertPlacedStation(new CookingDatabase.PlacedStationRow(
                stationId, DishStation.SMOKER_HEARTH, "world", 7, 64, 7, 0.0f, owner.toString(), now));
        db.upsertSmokerJob(new CookingDatabase.SmokerJobRow(
                stationId, owner.toString(), "Chef", "[\"ing:rice\"]", "[]", "{}", 3, now + 1));
    }

    /** Runs DDL (triggers) on a second connection to the same DB file, like an external fault. */
    private static void executeSql(CookingDatabase db, String sql) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.dbFile());
             Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private static void insertAiRecipe(
            CookingDatabase db, String hash, UUID discoverer, boolean bizarre, String name, long now) throws Exception {
        db.insertAiRecipeIfAbsent(new AiRecipeRecord(
                hash,
                DishStation.CAULDRON,
                List.of("ing:rice"),
                "テスト料理" + hash.substring(3),
                "コメント",
                3,
                bizarre ? AiVesselType.BIZARRE : AiVesselType.BOWL,
                bizarre,
                List.of(BuffSpec.potion("REGENERATION", 0, 240)),
                discoverer.toString(),
                name,
                1,
                now,
                false,
                true));
    }
}
