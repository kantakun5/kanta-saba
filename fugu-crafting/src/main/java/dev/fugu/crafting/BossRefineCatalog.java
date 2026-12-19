package dev.fugu.crafting;

import dev.fugu.api.item.BossResidueCatalog;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 精錬（生残滓 1 + 石炭 1 → 精錬残滓 1、B-251 §3.2.2 / B-268 §2）の純ロジック正本。
 *
 * <p>精錬残滓のベース素材は対応する生残滓と同じ 9 種（{@link BossToolCatalog#REFINED_BASE_MATERIAL_NAMES}
 * と一致）。合否は Material だけでは決めず、生残滓スロットの PDC
 * （{@code fugu_bosslife:residue_id} が正規残滓 ID と一致し {@code refined_id} が無い）で厳密に判定する。</p>
 */
final class BossRefineCatalog {
    static final String COAL_MATERIAL_NAME = "COAL";
    static final String RECIPE_KEY_PREFIX = "boss_refine_";

    /** 精錬 1 種の定義（残滓カタログ行 + ベース素材名）。 */
    record RefineDefinition(BossResidueCatalog.Residue residue, String baseMaterialName) {
        String bossId() {
            return residue.bossId();
        }

        String residueId() {
            return residue.residueId();
        }

        String refinedId() {
            return residue.refinedId();
        }

        String recipeKeyName() {
            return RECIPE_KEY_PREFIX + residue.refinedId();
        }
    }

    /** 作業台マトリクスの 1 スロット（素材名・生残滓 ID・精錬 ID・個数・`fugu_bosslife` PDC の有無）。 */
    record MatrixSlot(
            String materialName, String residueId, String refinedId, int amount, boolean hasBossLifePdc) {
        MatrixSlot {
            materialName = BossToolCatalog.normalizeMaterial(materialName);
            residueId = BossToolCatalog.normalizeRefinedId(residueId);
            refinedId = BossToolCatalog.normalizeRefinedId(refinedId);
            amount = Math.max(0, amount);
        }

        MatrixSlot(String materialName, String residueId, String refinedId, int amount) {
            this(materialName, residueId, refinedId, amount, residueId != null && !residueId.isBlank());
        }

        boolean isEmpty() {
            return materialName.isEmpty() || "AIR".equals(materialName) || amount <= 0;
        }

        /** 素の石炭スロットか（bosslife PDC を持つ石炭は不正として拒否）。 */
        boolean isPlainCoal() {
            return !isEmpty()
                    && COAL_MATERIAL_NAME.equals(materialName)
                    && residueId == null
                    && refinedId == null
                    && !hasBossLifePdc;
        }

        /**
         * その精錬レシピの生残滓スロットか。Material がベース素材と一致し、
         * PDC の {@code residue_id} が正規残滓 ID と一致すること（{@code refined_id} なし）。
         */
        boolean isRawResidueFor(RefineDefinition definition) {
            return !isEmpty()
                    && definition != null
                    && definition.baseMaterialName().equals(materialName)
                    && definition.residueId().equals(residueId)
                    && refinedId == null;
        }
    }

    /** 作業台レシピ記述子（Bukkit レシピ生成前の純データ）。 */
    record RecipeDescriptor(
            String key, String refinedId, String residueId, String baseMaterialName, String coalMaterialName) {}

    static final List<RefineDefinition> ALL =
            BossResidueCatalog.all().stream()
                    .map(residue -> new RefineDefinition(residue, baseMaterialNameFor(residue.bossId())))
                    .toList();

    private BossRefineCatalog() {}

    /** ボスごとのベース素材名（生残滓の Material と同一・`HuntResidueItems` / `RaidResidueItems` と一致）。 */
    static String baseMaterialNameFor(String bossId) {
        if (bossId == null) {
            throw new IllegalStateException("精錬ベース素材のボス ID が null です");
        }
        return switch (bossId.trim().toLowerCase(Locale.ROOT)) {
            case "nikillum" -> "IRON_INGOT";
            case "chogath" -> "AMETHYST_SHARD";
            case "ignis_rex" -> "BLAZE_POWDER";
            case "glacies_mech" -> "BLUE_ICE";
            case "ashvald" -> "NETHERITE_SCRAP";
            case "iron_warden" -> "NETHERITE_INGOT";
            case "arch_lich" -> "BONE";
            case "forge_titan" -> "MAGMA_CREAM";
            case "void_sovereign" -> "ENDER_EYE";
            default -> throw new IllegalStateException("精錬ベース素材未定義のボス ID: " + bossId);
        };
    }

    static List<RefineDefinition> all() {
        return ALL;
    }

    static Optional<RefineDefinition> byResidueId(String residueId) {
        String normalized = BossToolCatalog.normalizeRefinedId(residueId);
        if (normalized == null) {
            return Optional.empty();
        }
        for (RefineDefinition definition : ALL) {
            if (definition.residueId().equals(normalized)) {
                return Optional.of(definition);
            }
        }
        return Optional.empty();
    }

    static Optional<RefineDefinition> byRefinedId(String refinedId) {
        String normalized = BossToolCatalog.normalizeRefinedId(refinedId);
        if (normalized == null) {
            return Optional.empty();
        }
        for (RefineDefinition definition : ALL) {
            if (definition.refinedId().equals(normalized)) {
                return Optional.of(definition);
            }
        }
        return Optional.empty();
    }

    static Optional<RefineDefinition> byBossId(String bossId) {
        String normalized = BossToolCatalog.normalizeRefinedId(bossId);
        if (normalized == null) {
            return Optional.empty();
        }
        for (RefineDefinition definition : ALL) {
            if (definition.bossId().equals(normalized)) {
                return Optional.of(definition);
            }
        }
        return Optional.empty();
    }

    /** レシピキー名（`boss_refine_<refinedId>`）から精錬定義を引く。 */
    static Optional<RefineDefinition> byRecipeKeyName(String keyName) {
        if (keyName == null || !keyName.startsWith(RECIPE_KEY_PREFIX)) {
            return Optional.empty();
        }
        return byRefinedId(keyName.substring(RECIPE_KEY_PREFIX.length()));
    }

    static List<RecipeDescriptor> descriptors() {
        ArrayList<RecipeDescriptor> descriptors = new ArrayList<>(ALL.size());
        for (RefineDefinition definition : ALL) {
            descriptors.add(
                    new RecipeDescriptor(
                            CraftKeys.qualified(definition.recipeKeyName()),
                            definition.refinedId(),
                            definition.residueId(),
                            definition.baseMaterialName(),
                            COAL_MATERIAL_NAME));
        }
        return List.copyOf(descriptors);
    }

    /**
     * 作業台マトリクスが精錬レシピか判定する。非空スロットが「生残滓 1 種 + 素の石炭 1 種」の
     * ちょうど 2 つのときだけ定義を返す（通常素材・別ボス・不正 PDC・精錬残滓入力・余分な素材は拒否）。
     */
    static Optional<RefineDefinition> matchesMatrix(List<MatrixSlot> matrix) {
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
        for (RefineDefinition definition : ALL) {
            int rawCount = 0;
            int coalCount = 0;
            for (MatrixSlot slot : occupied) {
                if (slot.isRawResidueFor(definition)) {
                    rawCount++;
                } else if (slot.isPlainCoal()) {
                    coalCount++;
                }
            }
            if (rawCount == 1 && coalCount == 1) {
                return Optional.of(definition);
            }
        }
        return Optional.empty();
    }

    /** マッチする精錬の最大クラフト回数（生残滓個数と石炭個数の小さい方）。マッチしなければ 0。 */
    static int maxCrafts(List<MatrixSlot> matrix) {
        Optional<RefineDefinition> definition = matchesMatrix(matrix);
        if (definition.isEmpty() || matrix == null) {
            return 0;
        }
        long raw = 0;
        long coal = 0;
        for (MatrixSlot slot : matrix) {
            if (slot == null || slot.isEmpty()) {
                continue;
            }
            if (slot.isRawResidueFor(definition.get())) {
                raw += slot.amount();
            } else if (slot.isPlainCoal()) {
                coal += slot.amount();
            }
        }
        long crafts = Math.min(raw, coal);
        return crafts > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) crafts;
    }
}
