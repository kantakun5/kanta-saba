package dev.fugu.api.item;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * ボス残滓の純 Java カタログ（B-251 柱1）。
 *
 * <p>9 ボス（ハント 5・レイド 4）の残滓 ID・精錬 ID・表示名・日次上限・追加抽選確率を
 * イミュータブルに保持する正本。数値は計画書 {@code B-251 §3.2.1} で確定済みであり、
 * 本クラスでは変更しない。Bukkit 非依存のため PDC キーは文字列定数としてのみ公開し、
 * 実際の {@code PersistentDataContainer} への読み書きは呼び出し側（Paper 側）で行う。</p>
 */
public final class BossResidueCatalog {

    /** PDC 名前空間（{@code fugu_bosslife}）。 */
    public static final String PDC_NAMESPACE = "fugu_bosslife";
    /** PDC キー: ボス ID（String）。 */
    public static final String PDC_BOSS_ID = "residue_boss";
    /** PDC キー: 残滓 ID（String）。 */
    public static final String PDC_RESIDUE_ID = "residue_id";
    /** PDC キー: 精錬残滓 ID（String）。 */
    public static final String PDC_REFINED_ID = "refined_id";
    /** PDC キー: 残滓ティア（Integer 1..5）。 */
    public static final String PDC_TIER = "residue_tier";
    /** PDC キー: ボス専用保護タグ（Byte 1）。 */
    public static final String PDC_BOSS_ONLY = "boss_only";

    /** ボス残滓の区分。 */
    public enum Category {
        /** ハントボス（日次上限あり・追加抽選あり）。 */
        HUNT,
        /** レイドボス（日次上限なし・追加抽選なし）。 */
        RAID
    }

    /**
     * ボス残滓 1 種の定義。
     *
     * @param bossId ボス ID（null/blank 不可）
     * @param residueId 残滓 ID（null/blank 不可）
     * @param refinedId 精錬残滓 ID（null/blank 不可）
     * @param displayName 残滓の表示名（null/blank 不可）
     * @param refinedName 精錬残滓の表示名（null/blank 不可）
     * @param category 区分（null 不可）
     * @param tier ティア 1..5
     * @param dailyCap 1 日あたりの付与上限（0 = 上限なし）
     * @param extraChancePercent 追加抽選の確率パーセント 0..100（0 = 追加抽選なし）
     */
    public record Residue(
            String bossId,
            String residueId,
            String refinedId,
            String displayName,
            String refinedName,
            Category category,
            int tier,
            int dailyCap,
            int extraChancePercent) {

        public Residue {
            if (bossId == null || bossId.isBlank()) {
                throw new IllegalArgumentException("bossId は null/blank にできません");
            }
            if (residueId == null || residueId.isBlank()) {
                throw new IllegalArgumentException("residueId は null/blank にできません");
            }
            if (refinedId == null || refinedId.isBlank()) {
                throw new IllegalArgumentException("refinedId は null/blank にできません");
            }
            if (displayName == null || displayName.isBlank()) {
                throw new IllegalArgumentException("displayName は null/blank にできません");
            }
            if (refinedName == null || refinedName.isBlank()) {
                throw new IllegalArgumentException("refinedName は null/blank にできません");
            }
            if (category == null) {
                throw new IllegalArgumentException("category は null にできません");
            }
            if (tier < 1 || tier > 5) {
                throw new IllegalArgumentException("tier は 1..5 である必要があります: " + tier);
            }
            if (dailyCap < 0) {
                throw new IllegalArgumentException("dailyCap は 0 以上である必要があります: " + dailyCap);
            }
            if (extraChancePercent < 0 || extraChancePercent > 100) {
                throw new IllegalArgumentException(
                        "extraChancePercent は 0..100 である必要があります: " + extraChancePercent);
            }
        }
    }

    /** 確定データ 9 件（順序固定・B-251 §3.2.1）。 */
    private static final List<Residue> ALL = List.copyOf(List.of(
            new Residue("nikillum", "nikillum_blade_residue", "nikillum_refined",
                    "鋸刃の残滓", "精錬・鋸刃の残滓", Category.HUNT, 2, 3, 25),
            new Residue("chogath", "chogath_void_residue", "chogath_refined",
                    "虚無の残滓", "精錬・虚無の残滓", Category.HUNT, 3, 3, 25),
            new Residue("ignis_rex", "ignis_flame_residue", "ignis_rex_refined",
                    "紅蓮の残滓", "精錬・紅蓮の残滓", Category.HUNT, 3, 3, 25),
            new Residue("glacies_mech", "glacies_frost_residue", "glacies_mech_refined",
                    "氷結の残滓", "精錬・氷結の残滓", Category.HUNT, 4, 3, 25),
            new Residue("ashvald", "ashvald_ash_residue", "ashvald_refined",
                    "灰燼の残滓", "精錬・灰燼の残滓", Category.HUNT, 5, 2, 25),
            new Residue("iron_warden", "warden_iron_residue", "iron_warden_refined",
                    "鉄心の残滓", "精錬・鉄心の残滓", Category.RAID, 1, 0, 0),
            new Residue("arch_lich", "lich_bone_residue", "arch_lich_refined",
                    "霊骨の残滓", "精錬・霊骨の残滓", Category.RAID, 2, 0, 0),
            new Residue("forge_titan", "titan_core_residue", "forge_titan_refined",
                    "炉心の残滓", "精錬・炉心の残滓", Category.RAID, 3, 0, 0),
            new Residue("void_sovereign", "sovereign_void_residue", "void_sovereign_refined",
                    "虚核の残滓", "精錬・虚核の残滓", Category.RAID, 4, 0, 0)));

    private static final List<Residue> HUNT = List.copyOf(
            ALL.stream().filter(r -> r.category() == Category.HUNT).toList());
    private static final List<Residue> RAID = List.copyOf(
            ALL.stream().filter(r -> r.category() == Category.RAID).toList());

    private BossResidueCatalog() {
    }

    /** 全 9 件を確定順序で返す（不変リスト）。 */
    public static List<Residue> all() {
        return ALL;
    }

    /** ハント区分 5 件を返す（不変リスト）。 */
    public static List<Residue> hunt() {
        return HUNT;
    }

    /** レイド区分 4 件を返す（不変リスト）。 */
    public static List<Residue> raid() {
        return RAID;
    }

    /** ボス ID で検索する（前後空白 trim・大文字小文字区別なし）。null/blank は空。 */
    public static Optional<Residue> byBossId(String bossId) {
        return find(bossId, Residue::bossId);
    }

    /** 残滓 ID で検索する（前後空白 trim・大文字小文字区別なし）。null/blank は空。 */
    public static Optional<Residue> byResidueId(String residueId) {
        return find(residueId, Residue::residueId);
    }

    /** 精錬残滓 ID で検索する（前後空白 trim・大文字小文字区別なし）。null/blank は空。 */
    public static Optional<Residue> byRefinedId(String refinedId) {
        return find(refinedId, Residue::refinedId);
    }

    /**
     * 当日既付与数に対してあと何個付与可能かを返す。
     * 日次上限なし（{@code dailyCap == 0}）の場合は {@link Integer#MAX_VALUE}。
     * 既付与数が上限以上の場合は 0。
     */
    public static int remainingToday(Residue residue, int alreadyGrantedToday) {
        Objects.requireNonNull(residue, "residue");
        if (residue.dailyCap() == 0) {
            return Integer.MAX_VALUE;
        }
        int granted = Math.max(0, alreadyGrantedToday);
        return Math.max(0, residue.dailyCap() - granted);
    }

    /**
     * 0..99 の乱数ロールで追加付与するか判定する。
     * {@code extraChancePercent == 0} の場合は常に {@code false}。
     *
     * @throws IllegalArgumentException {@code roll0to99} が 0..99 の範囲外の場合
     */
    public static boolean extraGrantOnRoll(Residue residue, int roll0to99) {
        Objects.requireNonNull(residue, "residue");
        if (roll0to99 < 0 || roll0to99 > 99) {
            throw new IllegalArgumentException("roll0to99 は 0..99 である必要があります: " + roll0to99);
        }
        if (residue.extraChancePercent() == 0) {
            return false;
        }
        return roll0to99 < residue.extraChancePercent();
    }

    private static Optional<Residue> find(
            String query, java.util.function.Function<Residue, String> keyExtractor) {
        if (query == null || query.isBlank()) {
            return Optional.empty();
        }
        String normalized = query.trim().toLowerCase(Locale.ROOT);
        for (Residue residue : ALL) {
            if (keyExtractor.apply(residue).toLowerCase(Locale.ROOT).equals(normalized)) {
                return Optional.of(residue);
            }
        }
        return Optional.empty();
    }
}
