package dev.fugu.raid;

/**
 * アイアン・ウォーデンの「鉄壁構え」とシールド進行の純 Java 状態機械（B-275 §2.5）。
 *
 * <p>時刻は単調ミリ秒で引数から受け取り、内部で現在時刻を読まない。周期はスポーン基準で
 * 初回 6.0 秒後、以降開始間隔 12.0 秒ごと、構え時間 4.0 秒。背面ヒットで +20、弱点（雷）
 * ヒットで +40（弱点を優先し、弱点かつ背面でも +40 のみ）。100 でシールドブレイクし
 * 2.0 秒の短い崩し窓を開く。窓終了時にシールド進行は 0 へ戻る。構えが時間切れで終わる
 * 場合もシールド進行はリセットされる。</p>
 *
 * <p>スレッド安全ではない（呼び出し側＝ボス 1 体のサービス／ブリッジが直列化する）。</p>
 */
public final class RaidWardenShield {

    /** 初回の鉄壁構え開始（スポーン後ミリ秒）。 */
    public static final long FIRST_STANCE_DELAY_MS = 6_000L;
    /** 鉄壁構えの開始間隔（ミリ秒）。 */
    public static final long STANCE_INTERVAL_MS = 12_000L;
    /** 鉄壁構えの持続時間（ミリ秒）。 */
    public static final long STANCE_DURATION_MS = 4_000L;
    /** シールドブレイク窓の持続時間（ミリ秒）。 */
    public static final long SHIELD_BREAK_WINDOW_MS = 2_000L;
    /** シールドブレイク中の被ダメ倍率。 */
    public static final double SHIELD_BREAK_DAMAGE_MULTIPLIER = 1.5;
    /** シールド進行の上限。 */
    public static final double SHIELD_MAX = 100.0;
    /** 背面ヒットでのシールド進行。 */
    public static final double BACK_PROGRESS = 20.0;
    /** 弱点ヒットでのシールド進行。 */
    public static final double WEAKNESS_PROGRESS = 40.0;

    /** {@link #tick(long)} の遷移結果。 */
    public record TickResult(boolean stanceStarted, boolean stanceEnded, boolean shieldBreakEnded) {
    }

    /**
     * シールド進行ヒットの結果。
     *
     * @param progress 適用後のシールド進行（0..100）
     * @param added 今回の加算量（上限で切り捨て後の実加算量）
     * @param shieldBreakStarted このヒットでシールドブレイクが開始したか
     */
    public record HitResult(double progress, double added, boolean shieldBreakStarted) {
    }

    private boolean initialized;
    private long nextStanceStartMs;
    private long stanceUntilMs;
    private boolean stanceActive;
    private double progress;
    private long shieldBreakUntilMs;
    private boolean shieldBreakActive;
    private boolean stanceStartNoticePending;

    /** スポーン時刻（単調ミリ秒）で初期化する。 */
    public void reset(long spawnMs) {
        initialized = true;
        nextStanceStartMs = saturatingAdd(spawnMs, FIRST_STANCE_DELAY_MS);
        stanceUntilMs = 0L;
        stanceActive = false;
        progress = 0.0;
        shieldBreakUntilMs = 0L;
        shieldBreakActive = false;
        stanceStartNoticePending = false;
    }

    /** 現在時刻で周期・窓の遷移を進める。 */
    public TickResult tick(long nowMs) {
        return refresh(nowMs);
    }

    /**
     * 構え中のヒットをシールド進行へ反映する。構え中でなければ無視する。
     * 弱点ヒットは正面／背面にかかわらず +40（背面 +20 とは加算しない）。
     */
    public HitResult onHit(boolean front, boolean weaknessHit, long nowMs) {
        refresh(nowMs);
        if (!stanceActive || shieldBreakActive) {
            return new HitResult(progress, 0.0, false);
        }
        double requested = weaknessHit ? WEAKNESS_PROGRESS : (front ? 0.0 : BACK_PROGRESS);
        double added = Math.min(requested, SHIELD_MAX - progress);
        progress = Math.min(SHIELD_MAX, progress + requested);
        if (progress >= SHIELD_MAX) {
            shieldBreakActive = true;
            shieldBreakUntilMs = saturatingAdd(nowMs, SHIELD_BREAK_WINDOW_MS);
            stanceActive = false;
            stanceUntilMs = 0L;
            return new HitResult(progress, added, true);
        }
        return new HitResult(progress, added, false);
    }

    /** 現在時刻で判定した鉄壁構え中か。 */
    public boolean isStanceActive(long nowMs) {
        refresh(nowMs);
        return stanceActive;
    }

    /** 現在時刻で判定したシールドブレイク窓中か。 */
    public boolean isShieldBreakActive(long nowMs) {
        refresh(nowMs);
        return shieldBreakActive;
    }

    /** 現在のシールド進行（直近の refresh/tick/onHit 時点）。 */
    public double progress() {
        return progress;
    }

    /** 鉄壁構えの終了締切（単調ミリ秒。構え中でなければ 0）。 */
    public long stanceUntilMs() {
        return stanceActive ? stanceUntilMs : 0L;
    }

    /** シールドブレイク窓の終了締切（単調ミリ秒。窓中でなければ 0）。 */
    public long shieldBreakUntilMs() {
        return shieldBreakActive ? shieldBreakUntilMs : 0L;
    }

    /** 次回の鉄壁構え開始予定（単調ミリ秒）。 */
    public long nextStanceStartMs() {
        return nextStanceStartMs;
    }

    /**
     * 鉄壁構えの開始通知を一度だけ消費する。
     *
     * <p>構え開始は {@code tick} だけでなく被ダメ経路の問い合わせ（{@link #isStanceActive} 等）が
     * 先に refresh して検出する場合がある。その場合も開始通知を取りこぼさないよう、開始時に
     * 未消費フラグを立て、警告通知を出す側が {@code consumeStanceStartNotice() == true} の
     * ときに一度だけ通知できるようにする。</p>
     */
    public boolean consumeStanceStartNotice() {
        boolean pending = stanceStartNoticePending;
        stanceStartNoticePending = false;
        return pending;
    }

    /** 鉄壁構えの開始通知が未消費か。 */
    public boolean hasPendingStanceStartNotice() {
        return stanceStartNoticePending;
    }

    private TickResult refresh(long nowMs) {
        if (!initialized) {
            reset(nowMs);
            return new TickResult(false, false, false);
        }
        boolean stanceStarted = false;
        boolean stanceEnded = false;
        boolean shieldBreakEnded = false;
        if (shieldBreakActive && nowMs >= shieldBreakUntilMs) {
            shieldBreakActive = false;
            shieldBreakUntilMs = 0L;
            progress = 0.0;
            shieldBreakEnded = true;
        }
        if (stanceActive && nowMs >= stanceUntilMs) {
            stanceActive = false;
            stanceUntilMs = 0L;
            progress = 0.0;
            stanceEnded = true;
        }
        if (!stanceActive && !shieldBreakActive && nowMs >= nextStanceStartMs) {
            // 長期間 tick が無い場合でも周期を数えないよう、現在周期を算術で求める。
            // まるごと見逃した周期は開始せず、次の周期へ進む。
            long scheduledStart = nextStanceStartMs;
            long elapsed = nowMs - scheduledStart;
            long candidateStart = scheduledStart;
            if (elapsed > 0L) {
                long cycles = elapsed / STANCE_INTERVAL_MS;
                candidateStart = saturatingAdd(scheduledStart, cycles * STANCE_INTERVAL_MS);
            }
            long candidateEnd = saturatingAdd(candidateStart, STANCE_DURATION_MS);
            nextStanceStartMs = saturatingAdd(candidateStart, STANCE_INTERVAL_MS);
            if (nowMs < candidateEnd) {
                stanceActive = true;
                stanceUntilMs = candidateEnd;
                progress = 0.0;
                stanceStarted = true;
                stanceStartNoticePending = true;
            }
        }
        return new TickResult(stanceStarted, stanceEnded, shieldBreakEnded);
    }

    private static long saturatingAdd(long a, long b) {
        long result = a + b;
        if (((a ^ result) & (b ^ result)) < 0L) {
            return a >= 0L ? Long.MAX_VALUE : Long.MIN_VALUE;
        }
        return result;
    }
}
