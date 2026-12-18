package dev.fugu.cooking.buff;

import dev.fugu.api.combat.BossPrepService;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;

/**
 * B-251 ボス料理の対ボス効果適用（{@code fugu-cooking} 側の接続点）。
 *
 * <p>食べた時に既存の料理バフ（1 枠・最大 10 分・上位保護・{@code CookingBuffCaps}）を
 * {@link CookingBuffManager} が適用したうえで、本クラスが
 * {@code BossPrepService.applyFamily(player, Family.DISH, map, 600_000)} を呼ぶ。
 * サービス未登録（{@code FuguCombat} 無効）でも NPE せず、バニラバフのみで終了する。
 * 1枠ルールのため、非ボス料理（定番・AI創作・珍味）を食べた場合は旧 DISH 系を解除し、
 * ボス料理でもゲートOFF時は対ボス効果を適用せず旧 DISH 系を解除する
 * （{@link #applyOnConsume(UUID, String, boolean, BossPrepService)}）。
 * 牛乳飲用時も {@link #clearDishFamily(UUID)} で DISH 系のみを解除する（POTION等は保持）。</p>
 */
public final class BossDishPrepApplier {

    /** ボス料理の対ボス効果の持続時間（10 分）。既存料理バフの最大 10 分と一致する。 */
    public static final long BOSS_DISH_DURATION_MILLIS = 600_000L;

    /** 表示順を安定させるための Kind 順序（= DISH 系の現行 Kind すべて）。 */
    private static final List<BossPrepService.Kind> DISPLAY_ORDER = List.of(
            BossPrepService.Kind.DISH_OFFENSE,
            BossPrepService.Kind.DISH_DEFENSE,
            BossPrepService.Kind.DISH_ELEMENT_FIRE,
            BossPrepService.Kind.DISH_ELEMENT_ICE,
            BossPrepService.Kind.DISH_STATUS);

    /** 牛乳飲用時に解除する DISH 系の現行 Kind すべて（POTION/WHETSTONE/REINFORCE は対象外）。 */
    public static final List<BossPrepService.Kind> DISH_KINDS = DISPLAY_ORDER;

    private BossDishPrepApplier() {}

    /** 料理 ID から対ボス効果マップを引く（定番・未知は空マップ）。 */
    public static Map<BossPrepService.Kind, Double> bossPrepForDishId(String dishId) {
        if (dishId == null || dishId.isBlank()) {
            return Map.of();
        }
        Optional<DishDefinition> def = DishCatalog.byId(dishId);
        if (def.isEmpty()) {
            return Map.of();
        }
        Map<BossPrepService.Kind, Double> prep = def.get().bossPrep();
        return prep == null || prep.isEmpty() ? Map.of() : Map.copyOf(prep);
    }

    /**
     * サービスを解決して対ボス効果を適用する（本番経路）。
     * サービス未登録・解決失敗時は例外を投げず {@code false}。
     */
    public static boolean applyBossPrep(UUID playerId, Map<BossPrepService.Kind, Double> bossPrep) {
        return applyBossPrep(playerId, bossPrep, resolveServiceQuietly());
    }

    /** 料理 ID 指定の本番経路。 */
    public static boolean applyForDishId(UUID playerId, String dishId) {
        return applyBossPrep(playerId, bossPrepForDishId(dishId));
    }

    /** 料理 ID 指定（サービス明示版・単体テスト用）。 */
    public static boolean applyForDishId(
            UUID playerId, String dishId, BossPrepService service) {
        return applyBossPrep(playerId, bossPrepForDishId(dishId), service);
    }

    /**
     * 明示サービスへ {@code applyFamily(DISH, map, 600_000)} を 1 回呼ぶ。
     * {@code playerId} が null、効果が空、サービスが null の場合は呼ばない。
     * サービス側の例外は捕捉して {@code false} を返す（喫食フィードバックを壊さない）。
     */
    public static boolean applyBossPrep(
            UUID playerId,
            Map<BossPrepService.Kind, Double> bossPrep,
            BossPrepService service) {
        if (playerId == null || service == null || bossPrep == null || bossPrep.isEmpty()) {
            return false;
        }
        Map<BossPrepService.Kind, Double> copy = new LinkedHashMap<>(bossPrep);
        try {
            return service.applyFamily(
                    playerId, BossPrepService.Family.DISH, copy, BOSS_DISH_DURATION_MILLIS);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * 料理喫食時の対ボス効果の分岐（1枠ルール・P18 P1-1/P2-2 是正の中核）。
     * <ul>
     *   <li>ボス料理 かつ ゲートON → {@code applyFamily(DISH)} のみ（同一Family全置換）。</li>
     *   <li>非ボス料理（定番・AI創作・珍味）→ 旧 DISH 系を必ず解除する。</li>
     *   <li>ボス料理 かつ ゲートOFF → 対ボス効果は適用せず、旧 DISH 系を解除する。</li>
     * </ul>
     * 直接喫食・食卓取り分けの両経路とも {@link CookingBuffManager#applyDishBuff} 経由で本分岐を通る。
     */
    public static boolean applyOnConsume(
            UUID playerId, String dishId, boolean bossDishesEnabled) {
        return applyOnConsume(playerId, dishId, bossDishesEnabled, resolveServiceQuietly());
    }

    /** 喫食時分岐（サービス明示版・単体テスト用）。 */
    public static boolean applyOnConsume(
            UUID playerId, String dishId, boolean bossDishesEnabled, BossPrepService service) {
        Map<BossPrepService.Kind, Double> prep = bossPrepForDishId(dishId);
        if (!prep.isEmpty() && bossDishesEnabled) {
            return applyBossPrep(playerId, prep, service);
        }
        return clearDishFamily(playerId, service);
    }

    /**
     * 牛乳飲用時に DISH 系のみを解除する（本番経路。サービス未登録時は無動作）。
     * SPI には Family 単位の解除が無いため、現行 DISH Kind 5 種を
     * {@code clearKind} で個別に解除する。POTION/WHETSTONE/REINFORCE には触れない。
     */
    public static boolean clearDishFamily(UUID playerId) {
        return clearDishFamily(playerId, resolveServiceQuietly());
    }

    /** DISH 系の現行 Kind すべてを個別解除する（サービス明示版・単体テスト用）。 */
    public static boolean clearDishFamily(UUID playerId, BossPrepService service) {
        if (playerId == null || service == null) {
            return false;
        }
        boolean cleared = false;
        for (BossPrepService.Kind kind : DISH_KINDS) {
            try {
                service.clearKind(playerId, kind);
                cleared = true;
            } catch (RuntimeException ignored) {
                // 1種の解除失敗で牛乳飲用自体を壊さない（残りのKindは続けて解除を試みる）。
            }
        }
        return cleared;
    }

    /** {@code Bukkit.getServicesManager().load(BossPrepService.class)} を安全に解決する。 */
    public static BossPrepService resolveServiceQuietly() {
        try {
            var services = Bukkit.getServicesManager();
            if (services == null) {
                return null;
            }
            return services.load(BossPrepService.class);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** 対ボス効果の日本語表記（ツールチップ用）。空マップは空文字。 */
    public static String formatBossPrep(Map<BossPrepService.Kind, Double> bossPrep) {
        if (bossPrep == null || bossPrep.isEmpty()) {
            return "";
        }
        List<String> parts = new java.util.ArrayList<>();
        for (BossPrepService.Kind kind : DISPLAY_ORDER) {
            Double value = bossPrep.get(kind);
            if (value == null) {
                continue;
            }
            parts.add(formatBossPrepLine(kind, value));
        }
        // DISPLAY_ORDER 外が来ても取りこぼさない（将来の Kind 追加時）。
        for (Map.Entry<BossPrepService.Kind, Double> entry : bossPrep.entrySet()) {
            if (!DISPLAY_ORDER.contains(entry.getKey())) {
                parts.add(formatBossPrepLine(entry.getKey(), entry.getValue()));
            }
        }
        return String.join(" / ", parts);
    }

    private static String formatBossPrepLine(BossPrepService.Kind kind, double value) {
        String pct = formatPercent(value);
        return switch (kind) {
            case DISH_OFFENSE -> "ボスへの与ダメージ +" + pct + "%";
            case DISH_DEFENSE -> "ボスからの被ダメージ -" + pct + "%";
            case DISH_ELEMENT_FIRE -> "炎ダメージ -" + pct + "%";
            case DISH_ELEMENT_ICE -> "氷ダメージ -" + pct + "%";
            case DISH_STATUS -> "状態異常時間 -" + pct + "%";
            default -> kind.name() + " " + pct + "%";
        };
    }

    private static String formatPercent(double value) {
        if (!Double.isFinite(value)) {
            return "0";
        }
        double pct = value * 100.0;
        double rounded = Math.round(pct);
        if (Math.abs(pct - rounded) < 1e-9) {
            return String.valueOf((long) rounded);
        }
        return String.format(Locale.ROOT, "%.1f", pct);
    }
}
