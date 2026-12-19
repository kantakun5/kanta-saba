package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.skill.LifeSkillService;
import java.util.EnumMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MilestoneSupportTest {

    @Test
    void explicitDisplayMapAndSellerRejection() {
        assertEquals("miner", MilestoneSupport.idForDisplay("Miner").orElseThrow());
        assertEquals("lumber", MilestoneSupport.idForDisplay("Lumberjack").orElseThrow());
        assertEquals("farmer", MilestoneSupport.idForDisplay("Farmer").orElseThrow());
        assertEquals("fisher", MilestoneSupport.idForDisplay("Fisher").orElseThrow());
        assertEquals("crafter", MilestoneSupport.idForDisplay("Crafter").orElseThrow());
        assertEquals("collector", MilestoneSupport.idForDisplay("Collector").orElseThrow());
        assertEquals("slayer", MilestoneSupport.idForDisplay("Slayer").orElseThrow());
        assertTrue(MilestoneSupport.idForDisplay("seller").isEmpty());
        assertTrue(MilestoneSupport.idForDisplay("Unknown").isEmpty());
        assertTrue(MilestoneSupport.idForDisplay(null).isEmpty());
        assertFalse(MilestoneSupport.isAllowedId("seller"));
        assertFalse(MilestoneSupport.isAllowedId("MINER"));
        assertEquals("Lumberjack", MilestoneSupport.displayForId("lumber").orElseThrow());
    }

    @Test
    void achievementIsMinLevelOverTen() {
        assertEquals(1, MilestoneSupport.achievementFromLevels(allLevels(10)).orElseThrow());
        assertEquals(0, MilestoneSupport.achievementFromLevels(allLevels(9)).orElseThrow());
        assertEquals(10, MilestoneSupport.achievementFromLevels(allLevels(100)).orElseThrow());
        EnumMap<LifeSkillService.LifeJobKey, Integer> mixed = allLevels(50);
        mixed.put(LifeSkillService.LifeJobKey.ANGLER, 23);
        assertEquals(2, MilestoneSupport.achievementFromLevels(mixed).orElseThrow());
        EnumMap<LifeSkillService.LifeJobKey, Integer> missing = allLevels(50);
        missing.remove(LifeSkillService.LifeJobKey.MINER);
        assertTrue(MilestoneSupport.achievementFromLevels(missing).isEmpty());
        assertTrue(MilestoneSupport.achievementFromLevels(null).isEmpty());
    }

    @Test
    void rewardKeyFormat() {
        UUID owner = UUID.fromString("22222222-2222-2222-2222-222222222222");
        assertEquals(
                "minion-milestone-v1-22222222-2222-2222-2222-222222222222-1",
                MilestoneSupport.rewardKey(owner, 1));
        assertThrows(IllegalArgumentException.class, () -> MilestoneSupport.rewardKey(owner, 0));
        assertThrows(IllegalArgumentException.class, () -> MilestoneSupport.rewardKey(owner, 11));
    }

    @Test
    void payloadBuildAndExtract() {
        String payload = MilestoneSupport.buildPayload("lumber", "QUJD", "a".repeat(64));
        assertEquals("fugu:minion_reward", MilestoneSupport.payloadField(payload, "id"));
        assertEquals("lumber", MilestoneSupport.payloadField(payload, "minion_type"));
        assertEquals("a".repeat(64), MilestoneSupport.payloadField(payload, "item_sha256"));
        assertEquals("QUJD", MilestoneSupport.payloadField(payload, "item_b64"));
        assertEquals(1L, JsonMini.extractLong(payload, "count"));
    }

    private static EnumMap<LifeSkillService.LifeJobKey, Integer> allLevels(int level) {
        EnumMap<LifeSkillService.LifeJobKey, Integer> levels = new EnumMap<>(LifeSkillService.LifeJobKey.class);
        for (LifeSkillService.LifeJobKey job : LifeSkillService.LifeJobKey.values()) {
            levels.put(job, level);
        }
        return levels;
    }
}
