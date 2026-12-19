package dev.fugu.rpg.hunt;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossStanceRules;
import dev.fugu.api.combat.BossStanceTracker;
import dev.fugu.api.combat.BossStanceTuning;
import dev.fugu.api.combat.BossStanceView;
import java.util.Locale;
import java.util.Objects;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * B-275 Lane B1 の純 Java ヘルパ（単調クロック換算・背面判定・ Ashvald 写像・config チューニング・
 * デバッグ行生成）。成功時は Bukkit 非依存で単体テスト可能にする。
 */
public final class HuntStanceMath {

    /** チョガス雄叫びデバフの持続（80 tick = 4秒）。 */
    public static final long CHOGATH_ROAR_DURATION_MS = 80L * 50L;

    private HuntStanceMath() {}

    /** 単調ミリ秒（{@code System.nanoTime()} 基準）。壁時計は体勢判定に使わない。 */
    public static long monoMs() {
        return System.nanoTime() / 1_000_000L;
    }

    /** 単調ナノ秒。 */
    public static long monoNanos() {
        return System.nanoTime();
    }

    /**
     * 攻撃者がボスの背面にいるか。ボスの水平向きと「ボス→攻撃者」方向の内積が負なら背面。
     * 零ベクトル・非有限値は背面ではない。
     */
    public static boolean isBehind(
            double bossDirX, double bossDirZ, double toAttackerX, double toAttackerZ) {
        if (!Double.isFinite(bossDirX)
                || !Double.isFinite(bossDirZ)
                || !Double.isFinite(toAttackerX)
                || !Double.isFinite(toAttackerZ)) {
            return false;
        }
        double facingLen = Math.hypot(bossDirX, bossDirZ);
        double toLen = Math.hypot(toAttackerX, toAttackerZ);
        if (facingLen < 1.0e-9d || toLen < 1.0e-9d) {
            return false;
        }
        double dot =
                (bossDirX / facingLen) * (toAttackerX / toLen)
                        + (bossDirZ / facingLen) * (toAttackerZ / toLen);
        return dot < 0.0d;
    }

    /** Ashvald 可視化写像: 体勢進捗 = (1 - current / max) × 100、max が不正なら 0。 */
    public static double ashvaldProgress(double currentStance, double maxStance) {
        if (!Double.isFinite(currentStance) || !Double.isFinite(maxStance) || maxStance <= 0.0d) {
            return 0.0d;
        }
        double ratio = currentStance / maxStance;
        if (!Double.isFinite(ratio)) {
            return 0.0d;
        }
        double clamped = Math.max(0.0d, Math.min(1.0d, ratio));
        return (1.0d - clamped) * BossStanceRules.GAUGE_MAX;
    }

    /** Ashvald 表示専用ビューを作成する（§2.4）。残りスタッガー ms から終了ナノ秒を導出する。 */
    public static BossStanceView ashvaldView(
            String bossId,
            double currentStance,
            double maxStance,
            boolean broken,
            long remainingStaggerMs,
            long nowNanos) {
        long brokenUntil = 0L;
        if (broken && remainingStaggerMs > 0L) {
            long remainingNanos = remainingStaggerMs * 1_000_000L;
            brokenUntil = nowNanos > Long.MAX_VALUE - remainingNanos
                    ? Long.MAX_VALUE
                    : nowNanos + remainingNanos;
        }
        return BossStanceView.displayOnly(
                bossId,
                BossElement.NATURE,
                ashvaldProgress(currentStance, maxStance),
                broken,
                nowNanos,
                brokenUntil);
    }

    /** {@code hunt.stance.*} からチューニングを読む。未設定・不正値はコア既定へクランプされる。 */
    public static BossStanceTuning tuningFromConfig(FileConfiguration config) {
        if (config == null) {
            return BossStanceTuning.defaults();
        }
        return BossStanceTuning.of(
                config.getDouble("hunt.stance.gain-normal", BossStanceRules.GAIN_NORMAL),
                config.getDouble("hunt.stance.gain-weak", BossStanceRules.GAIN_WEAK),
                config.getDouble("hunt.stance.gain-just-dodge", BossStanceRules.GAIN_JUST_DODGE),
                config.getDouble("hunt.stance.gain-counter", BossStanceRules.GAIN_COUNTER),
                config.getDouble("hunt.stance.gain-part-break", BossStanceRules.GAIN_PART_BREAK),
                config.getLong("hunt.stance.break-duration-ms", BossStanceRules.BREAK_DURATION_MS),
                config.getDouble(
                        "hunt.stance.break-damage-multiplier", BossStanceRules.BREAK_DAMAGE_MULTIPLIER),
                config.getLong("hunt.stance.lock-duration-ms", BossStanceRules.LOCK_DURATION_MS));
    }

    /** 雄叫びメタデータの期限（壁時計 ms）。既存の短縮パイプラインとは独立した識別用マーカー。 */
    public static long roarUntilMs(long nowMs) {
        return nowMs + CHOGATH_ROAR_DURATION_MS;
    }

    public static boolean isRoarActive(long untilMs, long nowMs) {
        return untilMs > nowMs;
    }

    /**
     * 体勢蓄積デバッグ行（HuntDebug.line に渡す本文、先頭の "hunt debug" は HuntDebug 側で付く）。
     * 形式はライブ検証契約: {@code stance boss=<id> event=gain kind=... weak=... requested=... gained=... gauge=... breakStarted=... blocked=...}
     */
    public static String gainDebugLine(
            String bossId,
            BossStanceTracker.GainKind kind,
            boolean weak,
            BossStanceTracker.GainResult result) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(result, "result");
        return String.format(
                Locale.ROOT,
                "stance boss=%s event=gain kind=%s weak=%s requested=%s gained=%s gauge=%s breakStarted=%s blocked=%s",
                bossId == null ? "" : bossId,
                kind.name(),
                weak,
                formatNum(result.requested()),
                formatNum(result.gained()),
                formatNum(result.gauge()),
                result.breakStarted(),
                result.blocked());
    }

    public static String breakEndDebugLine(String bossId) {
        return "stance boss=" + (bossId == null ? "" : bossId) + " event=break_end gauge=0";
    }

    public static String lockEndDebugLine(String bossId) {
        return "stance boss=" + (bossId == null ? "" : bossId) + " event=lock_end gauge=0";
    }

    /** 固有深化の発動デバッグ行。本文は {@code deepening boss=<id> event=<...>} で始まる。 */
    public static String deepeningDebugLine(String bossId, String event, String extra) {
        String base =
                "deepening boss=" + (bossId == null ? "" : bossId) + " event=" + (event == null ? "" : event);
        return extra == null || extra.isBlank() ? base : base + " " + extra;
    }

    private static String formatNum(double value) {
        if (!Double.isFinite(value)) {
            return "0.0";
        }
        return Double.toString(value);
    }
}
