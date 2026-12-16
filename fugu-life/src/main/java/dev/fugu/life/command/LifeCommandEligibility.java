package dev.fugu.life.command;

import dev.fugu.life.core.LifeJobId;
import dev.fugu.life.skill.LifeSkillCatalog;
import java.util.Objects;
import java.util.UUID;

/**
 * Read-only command eligibility (spec 3.7/4.2): the three declared commands only
 * ever report eligibility. Every decision carries {@code readOnly=true} and
 * {@code sandboxMode=true}; no command path mutates profiles, skills, or consent.
 */
public final class LifeCommandEligibility {

    public static final boolean SANDBOX_MODE = true;

    public record CommandDecision(boolean allowed, String reasonCode, boolean readOnly,
                                  boolean sandboxMode, int resolvedSkillId, boolean evolved) {
    }

    private LifeCommandEligibility() {
    }

    /**
     * @param slot1SkillOrd stored slot-1 ordinal (0/1)
     * @param slot2SkillOrd stored slot-2 ordinal (0/1)
     */
    public static CommandDecision evaluate(LifeCommand command, UUID playerId, LifeJobId jobId,
                                           int level, boolean isMain,
                                           int slot1SkillOrd, int slot2SkillOrd,
                                           boolean inCombatOrRestricted) {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(playerId, "playerId");
        if (jobId == null) {
            return decision(false, "INVALID_JOB", -1, false);
        }
        if (level < 1 || level > 100 || slot1SkillOrd < 0 || slot1SkillOrd > 1
            || slot2SkillOrd < 0 || slot2SkillOrd > 1) {
            return decision(false, "INVALID_COMMAND_STATE", -1, false);
        }
        if (command == LifeCommand.LIFE) {
            return decision(true, "OK", -1, false);
        }
        int slot = command.slot();
        if (slot == 2 && !LifeSkillCatalog.isSlot2Unlocked(level)) {
            return decision(false, "SKILL_NOT_UNLOCKED", -1, false);
        }
        int assignedOrdinal = LifeSkillCatalog.assignedOrdinalForSlot(slot, slot1SkillOrd, slot2SkillOrd);
        int resolved = LifeSkillCatalog.resolvedSkillId(jobId.wireOrdinal(), assignedOrdinal);
        boolean evolved = LifeSkillCatalog.isEvolved(level, isMain);
        if (!LifeSkillCatalog.isAssignmentConsistent(level, slot, resolved, slot1SkillOrd, slot2SkillOrd)) {
            return decision(false, "STALE_SKILL_ASSIGNMENT", resolved, evolved);
        }
        if (inCombatOrRestricted) {
            return decision(false, "DENIED_COMBAT_OR_RESTRICTED", resolved, evolved);
        }
        return decision(true, "OK", resolved, evolved);
    }

    private static CommandDecision decision(boolean allowed, String reasonCode,
                                            int resolvedSkillId, boolean evolved) {
        return new CommandDecision(allowed, reasonCode, true, SANDBOX_MODE, resolvedSkillId, evolved);
    }
}
