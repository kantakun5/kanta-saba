package dev.fugu.jukebox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * B-287 guide hook wiring contract for {@code FuguJukeboxPlugin.openUiForPlayer}.
 *
 * <p>Instantiating the plugin (a {@code JavaPlugin} that needs Paper's plugin classloader)
 * and driving the final fallback GUI / channel handler classes needs a running server, so
 * this suite pins the success-only placement textually: a guide mark may only appear after
 * the Companion UI send or the chest GUI open has completed, immediately before the
 * {@code return true} of the same branch. The null/offline and no-handler {@code return
 * false} paths contain no mark.
 */
final class B287GuideHookTest {

    private static String openUiSegment() throws IOException {
        String source =
                Files.readString(
                        Path.of("src/main/java/dev/fugu/jukebox/FuguJukeboxPlugin.java"),
                        StandardCharsets.UTF_8);
        int start = source.indexOf("public boolean openUiForPlayer");
        int end = source.indexOf("\n    public JukeboxConfig", start);
        assertTrue(start >= 0 && end > start, "openUiForPlayer segment must be locatable");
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
    void guideMarksOnlyAfterSuccessfulUiOpenOnBothBranches() throws IOException {
        String segment = openUiSegment();

        assertEquals(2, countOccurrences(segment, "AdventureGuideSteps.CH6_JUKEBOX"));
        assertEquals(2, countOccurrences(segment, "catch (Throwable ignored)"));

        int firstMark = segment.indexOf("AdventureGuideSteps.CH6_JUKEBOX");
        int secondMark = segment.indexOf("AdventureGuideSteps.CH6_JUKEBOX", firstMark + 1);

        int nullGuardReturn = segment.indexOf("return false;");
        assertTrue(
                nullGuardReturn >= 0 && nullGuardReturn < firstMark,
                "the null/offline guard must precede every guide mark");

        int companionSend = segment.indexOf("channelHandler.sendLibraryPage");
        int companionReturn = segment.indexOf("return true;", firstMark);
        assertTrue(
                companionSend >= 0 && companionSend < firstMark,
                "Companion UI must be sent before the guide mark");
        assertTrue(
                companionReturn > firstMark && companionReturn < secondMark,
                "Companion mark must belong to the first (return true) branch");

        int fallbackOpen = segment.indexOf("fallbackGui.openMain");
        int fallbackReturn = segment.indexOf("return true;", secondMark);
        assertTrue(
                fallbackOpen > companionReturn && fallbackOpen < secondMark,
                "chest GUI must open before the fallback guide mark");
        assertTrue(
                fallbackReturn > secondMark,
                "fallback mark must come before its return true");
    }
}
