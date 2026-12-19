package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** B-287 guide hooks must stay on successful raid entry only (source-structure guard). */
class GuideHookSourceTest {

    private static String raidRunServiceSource() throws Exception {
        return Files.readString(Path.of("src/main/java/dev/fugu/raid/RaidRunService.java"));
    }

    private static int count(String haystack, String needle) {
        int found = 0;
        int from = 0;
        while (true) {
            int at = haystack.indexOf(needle, from);
            if (at < 0) {
                return found;
            }
            found++;
            from = at + needle.length();
        }
    }

    @Test
    void raidEnterHookFollowsSuccessfulEntryInBuildReady() throws Exception {
        String src = raidRunServiceSource();
        int buildReady = src.indexOf("public boolean onRunBuildReady(");
        assertTrue(buildReady >= 0);
        String tail = src.substring(buildReady);
        int entry = tail.indexOf("enterActiveRun(player, world)");
        int hook = tail.indexOf("AdventureGuideSteps.CH4_RAID_ENTER");
        assertTrue(entry >= 0 && hook > entry, "CH4_RAID_ENTER must follow successful enterActiveRun");
    }

    @Test
    void raidEnterHookCoversMidRunJoinSuccessBranches() throws Exception {
        String src = raidRunServiceSource();
        // onRunBuildReady starters + both joinRun success branches (no-billing and charged).
        assertEquals(3, count(src, "AdventureGuideSteps.CH4_RAID_ENTER"));
        // Each hook must directly follow a successful enterActiveRun check in its own branch
        // (two joinRun branches plus the onRunBuildReady starter loop).
        int from = 0;
        for (int i = 0; i < 3; i++) {
            int hook = src.indexOf("AdventureGuideSteps.CH4_RAID_ENTER", from);
            assertTrue(hook >= 0, "missing CH4_RAID_ENTER hook " + i);
            int windowStart = Math.max(0, hook - 500);
            assertTrue(
                    src.substring(windowStart, hook).contains("enterActiveRun(player"),
                    "CH4_RAID_ENTER hook " + i + " must follow successful enterActiveRun");
            from = hook + "AdventureGuideSteps.CH4_RAID_ENTER".length();
        }
    }
}
