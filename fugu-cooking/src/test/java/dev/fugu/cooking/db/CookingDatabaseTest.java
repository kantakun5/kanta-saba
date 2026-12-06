package dev.fugu.cooking.db;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishStation;
import java.nio.file.Path;
import java.util.List;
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
        try (CookingDatabase migrated = new CookingDatabase(legacyDb)) {
            CookingDatabase.PlacedFeastRow row = migrated.findFeast("old-1").orElseThrow();
            assertTrue(row.buffs().isEmpty());
            assertFalse(row.satiety());
            assertFalse(row.bizarre());
            assertEquals("", row.aiComment());
        }
    }
}
