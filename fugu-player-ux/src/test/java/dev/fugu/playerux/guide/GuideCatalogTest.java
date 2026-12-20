package dev.fugu.playerux.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.guide.AdventureGuideSteps;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class GuideCatalogTest {

    private static final Pattern WIRE_ICON = Pattern.compile("minecraft:[a-z0-9_]+");

    @Test
    void sevenChaptersThreeStepsMatchingFixedContract() {
        assertEquals(7, GuideCatalog.chapters().size());
        assertEquals(
                AdventureGuideSteps.CHAPTER_IDS,
                GuideCatalog.chapters().stream().map(GuideCatalog.Chapter::id).toList());
        assertEquals(21, GuideCatalog.allSteps().size());
        assertEquals(
                AdventureGuideSteps.ALL_STEPS,
                GuideCatalog.allSteps().stream().map(GuideCatalog.Step::id).toList());
        for (GuideCatalog.Chapter chapter : GuideCatalog.chapters()) {
            assertEquals(3, chapter.steps().size(), chapter.id());
            assertFalse(chapter.title().isBlank());
            assertFalse(chapter.subtitle().isBlank());
            assertFalse(chapter.relatedNote().isBlank());
            assertFalse(chapter.relatedCommands().isEmpty(), chapter.id());
            assertEquals(
                    "fugu:guide/" + chapter.id() + "/goal", chapter.goalAdvancementKey());
            assertTrue(WIRE_ICON.matcher(chapter.wireIcon()).matches(), chapter.wireIcon());
            assertTrue(chapter.goalTitle().contains(chapter.title()));
            for (GuideCatalog.Step step : chapter.steps()) {
                assertTrue(step.id().startsWith(chapter.id() + "/"), step.id());
                assertEquals(
                        AdventureGuideSteps.stepAdvancementKey(step.id()),
                        step.advancementKey());
                assertTrue(WIRE_ICON.matcher(step.wireIcon()).matches(), step.wireIcon());
                assertTrue(step.command().startsWith("/"), step.command());
                assertFalse(step.title().isBlank());
                assertFalse(step.hint().isBlank());
            }
        }
    }

    @Test
    void wireLengthLimitsHoldForEveryField() {
        for (GuideCatalog.Chapter chapter : GuideCatalog.chapters()) {
            assertTrue(chapter.id().length() <= 32, chapter.id());
            assertTrue(chapter.title().length() <= 48, chapter.title());
            assertTrue(chapter.subtitle().length() <= 48, chapter.subtitle());
            for (GuideCatalog.Step step : chapter.steps()) {
                assertTrue(step.id().length() <= 32, step.id());
                assertTrue(step.title().length() <= 48, step.title());
                assertTrue(step.hint().length() <= 120, step.hint());
                assertTrue(step.command().length() <= 64, step.command());
            }
        }
    }

    @Test
    void nextStepAndGoalCompletionFollowChapterOrder() {
        assertEquals(
                "ch1/menu", GuideCatalog.nextStep(Set.of()).orElseThrow().id());
        assertEquals(
                "ch1/kasegi",
                GuideCatalog.nextStep(Set.of("ch1/menu")).orElseThrow().id());
        // 章を飛ばしても章順・ステップ順で最初の未達成が返る。
        Set<String> scattered =
                Set.of("ch1/menu", "ch1/kasegi", "ch1/combat_mode", "ch2/login", "ch7/pet");
        assertEquals("ch2/daily", GuideCatalog.nextStep(scattered).orElseThrow().id());
        assertEquals(5, GuideCatalog.doneCount(scattered));
        assertEquals(
                3,
                GuideCatalog.doneCountInChapter(
                        scattered, GuideCatalog.chapterById("ch1").orElseThrow()));
        assertTrue(
                GuideCatalog.isGoalDone(
                        scattered, GuideCatalog.chapterById("ch1").orElseThrow()));
        assertFalse(
                GuideCatalog.isGoalDone(
                        scattered, GuideCatalog.chapterById("ch7").orElseThrow()));
        assertTrue(GuideCatalog.nextStep(Set.copyOf(AdventureGuideSteps.ALL_STEPS)).isEmpty());
        assertEquals(List.of(), GuideCatalog.chapters().get(0).relatedCommands().stream()
                .filter(c -> !c.startsWith("/"))
                .toList());
    }
}
