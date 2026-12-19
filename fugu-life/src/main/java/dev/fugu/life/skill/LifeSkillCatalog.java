package dev.fugu.life.skill;

import dev.fugu.life.core.LifeJobId;
import dev.fugu.life.core.LifeMasteryCatalog;

/**
 * The 14 active skills (spec 3.5): 7 jobs x 2 slots. Slot 1 unlocks at Lv1,
 * slot 2 at Lv25; the evolved form requires Lv40 and a main-job slot.
 * {@code resolvedSkillId = jobOrdinal * 2 + skillOrdinal} where skillOrdinal is slot-1.
 */
public enum LifeSkillCatalog {
    ORE_SONAR(0, LifeJobId.MINER, 1, "鉱脈ソナー", 45_000L, 10_000L),
    VEIN_OVERDRIVE(1, LifeJobId.MINER, 2, "地脈オーバードライブ", 90_000L, 45_000L),
    ABUNDANCE_BREATH(2, LifeJobId.HARVESTER_CHEF, 1, "豊穣の息吹", 60_000L, 60_000L),
    FOREST_FELL_OR_GOLDEN_HEAT(3, LifeJobId.HARVESTER_CHEF, 2, "森林一伐／黄金の火加減", 60_000L, 60_000L),
    SPECIAL_CAST_NET(4, LifeJobId.ANGLER, 1, "特製投網", 90_000L, 90_000L),
    CHUM_NABLA(5, LifeJobId.ANGLER, 2, "撒き餌・ナブラ召喚", 180_000L, 180_000L),
    SOUL_TEMPERING(6, LifeJobId.BLACKSMITH, 1, "魂の焼入れ", 120_000L, 120_000L),
    FIELD_REPAIR(7, LifeJobId.BLACKSMITH, 2, "フィールド修理", 120_000L, 120_000L),
    ALCHEMY_RESONANCE(8, LifeJobId.ALCHEMIST, 1, "錬金共鳴", 120_000L, 60_000L),
    BLESSED_INCENSE(9, LifeJobId.ALCHEMIST, 2, "祝福の香炉", 90_000L, 90_000L),
    ARCHITECT_WAND(10, LifeJobId.ARCHITECT, 1, "匠の建築ワンド", 500L, 500L),
    SKY_STEP(11, LifeJobId.ARCHITECT, 2, "空中足場（スカイ・ステップ）", 90_000L, 45_000L),
    TREASURE_COMPASS(12, LifeJobId.EXPLORER, 1, "秘宝コンパス", 60_000L, 60_000L),
    CAMP_FLAG(13, LifeJobId.EXPLORER, 2, "旅団のキャンプ旗", 300_000L, 180_000L);

    public static final int SLOT2_UNLOCK_LEVEL = 25;
    public static final int EVOLVED_LEVEL = 40;

    private final int skillId;
    private final LifeJobId jobId;
    private final int slot;
    private final String japaneseName;
    private final long cooldownNormalMs;
    private final long cooldownEvolvedMs;

    LifeSkillCatalog(int skillId, LifeJobId jobId, int slot, String japaneseName,
                     long cooldownNormalMs, long cooldownEvolvedMs) {
        this.skillId = skillId;
        this.jobId = jobId;
        this.slot = slot;
        this.japaneseName = japaneseName;
        this.cooldownNormalMs = cooldownNormalMs;
        this.cooldownEvolvedMs = cooldownEvolvedMs;
    }

    public int skillId() {
        return skillId;
    }

    public LifeJobId jobId() {
        return jobId;
    }

    /** Wire job ordinal 0..6. */
    public int jobOrdinal() {
        return jobId.wireOrdinal();
    }

    public int slot() {
        return slot;
    }

    /** 0 for slot 1, 1 for slot 2; {@code skillId == jobOrdinal * 2 + skillOrdinal}. */
    public int skillOrdinal() {
        return slot - 1;
    }

    public String japaneseName() {
        return japaneseName;
    }

    public long cooldownNormalMs() {
        return cooldownNormalMs;
    }

    public long cooldownEvolvedMs() {
        return cooldownEvolvedMs;
    }

    public long cooldownMs(boolean evolved) {
        return evolved ? cooldownEvolvedMs : cooldownNormalMs;
    }

    /** Base cooldown with the B-283 mastery reduction (-1%/rank, max -10%) applied. */
    public long effectiveCooldownMs(boolean evolved, int masteryRank) {
        return LifeMasteryCatalog.effectiveCooldownMs(cooldownMs(evolved), masteryRank);
    }

    public int unlockLevel() {
        return slot == 2 ? SLOT2_UNLOCK_LEVEL : 1;
    }

    public boolean isUnlockedAt(int level) {
        return level >= unlockLevel();
    }

    public boolean isEvolvedAt(int level, boolean isMain) {
        return isEvolved(level, isMain);
    }

    public static boolean isSlot2Unlocked(int level) {
        return level >= SLOT2_UNLOCK_LEVEL;
    }

    /** Evolved form: Lv40 or higher while the job occupies a main slot. */
    public static boolean isEvolved(int level, boolean isMain) {
        return level >= EVOLVED_LEVEL && isMain;
    }

    public static int resolvedSkillId(int jobOrdinal, int skillOrdinal) {
        if (jobOrdinal < 0 || jobOrdinal > 6) {
            throw new IllegalArgumentException("jobOrdinal must be 0..6: " + jobOrdinal);
        }
        if (skillOrdinal < 0 || skillOrdinal > 1) {
            throw new IllegalArgumentException("skillOrdinal must be 0..1: " + skillOrdinal);
        }
        return jobOrdinal * 2 + skillOrdinal;
    }

    public static int resolvedSkillId(LifeJobId jobId, int slot) {
        if (slot < 1 || slot > 2) {
            throw new IllegalArgumentException("slot must be 1..2: " + slot);
        }
        return resolvedSkillId(jobId.wireOrdinal(), slot - 1);
    }

    public static LifeSkillCatalog of(LifeJobId jobId, int slot) {
        int id = resolvedSkillId(jobId, slot);
        return bySkillId(id);
    }

    public static LifeSkillCatalog bySkillId(int skillId) {
        if (skillId < 0 || skillId > 13) {
            throw new IllegalArgumentException("skillId must be 0..13: " + skillId);
        }
        return values()[skillId];
    }

    /** Assigned ordinal for {@code slot} under the locked/unlocked well-formedness rules. */
    public static int assignedOrdinalForSlot(int slot, int slot1SkillOrd, int slot2SkillOrd) {
        if (slot == 1) {
            return slot1SkillOrd;
        }
        if (slot == 2) {
            return slot2SkillOrd;
        }
        throw new IllegalArgumentException("slot must be 1..2: " + slot);
    }

    /**
     * Whether an expected skill id matches the stored assignment and unlock state:
     * below Lv25 both ordinals must be 0; at Lv25 or above the two ordinals must differ,
     * and the expected id must equal the assigned skill of the requested slot.
     */
    public static boolean isAssignmentConsistent(int level, int slot, int expectedSkillId,
                                                 int slot1SkillOrd, int slot2SkillOrd) {
        if (slot < 1 || slot > 2 || slot1SkillOrd < 0 || slot1SkillOrd > 1
            || slot2SkillOrd < 0 || slot2SkillOrd > 1 || expectedSkillId < 0 || expectedSkillId > 13) {
            return false;
        }
        if (!isSlot2Unlocked(level)) {
            if (slot1SkillOrd != 0 || slot2SkillOrd != 0) {
                return false;
            }
        } else if (slot1SkillOrd == slot2SkillOrd) {
            return false;
        }
        int jobOrdinal = expectedSkillId / 2;
        if (expectedSkillId != resolvedSkillId(jobOrdinal, assignedOrdinalForSlot(slot, slot1SkillOrd, slot2SkillOrd))) {
            return false;
        }
        return isUnlockedAt(level, slot);
    }

    private static boolean isUnlockedAt(int level, int slot) {
        return slot == 1 || isSlot2Unlocked(level);
    }
}
