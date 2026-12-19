package dev.fugu.raid;

/**
 * ヴォイド・ソヴリンの反撃窓の純 Java ヘルパ（B-275 §2.5）。
 *
 * <p>テレポ斬り（{@code blink_slash}）・重力パルス（{@code void_pull}）の各テレグラフ
 * 解決時に {@link #onTelegraphResolved(long)} を呼び、1.5 秒の反撃窓を開く。窓中の
 * 弱点（光）ヒットは蓄積 ×2 になり、窓外・非弱点ヒットは通常どおりである。</p>
 *
 * <p>時刻は単調ミリ秒で引数から受け取る。スレッド安全ではない。</p>
 */
public final class RaidVoidPunishTracker {

    /** 反撃窓の持続時間（ミリ秒）。 */
    public static final long PUNISH_WINDOW_MS = 1_500L;
    /** 窓中の弱点ヒットの蓄積倍率。 */
    public static final double WEAKNESS_HIT_MULTIPLIER = 2.0;

    private boolean active;
    private long punishUntilMs;

    /** テレグラフ解決時に反撃窓を開く（解決時刻 + 1.5 秒まで）。 */
    public void onTelegraphResolved(long nowMs) {
        active = true;
        punishUntilMs = saturatingAdd(nowMs, PUNISH_WINDOW_MS);
    }

    /**
     * 現在時刻で判定した反撃窓中か（締切ちょうどでは終了）。
     * 明示フラグで判定するため、単調時計が負値でもセンチネルと混同しない。
     */
    public boolean isActive(long nowMs) {
        return active && nowMs < punishUntilMs;
    }

    /** ヒットの蓄積倍率。弱点かつ窓中のときのみ ×2、それ以外は 1.0。 */
    public double multiplierForHit(boolean weaknessHit, long nowMs) {
        return weaknessHit && isActive(nowMs) ? WEAKNESS_HIT_MULTIPLIER : 1.0;
    }

    /** 反撃窓の終了締切（単調ミリ秒。未設定は 0）。 */
    public long punishUntilMs() {
        return punishUntilMs;
    }

    /** 反撃窓を消去する（ボス出現・リセット時）。 */
    public void clear() {
        active = false;
        punishUntilMs = 0L;
    }

    private static long saturatingAdd(long a, long b) {
        long result = a + b;
        if (((a ^ result) & (b ^ result)) < 0L) {
            return a >= 0L ? Long.MAX_VALUE : Long.MIN_VALUE;
        }
        return result;
    }
}
