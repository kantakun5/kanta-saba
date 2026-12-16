package dev.fugu.combat.prep;

import dev.fugu.api.combat.BossPrepService;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * {@link BossPrepService} の FuguCombat 実装（B-251 Slice 2 §2 の合成規則）。
 *
 * <p>純 Java でスレッド安全。状態はプレイヤーごとに不変の {@link EnumMap} として
 * {@link ConcurrentHashMap} に保持し、更新は {@code compute} で原子的に差し替える
 * （公開後の Map は決して変更しない）。そのため {@code clear} と {@code apply} が
 * 競合しても孤児状態へ書くことはなく、期限切れ・空になった状態は
 * {@link #snapshot(UUID)} / {@link #isActive(UUID, Kind)} / {@link #clear(UUID)} 時に
 * 除去して Map を肥大させない。期限は生成時に与えた時計
 * （既定は {@link System#currentTimeMillis()}）基準である。</p>
 *
 * <p>さらに「直近 10 秒以内にボスと戦闘したか」の戦闘ウィンドウ
 * （{@link #noteBossCombat(UUID)} / {@link #isBossCombatRecent(UUID)}）を保持し、
 * 状態異常時間・防具耐久の対ボス限定判定に使う。</p>
 */
public final class BossPrepServiceImpl implements BossPrepService {

    /** {@link #apply} の持続時間上限（ミリ秒）。 */
    public static final long MAX_DURATION_MILLIS = 3_600_000L;
    /** 被ダメ倍率の下限クランプ。 */
    public static final double MIN_INCOMING_MULTIPLIER = 0.50;
    /** 属性軽減倍率の下限クランプ。 */
    public static final double MIN_ELEMENT_MULTIPLIER = 0.70;
    /** 防具耐久倍率の下限クランプ。 */
    public static final double MIN_ARMOR_DURABILITY_MULTIPLIER = 0.25;
    /** ボス戦闘ウィンドウ（ミリ秒）。 */
    public static final long BOSS_COMBAT_WINDOW_MS = 10_000L;
    /** 貢献者記録の保持期間（ミリ秒）。未討伐終了で残る記録はこの期間で掃除する。 */
    public static final long CONTRIBUTOR_RETENTION_MS = 300_000L;

    private record Entry(double value, long expiresAtMs) {}

    private final ConcurrentHashMap<UUID, EnumMap<Kind, Entry>> states = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> lastBossCombatMs = new ConcurrentHashMap<>();
    /** ボスエンティティ UUID -> 貢献プレイヤー UUID -> 最終与ダメ時刻（討伐時消費の判定用）。 */
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<UUID, Long>> bossContributors =
            new ConcurrentHashMap<>();
    private final LongSupplier clock;

    public BossPrepServiceImpl() {
        this(System::currentTimeMillis);
    }

    BossPrepServiceImpl(LongSupplier clock) {
        this.clock = clock;
    }

    @Override
    public boolean apply(UUID playerId, Kind kind, double value, long durationMillis) {
        if (playerId == null || kind == null || !isValidValue(value) || !isValidDuration(durationMillis)) {
            return false;
        }
        Family family = kind.family();
        if (family != null) {
            // 単一 Kind 用として後方互換を保ちつつ、Family 単位の解除で applyFamily へ委譲する。
            return applyFamily(playerId, family, Map.of(kind, value), durationMillis);
        }
        // WHETSTONE / REINFORCE は個別 1 枠（上書きのみ・Family 解除なし）。
        long now = clock.getAsLong();
        long expiresAt = now + durationMillis;
        states.compute(
                playerId,
                (id, current) -> {
                    EnumMap<Kind, Entry> next = liveCopy(current, now);
                    next.put(kind, new Entry(value, expiresAt));
                    return next;
                });
        return true;
    }

    @Override
    public boolean applyFamily(
            UUID playerId, Family family, Map<Kind, Double> values, long durationMillis) {
        if (playerId == null || family == null || values == null || values.isEmpty()) {
            return false;
        }
        if (!isValidDuration(durationMillis)) {
            return false;
        }
        // 防御的コピー（呼出側の Map は保持しない）。検証は変更前に全件行う。
        EnumMap<Kind, Double> copy = new EnumMap<>(Kind.class);
        for (Map.Entry<Kind, Double> entry : values.entrySet()) {
            Kind kind = entry.getKey();
            Double value = entry.getValue();
            if (kind == null || value == null || kind.family() != family || !isValidValue(value)) {
                return false;
            }
            copy.put(kind, value);
        }
        long now = clock.getAsLong();
        long expiresAt = now + durationMillis;
        states.compute(
                playerId,
                (id, current) -> {
                    EnumMap<Kind, Entry> next = liveCopy(current, now);
                    // 同一 Family の旧効果を全て解除してから新アイテムの Kind 群を入れる。
                    next.keySet().removeIf(kind -> kind.family() == family);
                    copy.forEach((kind, value) -> next.put(kind, new Entry(value, expiresAt)));
                    return next;
                });
        return true;
    }

    @Override
    public Snapshot snapshot(UUID playerId) {
        if (playerId == null) {
            return Snapshot.NEUTRAL;
        }
        long now = clock.getAsLong();
        EnumMap<Kind, Entry> live = liveSnapshot(playerId, now);
        if (live == null || live.isEmpty()) {
            return Snapshot.NEUTRAL;
        }
        double offenseBonus = value(live, Kind.DISH_OFFENSE)
                + value(live, Kind.POTION_OFFENSE)
                + value(live, Kind.WHETSTONE);
        double strongestStatus = Math.max(
                value(live, Kind.DISH_STATUS), value(live, Kind.POTION_CLEANSE));
        return new Snapshot(
                1.0 + offenseBonus,
                incomingMultiplier(live),
                elementMultiplier(live, Kind.DISH_ELEMENT_FIRE),
                elementMultiplier(live, Kind.DISH_ELEMENT_ICE),
                1.0 - strongestStatus,
                elementMultiplier(live, Kind.REINFORCE, MIN_ARMOR_DURABILITY_MULTIPLIER));
    }

    @Override
    public boolean isActive(UUID playerId, Kind kind) {
        if (playerId == null || kind == null) {
            return false;
        }
        long now = clock.getAsLong();
        EnumMap<Kind, Entry> live = liveSnapshot(playerId, now);
        return live != null && live.containsKey(kind);
    }

    @Override
    public void clearKind(UUID playerId, Kind kind) {
        if (playerId == null || kind == null) {
            return;
        }
        states.compute(
                playerId,
                (id, current) -> {
                    if (current == null || !current.containsKey(kind)) {
                        return current;
                    }
                    EnumMap<Kind, Entry> next = new EnumMap<>(current);
                    next.remove(kind);
                    return next.isEmpty() ? null : next;
                });
    }

    @Override
    public void clear(UUID playerId) {
        if (playerId == null) {
            return;
        }
        // compute と原子的に競合するため孤児状態は生じない。
        states.remove(playerId);
        lastBossCombatMs.remove(playerId);
        bossContributors.values().forEach(contributors -> contributors.remove(playerId));
        bossContributors.entrySet().removeIf(entry -> entry.getValue().isEmpty());
    }

    /** 全プレイヤーの効果と戦闘ウィンドウを消去する（プラグイン停止時）。 */
    public void clearAll() {
        states.clear();
        lastBossCombatMs.clear();
        bossContributors.clear();
    }

    /** 追跡中のプレイヤー状態数（寿命管理の確認用）。 */
    int trackedStateCount() {
        return states.size();
    }

    /** ボスとの戦闘発生を記録する（対ボス限定ウィンドウの起点）。 */
    public void noteBossCombat(UUID playerId) {
        noteBossCombat(playerId, clock.getAsLong());
    }

    void noteBossCombat(UUID playerId, long nowMs) {
        if (playerId != null) {
            lastBossCombatMs.put(playerId, nowMs);
        }
    }

    /**
     * 特定ボスへの与ダメ/被ダメ戦闘を記録する（討伐時の砥石・補強消費の
     * 貢献者判定用）。{@code bossEntityId} が null の場合は戦闘ウィンドウのみ記録する。
     * 被ダメのみのプレイヤー（与ダメ 0）も「攻撃を受けた＝戦闘参加」として
     * 貢献者に含める（現仕様）。
     */
    public void noteBossCombat(UUID playerId, UUID bossEntityId) {
        noteBossCombat(playerId, bossEntityId, clock.getAsLong());
    }

    void noteBossCombat(UUID playerId, UUID bossEntityId, long nowMs) {
        noteBossCombat(playerId, nowMs);
        if (playerId != null && bossEntityId != null) {
            bossContributors
                    .computeIfAbsent(bossEntityId, id -> new ConcurrentHashMap<>())
                    .put(playerId, nowMs);
        }
    }

    /**
     * 直近 {@link #BOSS_COMBAT_WINDOW_MS} 以内に指定ボスへ与ダメ等をした
     * プレイヤー集合を返す（期限切れは除去する）。
     */
    public Set<UUID> contributorsWithin(UUID bossEntityId) {
        return contributorsWithin(bossEntityId, clock.getAsLong(), BOSS_COMBAT_WINDOW_MS);
    }

    Set<UUID> contributorsWithin(UUID bossEntityId, long nowMs, long windowMs) {
        if (bossEntityId == null) {
            return Set.of();
        }
        ConcurrentHashMap<UUID, Long> contributors = bossContributors.get(bossEntityId);
        if (contributors == null) {
            return Set.of();
        }
        Set<UUID> live = new HashSet<>();
        contributors.forEach(
                (playerId, lastMs) -> {
                    if (nowMs - lastMs <= windowMs) {
                        live.add(playerId);
                    }
                });
        contributors.entrySet().removeIf(entry -> nowMs - entry.getValue() > windowMs);
        if (contributors.isEmpty()) {
            bossContributors.remove(bossEntityId, contributors);
        }
        return live;
    }

    /** 討伐済みボスの貢献者記録を破棄する（Map の寿命管理用）。 */
    public void forgetBoss(UUID bossEntityId) {
        if (bossEntityId != null) {
            bossContributors.remove(bossEntityId);
        }
    }

    /**
     * 保持期間（{@link #CONTRIBUTOR_RETENTION_MS}）を超えた貢献者記録を除去する。
     * 未討伐終了（タイムアウト・消失）で討伐イベントが来ないボスの記録を、
     * プラグインの定期タスクから機会的に掃除するための経路。
     * プレイヤー退出時は {@link #clear(UUID)} がそのプレイヤーの記録を全て除去する。
     */
    public void pruneStaleBossContributors() {
        long cutoff = clock.getAsLong() - CONTRIBUTOR_RETENTION_MS;
        bossContributors.values().forEach(
                contributors -> contributors.entrySet().removeIf(entry -> entry.getValue() <= cutoff));
        bossContributors.entrySet().removeIf(entry -> entry.getValue().isEmpty());
    }

    /** 追跡中のボス貢献者記録数（寿命管理の確認用）。 */
    int trackedBossCount() {
        return bossContributors.size();
    }

    /** 直近 {@link #BOSS_COMBAT_WINDOW_MS} 以内にボスと戦闘したか。 */
    public boolean isBossCombatRecent(UUID playerId) {
        return isBossCombatRecent(playerId, clock.getAsLong());
    }

    boolean isBossCombatRecent(UUID playerId, long nowMs) {
        if (playerId == null) {
            return false;
        }
        Long last = lastBossCombatMs.get(playerId);
        if (last == null) {
            return false;
        }
        if (nowMs - last > BOSS_COMBAT_WINDOW_MS) {
            lastBossCombatMs.remove(playerId, last);
            return false;
        }
        return true;
    }

    /**
     * 現在有効なエントリだけの不変コピーを返し、期限切れ分を状態へ反映する。
     * 全て期限切れの場合は状態自体を除去する（Map を肥大させない）。
     * 並行更新時は条件付き置換のみ行い、競合相手の状態は尊重する。
     */
    private EnumMap<Kind, Entry> liveSnapshot(UUID playerId, long nowMs) {
        EnumMap<Kind, Entry> current = states.get(playerId);
        if (current == null) {
            return null;
        }
        EnumMap<Kind, Entry> live = liveCopy(current, nowMs);
        if (live.size() == current.size()) {
            return live;
        }
        if (live.isEmpty()) {
            states.remove(playerId, current);
            return live;
        }
        states.compute(
                playerId,
                (id, existing) -> existing == current ? live : existing);
        return live;
    }

    private static EnumMap<Kind, Entry> liveCopy(EnumMap<Kind, Entry> current, long nowMs) {
        EnumMap<Kind, Entry> live = new EnumMap<>(Kind.class);
        if (current != null) {
            current.forEach(
                    (kind, entry) -> {
                        if (entry.expiresAtMs() > nowMs) {
                            live.put(kind, entry);
                        }
                    });
        }
        return live;
    }

    private static boolean isValidValue(double value) {
        return Double.isFinite(value) && value >= 0.0 && value <= 1.0;
    }

    private static boolean isValidDuration(long durationMillis) {
        return durationMillis >= 1L && durationMillis <= MAX_DURATION_MILLIS;
    }

    private static double value(EnumMap<Kind, Entry> entries, Kind kind) {
        Entry entry = entries.get(kind);
        return entry == null ? 0.0 : entry.value();
    }

    private static double incomingMultiplier(EnumMap<Kind, Entry> entries) {
        double multiplier = 1.0;
        multiplier *= 1.0 - value(entries, Kind.DISH_DEFENSE);
        multiplier *= 1.0 - value(entries, Kind.POTION_DEFENSE);
        return Math.max(MIN_INCOMING_MULTIPLIER, multiplier);
    }

    private static double elementMultiplier(EnumMap<Kind, Entry> entries, Kind kind) {
        return elementMultiplier(entries, kind, MIN_ELEMENT_MULTIPLIER);
    }

    private static double elementMultiplier(EnumMap<Kind, Entry> entries, Kind kind, double floor) {
        Entry entry = entries.get(kind);
        if (entry == null) {
            return 1.0;
        }
        return Math.max(floor, 1.0 - entry.value());
    }
}
