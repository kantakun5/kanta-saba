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

        int joinRun = src.indexOf("public void joinRun(Player player, Consumer<Boolean> onConfirmed)");
        int freeBranchStart = src.indexOf("if (entryBillingService == null)", joinRun);
        int chargedBranchStart = src.indexOf("future.whenComplete", freeBranchStart);
        int buildReadyStart = src.indexOf("public boolean onRunBuildReady(", chargedBranchStart);
        int buildReadyEnd = src.indexOf("public void onRunBuildFailed(", buildReadyStart);
        assertTrue(
                joinRun >= 0
                        && freeBranchStart > joinRun
                        && chargedBranchStart > freeBranchStart
                        && buildReadyStart > chargedBranchStart
                        && buildReadyEnd > buildReadyStart,
                "raid branch boundaries must exist in joinRun/onRunBuildReady order");

        assertHookAfterDurableEntry(
                src.substring(freeBranchStart, chargedBranchStart),
                "free joinRun branch",
                "§aレイドランに参加しました！runId=",
                "tryRecordRunStartedWithCooldown",
                "if (!recorded)");
        assertHookAfterDurableEntry(
                src.substring(chargedBranchStart, buildReadyStart),
                "charged joinRun branch",
                "§aレイドランに参加しました！runId=",
                "entryBillingService.tryRecordJoinedPlayerEntered(",
                "isEntryParentConfirmed",
                "if (!parentConfirmed)");
        assertHookAfterDurableEntry(
                src.substring(buildReadyStart, buildReadyEnd),
                "onRunBuildReady branch",
                "§aレイドラン開始！runId=",
                "if (thisConfirmed)");
    }

    private static void assertHookAfterDurableEntry(
            String branch, String branchName, String successMessage, String... durableGuards) {
        int handover = branch.indexOf("teleportEntryHandover(");
        int entry = branch.indexOf("enterActiveRun(player");
        int hook = branch.indexOf("AdventureGuideSteps.CH4_RAID_ENTER");
        assertTrue(
                handover >= 0 && handover < hook,
                branchName + ": teleport handover must precede CH4_RAID_ENTER hook");
        assertTrue(
                entry >= 0 && entry < hook,
                branchName + ": enterActiveRun must precede CH4_RAID_ENTER hook");
        for (String guard : durableGuards) {
            int at = branch.indexOf(guard, entry);
            assertTrue(
                    at > entry && at < hook,
                    branchName + ": durable-entry guard must follow entry and precede hook: " + guard);
        }
        int success = branch.indexOf(successMessage);
        assertTrue(success > hook, branchName + ": success message must follow CH4_RAID_ENTER hook");
    }
}
