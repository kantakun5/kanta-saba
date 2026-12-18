package dev.fugu.api.combat;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

/**
 * 対ボス準備品（B-251）の効果集約 SPI。
 *
 * <p>実装は {@code FuguCombat}（{@code fugu-combat}）が提供し、生成側
 * （{@code fugu-cooking} / {@code fugu-potions} / {@code fugu-crafting}）は
 * {@code Bukkit.getServicesManager().load(BossPrepService.class)} で取得して
 * {@link #apply(UUID, Kind, double, long)} を呼ぶだけである。ダメージ計算・耐久消費・
 * 状態異常時間の補正はすべて実装側（FuguCombat）が行うため、本 SPI は純 Java
 * （{@code org.bukkit} 非依存）で定義する。</p>
 *
 * <p>合成規則（確定）:</p>
 * <ul>
 *   <li>与ダメ系（{@link Kind#DISH_OFFENSE}・{@link Kind#POTION_OFFENSE}・
 *       {@link Kind#WHETSTONE}）は加算して 1 回乗算（例: +3% +5% = {@code 1.08}）。</li>
 *   <li>被ダメ系（{@link Kind#DISH_DEFENSE}・{@link Kind#POTION_DEFENSE}）は乗算し、
 *       下限 {@code 0.50} でクランプ。</li>
 *   <li>属性軽減（{@link Kind#DISH_ELEMENT_FIRE} / {@link Kind#DISH_ELEMENT_ICE}）は
 *       各系統で乗算し、下限 {@code 0.70} でクランプ。</li>
 *   <li>状態異常時間（{@link Kind#DISH_STATUS}・{@link Kind#POTION_CLEANSE}）は
 *       最も強い 1 つを採用（加算しない）。</li>
 *   <li>耐久（{@link Kind#REINFORCE}）は乗算し、下限 {@code 0.25} でクランプ。</li>
 *   <li>「1 枠 = 1 アイテム」を維持しつつ、1 アイテムが複数 Kind を同時に持てる
 *       （{@link #applyFamily(UUID, Family, Map, long)}）。王殺し系（{@link Family#POTION}）は
 *       同時 1 本のみ（新しい {@code applyFamily} で旧 {@code POTION_*} を全て解除）、
 *       料理系（{@link Family#DISH}）も同時 1 皿のみ（新しい料理で旧 {@code DISH_*} を
 *       全て解除）。別アイテムを適用すると旧 Family の全 Kind が消える。砥石・補強は
 *       各 1 枠で再適用は上書き（延長しない）。</li>
 * </ul>
 */
public interface BossPrepService {

    /** 対ボス準備品の効果種別。 */
    enum Kind {
        /** ボスへの与ダメージ +x（0.03 = +3%）。 */
        DISH_OFFENSE,
        /** ボスからの被ダメージ -x（0.08 = -8%）。 */
        DISH_DEFENSE,
        /** 炎ダメージ -x（0.10 = -10%）。 */
        DISH_ELEMENT_FIRE,
        /** 氷ダメージ -x。 */
        DISH_ELEMENT_ICE,
        /** 状態異常時間 -x。 */
        DISH_STATUS,
        /** 王殺し霊薬: ボスへの与ダメージ +x。 */
        POTION_OFFENSE,
        /** 王殺し霊薬: ボスからの被ダメージ -x。 */
        POTION_DEFENSE,
        /** 王殺し霊薬: 状態異常時間 -x（浄化）。 */
        POTION_CLEANSE,
        /** 王殺しの砥石: ボスへの与ダメージ +x。 */
        WHETSTONE,
        /** 王殺しの補強: ボス戦中の防具耐久消費 -x。 */
        REINFORCE;

        /**
         * この効果が属する Family（WHETSTONE / REINFORCE は個別枠のため {@code null}）。
         *
         * @return 所属 Family、または個別枠の場合は {@code null}
         */
        public Family family() {
            return switch (this) {
                case DISH_OFFENSE, DISH_DEFENSE, DISH_ELEMENT_FIRE, DISH_ELEMENT_ICE, DISH_STATUS ->
                        Family.DISH;
                case POTION_OFFENSE, POTION_DEFENSE, POTION_CLEANSE -> Family.POTION;
                case WHETSTONE, REINFORCE -> null;
            };
        }
    }

    /** 1 枠 = 1 アイテムを表す系統（料理 / 王殺し霊薬）。砥石・補強は個別枠で Family を持たない。 */
    enum Family {
        /** 料理（{@code DISH_*}）。新しく適用すると旧料理の全 Kind を解除する。 */
        DISH,
        /** 王殺し霊薬（{@code POTION_*}）。新しく適用すると旧霊薬の全 Kind を解除する。 */
        POTION
    }

    /**
     * 単一効果を適用する。同系統（{@code DISH_*} / {@code POTION_*}）の再適用は旧系統を
     * 全て解除して上書きする（延長しない。実装は単一要素の {@link #applyFamily} 相当へ
     * 委譲する）。砥石・補強も各 1 枠で上書きする。複合効果は
     * {@link #applyFamily(UUID, Family, Map, long)} を使う。
     *
     * @param playerId 対象プレイヤー（null の場合は {@code false}）
     * @param kind 効果種別（null の場合は {@code false}）
     * @param value 効果値 0..1（範囲外・NaN・無限大の場合は {@code false}）
     * @param durationMillis 持続時間 1..3_600_000 ミリ秒（範囲外の場合は {@code false}）
     * @return 適用できた場合は {@code true}、値域外・null の場合は {@code false}
     */
    boolean apply(UUID playerId, Kind kind, double value, long durationMillis);

    /**
     * 同一 Family の既存効果を全て解除してから、指定 Kind 群を同時に適用する
     * （1 アイテム = 1 枠の複合効果用。例: 炎ダメージ −10% と与ダメ +3% を持つ料理）。
     *
     * <p>指定できる {@link Kind} は {@code family} に属するもののみ
     * （{@link Family#DISH} なら {@code DISH_*}、{@link Family#POTION} なら
     * {@code POTION_*}）。{@code WHETSTONE} / {@code REINFORCE} は個別枠のため
     * 本メソッドでは指定できない（従来どおり {@link #apply} で単独適用する）。
     * 呼出側の {@code values} は防御的にコピーされ、保持されない。</p>
     *
     * <p>既定実装は旧実装向けのフォールバックとして {@link #apply} の繰り返しで近似する
     * （複合効果は保証されない）が、全エントリを事前検証してから適用するため、
     * 1 件でも不正なエントリがあれば何も適用せず {@code false} を返す（原子的な拒否）。
     * 現在の実装（FuguCombat）も同じ意味で原子的に適用する。</p>
     *
     * @param playerId 対象プレイヤー（null の場合は {@code false}）
     * @param family 系統（null の場合は {@code false}）
     * @param values 効果値のマップ（null/空・null キー/値・Family 外の Kind を含む場合は {@code false}）
     * @param durationMillis 持続時間 1..3_600_000 ミリ秒（範囲外の場合は {@code false}）
     * @return 適用できた場合は {@code true}、値域外・null の場合は {@code false}
     */
    default boolean applyFamily(
            UUID playerId, Family family, Map<Kind, Double> values, long durationMillis) {
        if (playerId == null || family == null || values == null || values.isEmpty()) {
            return false;
        }
        if (durationMillis < 1L || durationMillis > 3_600_000L) {
            return false;
        }
        // 全エントリを事前検証（値域も含む）してから適用する。途中で不正が見つかっても
        // 既に適用した分が残らないよう、検証と防御的コピーを適用前に終える。
        EnumMap<Kind, Double> copy = new EnumMap<>(Kind.class);
        for (Map.Entry<Kind, Double> entry : values.entrySet()) {
            Kind kind = entry.getKey();
            Double value = entry.getValue();
            if (kind == null
                    || value == null
                    || kind.family() != family
                    || !Double.isFinite(value)
                    || value < 0.0
                    || value > 1.0) {
                return false;
            }
            copy.put(kind, value);
        }
        boolean applied = false;
        for (Map.Entry<Kind, Double> entry : copy.entrySet()) {
            applied = apply(playerId, entry.getKey(), entry.getValue(), durationMillis) || applied;
        }
        return applied;
    }

    /**
     * 現在有効な補正の集約（期限切れは除外）。
     *
     * @param playerId 対象プレイヤー（null の場合は {@link Snapshot#NEUTRAL}）
     * @return 集約スナップショット（効果が無い場合は {@link Snapshot#NEUTRAL}）
     */
    Snapshot snapshot(UUID playerId);

    /**
     * 指定種別の効果が現在有効か。
     *
     * @param playerId 対象プレイヤー（null の場合は {@code false}）
     * @param kind 効果種別（null の場合は {@code false}）
     * @return 有効な場合は {@code true}
     */
    boolean isActive(UUID playerId, Kind kind);

    /**
     * 指定プレイヤーの対ボス準備品効果を全て解除する（null の場合は何もしない）。
     *
     * @param playerId 対象プレイヤー
     */
    void clear(UUID playerId);

    /**
     * 指定プレイヤーの指定種別の効果のみを解除する（例: ボス 1 体討伐時に
     * {@link Kind#WHETSTONE} / {@link Kind#REINFORCE} を消費する）。
     * 他の種別・他プレイヤーには影響しない。
     *
     * <p>既定実装は何もしない（旧実装との互換維持用）。現在の実装（FuguCombat）は
     * 種別単位で解除する。</p>
     *
     * @param playerId 対象プレイヤー（null の場合は何もしない）
     * @param kind 解除する種別（null の場合は何もしない）
     */
    default void clearKind(UUID playerId, Kind kind) {
        // 既定実装では何もしない（後方互換）。
    }

    /**
     * 集約済み補正倍率。
     *
     * @param outgoingBossMultiplier ボスへの与ダメージ倍率（1.03 等。加算合成して 1 回だけ乗算）
     * @param incomingBossMultiplier ボスからの被ダメージ倍率（0.92 等）
     * @param fireDamageMultiplier 炎ダメージ倍率（0.90 等）
     * @param iceDamageMultiplier 氷ダメージ倍率
     * @param statusDurationMultiplier 状態異常時間倍率（0.70 等。最も強い 1 つを採用）
     * @param armorDurabilityMultiplier 防具耐久消費倍率（0.50 等）
     */
    record Snapshot(
            double outgoingBossMultiplier,
            double incomingBossMultiplier,
            double fireDamageMultiplier,
            double iceDamageMultiplier,
            double statusDurationMultiplier,
            double armorDurabilityMultiplier) {

        /** 補正なし（全て 1.0）。 */
        public static final Snapshot NEUTRAL =
                new Snapshot(1.0, 1.0, 1.0, 1.0, 1.0, 1.0);
    }
}
