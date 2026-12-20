package dev.fugu.cooking.catalog;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.Locale;

/**
 * B-268 / B-251 §3.2.3: 生活職（農林料理師 HARVESTER_CHEF）レベルによる
 * ボス料理の解禁判定（純 Java・Bukkit 非依存）。
 *
 * <p>確定仕様:
 * <ul>
 *   <li>基本2種 {@code boss_ignis_grill} / {@code boss_glacies_soup} = Lv10</li>
 *   <li>上位2種 {@code boss_ashvald_course} / {@code boss_void_feast} = Lv30</li>
 *   <li>定番40種・通常食材 = レベル要件なし ({@code 0})</li>
 *   <li>未知の {@code boss_*} 料理ID、および対応付けのないボス料理定義は
 *       fail-closed ({@link Integer#MAX_VALUE} = 実質未解禁) として扱う。
 *       将来ボス料理を追加する場合はこの表へ ID を必ず登録すること。</li>
 *   <li>精錬残滓は入力そのものにも下限がある: 紅蓮/氷結の精錬残滓 = Lv10、
 *       灰燼/虚核の精錬残滓 = Lv30、その他の精錬残滓 (ボス料理に使わない種別) = Lv10、
 *       未知の精錬残滓ID = fail-closed。</li>
 * </ul>
 * config ゲート {@code boss-dishes.enabled}（既定 OFF）はレベル判定より上位で、
 * OFF 時はボス料理・精錬残滓の投入/調理を全員拒否する（本クラスの
 * {@code isUnlocked} / {@code BossResidueTokens} のレベル付き判定が担う）。</p>
 */
public final class BossDishUnlock {

    /** 基本ボス料理2種の解禁レベル。 */
    public static final int BASIC_LEVEL = 10;

    /** 上位ボス料理2種の解禁レベル。 */
    public static final int ADVANCED_LEVEL = 30;

    /** 要件なし（定番料理・通常食材）。 */
    public static final int NO_REQUIREMENT = 0;

    /** fail-closed（未知ボス料理 / 未知精錬残滓 / 対応付けなし）。 */
    public static final int NEVER_UNLOCKED = Integer.MAX_VALUE;

    private BossDishUnlock() {}

    /**
     * 料理IDごとの必要農林料理師レベル。
     * 基本2種=10、上位2種=30、未知 {@code boss_*} = {@link #NEVER_UNLOCKED}、
     * それ以外（定番・未知の非ボスID・null/blank）= {@link #NO_REQUIREMENT}。
     */
    public static int requiredLevelForDishId(String dishId) {
        if (dishId == null || dishId.isBlank()) {
            return NO_REQUIREMENT;
        }
        String id = dishId.strip().toLowerCase(Locale.ROOT);
        return switch (id) {
            case "boss_ignis_grill", "boss_glacies_soup" -> BASIC_LEVEL;
            case "boss_ashvald_course", "boss_void_feast" -> ADVANCED_LEVEL;
            default -> id.startsWith("boss_") ? NEVER_UNLOCKED : NO_REQUIREMENT;
        };
    }

    /**
     * 料理定義ごとの必要レベル。定番料理は {@link #NO_REQUIREMENT}。
     * ボス料理だがIDの対応付けが無い場合は fail-closed。
     */
    public static int requiredLevelForDish(DishDefinition dish) {
        if (dish == null || !dish.isBossDish()) {
            return NO_REQUIREMENT;
        }
        int required = requiredLevelForDishId(dish.id());
        return required == NO_REQUIREMENT ? NEVER_UNLOCKED : required;
    }

    /** 精錬残滓ID ({@code *_refined}) ごとの必要レベル。未知IDは fail-closed。 */
    public static int requiredLevelForRefinedId(String refinedId) {
        if (refinedId == null || refinedId.isBlank()) {
            return NEVER_UNLOCKED;
        }
        String id = refinedId.strip().toLowerCase(Locale.ROOT);
        return switch (id) {
            case "ashvald_refined", "void_sovereign_refined" -> ADVANCED_LEVEL;
            case "ignis_rex_refined", "glacies_mech_refined" -> BASIC_LEVEL;
            default -> BossResidueCatalog.byRefinedId(id).isPresent() ? BASIC_LEVEL : NEVER_UNLOCKED;
        };
    }

    /** トークンごとの必要レベル。精錬残滓以外は {@link #NO_REQUIREMENT}。 */
    public static int requiredLevelForToken(IngredientToken token) {
        if (token == null || token.kind() != IngredientToken.Kind.BOSS_REFINED_RESIDUE) {
            return NO_REQUIREMENT;
        }
        return requiredLevelForRefinedId(token.id());
    }

    /**
     * ゲート+レベルでの料理解禁可否。定番料理は常時解禁、
     * ボス料理はゲートONかつレベルが要件以上でのみ解禁。null定義は不可。
     */
    public static boolean isUnlocked(DishDefinition dish, boolean bossDishesEnabled, int harvesterLevel) {
        if (dish == null) {
            return false;
        }
        if (!dish.isBossDish()) {
            return true;
        }
        return bossDishesEnabled && harvesterLevel >= requiredLevelForDish(dish);
    }

    /**
     * 料理ID文字列での解禁可否（既知ID前提）。
     * {@code boss_*} の未知IDは fail-closed で不可、非ボスIDは要件なしとして可。
     * null/blank のIDは存在しない料理として不可。
     */
    public static boolean isUnlocked(String dishId, boolean bossDishesEnabled, int harvesterLevel) {
        if (dishId == null || dishId.isBlank()) {
            return false;
        }
        int required = requiredLevelForDishId(dishId);
        if (required == NO_REQUIREMENT) {
            return true;
        }
        return bossDishesEnabled && harvesterLevel >= required;
    }

    /** 精錬残滓トークンの投入可否（ゲートOFFは常に不可、ゲートONはレベル要件で判定）。 */
    public static boolean isRefinedResidueAllowed(
            IngredientToken token, boolean bossDishesEnabled, int harvesterLevel) {
        if (token == null || token.kind() != IngredientToken.Kind.BOSS_REFINED_RESIDUE) {
            return true;
        }
        return bossDishesEnabled && harvesterLevel >= requiredLevelForToken(token);
    }

    /** 解禁フィードバック文言（例:「農林料理師 Lv10 で解禁」）。要件なしは空文字。 */
    public static String lockedMessage(int requiredLevel) {
        if (requiredLevel <= NO_REQUIREMENT) {
            return "";
        }
        if (requiredLevel >= NEVER_UNLOCKED) {
            return "このボス料理は現在解禁されていません";
        }
        return "農林料理師 Lv" + requiredLevel + " で解禁";
    }

    /** 料理IDに対応する解禁フィードバック文言。 */
    public static String lockedMessageForDishId(String dishId) {
        return lockedMessage(requiredLevelForDishId(dishId));
    }
}
