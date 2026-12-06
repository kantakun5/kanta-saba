package dev.fugu.cooking.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishDefinition;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class CoreConfigRankAndCapsTest {
    @Test
    void configDefaultsAndYamlOverrides() {
        CookingConfig def = CookingConfig.defaults();
        assertEquals("fugu_coin", def.currencyId());
        assertEquals(2, def.currencyScale());
        assertEquals(10_000L, def.toMinor(100L));
        assertEquals("sarashina3-nano", def.aiModel());
        assertEquals(30, def.aiDailyLimit());
        assertEquals(10, def.aiCooldownSeconds());
        assertFalse(def.resourcePackRequired());

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("currency-scale", 3);
        yaml.set("ai.daily-limit", 12);
        yaml.set("shop.gold-leaf-coins", 750);
        CookingConfig parsed = CookingConfig.fromConfig(yaml);
        assertEquals(3, parsed.currencyScale());
        assertEquals(12, parsed.aiDailyLimit());
        assertEquals(750_000L, parsed.toMinor(750L));
    }

    @Test
    void keysMatchLockedNamespaces() {
        assertEquals("fugu_cooking:dish_id", CookingKeys.DISH_ID.toString());
        assertEquals("fugu_cooking:stars", CookingKeys.STARS.toString());
        assertEquals("fugu_cooking:servings", CookingKeys.SERVINGS.toString());
        assertEquals("fugu_cooking:feast_table", CookingKeys.FEAST_TABLE.toString());
        assertEquals("fugu_cooking:ai_combo_hash", CookingKeys.AI_COMBO_HASH.toString());
        assertEquals("fugu_fishing:fish_id", CookingKeys.FISHING_FISH_ID.toString());
        assertEquals("fugu_fishing:rarity", CookingKeys.FISHING_RARITY.toString());
        assertEquals("fugu_fishing:size_cm", CookingKeys.FISHING_SIZE_CM.toString());
        assertEquals("fugu_fishing:caught_at", CookingKeys.FISHING_CAUGHT_AT.toString());
    }

    @Test
    void rankProgressionAndBonuses() {
        assertEquals(CookingRank.LV1, CookingRank.forXp(0));
        assertEquals(0, CookingRank.LV1.qualityBonusPercent());
        assertEquals(CookingRank.LV4, CookingRank.forXp(600));
        assertEquals(10, CookingRank.LV4.qualityBonusPercent());
        assertEquals(CookingRank.LV7, CookingRank.forXp(2400));
        assertEquals(20, CookingRank.LV7.qualityBonusPercent());
        assertEquals(CookingRank.LV10, CookingRank.forXp(7000));
        assertEquals(35, CookingRank.LV10.qualityBonusPercent());
        assertEquals(1, CookingRank.LV10.extraFeastServings());
        assertEquals(0, CookingRank.LV9.extraFeastServings());
    }

    @Test
    void dailySpecialDeterministicAndRotatesAt0200Jst() {
        ZoneId jst = DailySpecial.JST;
        // 2026-12-06 01:59 JST belongs to 2026-12-05
        Clock beforeReset = Clock.fixed(Instant.parse("2026-12-05T16:59:00Z"), jst);
        Clock afterReset = Clock.fixed(Instant.parse("2026-12-05T17:00:00Z"), jst);
        assertEquals("2026-12-05", DailySpecial.dayKey(beforeReset));
        assertEquals("2026-12-06", DailySpecial.dayKey(afterReset));

        LocalDate day = LocalDate.of(2026, 12, 6);
        DishDefinition first = DailySpecial.forDate(day);
        assertEquals(first, DailySpecial.forDate(day));
        assertNotEquals(DailySpecial.forDate(day.minusDays(1)), first);
    }

    @Test
    void buffCapsClampAmplifierAndDurationAndRejectDisallowed() {
        BuffSpec highStrength = CookingBuffCaps.clamp(BuffSpec.potion("STRENGTH", 5, 9999)).orElseThrow();
        assertEquals(0, highStrength.amplifier());
        assertEquals(600, highStrength.durationSeconds());

        BuffSpec lowHaste = CookingBuffCaps.clamp(BuffSpec.potion("FAST_DIGGING", 3, 5)).orElseThrow();
        assertEquals("HASTE", lowHaste.effectType());
        assertEquals(1, lowHaste.amplifier());
        assertEquals(30, lowHaste.durationSeconds());

        assertTrue(CookingBuffCaps.clamp(BuffSpec.potion("WITHER", 0, 120)).isEmpty());
        assertTrue(CookingBuffCaps.clamp(BuffSpec.potion("POISON", 0, 120)).isEmpty());
        assertTrue(CookingBuffCaps.clamp(BuffSpec.potion("INSTANT_DAMAGE", 0, 120)).isEmpty());

        BuffSpec gag = CookingBuffCaps.clampBizarre(BuffSpec.potion("NAUSEA", 4, 60)).orElseThrow();
        assertEquals(0, gag.amplifier());
        assertEquals(15, gag.durationSeconds());
        assertTrue(CookingBuffCaps.clampBizarre(BuffSpec.potion("WITHER", 0, 10)).isEmpty());

        List<BuffSpec> merged = CookingBuffCaps.clampAll(List.of(
                BuffSpec.potion("SPEED", 0, 100),
                BuffSpec.potion("SPEED", 3, 250),
                BuffSpec.potion("WITHER", 1, 100)));
        assertEquals(1, merged.size());
        assertEquals(1, merged.get(0).amplifier());
        assertEquals(250, merged.get(0).durationSeconds());
    }
}
