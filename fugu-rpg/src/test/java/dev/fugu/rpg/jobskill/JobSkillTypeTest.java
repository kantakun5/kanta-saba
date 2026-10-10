package dev.fugu.rpg.jobskill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class JobSkillTypeTest {
    @Test
    void mapsDefaultEnglishJobNames() {
        assertEquals(JobSkillType.MINER, JobSkillType.fromJobName("Miner").orElseThrow());
        assertEquals(JobSkillType.WOODCUTTER, JobSkillType.fromJobName("Woodcutter").orElseThrow());
        assertEquals(JobSkillType.HUNTER, JobSkillType.fromJobName("Hunter").orElseThrow());
    }

    @Test
    void mapsJapaneseAliases() {
        assertEquals(JobSkillType.FARMER, JobSkillType.fromJobName("農家").orElseThrow());
        assertTrue(JobSkillType.fromJobName("unknown-job-xyz").isEmpty());
    }

    @Test
    void dailyWorkNamesAndCooldowns() {
        assertEquals("一伐", JobSkillType.WOODCUTTER.displayJa());
        assertEquals("鉱脈", JobSkillType.MINER.displayJa());
        assertEquals("地ならし", JobSkillType.DIGGER.displayJa());
        assertEquals("速築", JobSkillType.BUILDER.displayJa());
        assertEquals("投網", JobSkillType.FISHERMAN.displayJa());
        assertEquals("洞窟見え", JobSkillType.EXPLORER.displayJa());
        assertEquals("調合の雨", JobSkillType.BREWER.displayJa());
        assertEquals(180, JobSkillType.WOODCUTTER.cooldownSec());
        assertEquals(120, JobSkillType.WOODCUTTER.modeDurationSec());
        assertEquals(120, JobSkillType.DIGGER.cooldownSec());
        assertEquals(60, JobSkillType.DIGGER.modeDurationSec());
        assertTrue(JobSkillType.MINER.timedMode());
        assertFalse(JobSkillType.FISHERMAN.timedMode());
    }

    @Test
    void huntRaidFormNamesAndCooldown() {
        assertEquals("薙ぎ", JobSkillType.WOODCUTTER.displayJa(true));
        assertEquals("急所", JobSkillType.MINER.displayJa(true));
        assertEquals("足元崩し", JobSkillType.DIGGER.displayJa(true));
        assertEquals("支え", JobSkillType.BUILDER.displayJa(true));
        assertEquals("囮", JobSkillType.HUNTER.displayJa(true));
        assertEquals("解毒", JobSkillType.BREWER.displayJa(true));
        assertEquals(25, JobSkillType.WOODCUTTER.cooldownSec(true));
        assertEquals(25, JobSkillType.FISHERMAN.cooldownSec(true));
        assertEquals(20, JobSkillType.HUNTER.cooldownSec(true));
        assertEquals(50, JobSkillType.MINER.cooldownSec(true));
        assertEquals(45, JobSkillType.BUILDER.cooldownSec(true));
        assertEquals(60, JobSkillType.WEAPONSMITH.cooldownSec(true));
        assertEquals(180, JobSkillType.WOODCUTTER.cooldownSec(false));
        assertTrue(JobSkillType.BUILDER.huntSwaps());
        assertFalse(JobSkillType.HUNTER.huntSwaps());
    }
}
