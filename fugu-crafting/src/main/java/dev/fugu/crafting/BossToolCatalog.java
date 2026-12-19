package dev.fugu.crafting;

import dev.fugu.api.combat.BossPrepService;
import dev.fugu.api.item.BossResidueCatalog;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 王殺しの砥石・補強キット（B-251 §3.2.5）の純ロジック正本。
 *
 * <p>数値は計画書確定値（砥石 +5% / 補強 耐久消費 -50% / いずれも 20 分）。
 * 素材の鍛冶共通素材は既存レシピで最も一般的な鉄インゴットに固定する。
 * 精錬残滓は PDC（{@code fugu_bosslife:refined_id}）で識別し、生成経路の
 * 実装有無にかかわらず本カタログの判定だけで合否が決まる。</p>
 */
final class BossToolCatalog {
    static final String ID_WHETSTONE = "boss_whetstone";
    static final String ID_REINFORCE = "boss_reinforce_kit";

    /** 鍛冶共通素材（単体テストで固定）。 */
    static final String COMMON_MATERIAL_NAME = "IRON_INGOT";
    static final String COMMON_MATERIAL_DISPLAY = "鉄インゴット";

    static final double WHETSTONE_VALUE = 0.05;
    static final double REINFORCE_VALUE = 0.50;
    static final long DURATION_MILLIS = 1_200_000L;

    /** 砥石・補強の解禁に必要な鍛冶職人レベル（B-268・config ON 時のみ適用）。 */
    static final int REQUIRED_BLACKSMITH_LEVEL = 10;

    /** 未解禁時に提示する文言（非ネオン・既存の日本語作法に合わせる）。 */
    static final String LOCKED_MESSAGE = "鍛冶職人 Lv10 で解禁";

    /** 精錬残滓のベース素材候補（残滓 9 種の確定 Material）。レシピの受け皿用で、合否は PDC で決める。 */
    static final List<String> REFINED_BASE_MATERIAL_NAMES =
            List.of(
                    "IRON_INGOT",
                    "AMETHYST_SHARD",
                    "BLAZE_POWDER",
                    "BLUE_ICE",
                    "NETHERITE_SCRAP",
                    "NETHERITE_INGOT",
                    "BONE",
                    "MAGMA_CREAM",
                    "ENDER_EYE");

    record Definition(
            String id,
            String displayName,
            String baseMaterialName,
            Set<String> allowedRefinedIds,
            BossPrepService.Kind kind,
            double value,
            long durationMillis,
            String effectDescription,
            String targetDescription) {}

    static final Definition WHETSTONE =
            new Definition(
                    ID_WHETSTONE,
                    "王殺しの砥石",
                    "BRICK",
                    Set.of("nikillum_refined", "iron_warden_refined"),
                    BossPrepService.Kind.WHETSTONE,
                    WHETSTONE_VALUE,
                    DURATION_MILLIS,
                    "ボスへの与ダメージ +5%、20分間有効",
                    "武器（剣・斧・メイス・槍・弓・クロスボウ）に右クリックで使用");
    static final Definition REINFORCE =
            new Definition(
                    ID_REINFORCE,
                    "王殺しの補強",
                    "PAPER",
                    Set.of("forge_titan_refined", "ashvald_refined"),
                    BossPrepService.Kind.REINFORCE,
                    REINFORCE_VALUE,
                    DURATION_MILLIS,
                    "ボス戦中の防具耐久消費 -50%、20分間有効",
                    "防具（ヘルメット・チェストプレート・レギンス・ブーツ）に右クリックで使用");

    static final List<Definition> ALL = List.of(WHETSTONE, REINFORCE);

    /** 作業台レシピ記述子（Bukkit レシピ生成前の純データ）。 */
    record RecipeDescriptor(
            String key, String toolId, List<String> refinedBaseMaterialNames, String commonMaterialName) {}

    /** 作業台マトリクスの 1 スロット（素材名・精錬 ID・個数・`fugu_bosslife` PDC の有無）。 */
    record MatrixSlot(String materialName, String refinedId, int amount, boolean hasBossLifePdc) {
        MatrixSlot {
            materialName = normalizeMaterial(materialName);
            refinedId = normalizeRefinedId(refinedId);
            amount = Math.max(0, amount);
        }

        MatrixSlot(String materialName, String refinedId, int amount) {
            this(materialName, refinedId, amount, refinedId != null && !refinedId.isBlank());
        }

        boolean isEmpty() {
            return materialName.isEmpty() || "AIR".equals(materialName) || amount <= 0;
        }

        /**
         * 鍛冶共通素材（鉄インゴット）として数えられるか。
         * 生残滓のように {@code fugu_bosslife} 名前空間の PDC を持つ鉄インゴットは
         * 保護アイテムの誤消費を防ぐため共通素材として扱わない。
         */
        boolean isPlainCommon() {
            return !isEmpty()
                    && COMMON_MATERIAL_NAME.equals(materialName)
                    && refinedId == null
                    && !hasBossLifePdc;
        }
    }

    enum TargetHand {
        MAIN_HAND,
        OFF_HAND,
        WORN_ARMOR
    }

    record Resolution(Definition tool, TargetHand targetHand) {}

    private BossToolCatalog() {}

    /** 鍛冶職人レベルが砥石・補強の解禁条件（Lv10 以上）を満たすか。 */
    static boolean blacksmithUnlocked(int level) {
        return level >= REQUIRED_BLACKSMITH_LEVEL;
    }

    static List<Definition> all() {
        return ALL;
    }

    static Optional<Definition> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        String normalized = id.trim().toLowerCase(Locale.ROOT);
        for (Definition definition : ALL) {
            if (definition.id().equals(normalized)) {
                return Optional.of(definition);
            }
        }
        return Optional.empty();
    }

    static List<RecipeDescriptor> descriptors() {
        ArrayList<RecipeDescriptor> descriptors = new ArrayList<>(ALL.size());
        for (Definition definition : ALL) {
            descriptors.add(
                    new RecipeDescriptor(
                            CraftKeys.qualified(definition.id()),
                            definition.id(),
                            REFINED_BASE_MATERIAL_NAMES,
                            COMMON_MATERIAL_NAME));
        }
        return List.copyOf(descriptors);
    }

    static boolean isWeaponTarget(GearKind gear) {
        return gear == GearKind.SWORD
                || gear == GearKind.AXE
                || gear == GearKind.MACE
                || gear == GearKind.SPEAR
                || gear == GearKind.BOW
                || gear == GearKind.CROSSBOW;
    }

    static boolean isArmorTarget(GearKind gear) {
        return gear == GearKind.HELMET
                || gear == GearKind.CHESTPLATE
                || gear == GearKind.LEGGINGS
                || gear == GearKind.BOOTS;
    }

    static boolean isEligibleTarget(Definition definition, GearKind gear) {
        if (definition == null || gear == null) {
            return false;
        }
        return definition.kind() == BossPrepService.Kind.WHETSTONE
                ? isWeaponTarget(gear)
                : isArmorTarget(gear);
    }

    /** 精錬残滓 ID がこの道具の許容素材か（未知 ID・別ボス由来・PDC なしは拒否）。 */
    static boolean acceptsRefined(Definition definition, String refinedId) {
        String normalized = normalizeRefinedId(refinedId);
        if (definition == null || normalized == null) {
            return false;
        }
        return definition.allowedRefinedIds().contains(normalized)
                && BossResidueCatalog.byRefinedId(normalized).isPresent();
    }

    /**
     * 作業台マトリクスがボス道具レシピか判定する。
     * 精錬残滓スロットがちょうど 1 つと、PDC の無い鉄インゴットがちょうど 1 つの合計 2 スロットのみ有効。
     */
    static Optional<Definition> matchesMatrix(List<MatrixSlot> matrix) {
        if (matrix == null) {
            return Optional.empty();
        }
        ArrayList<MatrixSlot> occupied = new ArrayList<>();
        for (MatrixSlot slot : matrix) {
            if (slot != null && !slot.isEmpty()) {
                occupied.add(slot);
            }
        }
        if (occupied.size() != 2) {
            return Optional.empty();
        }
        for (Definition definition : ALL) {
            int refinedCount = 0;
            int commonCount = 0;
            for (MatrixSlot slot : occupied) {
                if (acceptsRefined(definition, slot.refinedId())) {
                    refinedCount++;
                } else if (slot.isPlainCommon()) {
                    commonCount++;
                }
            }
            if (refinedCount == 1 && commonCount == 1) {
                return Optional.of(definition);
            }
        }
        return Optional.empty();
    }

    /** マッチするレシピの最大クラフト回数（精錬個数と鉄インゴット個数の小さい方）。マッチしなければ 0。 */
    static int maxCrafts(List<MatrixSlot> matrix) {
        Optional<Definition> definition = matchesMatrix(matrix);
        if (definition.isEmpty() || matrix == null) {
            return 0;
        }
        long refined = 0;
        long common = 0;
        for (MatrixSlot slot : matrix) {
            if (slot == null || slot.isEmpty()) {
                continue;
            }
            if (acceptsRefined(definition.get(), slot.refinedId())) {
                refined += slot.amount();
            } else if (slot.isPlainCommon()) {
                common += slot.amount();
            }
        }
        long crafts = Math.min(refined, common);
        return crafts > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) crafts;
    }

    /**
     * 両手の道具・装備から使用先を決める。
     * 道具と対象が反対の手、または補強キット単独所持時は装着中防具が対象になる。
     */
    static Optional<Resolution> resolveUse(
            String mainToolId, GearKind mainGear, String offToolId, GearKind offGear) {
        Optional<Definition> mainTool = byId(mainToolId);
        Optional<Definition> offTool = byId(offToolId);
        if (mainTool.isPresent() && offTool.isPresent()) {
            return Optional.empty();
        }
        if (mainTool.isPresent()) {
            Definition tool = mainTool.get();
            if (isEligibleTarget(tool, offGear)) {
                return Optional.of(new Resolution(tool, TargetHand.OFF_HAND));
            }
            if (tool.kind() == BossPrepService.Kind.REINFORCE && offGear == GearKind.OTHER) {
                return Optional.of(new Resolution(tool, TargetHand.WORN_ARMOR));
            }
            return Optional.empty();
        }
        if (offTool.isPresent()) {
            Definition tool = offTool.get();
            if (isEligibleTarget(tool, mainGear)) {
                return Optional.of(new Resolution(tool, TargetHand.MAIN_HAND));
            }
            if (tool.kind() == BossPrepService.Kind.REINFORCE && mainGear == GearKind.OTHER) {
                return Optional.of(new Resolution(tool, TargetHand.WORN_ARMOR));
            }
        }
        return Optional.empty();
    }

    static boolean isPrepActive(Long expiryMillis, long nowMillis) {
        return expiryMillis != null && expiryMillis > nowMillis;
    }

    static boolean canApplyPrep(Long expiryMillis, long nowMillis) {
        return !isPrepActive(expiryMillis, nowMillis);
    }

    static long expiryAt(long nowMillis, Definition definition) {
        return nowMillis + definition.durationMillis();
    }

    static String normalizeRefinedId(String refinedId) {
        if (refinedId == null || refinedId.isBlank()) {
            return null;
        }
        return refinedId.trim().toLowerCase(Locale.ROOT);
    }

    static String normalizeMaterial(String materialName) {
        if (materialName == null || materialName.isBlank()) {
            return "";
        }
        int colon = materialName.lastIndexOf(':');
        String bare = colon >= 0 ? materialName.substring(colon + 1) : materialName;
        return bare.trim().toUpperCase(Locale.ROOT);
    }

    /** レシピ説明文（精錬残滓名は BossResidueCatalog の表示名から引く）。 */
    static String recipeDescription(Definition definition) {
        ArrayList<String> names = new ArrayList<>();
        for (String refinedId : definition.allowedRefinedIds()) {
            BossResidueCatalog.byRefinedId(refinedId)
                    .ifPresent(residue -> names.add(residue.refinedName()));
        }
        names.sort(null);
        return String.join(" or ", names) + " ×1 + " + COMMON_MATERIAL_DISPLAY + " ×1";
    }

    /** GUI・図鑑向けの説明行（効果・レシピ・対象）。 */
    static List<String> guideLines(Definition definition) {
        return List.of(
                definition.effectDescription(),
                recipeDescription(definition),
                definition.targetDescription());
    }
}
