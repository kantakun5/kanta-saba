package dev.fugu.api.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class AdventureGuideApiTest {

    @Test
    void fixedStepAndChapterConstants() {
        assertEquals("fugu:guide/root", AdventureGuideSteps.ROOT_KEY);
        assertEquals(
                List.of("ch1", "ch2", "ch3", "ch4", "ch5", "ch6", "ch7"),
                AdventureGuideSteps.CHAPTER_IDS);
        assertEquals(
                List.of(
                        "ch1/menu",
                        "ch1/kasegi",
                        "ch1/combat_mode",
                        "ch2/login",
                        "ch2/daily",
                        "ch2/achievements",
                        "ch3/cook",
                        "ch3/fish",
                        "ch3/life",
                        "ch4/combat_skill",
                        "ch4/hunt_hit",
                        "ch4/raid_enter",
                        "ch5/shop",
                        "ch5/auction",
                        "ch5/market",
                        "ch6/gacha",
                        "ch6/lounge",
                        "ch6/jukebox",
                        "ch7/hunt_defeat",
                        "ch7/forge",
                        "ch7/pet"),
                AdventureGuideSteps.ALL_STEPS);
        assertEquals(21, AdventureGuideSteps.ALL_STEPS.size());
        assertEquals(21, AdventureGuideSteps.ALL_STEPS.stream().distinct().count());
        assertEquals(7, AdventureGuideSteps.ALL_GOAL_KEYS.size());
        assertEquals(7, AdventureGuideSteps.ALL_GOAL_KEYS.stream().distinct().count());
        for (String step : AdventureGuideSteps.ALL_STEPS) {
            assertTrue(AdventureGuideSteps.isKnownStep(step), step);
        }
        assertFalse(AdventureGuideSteps.isKnownStep("ch9/nope"));
        assertFalse(AdventureGuideSteps.isKnownStep(null));
        assertFalse(AdventureGuideSteps.isKnownStep(""));
        assertTrue(AdventureGuideSteps.isKnownChapter("ch7"));
        assertEquals(3, AdventureGuideSteps.stepsOfChapter("ch5").size());
        assertTrue(AdventureGuideSteps.stepsOfChapter("ch9").isEmpty());
    }

    @Test
    void advancementKeyHelpers() {
        assertEquals(
                "fugu:guide/ch1/menu",
                AdventureGuideSteps.stepAdvancementKey(AdventureGuideSteps.CH1_MENU));
        assertEquals(
                "fugu:guide/ch7/pet",
                AdventureGuideSteps.stepAdvancementKey(AdventureGuideSteps.CH7_PET));
        assertEquals(
                "fugu:guide/ch3/goal",
                AdventureGuideSteps.goalAdvancementKey(AdventureGuideSteps.CH3));
        assertThrows(
                NullPointerException.class, () -> AdventureGuideSteps.stepAdvancementKey(null));
        assertThrows(
                IllegalArgumentException.class, () -> AdventureGuideSteps.stepAdvancementKey(" "));
        assertThrows(
                IllegalArgumentException.class, () -> AdventureGuideSteps.goalAdvancementKey(""));
    }

    @Test
    void signalsNeverThrowWithoutServerOrSink() {
        UUID player = UUID.randomUUID();
        // Bukkit サーバー不在（単体テスト環境）でも例外を投げないこと。
        assertDoesNotThrow(() -> AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH1_MENU));
        assertDoesNotThrow(() -> AdventureGuideSignals.markStep((org.bukkit.entity.Player) null, "ch1/menu"));
        assertDoesNotThrow(() -> AdventureGuideSignals.markStep(player, null));
        assertDoesNotThrow(() -> AdventureGuideSignals.markStep(player, "  "));
        assertDoesNotThrow(() -> AdventureGuideSignals.markStep((UUID) null, "ch1/menu"));
    }

    @Test
    void signalsDeliverToSinkAndSwallowSinkFailures() {
        UUID player = UUID.randomUUID();
        List<String> seen = new ArrayList<>();
        AdventureGuideSink sink = (uuid, step) -> seen.add(uuid + ":" + step);
        AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH2_DAILY, () -> sink);
        assertEquals(List.of(player + ":ch2/daily"), seen);

        AdventureGuideSignals.markStep(player, "ch2/daily", () -> null);
        assertEquals(1, seen.size());

        AtomicInteger calls = new AtomicInteger();
        AdventureGuideSink broken =
                (uuid, step) -> {
                    calls.incrementAndGet();
                    throw new IllegalStateException("boom");
                };
        assertDoesNotThrow(
                () -> AdventureGuideSignals.markStep(player, "ch2/daily", () -> broken));
        assertEquals(1, calls.get());

        assertDoesNotThrow(
                () ->
                        AdventureGuideSignals.markStep(
                                player,
                                "ch2/daily",
                                () -> {
                                    throw new IllegalStateException("no services");
                                }));
        assertDoesNotThrow(
                () -> AdventureGuideSignals.markStep(player, "ch2/daily", (java.util.function.Supplier<AdventureGuideSink>) null));
        // blank は Sink に届かない
        AdventureGuideSignals.markStep(player, " ", () -> sink);
        assertEquals(1, seen.size());
    }
}
