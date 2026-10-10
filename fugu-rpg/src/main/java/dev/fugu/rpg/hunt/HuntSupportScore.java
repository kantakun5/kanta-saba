package dev.fugu.rpg.hunt;

import dev.fugu.rpg.jobskill.JobSkillType;

/** Integer support MVP score (D-052): heal / barrier / skill use / debuff. */
public final class HuntSupportScore {
    private HuntSupportScore() {}

    public static int forSkill(JobSkillType skill) {
        if (skill == null) {
            return 5;
        }
        return switch (skill) {
            case WOODCUTTER, DIGGER, FISHERMAN -> 10;
            case MINER, BUILDER, FARMER, EXPLORER, HUNTER, BREWER -> 12;
            case ENCHANTER -> 15;
            case CRAFTER, GENERIC -> 8;
            case WEAPONSMITH -> 5;
        };
    }

    public static int interruptBonus() {
        return 20;
    }
}
