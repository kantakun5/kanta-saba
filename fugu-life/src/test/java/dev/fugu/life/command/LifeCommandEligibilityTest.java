package dev.fugu.life.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.life.core.LifeJobId;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeCommandEligibilityTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000003");

    private static LifeCommandEligibility.CommandDecision eval(LifeCommand command, LifeJobId job,
                                                               int level, boolean main,
                                                               int ord1, int ord2, boolean combat) {
        return LifeCommandEligibility.evaluate(command, PLAYER, job, level, main, ord1, ord2, combat);
    }

    @Test
    void statusCommandIsAlwaysReadOnly() {
        LifeCommandEligibility.CommandDecision decision = eval(LifeCommand.LIFE, LifeJobId.MINER, 1, false, 0, 0, true);
        assertTrue(decision.allowed());
        assertEquals(-1, decision.resolvedSkillId());
        assertTrue(decision.readOnly());
        assertTrue(decision.sandboxMode());
        assertTrue(LifeCommandEligibility.SANDBOX_MODE);
    }

    @Test
    void slot1CommandResolvesAssignedSkillFromLv1() {
        LifeCommandEligibility.CommandDecision decision = eval(LifeCommand.LIFE1, LifeJobId.ANGLER, 1, false, 0, 0, false);
        assertTrue(decision.allowed());
        assertEquals(4, decision.resolvedSkillId());
        assertFalse(decision.evolved());
    }

    @Test
    void slot2CommandNeedsLv25() {
        LifeCommandEligibility.CommandDecision locked = eval(LifeCommand.LIFE2, LifeJobId.MINER, 24, false, 0, 0, false);
        assertFalse(locked.allowed());
        assertEquals("SKILL_NOT_UNLOCKED", locked.reasonCode());

        LifeCommandEligibility.CommandDecision unlocked = eval(LifeCommand.LIFE2, LifeJobId.MINER, 25, false, 0, 1, false);
        assertTrue(unlocked.allowed());
        assertEquals(1, unlocked.resolvedSkillId());
    }

    @Test
    void evolutionNeedsLv40AndMainSlot() {
        assertTrue(eval(LifeCommand.LIFE1, LifeJobId.MINER, 40, true, 0, 1, false).evolved());
        assertFalse(eval(LifeCommand.LIFE1, LifeJobId.MINER, 40, false, 0, 1, false).evolved());
        assertFalse(eval(LifeCommand.LIFE1, LifeJobId.MINER, 39, true, 0, 1, false).evolved());
    }

    @Test
    void swappedAssignmentsResolvePerSlot() {
        assertEquals(5, eval(LifeCommand.LIFE1, LifeJobId.ANGLER, 30, false, 1, 0, false).resolvedSkillId());
        assertEquals(4, eval(LifeCommand.LIFE2, LifeJobId.ANGLER, 30, false, 1, 0, false).resolvedSkillId());
    }

    @Test
    void inconsistentAssignmentIsStale() {
        LifeCommandEligibility.CommandDecision decision = eval(LifeCommand.LIFE2, LifeJobId.MINER, 25, false, 0, 0, false);
        assertFalse(decision.allowed());
        assertEquals("STALE_SKILL_ASSIGNMENT", decision.reasonCode());
    }

    @Test
    void skillCommandsDenyInCombatButStatusStillReads() {
        LifeCommandEligibility.CommandDecision decision = eval(LifeCommand.LIFE1, LifeJobId.MINER, 10, false, 0, 0, true);
        assertFalse(decision.allowed());
        assertEquals("DENIED_COMBAT_OR_RESTRICTED", decision.reasonCode());
        assertTrue(decision.readOnly());
        assertTrue(eval(LifeCommand.LIFE, LifeJobId.MINER, 10, false, 0, 0, true).allowed());
    }

    @Test
    void everyDecisionIsReadOnlyAndSandboxed() {
        for (LifeCommand command : LifeCommand.values()) {
            LifeCommandEligibility.CommandDecision decision = eval(
                command, LifeJobId.EXPLORER, 100, true, 0, 1, false);
            assertTrue(decision.readOnly());
            assertTrue(decision.sandboxMode());
        }
        assertEquals("life", LifeCommand.LIFE.commandName());
        assertEquals("life1", LifeCommand.LIFE1.commandName());
        assertEquals("life2", LifeCommand.LIFE2.commandName());
        assertThrows(IllegalArgumentException.class, () -> LifeCommand.fromName("life3"));
        assertEquals("INVALID_JOB", eval(LifeCommand.LIFE, null, 1, false, 0, 0, false).reasonCode());
    }
}
