package dev.fugu.combat.prep;

import dev.fugu.api.combat.BossPrepService.Snapshot;

/**
 * 対ボス準備品のダメージ・耐久・状態異常時間への補正を切り出した純関数群（B-251 Slice 2）。
 *
 * <p>すべて対ボス限定であり、非ボス対象では倍率 1.0（無変化）になるよう呼び出し側が
 * {@link BossPrepTarget#isBossEntity(org.bukkit.entity.Entity)} で判定してから使う。
 * 本クラス自体は Bukkit 非依存で単体テスト可能にする。</p>
 */
public final class BossPrepDamageMath {

    /** 属性ダメージの系統（{@link BossPrepListener} が Bukkit のダメージ原因から変換する）。 */
    public enum Element {
        FIRE,
        ICE,
        OTHER
    }

    private BossPrepDamageMath() {}

    /** ボスへの与ダメージ倍率を返す（非ボスの場合は 1.0）。 */
    public static double outgoingMultiplier(Snapshot snapshot, boolean targetIsBoss) {
        if (!targetIsBoss || snapshot == null) {
            return 1.0;
        }
        return snapshot.outgoingBossMultiplier();
    }

    /** ボスへの与ダメージに {@code outgoingBossMultiplier} を 1 回乗算する。 */
    public static double applyOutgoing(double damage, Snapshot snapshot, boolean targetIsBoss) {
        if (!targetIsBoss || snapshot == null) {
            return damage;
        }
        return damage * snapshot.outgoingBossMultiplier();
    }

    /** ボスからの被ダメージ倍率（属性軽減込み）を返す。非ボスの場合は 1.0。 */
    public static double incomingMultiplier(
            Snapshot snapshot, boolean sourceIsBoss, Element element) {
        if (!sourceIsBoss || snapshot == null) {
            return 1.0;
        }
        double multiplier = snapshot.incomingBossMultiplier();
        if (element == Element.FIRE) {
            multiplier *= snapshot.fireDamageMultiplier();
        } else if (element == Element.ICE) {
            multiplier *= snapshot.iceDamageMultiplier();
        }
        return multiplier;
    }

    /** 属性系統に対応する軽減倍率だけを返す（OTHER は 1.0）。 */
    public static double elementMultiplier(Snapshot snapshot, Element element) {
        if (snapshot == null || element == null) {
            return 1.0;
        }
        return switch (element) {
            case FIRE -> snapshot.fireDamageMultiplier();
            case ICE -> snapshot.iceDamageMultiplier();
            case OTHER -> 1.0;
        };
    }

    /**
     * 防具耐久消費ダメージ（整数）に倍率を適用する（対ボス戦闘ウィンドウ内のみ）。
     * 1 未満に切り捨て、0 以下にはクランプする。
     */
    public static int scaledWear(int damage, double multiplier, boolean bossCombatRecent) {
        if (!bossCombatRecent || damage <= 0) {
            return damage;
        }
        if (!Double.isFinite(multiplier) || multiplier >= 1.0) {
            return damage;
        }
        return Math.max(0, (int) Math.floor(damage * multiplier));
    }

    /**
     * 既存 CC 耐性と対ボス状態異常補正を合成した時間倍率を返す。
     * CC 耐性（パーセント、0 以下は無効扱い）とボス補正倍率（0..1 前提）を乗算し、
     * 1.0 を超えない範囲に丸める純関数（Bukkit 非依存のため単体テスト可能）。
     */
    public static double statusDurationFactor(int ccResistPercent, double bossStatusMultiplier) {
        double ccFactor = ccResistPercent <= 0 ? 1.0 : Math.max(0.0, 1.0 - ccResistPercent / 100.0);
        double bossFactor = Double.isFinite(bossStatusMultiplier)
                ? Math.max(0.0, Math.min(1.0, bossStatusMultiplier))
                : 1.0;
        return Math.min(1.0, ccFactor * bossFactor);
    }

    /** 状態異常時間（ティック）に倍率を適用する（最低 1 ティック）。 */
    public static int scaledDurationTicks(int durationTicks, double multiplier) {
        if (durationTicks <= 0) {
            return durationTicks;
        }
        if (!Double.isFinite(multiplier) || multiplier >= 1.0) {
            return durationTicks;
        }
        return Math.max(1, (int) Math.round(durationTicks * multiplier));
    }
}
