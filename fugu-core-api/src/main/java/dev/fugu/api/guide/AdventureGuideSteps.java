package dev.fugu.api.guide;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * B-287「冒険ガイド」の固定契約（ステップID・章ID・実績キー）。他レーンと共有する単一定義元。
 *
 * <p>全21ステップ（7章×3）は既存・新規どちらでも再実行可能な成功行動でのみ判定する（遡及なし）。
 * 実績キーは {@code fugu:guide/<chapter>/<step>} と {@code fugu:guide/<chapter>/goal}、
 * ルートは {@code fugu:guide/root}（報酬対象外）。
 */
public final class AdventureGuideSteps {

    public static final String ROOT_KEY = "fugu:guide/root";

    public static final String CH1 = "ch1";
    public static final String CH2 = "ch2";
    public static final String CH3 = "ch3";
    public static final String CH4 = "ch4";
    public static final String CH5 = "ch5";
    public static final String CH6 = "ch6";
    public static final String CH7 = "ch7";

    public static final String CH1_MENU = "ch1/menu";
    public static final String CH1_KASEGI = "ch1/kasegi";
    public static final String CH1_COMBAT_MODE = "ch1/combat_mode";

    public static final String CH2_LOGIN = "ch2/login";
    public static final String CH2_DAILY = "ch2/daily";
    public static final String CH2_ACHIEVEMENTS = "ch2/achievements";

    public static final String CH3_COOK = "ch3/cook";
    public static final String CH3_FISH = "ch3/fish";
    public static final String CH3_LIFE = "ch3/life";

    public static final String CH4_COMBAT_SKILL = "ch4/combat_skill";
    public static final String CH4_HUNT_HIT = "ch4/hunt_hit";
    public static final String CH4_RAID_ENTER = "ch4/raid_enter";

    public static final String CH5_SHOP = "ch5/shop";
    public static final String CH5_AUCTION = "ch5/auction";
    public static final String CH5_MARKET = "ch5/market";

    public static final String CH6_GACHA = "ch6/gacha";
    public static final String CH6_LOUNGE = "ch6/lounge";
    public static final String CH6_JUKEBOX = "ch6/jukebox";

    public static final String CH7_HUNT_DEFEAT = "ch7/hunt_defeat";
    public static final String CH7_FORGE = "ch7/forge";
    public static final String CH7_PET = "ch7/pet";

    /** 全章ID（ch1〜ch7順・不変）。 */
    public static final List<String> CHAPTER_IDS =
            List.of(CH1, CH2, CH3, CH4, CH5, CH6, CH7);

    /** 全ステップID（章順・章内順・不変）。 */
    public static final List<String> ALL_STEPS =
            List.of(
                    CH1_MENU,
                    CH1_KASEGI,
                    CH1_COMBAT_MODE,
                    CH2_LOGIN,
                    CH2_DAILY,
                    CH2_ACHIEVEMENTS,
                    CH3_COOK,
                    CH3_FISH,
                    CH3_LIFE,
                    CH4_COMBAT_SKILL,
                    CH4_HUNT_HIT,
                    CH4_RAID_ENTER,
                    CH5_SHOP,
                    CH5_AUCTION,
                    CH5_MARKET,
                    CH6_GACHA,
                    CH6_LOUNGE,
                    CH6_JUKEBOX,
                    CH7_HUNT_DEFEAT,
                    CH7_FORGE,
                    CH7_PET);

    /** 全章ゴール実績キー（章順・不変）。 */
    public static final List<String> ALL_GOAL_KEYS =
            List.of(
                    goalAdvancementKey(CH1),
                    goalAdvancementKey(CH2),
                    goalAdvancementKey(CH3),
                    goalAdvancementKey(CH4),
                    goalAdvancementKey(CH5),
                    goalAdvancementKey(CH6),
                    goalAdvancementKey(CH7));

    private static final Set<String> STEP_SET = Set.copyOf(ALL_STEPS);
    private static final Set<String> CHAPTER_SET = Set.copyOf(CHAPTER_IDS);

    private AdventureGuideSteps() {}

    /** ステップ実績キー {@code fugu:guide/<stepId>} を返す。 */
    public static String stepAdvancementKey(String stepId) {
        Objects.requireNonNull(stepId, "stepId");
        if (stepId.isBlank()) {
            throw new IllegalArgumentException("stepId must not be blank");
        }
        return "fugu:guide/" + stepId;
    }

    /** 章ゴール実績キー {@code fugu:guide/<chapterId>/goal} を返す。 */
    public static String goalAdvancementKey(String chapterId) {
        Objects.requireNonNull(chapterId, "chapterId");
        if (chapterId.isBlank()) {
            throw new IllegalArgumentException("chapterId must not be blank");
        }
        return "fugu:guide/" + chapterId + "/goal";
    }

    public static boolean isKnownStep(String stepId) {
        return stepId != null && STEP_SET.contains(stepId);
    }

    public static boolean isKnownChapter(String chapterId) {
        return chapterId != null && CHAPTER_SET.contains(chapterId);
    }

    /** 指定章の3ステップ（ALL_STEPS の順序を保持）。未知章は空リスト。 */
    public static List<String> stepsOfChapter(String chapterId) {
        if (!isKnownChapter(chapterId)) {
            return List.of();
        }
        String prefix = chapterId + "/";
        return ALL_STEPS.stream().filter(id -> id.startsWith(prefix)).toList();
    }
}
