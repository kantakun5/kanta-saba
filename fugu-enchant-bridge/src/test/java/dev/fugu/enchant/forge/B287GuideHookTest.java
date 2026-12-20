package dev.fugu.enchant.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.enchant.forge.ForgeMath.Outcome;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-287 guide hook wiring contract for {@code ForgeSessionService.finalizeRun}.
 *
 * <p>Driving {@code finalizeRun} behaviourally needs live Paper item-meta / enchantment
 * registries and a bootstrapped server, which this plain-JVM suite does not have; the
 * existing forge suites likewise never invoke it. This suite therefore pins the
 * success-only placement textually (after the outcome is applied to the base item and
 * reflected into the inventory, guarded by {@code outcome.isWin()}, and unreachable from
 * the refund / mismatch early returns) and pins the {@code isWin()} semantics the guard
 * relies on.
 */
final class B287GuideHookTest {

    private static String finalizeRunSegment() throws IOException {
        String source =
                Files.readString(
                        Path.of(
                                "src/main/java/dev/fugu/enchant/forge/ForgeSessionService.java"),
                        StandardCharsets.UTF_8);
        int start = source.indexOf("private void finalizeRun");
        int end = source.indexOf("\n    private int applyOutcomeToBase", start);
        assertTrue(start >= 0 && end > start, "finalizeRun segment must be locatable");
        return source.substring(start, end);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    @Test
    void guideMarkOnlyAfterWinningOutcomeIsReflectedOnBaseItem() throws IOException {
        String segment = finalizeRunSegment();

        assertEquals(1, countOccurrences(segment, "AdventureGuideSteps.CH7_FORGE"));
        assertEquals(1, countOccurrences(segment, "catch (Throwable ignored)"));

        int appliedToBase = segment.indexOf("inv.setItem(run.baseSlot, liveBase)");
        int winGuard = segment.indexOf("if (run.outcome.isWin())");
        int mark = segment.indexOf("AdventureGuideSteps.CH7_FORGE");
        assertTrue(appliedToBase >= 0, "base-item reflection point must exist");
        assertTrue(
                appliedToBase < winGuard && winGuard < mark,
                "the mark must follow the base reflection and sit inside the isWin guard");

        int mismatchRefund = segment.indexOf("\"post-mismatch-\"");
        assertTrue(
                mismatchRefund >= 0 && mismatchRefund < mark,
                "the mismatch refund path must precede (and return before) the mark");
    }

    @Test
    void forgeOutcomeWinSemanticsMatchGuideGuard() {
        assertTrue(Outcome.GREAT_SUCCESS.isWin());
        assertTrue(Outcome.SUCCESS.isWin());
        assertFalse(Outcome.FAIL.isWin());
        assertFalse(Outcome.CRIT_FAIL.isWin());
    }
}
