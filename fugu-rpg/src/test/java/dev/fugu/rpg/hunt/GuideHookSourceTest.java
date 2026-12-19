package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** B-287 guide hooks must stay on the success points only (source-structure guard). */
class GuideHookSourceTest {

    private static String huntServiceSource() throws Exception {
        return Files.readString(Path.of("src/main/java/dev/fugu/rpg/hunt/HuntService.java"));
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
    void huntHitHookFollowsBossDamageAccumulation() throws Exception {
        String src = huntServiceSource();
        int damage = src.indexOf("s.damage += amount;");
        int hook = src.indexOf("AdventureGuideSteps.CH4_HUNT_HIT");
        assertTrue(damage >= 0 && hook > damage, "CH4_HUNT_HIT must follow s.damage accumulation");
        assertEquals(1, count(src, "AdventureGuideSteps.CH4_HUNT_HIT"));
    }

    @Test
    void huntDefeatHookFollowsDefeatedEventForEligiblePlayers() throws Exception {
        String src = huntServiceSource();
        int event = src.indexOf("new HuntBossDefeatedEvent(");
        int hook = src.indexOf("AdventureGuideSteps.CH7_HUNT_DEFEAT");
        assertTrue(event >= 0 && hook > event, "CH7_HUNT_DEFEAT must follow HuntBossDefeatedEvent");
        assertTrue(src.contains("for (UUID eligibleId : result.eligible())"));
        assertEquals(2, count(src, "AdventureGuideSteps.CH7_HUNT_DEFEAT"));
        assertTrue(
                src.contains("eligiblePlayer, AdventureGuideSteps.CH7_HUNT_DEFEAT"),
                "online eligible player must use the Player overload");
        assertTrue(
                src.contains("eligibleId, AdventureGuideSteps.CH7_HUNT_DEFEAT"),
                "offline eligible player must fall back to the UUID overload");
    }
}
