package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.rpg.jobskill.JobSkillType;
import org.junit.jupiter.api.Test;

class HuntSupportScoreTest {
    @Test
    void raidUtilityScores() {
        assertEquals(10, HuntSupportScore.forSkill(JobSkillType.WOODCUTTER));
        assertEquals(12, HuntSupportScore.forSkill(JobSkillType.MINER));
        assertEquals(12, HuntSupportScore.forSkill(JobSkillType.BUILDER));
        assertEquals(12, HuntSupportScore.forSkill(JobSkillType.HUNTER));
        assertEquals(12, HuntSupportScore.forSkill(JobSkillType.BREWER));
        assertEquals(15, HuntSupportScore.forSkill(JobSkillType.ENCHANTER));
        assertEquals(20, HuntSupportScore.interruptBonus());
    }
}
