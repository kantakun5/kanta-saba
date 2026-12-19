package dev.fugu.potions;

import dev.fugu.api.combat.BossPrepService;
import dev.fugu.api.item.BossResidueCatalog;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * B-251 王殺しの霊薬 4 種のレシピ・対ボス効果・精錬残滓 PDC 判定（レーン E で固定）。
 *
 * <p>既存ベース素材は既存 Fugu 霊薬の共通ベース {@code nether_wart}（奇妙なポーションの素）。
 * 精錬残滓は素材 Material ではなく PDC {@code fugu_bosslife:refined_id} で識別するため、
 * 釜レシピ内では疑似キー {@code refined:<refined_id>} として扱う。王殺し霊薬は
 * 禁断の錬金炉専用とし、醸造台レシピは登録しない（精錬残滓を含む BrewEvent は
 * 中央ソウルバインドガードと競合するため）。</p>
 */
public final class BossPotionSpecs {
    /** 王殺し霊薬の既存ベース素材（既存 13 種の共通ベース）。 */
    public static final String BASE_MATERIAL_KEY = "nether_wart";
    /** 王殺し霊薬の持続（5 分）。濃縮時は既存仕様（+30%）で延長される。 */
    public static final long BOSS_DURATION_MILLIS = 300_000L;
    public static final String REFINED_KEY_PREFIX = "refined:";
    public static final NamespacedKey REFINED_PDC_KEY =
            new NamespacedKey(BossResidueCatalog.PDC_NAMESPACE, BossResidueCatalog.PDC_REFINED_ID);
    /** 保護マーカーPDCキー（{@code fugu_bosslife:boss_prep_item}、Byte 1）。生成時の付与はここが正本。 */
    public static final NamespacedKey BOSS_PREP_ITEM_KEY =
            new NamespacedKey(BossResidueCatalog.PDC_NAMESPACE, "boss_prep_item");

    /**
     * @param kind 霊薬種別
     * @param refinedIds 許容する精錬残滓 ID（守り/集中/浄化はどちらか 1 個、深淵は両方 1 個ずつ）
     * @param requiresBothRefined 深淵用（true の場合は refinedIds 全てが各 1 個必要）
     * @param requiresBaseMaterial ネザーウォート（ベース）を必要とするか（深淵は不要）
     * @param prepValues 対ボス効果（Kind → 値）
     */
    public record Spec(
            PotionKind kind,
            List<String> refinedIds,
            boolean requiresBothRefined,
            boolean requiresBaseMaterial,
            Map<BossPrepService.Kind, Double> prepValues) {
        public Spec {
            Objects.requireNonNull(kind, "kind");
            refinedIds = List.copyOf(refinedIds);
            prepValues = Map.copyOf(prepValues);
        }

        /** 表示・所持判定用の全素材キー（代替精錬残滓は全て列挙する）。 */
        public List<String> displayIngredientKeys() {
            java.util.ArrayList<String> out = new java.util.ArrayList<>();
            if (requiresBaseMaterial) {
                out.add(BASE_MATERIAL_KEY);
            }
            for (String refinedId : refinedIds) {
                out.add(refinedIngredientKey(refinedId));
            }
            return List.copyOf(out);
        }
    }

    private static String refinedIdForBoss(String bossId) {
        return BossResidueCatalog.byBossId(bossId)
                .map(BossResidueCatalog.Residue::refinedId)
                .orElseThrow(() -> new IllegalStateException("unknown boss: " + bossId));
    }

    private static final List<Spec> SPECS = List.of(
            new Spec(
                    PotionKind.BOSS_SLAYER_GUARD,
                    List.of(refinedIdForBoss("chogath"), refinedIdForBoss("iron_warden")),
                    false,
                    true,
                    Map.of(BossPrepService.Kind.POTION_DEFENSE, 0.08)),
            new Spec(
                    PotionKind.BOSS_SLAYER_FOCUS,
                    List.of(refinedIdForBoss("ignis_rex"), refinedIdForBoss("arch_lich")),
                    false,
                    true,
                    Map.of(BossPrepService.Kind.POTION_OFFENSE, 0.05)),
            new Spec(
                    PotionKind.BOSS_SLAYER_PURGE,
                    List.of(refinedIdForBoss("glacies_mech"), refinedIdForBoss("forge_titan")),
                    false,
                    true,
                    Map.of(BossPrepService.Kind.POTION_CLEANSE, 0.30)),
            new Spec(
                    PotionKind.ABYSS_ELIXIR,
                    List.of(refinedIdForBoss("void_sovereign"), refinedIdForBoss("ashvald")),
                    true,
                    false,
                    Map.of(
                            BossPrepService.Kind.POTION_DEFENSE, 0.06,
                            BossPrepService.Kind.POTION_OFFENSE, 0.03)));

    private static final Map<PotionKind, Spec> BY_KIND = indexByKind();

    private BossPotionSpecs() {}

    private static Map<PotionKind, Spec> indexByKind() {
        java.util.LinkedHashMap<PotionKind, Spec> map = new java.util.LinkedHashMap<>();
        for (Spec spec : SPECS) {
            map.put(spec.kind(), spec);
        }
        return Map.copyOf(map);
    }

    public static List<Spec> specs() {
        return SPECS;
    }

    public static Spec specFor(PotionKind kind) {
        return kind == null ? null : BY_KIND.get(kind);
    }

    public static boolean isBossKind(PotionKind kind) {
        return kind != null && kind.isBossPrep();
    }

    /**
     * Companionスナップショット用の発見済み件数。王殺し系は表示対象（解禁時）のみ加算し、
     * 分母（表示エントリ数）と分子の整合を保つ。ゲートOFF時は従来23種のまま（上限23）。
     *
     * @param discoveredCounts 発見済み種別ID→醸造回数
     * @param kindVisible 表示対象に含めるか（従来種は常にtrue、王殺し系は解禁ゲート連動で呼出側が判定）
     */
    public static int snapshotDiscoveredCount(
            Map<String, Integer> discoveredCounts, java.util.function.Predicate<PotionKind> kindVisible) {
        if (discoveredCounts == null || discoveredCounts.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (PotionKind kind : PotionKind.values()) {
            if (kindVisible != null && !kindVisible.test(kind)) {
                continue;
            }
            if (discoveredCounts.containsKey(kind.id())) {
                count++;
            }
        }
        return count;
    }

    /** 対ボス効果マップ（王殺し系以外は空）。 */
    public static Map<BossPrepService.Kind, Double> prepValues(PotionKind kind) {
        Spec spec = specFor(kind);
        return spec == null ? Map.of() : spec.prepValues();
    }

    public static String refinedIngredientKey(String refinedId) {
        return REFINED_KEY_PREFIX + refinedId;
    }

    /**
     * 疑似キー {@code refined:<id>} を検証して精錬残滓 ID を返す。
     * カタログに存在しない ID・形式不正は空。
     */
    public static Optional<String> parseRefinedIngredientKey(String rawKey) {
        if (rawKey == null) {
            return Optional.empty();
        }
        String key = rawKey.trim().toLowerCase(Locale.ROOT);
        if (!key.startsWith(REFINED_KEY_PREFIX)) {
            return Optional.empty();
        }
        String id = key.substring(REFINED_KEY_PREFIX.length());
        return BossResidueCatalog.byRefinedId(id).map(BossResidueCatalog.Residue::refinedId);
    }

    public static boolean isRefinedIngredientKey(String rawKey) {
        return parseRefinedIngredientKey(rawKey).isPresent();
    }

    /**
     * PDC ビューから精錬残滓 ID を読む。{@code fugu_bosslife:refined_id} が
     * カタログ上の正しい精錬 ID のときのみ返し、それ以外（なし/別形式/未知 ID）は空。
     */
    public static String refinedIdOfPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return null;
        }
        String raw;
        try {
            raw = pdc.get(REFINED_PDC_KEY, PersistentDataType.STRING);
        } catch (RuntimeException ex) {
            return null;
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return BossResidueCatalog.byRefinedId(raw)
                .map(BossResidueCatalog.Residue::refinedId)
                .orElse(null);
    }

    /** アイテムスタックから精錬残滓 ID を読む（PDC が無い・読めない場合は null）。 */
    public static String refinedIdOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        try {
            var meta = stack.getItemMeta();
            return meta == null ? null : refinedIdOfPdc(meta.getPersistentDataContainer());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** この霊薬の精錬残滓として許容されるか（代替精錬残滓のいずれかと一致）。 */
    public static boolean matchesRefined(PotionKind kind, String refinedId) {
        Spec spec = specFor(kind);
        if (spec == null || refinedId == null) {
            return false;
        }
        return spec.refinedIds().contains(refinedId);
    }

    /**
     * 王殺し霊薬の生成アイテムへ保護マーカー（{@code fugu_bosslife:boss_prep_item}=Byte 1）を付ける。
     * 王殺し系以外・不正引数では何もしない。取引/オークション/売却/ミニオン等の
     * {@code fugu_bosslife} 名前空間保護判定で遮断できるようにするのが目的。
     */
    public static boolean stampBossPrepMarker(PotionKind kind, PersistentDataContainer pdc) {
        if (kind == null || !kind.isBossPrep() || pdc == null) {
            return false;
        }
        try {
            pdc.set(BOSS_PREP_ITEM_KEY, PersistentDataType.BYTE, (byte) 1);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** PDCビューに保護マーカー（Byte 1）があるか。 */
    public static boolean isBossPrepItemPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        try {
            Byte value = pdc.get(BOSS_PREP_ITEM_KEY, PersistentDataType.BYTE);
            return value != null && value == (byte) 1;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * 期限切れ解除の可否。期限切れ種が王殺し系で、かつ現在有効な別の王殺し種が残っている間は
     * 解除しない（新しい王殺し霊薬の効果まで消さないため）。legacy種の期限切れでは常にfalse。
     */
    public static boolean shouldClearBossPrepOnExpiry(
            PotionKind expiredKind, java.util.Collection<PotionKind> currentlyActiveKinds) {
        if (expiredKind == null || !expiredKind.isBossPrep()) {
            return false;
        }
        if (currentlyActiveKinds != null) {
            for (PotionKind active : currentlyActiveKinds) {
                if (active != null && active.isBossPrep() && active != expiredKind) {
                    return false;
                }
            }
        }
        return true;
    }

    /** 王殺し霊薬が持ちうる対ボス効果種別（現行 3 Kind）。 */
    public static final List<BossPrepService.Kind> POTION_KINDS = List.of(
            BossPrepService.Kind.POTION_OFFENSE,
            BossPrepService.Kind.POTION_DEFENSE,
            BossPrepService.Kind.POTION_CLEANSE);

    /**
     * 王殺し霊薬の対ボス効果を解除する（POTION 3 Kind のみ。DISH/WHETSTONE/REINFORCE には触らない）。
     * サービス未登録・不正引数では何もせず {@code false}。例外は種別ごとに飲み込む。
     */
    public static boolean clearBossPrep(BossPrepService service, java.util.UUID playerId) {
        if (service == null || playerId == null) {
            return false;
        }
        for (BossPrepService.Kind kind : POTION_KINDS) {
            try {
                service.clearKind(playerId, kind);
            } catch (RuntimeException ignored) {
                // 1 種の失敗で残りを止めない。
            }
        }
        return true;
    }

    /**
     * 解除された種別群に王殺し霊薬が含まれる場合のみ {@link #clearBossPrep} を呼ぶ。
     * 既存 23 種のみの解除では SPI を一切呼ばない。
     */
    public static boolean clearBossPrepIfRemoved(
            BossPrepService service, java.util.UUID playerId, java.util.Collection<PotionKind> removedKinds) {
        if (removedKinds == null || removedKinds.stream().noneMatch(PotionKind::isBossPrep)) {
            return false;
        }
        return clearBossPrep(service, playerId);
    }

    /**
     * 王殺し霊薬の対ボス効果を {@code Family.POTION} で適用する（1 本ルールは
     * {@link BossPrepService#applyFamily} が旧 POTION を全解除する仕様で実現する）。
     * サービス未登録・対象外種別では何もせず {@code false}。
     */
    public static boolean applyBossPrep(
            BossPrepService service, java.util.UUID playerId, PotionKind kind, long durationMillis) {
        if (service == null || playerId == null || kind == null) {
            return false;
        }
        Map<BossPrepService.Kind, Double> values = prepValues(kind);
        if (values.isEmpty()) {
            return false;
        }
        try {
            return service.applyFamily(
                    playerId, BossPrepService.Family.POTION, values, durationMillis);
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
