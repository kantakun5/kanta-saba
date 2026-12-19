package dev.fugu.companion.fabric.client.life;

import java.util.List;
import java.util.Locale;

/**
 * Display-only skill/passive labels for {@code FuguLifeScreen} tab 2. Names mirror the
 * frozen design table (B-245 §3.5 / {@code LifeSkillCatalog} in {@code fugu-life},
 * which the Fabric client does not depend on) and the passive rows of design §4.
 * No numeric passive values are carried here: the wire has no passive-value fields,
 * so the screen shows the fixed names with {@code ―} placeholders only.
 */
public final class LifeSkillLabels {
    public static final int SLOT2_UNLOCK_LEVEL = 25;
    public static final int EVOLVED_LEVEL = 40;
    public static final String MISSING = "―";

    // resolvedSkillId = jobOrdinal * 2 + skillOrdinal (slot 1 -> ordinal 0, slot 2 -> ordinal 1).
    private static final String[] SKILL_NAMES = {
        "鉱脈ソナー",
        "地脈オーバードライブ",
        "豊穣の息吹",
        "森林一伐／黄金の火加減",
        "特製投網",
        "撒き餌・ナブラ召喚",
        "魂の焼入れ",
        "フィールド修理",
        "錬金共鳴",
        "祝福の香炉",
        "匠の建築ワンド",
        "空中足場（スカイ・ステップ）",
        "秘宝コンパス",
        "旅団のキャンプ旗"
    };

    // Design §4 passive row names per job ordinal 0..6 (3 per job, fixed labels only).
    private static final String[][] PASSIVE_NAMES = {
        {"鉱脈の嗅覚", "精錬達人", "ジオード鑑定眼"},
        {"豊作の手", "巨木の伐採術", "料理人の極意"},
        {"潮読み", "希少魚嗅覚", "鮮魚目利き"},
        {"鍛造の匠", "銘入りの技", "道具長持ち"},
        {"禁断炉の調律", "霊薬特濃化", "薬瓶回収"},
        {"棟梁のリーチ", "高所セーフティ＆向き固定", "トビの常連"},
        {"韋駄天", "宝探し", "広域踏査"}
    };

    private LifeSkillLabels() {}

    public static String skillName(int skillId) {
        return skillId >= 0 && skillId < SKILL_NAMES.length ? SKILL_NAMES[skillId] : MISSING;
    }

    /** Skill name for a {@code (jobOrdinal 0..6, slot 1..2)} pair, or {@code ―} when invalid. */
    public static String skillNameForSlot(int jobId, int slot) {
        if (jobId < 0 || jobId > 6 || slot < 1 || slot > 2) {
            return MISSING;
        }
        return skillName(jobId * 2 + (slot - 1));
    }

    /** Resolved skill id ({@code jobId * 2 + skillOrdinal}), or {@code -1} when invalid. */
    public static int resolvedSkillId(int jobId, int skillOrdinal) {
        if (jobId < 0 || jobId > 6 || skillOrdinal < 0 || skillOrdinal > 1) {
            return -1;
        }
        return jobId * 2 + skillOrdinal;
    }

    /** The 3 fixed passive names of a job ordinal, or three {@code ―} rows when invalid. */
    public static List<String> passiveNames(int jobId) {
        if (jobId < 0 || jobId >= PASSIVE_NAMES.length) {
            return List.of(MISSING, MISSING, MISSING);
        }
        return List.of(PASSIVE_NAMES[jobId]);
    }

    public static boolean isSlot2Unlocked(int level) {
        return level >= SLOT2_UNLOCK_LEVEL;
    }

    /** Evolved form: Lv40 or higher while the job occupies a main slot. */
    public static boolean isEvolved(int level, boolean isMain) {
        return level >= EVOLVED_LEVEL && isMain;
    }

    /** Two-line weekly-trial row text (full job name on line 1, short status on line 2). */
    public record WeeklyRowText(String jobLine, String statusLine) {}

    /**
     * Builds the two-line weekly-trial row labels (B-283). Pure and width-free by
     * design: line 2 is kept short enough to fit the ~131px left text area at base
     * size in a single line (e.g. {@code ②XP 2,000/2,000 受取可}), so the
     * {@code /2,000} progress and the claim state never need an ellipsis trim.
     * Wire values mirror {@code LifeScreenModel.WeeklyTrialRowView}:
     * choice {@code 0=NONE, 1=BOSS_ITEM, 2=JOB_XP}; status {@code 0=ACTIVE,
     * 1=COMPLETED, 2=CLAIMED}. Out-of-range values degrade to the unchosen label.
     */
    public static WeeklyRowText weeklyRowText(String jobName, int choice, int status, int progressXp) {
        String jobLine = jobName == null || jobName.isBlank() ? MISSING : jobName;
        String claimSuffix =
                switch (status) {
                    case 2 -> " 受取済";
                    case 1 -> " 受取可";
                    default -> "";
                };
        String statusLine =
                switch (choice) {
                    case 1 -> "①納品済" + claimSuffix;
                    case 2 -> "②XP "
                            + String.format(Locale.ROOT, "%,d", Math.max(0, progressXp))
                            + "/2,000"
                            + claimSuffix;
                    default -> "未選択";
                };
        return new WeeklyRowText(jobLine, statusLine);
    }
}
