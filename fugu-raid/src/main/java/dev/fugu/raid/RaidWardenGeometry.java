package dev.fugu.raid;

/**
 * アイアン・ウォーデンの鉄壁構えに関する純 Java 角度判定（B-275 §2.5）。
 *
 * <p>正面はボスの水平向きと「ボス→攻撃者」方向の内積が {@code cos(60°) = 0.5} 以上
 * （正面 120° 以内）の場合のみ。いずれかのベクトルが退化（長さ 0）・非有限の場合は
 * 内積 0（正面ではない）として扱う。</p>
 */
public final class RaidWardenGeometry {

    /** 正面判定の内積しきい値（cos(60°)）。 */
    public static final double FRONT_DOT_THRESHOLD = 0.5;

    private RaidWardenGeometry() {
    }

    /**
     * ボス水平向きとボス→攻撃者方向の正規化内積を返す（-1..1 へクランプ）。
     * 退化・非有限ベクトルは 0 を返す。
     */
    public static double horizontalDot(
            double bossDirX, double bossDirZ, double toAttackerX, double toAttackerZ) {
        if (!Double.isFinite(bossDirX)
                || !Double.isFinite(bossDirZ)
                || !Double.isFinite(toAttackerX)
                || !Double.isFinite(toAttackerZ)) {
            return 0.0;
        }
        double bossLen = Math.hypot(bossDirX, bossDirZ);
        double attackerLen = Math.hypot(toAttackerX, toAttackerZ);
        if (bossLen < 1.0e-9 || attackerLen < 1.0e-9) {
            return 0.0;
        }
        double dot = (bossDirX * toAttackerX + bossDirZ * toAttackerZ) / (bossLen * attackerLen);
        return Math.max(-1.0, Math.min(1.0, dot));
    }

    /** 内積から正面（120° 以内）かを判定する。 */
    public static boolean isFront(double dot) {
        return Double.isFinite(dot) && dot >= FRONT_DOT_THRESHOLD;
    }

    /** ベクトルから直接正面ヒットかを判定する。 */
    public static boolean isFrontHit(
            double bossDirX, double bossDirZ, double toAttackerX, double toAttackerZ) {
        return isFront(horizontalDot(bossDirX, bossDirZ, toAttackerX, toAttackerZ));
    }
}
