package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PotionLogicTest {
    @Test
    void kindsUseThePlanDurations() {
        assertEquals(27, PotionKind.values().length);
        assertEquals(23, PotionKind.legacyCount());
        assertEquals(60_000L, PotionLogic.durationMillis(PotionKind.AMPLIFY));
        assertEquals(60_000L, PotionLogic.durationMillis(PotionKind.LOW_GRAVITY));
        assertEquals(60_000L, PotionLogic.durationMillis(PotionKind.HIGH_GRAVITY));
        assertEquals(45_000L, PotionLogic.durationMillis(PotionKind.SHRINK));
        assertEquals(45_000L, PotionLogic.durationMillis(PotionKind.GROW));
        assertEquals(30_000L, PotionLogic.durationMillis(PotionKind.DEALT_UP));
        assertEquals(30_000L, PotionLogic.durationMillis(PotionKind.TAKEN_UP));
        assertEquals(90_000L, PotionLogic.durationMillis(PotionKind.FOOD_DOUBLE));
        assertEquals(90_000L, PotionLogic.durationMillis(PotionKind.FOOD_HALF));
        assertEquals(45_000L, PotionLogic.durationMillis(PotionKind.POOP_SMELL));
        assertEquals(30_000L, PotionLogic.durationMillis(PotionKind.POOP_SLIP));
        assertEquals(45_000L, PotionLogic.durationMillis(PotionKind.FOV_WIDE));
        assertEquals(45_000L, PotionLogic.durationMillis(PotionKind.FOV_NARROW));
        assertEquals(60_000L, PotionLogic.durationMillis(PotionKind.MAGNET));
        assertEquals(45_000L, PotionLogic.durationMillis(PotionKind.ORE_SONAR));
        assertEquals(60_000L, PotionLogic.durationMillis(PotionKind.MOON_LEAP));
        assertEquals(45_000L, PotionLogic.durationMillis(PotionKind.DASH_WIND));
        assertEquals(30_000L, PotionLogic.durationMillis(PotionKind.DECOY_CLONE));
        assertEquals(90_000L, PotionLogic.durationMillis(PotionKind.RAINBOW_AURA));
        assertEquals(60_000L, PotionLogic.durationMillis(PotionKind.TITAN_REACH));
        assertEquals(45_000L, PotionLogic.durationMillis(PotionKind.FEATHER_STEP));
        assertEquals(90_000L, PotionLogic.durationMillis(PotionKind.DOUBLE_XP));
        assertEquals(45_000L, PotionLogic.durationMillis(PotionKind.MYSTERY_BREW));
        assertEquals(300_000L, PotionLogic.durationMillis(PotionKind.BOSS_SLAYER_GUARD));
        assertEquals(300_000L, PotionLogic.durationMillis(PotionKind.BOSS_SLAYER_FOCUS));
        assertEquals(300_000L, PotionLogic.durationMillis(PotionKind.BOSS_SLAYER_PURGE));
        assertEquals(300_000L, PotionLogic.durationMillis(PotionKind.ABYSS_ELIXIR));
    }

    @Test
    void kindIdsAreSnakeCase() {
        assertEquals(PotionKind.FOV_WIDE, PotionKind.byId("fov_wide"));
        assertEquals(PotionKind.FOV_NARROW, PotionKind.byId("fov_narrow"));
        assertEquals(PotionKind.LOW_GRAVITY, PotionKind.byId("low_gravity"));
        assertEquals(PotionKind.LOW_GRAVITY, PotionKind.byId("LOW_GRAVITY"));
        assertEquals(PotionKind.POOP_SLIP, PotionKind.byId("Poop_Slip"));
        assertEquals(PotionKind.MAGNET, PotionKind.byId("magnet"));
        assertEquals(PotionKind.ORE_SONAR, PotionKind.byId("ore_sonar"));
        assertEquals(PotionKind.MOON_LEAP, PotionKind.byId("moon_leap"));
        assertEquals(PotionKind.DASH_WIND, PotionKind.byId("dash_wind"));
        assertEquals(PotionKind.DECOY_CLONE, PotionKind.byId("decoy_clone"));
        assertEquals(PotionKind.RAINBOW_AURA, PotionKind.byId("rainbow_aura"));
        assertEquals(PotionKind.TITAN_REACH, PotionKind.byId("titan_reach"));
        assertEquals(PotionKind.FEATHER_STEP, PotionKind.byId("feather_step"));
        assertEquals(PotionKind.DOUBLE_XP, PotionKind.byId("double_xp"));
        assertEquals(PotionKind.MYSTERY_BREW, PotionKind.byId("mystery_brew"));
        assertEquals(PotionKind.BOSS_SLAYER_GUARD, PotionKind.byId("boss_slayer_guard"));
        assertEquals(PotionKind.BOSS_SLAYER_FOCUS, PotionKind.byId("boss_slayer_focus"));
        assertEquals(PotionKind.BOSS_SLAYER_PURGE, PotionKind.byId("boss_slayer_purge"));
        assertEquals(PotionKind.ABYSS_ELIXIR, PotionKind.byId("abyss_elixir"));
        assertNull(PotionKind.byId("low-gravity"));
        assertNull(PotionKind.byId("nope"));
        assertNull(PotionKind.byId(null));
    }

    @Test
    void sameKindRefreshesEndTimeWithoutStacking() {
        PotionLogic logic = new PotionLogic();
        UUID player = UUID.randomUUID();
        PotionLogic.DrinkResult first = logic.drink(player, PotionKind.LOW_GRAVITY, 1_000L);
        assertFalse(first.refreshed());
        assertNull(first.replaced());
        assertTrue(logic.has(player, PotionKind.LOW_GRAVITY, 60_999L));
        assertFalse(logic.has(player, PotionKind.LOW_GRAVITY, 61_000L));

        PotionLogic.DrinkResult second = logic.drink(player, PotionKind.LOW_GRAVITY, 5_000L);
        assertTrue(second.refreshed());
        assertFalse(second.applyAmplify());
        assertNull(second.replaced());
        assertTrue(logic.has(player, PotionKind.LOW_GRAVITY, 64_999L));
        assertFalse(logic.has(player, PotionKind.LOW_GRAVITY, 65_000L));
        assertEquals(1, logic.expire(65_000L).size());
    }

    @Test
    void oppositePairsOverwriteAndOthersStay() {
        PotionLogic logic = new PotionLogic();
        UUID player = UUID.randomUUID();
        assertPairs(
                logic,
                player,
                PotionKind.LOW_GRAVITY,
                PotionKind.HIGH_GRAVITY,
                PotionKind.SHRINK,
                PotionKind.GROW,
                PotionKind.DEALT_UP,
                PotionKind.TAKEN_UP,
                PotionKind.FOOD_DOUBLE,
                PotionKind.FOOD_HALF,
                PotionKind.FOV_WIDE,
                PotionKind.FOV_NARROW);
        logic.drink(player, PotionKind.POOP_SMELL, 10L);
        logic.drink(player, PotionKind.POOP_SLIP, 10L);
        logic.drink(player, PotionKind.AMPLIFY, 10L);
        assertTrue(logic.has(player, PotionKind.POOP_SMELL, 20L));
        assertTrue(logic.has(player, PotionKind.POOP_SLIP, 20L));
        assertTrue(logic.has(player, PotionKind.AMPLIFY, 20L));
        assertNull(PotionLogic.opposite(PotionKind.AMPLIFY));
        assertNull(PotionLogic.opposite(PotionKind.POOP_SMELL));
        assertNull(PotionLogic.opposite(PotionKind.POOP_SLIP));
        assertNull(PotionLogic.opposite(PotionKind.MAGNET));
        assertNull(PotionLogic.opposite(PotionKind.ORE_SONAR));
        assertNull(PotionLogic.opposite(PotionKind.MOON_LEAP));
        assertNull(PotionLogic.opposite(PotionKind.DASH_WIND));
        assertNull(PotionLogic.opposite(PotionKind.DECOY_CLONE));
        assertNull(PotionLogic.opposite(PotionKind.RAINBOW_AURA));
        assertNull(PotionLogic.opposite(PotionKind.TITAN_REACH));
        assertNull(PotionLogic.opposite(PotionKind.FEATHER_STEP));
        assertNull(PotionLogic.opposite(PotionKind.DOUBLE_XP));
        assertNull(PotionLogic.opposite(PotionKind.MYSTERY_BREW));
        assertNull(PotionLogic.opposite(PotionKind.BOSS_SLAYER_GUARD));
        assertNull(PotionLogic.opposite(PotionKind.BOSS_SLAYER_FOCUS));
        assertNull(PotionLogic.opposite(PotionKind.BOSS_SLAYER_PURGE));
        assertNull(PotionLogic.opposite(PotionKind.ABYSS_ELIXIR));
    }

    @Test
    void expiryAndClearDropOnlyWhatTheyShould() {
        PotionLogic logic = new PotionLogic();
        UUID player = UUID.randomUUID();
        logic.drink(player, PotionKind.DEALT_UP, 0L);
        logic.drink(player, PotionKind.POOP_SMELL, 0L);
        List<PotionLogic.Expired> due = logic.expire(30_000L);
        assertEquals(List.of(PotionKind.DEALT_UP), due.stream().map(PotionLogic.Expired::kind).toList());
        assertTrue(logic.has(player, PotionKind.POOP_SMELL, 30_000L));
        assertFalse(logic.has(player, PotionKind.DEALT_UP, 30_000L));

        PotionLogic.ClearResult cleared = logic.clear(player);
        assertEquals(Set.of(PotionKind.POOP_SMELL), cleared.kinds());
        assertFalse(logic.has(player, PotionKind.POOP_SMELL, 30_000L));
        assertTrue(logic.clear(player).kinds().isEmpty());
    }

    @Test
    void amplifyRefreshExtendsTimeWithoutAnotherStep() {
        PotionLogic logic = new PotionLogic();
        UUID player = UUID.randomUUID();
        PotionLogic.DrinkResult first = logic.drink(player, PotionKind.AMPLIFY, 0L);
        assertTrue(first.applyAmplify());
        assertFalse(first.refreshed());
        logic.rememberAmplify(player, List.of(
                new PotionLogic.AmplifyChange("minecraft:speed", 0, 1, 200),
                new PotionLogic.AmplifyChange("minecraft:strength", 2, 3, 400)));

        PotionLogic.DrinkResult refresh = logic.drink(player, PotionKind.AMPLIFY, 10_000L);
        assertTrue(refresh.refreshed());
        assertFalse(refresh.applyAmplify());
        assertTrue(logic.has(player, PotionKind.AMPLIFY, 61_000L));
        assertTrue(logic.has(player, PotionKind.AMPLIFY, 69_999L));
        assertFalse(logic.has(player, PotionKind.AMPLIFY, 70_000L));

        List<PotionLogic.Expired> expired = logic.expire(70_000L);
        assertEquals(1, expired.size());
        assertEquals(PotionKind.AMPLIFY, expired.get(0).kind());
        Map<String, PotionLogic.AmplifyMark> marks = new HashMap<>();
        for (PotionLogic.AmplifyMark mark : expired.get(0).amplifyMarks()) {
            marks.put(mark.effectKey(), mark);
        }
        assertEquals(0, marks.get("minecraft:speed").originalAmplifier());
        assertEquals(1, marks.get("minecraft:speed").appliedAmplifier());
        assertEquals(2, marks.get("minecraft:strength").originalAmplifier());
        assertEquals(3, marks.get("minecraft:strength").appliedAmplifier());
        assertTrue(logic.expire(70_000L).isEmpty());
        assertFalse(PotionTexts.refreshed(PotionKind.AMPLIFY).contains("さらに1段"));
        assertEquals("効果2倍：時間が延びた（60秒）", PotionTexts.refreshed(PotionKind.AMPLIFY));

        assertTrue(PotionLogic.amplifyDrinkAllowed(true, false));
        assertFalse(PotionLogic.amplifyDrinkAllowed(false, false));
        assertTrue(PotionLogic.amplifyDrinkAllowed(false, true));

        PotionLogic.DrinkResult again = logic.drink(player, PotionKind.AMPLIFY, 70_000L);
        assertTrue(again.applyAmplify());
        assertFalse(again.refreshed());
    }

    @Test
    void clearReturnsAmplifyMarksOnce() {
        PotionLogic logic = new PotionLogic();
        UUID player = UUID.randomUUID();
        logic.drink(player, PotionKind.AMPLIFY, 0L);
        logic.rememberAmplify(
                player, List.of(new PotionLogic.AmplifyChange("minecraft:strength", 0, 1, 40)));
        PotionLogic.ClearResult cleared = logic.clear(player);
        assertEquals(1, cleared.amplifyMarks().size());
        assertEquals("minecraft:strength", cleared.amplifyMarks().get(0).effectKey());
        assertTrue(logic.clear(player).amplifyMarks().isEmpty());
    }

    @Test
    void amplifyAllowlistRaisesAmplifierByOneAndStopsAtTheCap() {
        assertEquals(14, PotionLogic.AMPLIFY_CAPS.size());
        assertEquals(4, PotionLogic.AMPLIFY_CAPS.get("minecraft:speed"));
        assertEquals(3, PotionLogic.AMPLIFY_CAPS.get("minecraft:slowness"));
        assertEquals(4, PotionLogic.AMPLIFY_CAPS.get("minecraft:haste"));
        assertEquals(2, PotionLogic.AMPLIFY_CAPS.get("minecraft:mining_fatigue"));
        assertEquals(3, PotionLogic.AMPLIFY_CAPS.get("minecraft:strength"));
        assertEquals(2, PotionLogic.AMPLIFY_CAPS.get("minecraft:weakness"));
        assertEquals(3, PotionLogic.AMPLIFY_CAPS.get("minecraft:jump_boost"));
        assertEquals(3, PotionLogic.AMPLIFY_CAPS.get("minecraft:regeneration"));
        assertEquals(2, PotionLogic.AMPLIFY_CAPS.get("minecraft:resistance"));
        assertEquals(4, PotionLogic.AMPLIFY_CAPS.get("minecraft:absorption"));
        assertEquals(3, PotionLogic.AMPLIFY_CAPS.get("minecraft:poison"));
        assertEquals(3, PotionLogic.AMPLIFY_CAPS.get("minecraft:hunger"));
        assertEquals(3, PotionLogic.AMPLIFY_CAPS.get("minecraft:luck"));
        assertEquals(3, PotionLogic.AMPLIFY_CAPS.get("minecraft:unluck"));

        List<PotionLogic.AmplifyChange> planned = PotionLogic.planAmplify(List.of(
                new PotionLogic.EffectView("minecraft:speed", 0, 100, false),
                new PotionLogic.EffectView("minecraft:speed", 3, 50, false),
                new PotionLogic.EffectView("minecraft:speed", 4, 50, false),
                new PotionLogic.EffectView("minecraft:speed", 5, 50, false),
                new PotionLogic.EffectView("minecraft:resistance", 1, 30, false),
                new PotionLogic.EffectView("minecraft:resistance", 2, 30, false),
                new PotionLogic.EffectView("minecraft:wither", 0, 80, false),
                new PotionLogic.EffectView("minecraft:levitation", 0, 80, false),
                new PotionLogic.EffectView("minecraft:night_vision", 0, 80, false),
                new PotionLogic.EffectView("minecraft:instant_health", 0, 1, false),
                new PotionLogic.EffectView("minecraft:speed", 1, 40, true),
                new PotionLogic.EffectView("minecraft:haste", 0, -1, false),
                new PotionLogic.EffectView("minecraft:unluck", 2, 15, false)));

        assertEquals(
                List.of(
                        new PotionLogic.AmplifyChange("minecraft:speed", 0, 1, 100),
                        new PotionLogic.AmplifyChange("minecraft:speed", 3, 4, 50),
                        new PotionLogic.AmplifyChange("minecraft:resistance", 1, 2, 30),
                        new PotionLogic.AmplifyChange("minecraft:unluck", 2, 3, 15)),
                planned);
        assertTrue(PotionLogic.shouldRestoreAmplify(2, 2));
        assertFalse(PotionLogic.shouldRestoreAmplify(3, 2));
    }

    @Test
    void foodDoubleCapsTheExtraAndHalfRoundsDown() {
        assertEquals(20, PotionLogic.adjustFoodLevel(10, 18, PotionLogic.FoodMode.DOUBLE));
        assertEquals(20, PotionLogic.adjustFoodLevel(10, 20, PotionLogic.FoodMode.DOUBLE));
        assertEquals(20, PotionLogic.adjustFoodLevel(10, 15, PotionLogic.FoodMode.DOUBLE));
        assertEquals(20, PotionLogic.adjustFoodLevel(15, 23, PotionLogic.FoodMode.DOUBLE));
        assertEquals(20, PotionLogic.adjustFoodLevel(18, 26, PotionLogic.FoodMode.DOUBLE));
        assertEquals(12, PotionLogic.adjustFoodLevel(10, 14, PotionLogic.FoodMode.HALF));
        assertEquals(10, PotionLogic.adjustFoodLevel(10, 11, PotionLogic.FoodMode.HALF));
        assertNull(PotionLogic.adjustFoodLevel(10, 10, PotionLogic.FoodMode.DOUBLE));
        assertNull(PotionLogic.adjustFoodLevel(10, 6, PotionLogic.FoodMode.HALF));

        assertEquals(13f, PotionLogic.adjustSaturation(1f, 6f, 20, PotionLogic.FoodMode.DOUBLE), 0.0001f);
        assertEquals(20f, PotionLogic.adjustSaturation(10f, 12.8f, 20, PotionLogic.FoodMode.DOUBLE), 0.0001f);
        assertEquals(4f, PotionLogic.adjustSaturation(1f, 6f, 10, PotionLogic.FoodMode.HALF), 0.0001f);
        assertEquals(2f, PotionLogic.adjustSaturation(0f, 5f, 2, PotionLogic.FoodMode.HALF), 0.0001f);
        assertEquals(4f, PotionLogic.adjustSaturation(4f, 0.5f, 4, PotionLogic.FoodMode.HALF), 0.0001f);
        assertEquals(3f, PotionLogic.adjustSaturation(3f, -2f, 8, PotionLogic.FoodMode.DOUBLE), 0.0001f);
    }

    @Test
    void damageMultipliersIncludeTheBossCap() {
        assertEquals(10.0, PotionLogic.scaleDamage(10, false, false, false), 1e-9);
        assertEquals(14.0, PotionLogic.scaleDamage(10, true, false, false), 1e-9);
        assertEquals(12.0, PotionLogic.scaleDamage(10, true, true, false), 1e-9);
        assertEquals(14.0, PotionLogic.scaleDamage(10, false, true, true), 1e-9);
        assertEquals(19.6, PotionLogic.scaleDamage(10, true, false, true), 1e-9);
        assertEquals(16.8, PotionLogic.scaleDamage(10, true, true, true), 1e-9);
        assertEquals(0.0, PotionLogic.scaleDamage(0, true, false, true), 1e-9);
        assertEquals(18.0, PotionLogic.scaleFallDamage(10, true), 1e-9);
        assertEquals(10.0, PotionLogic.scaleFallDamage(10, false), 1e-9);
        assertEquals(0.0, PotionLogic.scaleFallDamage(0, true), 1e-9);
        assertEquals(PotionLogic.HIGH_GRAVITY_FALL_MULTIPLIER, 1.8, 0.0);
    }

    @Test
    void slipAddsHorizontalSpeedUntilTheCap() {
        PotionLogic.Motion coast = new PotionLogic.Motion(0.2, -0.05, 0.0);
        assertSame(coast, PotionLogic.slip(coast, false, false, false, false, false));
        assertSame(coast, PotionLogic.slip(coast, true, true, false, false, false));
        assertSame(coast, PotionLogic.slip(coast, true, false, true, false, false));
        assertSame(coast, PotionLogic.slip(coast, true, false, false, true, false));
        assertSame(coast, PotionLogic.slip(coast, true, false, false, false, true));

        PotionLogic.Motion still = new PotionLogic.Motion(0.01, 0.0, 0.0);
        assertSame(still, PotionLogic.slip(still, true, false, false, false, false));
        PotionLogic.Motion fast = new PotionLogic.Motion(0.5, 0.2, 0.0);
        assertSame(fast, PotionLogic.slip(fast, true, false, false, false, false));

        PotionLogic.Motion boosted = PotionLogic.slip(coast, true, false, false, false, false);
        assertEquals(-0.05, boosted.y(), 1e-9);
        assertEquals(0.24, boosted.x(), 1e-9);
        assertEquals(0.0, boosted.z(), 1e-9);

        PotionLogic.Motion capped = PotionLogic.slip(new PotionLogic.Motion(0.34, 0.1, 0.0), true, false, false, false, false);
        assertEquals(0.35, capped.x(), 1e-9);
        assertEquals(0.0, capped.z(), 1e-9);
        assertEquals(0.1, capped.y(), 1e-9);

        PotionLogic.Motion diagonal = PotionLogic.slip(new PotionLogic.Motion(-0.1, 0.4, -0.1), true, false, false, false, false);
        assertEquals(diagonal.x(), diagonal.z(), 1e-9);
        assertTrue(diagonal.x() < -0.1);
        assertEquals(0.4, diagonal.y(), 1e-9);
        assertTrue(Math.hypot(diagonal.x(), diagonal.z()) <= PotionLogic.SLIP_CAP + 1e-9);
    }

    @Test
    void grownBoxFitsAThreeHighCorridorAndRefusesWidenedWalls() {
        assertEquals(0.9, PotionLogic.GROWN_WIDTH, 0.0);
        assertEquals(2.7, PotionLogic.GROWN_HEIGHT, 0.0);
        Set<String> solid = new HashSet<>();
        PotionLogic.BlockGrid grid = (x, y, z) -> solid.contains(cell(x, y, z));

        assertTrue(PotionLogic.headroomClear(0.5, 64, 0.5, grid));
        assertFalse(PotionLogic.headroomClear(0.5, 64, 0.5, null));

        solid.add(cell(0, 63, 0));
        assertTrue(PotionLogic.headroomClear(0.5, 64, 0.5, grid));

        solid.add(cell(0, 67, 0));
        assertTrue(PotionLogic.headroomClear(0.5, 64, 0.5, grid));

        solid.add(cell(0, 66, 0));
        assertFalse(PotionLogic.headroomClear(0.5, 64, 0.5, grid));

        solid.clear();
        solid.add(cell(1, 64, 0));
        solid.add(cell(1, 65, 0));
        solid.add(cell(1, 66, 0));
        assertTrue(PotionLogic.headroomClear(0.5, 64, 0.5, grid));
        assertFalse(PotionLogic.headroomClear(0.65, 64, 0.5, grid));
        assertFalse(PotionLogic.headroomClear(1.0, 64, 0.5, grid));

        solid.clear();
        assertTrue(PotionLogic.headroomClear(0.65, 64, 0.5, grid));
        solid.add(cell(0, 65, -1));
        assertFalse(PotionLogic.headroomClear(0.5, 64, 0.35, grid));
        assertTrue(PotionLogic.headroomClear(0.5, 64, 0.5, grid));
    }

    @Test
    void fovSignalUsesTheCopyWindowAndKeepsTheNormalLineWhenUnsent() {
        assertEquals(1.4, PotionLogic.fovMultiplier(PotionKind.FOV_WIDE), 0.0);
        assertEquals(0.6, PotionLogic.fovMultiplier(PotionKind.FOV_NARROW), 0.0);
        assertEquals(1.0, PotionLogic.fovMultiplier(PotionKind.LOW_GRAVITY), 0.0);
        assertEquals(10, PotionLogic.FOV_FADE_TICKS);
        assertEquals(900, PotionLogic.FOV_HOLD_TICKS);
        assertTrue(PotionLogic.fov(PotionKind.FOV_WIDE));
        assertFalse(PotionLogic.fov(PotionKind.GROW));

        PotionLogic logic = new PotionLogic();
        UUID player = UUID.randomUUID();
        PotionLogic.DrinkResult first = logic.drink(player, PotionKind.FOV_WIDE, 0L);
        assertFalse(first.refreshed());
        assertFalse(first.applyAmplify());
        PotionLogic.DrinkResult refresh = logic.drink(player, PotionKind.FOV_WIDE, 1_000L);
        assertTrue(refresh.refreshed());
        assertNull(refresh.replaced());
        assertTrue(logic.has(player, PotionKind.FOV_WIDE, 45_999L));
        assertFalse(logic.has(player, PotionKind.FOV_WIDE, 46_000L));

        String drank = PotionTexts.drank(PotionKind.FOV_WIDE);
        assertEquals(drank + "（演出オフ中）", PotionTexts.withFovEffectOff(drank));
        assertEquals("広視野が切れた。視野が元に戻った", PotionTexts.expired(PotionKind.FOV_WIDE));
        assertFalse(PotionTexts.expired(PotionKind.FOV_WIDE).contains("演出オフ中"));
        assertFalse(PotionTexts.expired(PotionKind.FOV_NARROW).contains("演出オフ中"));
    }

    @Test
    void attributeModifiersUseStableKeys() {
        List<PotionLogic.ModifierSpec> low = PotionLogic.modifiers(PotionKind.LOW_GRAVITY);
        assertEquals("gravity", low.get(0).attribute());
        assertEquals(-0.5, low.get(0).amount(), 0.0);
        assertEquals(PotionLogic.Operation.ADD_SCALAR, low.get(0).operation());
        assertEquals("safe_fall_distance", low.get(1).attribute());
        assertEquals(6.0, low.get(1).amount(), 0.0);
        assertEquals(PotionLogic.Operation.ADD_NUMBER, low.get(1).operation());

        List<PotionLogic.ModifierSpec> high = PotionLogic.modifiers(PotionKind.HIGH_GRAVITY);
        assertEquals(1, high.size());
        assertEquals(0.8, high.get(0).amount(), 0.0);
        assertEquals(PotionLogic.Operation.ADD_SCALAR, high.get(0).operation());

        assertEquals(-0.5, PotionLogic.modifiers(PotionKind.SHRINK).get(0).amount(), 0.0);
        assertEquals(0.5, PotionLogic.modifiers(PotionKind.GROW).get(0).amount(), 0.0);
        assertTrue(PotionLogic.modifiers(PotionKind.AMPLIFY).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.POOP_SLIP).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.FOV_WIDE).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.FOV_NARROW).isEmpty());
        assertEquals(2, PotionLogic.modifiers(PotionKind.MOON_LEAP).size());
        assertEquals(2, PotionLogic.modifiers(PotionKind.DASH_WIND).size());
        assertEquals(1, PotionLogic.modifiers(PotionKind.RAINBOW_AURA).size());
        assertEquals(1, PotionLogic.modifiers(PotionKind.TITAN_REACH).size());
        assertTrue(PotionLogic.modifiers(PotionKind.MAGNET).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.ORE_SONAR).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.DECOY_CLONE).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.FEATHER_STEP).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.DOUBLE_XP).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.MYSTERY_BREW).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.BOSS_SLAYER_GUARD).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.BOSS_SLAYER_FOCUS).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.BOSS_SLAYER_PURGE).isEmpty());
        assertTrue(PotionLogic.modifiers(PotionKind.ABYSS_ELIXIR).isEmpty());
        assertEquals(11, new HashSet<>(PotionLogic.allModifierKeys()).size());
    }

    @Test
    void customDurationAndActiveRemainingMillisTrackPerPlayer() {
        PotionLogic logic = new PotionLogic();
        UUID player = UUID.randomUUID();
        logic.drink(player, PotionKind.MAGNET, 1_000L, 78_000L);
        logic.drink(player, PotionKind.DOUBLE_XP, 1_000L);
        Map<PotionKind, Long> remaining = logic.activeRemainingMillis(player, 11_000L);
        assertEquals(2, remaining.size());
        assertEquals(68_000L, remaining.get(PotionKind.MAGNET));
        assertEquals(80_000L, remaining.get(PotionKind.DOUBLE_XP));
        assertTrue(logic.activeRemainingMillis(player, 91_000L).isEmpty());
    }

    private static void assertPairs(PotionLogic logic, UUID player, PotionKind... pairs) {
        long now = 100L;
        for (int i = 0; i < pairs.length; i += 2) {
            PotionKind left = pairs[i];
            PotionKind right = pairs[i + 1];
            logic.drink(player, left, now);
            PotionLogic.DrinkResult replaced = logic.drink(player, right, now + 1);
            assertEquals(left, replaced.replaced());
            assertFalse(replaced.refreshed());
            assertTrue(logic.has(player, right, now + 1));
            assertFalse(logic.has(player, left, now + 1));
            assertEquals(left, PotionLogic.opposite(right));
            assertEquals(right, PotionLogic.opposite(left));
            logic.clear(player);
        }
    }

    private static String cell(int x, int y, int z) {
        return x + "," + y + "," + z;
    }
}
