package dev.fugu.api.combat;

/**
 * 共通体勢ゲージの純 Java 状態機械（B-275 §2.2・§2.3・§3.1）。
 *
 * <p>時刻は必ず引数 {@code nowMs}（単調ミリ秒）で受け取り、内部で現在時刻を読まない
 * （テスト容易性）。実運用では {@code System.nanoTime() / 1_000_000} 等の単調時計を渡すこと。
 * 現在時刻に依存しない読み出し（{@link #gauge()} 等）は直近の {@code tick/apply} 時点の状態を返す。</p>
 *
 * <p>状態遷移:</p>
 * <ul>
 *   <li>蓄積でゲージが 100 に到達した瞬間に崩し開始（{@code brokenUntil = now + breakDuration}）。
 *       崩し中はゲージ 100 のまま全蓄積を無視し、被ダメ倍率は崩し倍率。</li>
 *   <li>崩し終了時（締切到達）にゲージを 0 へ戻し、{@code lockedUntil = 崩し締切 + lockDuration}
 *       のロックへ移行する。締切基準のため、tick が遅れてもロック期間は延びない。
 *       ロック中は全蓄積を無視し、終了後に通常蓄積を再開する。</li>
 *   <li>既存ブレイク窓の凍結（{@link #setExternalBreakWindow}）中は通常蓄積を無視するが、
 *       部位破壊のみゲージへ加算する（上限 100 でクランプし、凍結中は崩しを発動しない）。
 *       凍結解除時に自動発動はせず、ゲージが既に 100 の場合は次に受け付けた有効な
 *       蓄積呼び出し（加算量 0 でも可）で崩しを開始する。
 *       崩し/ロックの時間経過自体は凍結中も進む（凍結してもタイマーは止まらない）。</li>
 * </ul>
 *
 * <p>不正な蓄積入力（負値・NaN・無限の multiplier / amount）は 1.0 等へ読み替えず、
 * 無効化して {@code gained=0, requested=0, blocked=true} を返す。</p>
 *
 * <p>スレッド安全ではない（ボス 1 体につき 1 インスタンスを想定し、呼び出し側が直列化する）。</p>
 */
public final class BossStanceTracker {

    /** 蓄積の発生源。 */
    public enum GainKind {
        /** 通常ヒット。 */
        NORMAL,
        /** 弱点ヒット。 */
        WEAK,
        /** ジャスト回避。 */
        JUST_DODGE,
        /** カウンター。 */
        COUNTER,
        /** 部位破壊。 */
        PART_BREAK,
        /** 任意量（最終加算量を直接指定）。 */
        CUSTOM
    }

    /**
     * 蓄積適用の結果。
     *
     * @param requested 要求量（状態ブロック時は算出後の要求量、不正入力時は 0）
     * @param gained 実際に加算された量（ゲージ上限での切り捨て後の実加算量）
     * @param gauge 適用後のゲージ 0..100
     * @param breakStarted この適用で崩しが開始したか
     * @param blocked 状態（崩し中/ロック中/既存窓凍結中の部位破壊以外）または不正入力で受け付けなかったか
     *                （凍結中の部位破壊は加算され {@code blocked=false}、ただし崩しは発動しない）
     */
    public record GainResult(
            double requested, double gained, double gauge, boolean breakStarted, boolean blocked) {
    }

    private final BossStanceTuning tuning;
    private double gauge;
    private boolean broken;
    private long brokenUntilMs;
    private boolean locked;
    private long lockedUntilMs;
    private boolean externalBreakWindow;
    private long lastUpdatedMs;

    /** 既定チューニングで開始する（{@code bossId} は不要）。 */
    public BossStanceTracker() {
        this(BossStanceTuning.defaults());
    }

    /** 指定チューニングで開始する（null は既定）。 */
    public BossStanceTracker(BossStanceTuning tuning) {
        this.tuning = tuning == null ? BossStanceTuning.defaults() : tuning;
    }

    /** 通常ヒット（非弱点）を蓄積する。 */
    public GainResult applyNormalHit(boolean weaknessHit, long nowMs) {
        return applyHit(weaknessHit, 1.0, nowMs);
    }

    /**
     * ヒットを蓄積する。基本量は弱点時 {@code gainWeak}・通常時 {@code gainNormal} に
     * {@code multiplier}（ボス固有深化の ×2 等）を乗算する。
     * multiplier が NaN/無限/負値の場合は無効化する（{@code gained=0}）。
     */
    public GainResult applyHit(boolean weaknessHit, double multiplier, long nowMs) {
        refresh(nowMs);
        if (!Double.isFinite(multiplier) || multiplier < 0.0) {
            return invalidResult();
        }
        double base = weaknessHit ? tuning.gainWeak() : tuning.gainNormal();
        double requested = base * multiplier;
        if (!Double.isFinite(requested)) {
            return invalidResult();
        }
        return applyAmount(requested, nowMs, false);
    }

    /** ジャスト回避（+12 既定）を蓄積する。 */
    public GainResult applyJustDodge(long nowMs) {
        refresh(nowMs);
        return applyAmount(tuning.gainJustDodge(), nowMs, false);
    }

    /** カウンター成功（+12 既定）を蓄積する。 */
    public GainResult applyCounter(long nowMs) {
        refresh(nowMs);
        return applyAmount(tuning.gainCounter(), nowMs, false);
    }

    /**
     * 部位破壊（+25 既定）を蓄積する。
     * 既存ブレイク窓の凍結中でもゲージへ加算する（上限 100 でクランプ）が、
     * 凍結中は崩しを発動しない。崩し中・ロック中は従来どおり無視する。
     */
    public GainResult applyPartBreak(long nowMs) {
        refresh(nowMs);
        return applyAmount(tuning.gainPartBreak(), nowMs, true);
    }

    /**
     * 最終加算量を直接適用する（{@link GainKind#CUSTOM} 用・内部利用可）。
     * 加算量は常に {@code amount} を使う。{@code kind} は部位破壊
     * （{@link GainKind#PART_BREAK}）の凍結中例外の判定にも使われるため、
     * 凍結中の部位破壊として加算したい場合は {@code PART_BREAK} を渡すこと。
     * kind が null、または amount が NaN/無限/負値の場合は無効化する。
     */
    public GainResult applyGain(GainKind kind, double amount, long nowMs) {
        refresh(nowMs);
        if (kind == null || !Double.isFinite(amount) || amount < 0.0) {
            return invalidResult();
        }
        return applyAmount(amount, nowMs, kind == GainKind.PART_BREAK);
    }

    /** 期限遷移（崩し終了→ロック、ロック終了）を反映する。複数期間を跨いでも正しく遷移する。 */
    public void tick(long nowMs) {
        refresh(nowMs);
    }

    /** 現在時刻で判定した崩し中フラグ。 */
    public boolean isBroken(long nowMs) {
        refresh(nowMs);
        return broken;
    }

    /** 現在時刻で判定したロック中フラグ（崩し終了後の再蓄積停止期間）。 */
    public boolean isLocked(long nowMs) {
        refresh(nowMs);
        return locked;
    }

    /** 進捗（崩し中は 100、それ以外はゲージ値）。 */
    public double progress(long nowMs) {
        refresh(nowMs);
        return broken ? BossStanceRules.GAUGE_MAX : gauge;
    }

    /** 直近更新時点の進捗（崩し中は 100）。時刻遷移は行わないため、通常は {@link #progress(long)} を使う。 */
    public double progress() {
        return broken ? BossStanceRules.GAUGE_MAX : gauge;
    }

    /** 直近更新時点のゲージ値 0..100（時刻遷移は行わない）。 */
    public double gauge() {
        return gauge;
    }

    /** 被ダメ倍率（崩し中は崩し倍率、それ以外 1.0）。 */
    public double damageMultiplier(long nowMs) {
        refresh(nowMs);
        return broken ? tuning.breakDamageMultiplier() : 1.0;
    }

    /**
     * 既存ブレイク窓の凍結を設定する（B-275 §2.3）。
     * 凍結中は部位破壊のみゲージへ加算し（崩しは発動しない）、それ以外の蓄積は無視するが、
     * 崩し/ロックの時間経過は進む。凍結解除時に自動発動はしない（次に受け付けた
     * 有効な蓄積呼び出しで崩しを開始し、加算量 0 でも可）。
     * 先に {@code nowMs} での期限遷移を反映してからフラグを切り替える。
     */
    public void setExternalBreakWindow(boolean active, long nowMs) {
        refresh(nowMs);
        this.externalBreakWindow = active;
    }

    /** 既存ブレイク窓で凍結中か。 */
    public boolean isExternalBreakWindow() {
        return externalBreakWindow;
    }

    /** 全状態を初期化する（凍結フラグも解除）。 */
    public void reset(long nowMs) {
        gauge = 0.0;
        broken = false;
        brokenUntilMs = 0L;
        locked = false;
        lockedUntilMs = 0L;
        externalBreakWindow = false;
        lastUpdatedMs = nowMs;
    }

    /** 保持するチューニング。 */
    public BossStanceTuning tuning() {
        return tuning;
    }

    /** 崩し終了締切（単調ミリ秒。崩し中でなければ 0）。時刻遷移は行わない。 */
    public long brokenUntilMs() {
        return brokenUntilMs;
    }

    /** ロック終了締切（単調ミリ秒。ロック中でなければ 0）。時刻遷移は行わない。 */
    public long lockedUntilMs() {
        return lockedUntilMs;
    }

    /** 直近に受け取った時刻。 */
    public long lastUpdatedMs() {
        return lastUpdatedMs;
    }

    /**
     * スナップショットを生成する（ミリ秒・ナノ秒の両時刻を受ける版）。
     *
     * <p>{@code nowMs} は状態機械の判定に、{@code nowNanos} はビュー公開時刻と
     * 残り時間計算の基準に使う。両者は同一の単調時計由来であることを前提とし、
     * 締切ナノ秒は {@code 締切ミリ秒 × 1_000_000} で換算する
     * （実運用では {@code nowMs = System.nanoTime() / 1_000_000} と渡すこと）。</p>
     *
     * @param bossId ボス ID（弱点解決には使わない。null は空文字として保持）
     * @param weakness 弱点属性（null 可）
     * @param displayOnly 表示専用か
     * @param nowMs 状態判定用の単調ミリ秒
     * @param nowNanos 公開時刻用の単調ナノ秒
     */
    public BossStanceView snapshot(
            String bossId, BossElement weakness, boolean displayOnly, long nowMs, long nowNanos) {
        refresh(nowMs);
        return new BossStanceView(
                bossId,
                weakness,
                broken ? BossStanceRules.GAUGE_MAX : gauge,
                BossStanceRules.GAUGE_MAX,
                broken,
                displayOnly,
                nowNanos,
                broken ? msToNanosSaturated(brokenUntilMs) : 0L,
                locked ? msToNanosSaturated(lockedUntilMs) : 0L);
    }

    /** 弱点・表示専用フラグを指定し、ボス ID は空で記録するスナップショット（ミリ秒・ナノ秒の両時刻版）。 */
    public BossStanceView snapshot(
            BossElement weakness, boolean displayOnly, long nowMs, long nowNanos) {
        return snapshot("", weakness, displayOnly, nowMs, nowNanos);
    }

    /** 弱点は呼び出し側が指定し、ボス ID は空で記録するスナップショット（ナノ秒はミリ秒から換算）。 */
    public BossStanceView snapshot(BossElement weakness, boolean displayOnly, long nowMs) {
        return snapshot("", weakness, displayOnly, nowMs, msToNanosSaturated(nowMs));
    }

    /** 弱点・表示専用フラグなし（通常蓄積）のスナップショット（ナノ秒はミリ秒から換算）。 */
    public BossStanceView snapshot(BossElement weakness, long nowMs) {
        return snapshot("", weakness, false, nowMs, msToNanosSaturated(nowMs));
    }

    /** ボス ID からカタログで弱点を解決するスナップショット（未知 ID は弱点 null）。 */
    public BossStanceView snapshot(String bossId, long nowMs, long nowNanos) {
        BossElement weakness = BossWeaknessCatalog.elementForBossId(bossId).orElse(null);
        return snapshot(bossId, weakness, false, nowMs, nowNanos);
    }

    /** 弱点・ボス ID なしのスナップショット（ナノ秒はミリ秒から換算）。 */
    public BossStanceView snapshot(long nowMs) {
        return snapshot("", null, false, nowMs, msToNanosSaturated(nowMs));
    }

    private GainResult applyAmount(double requested, long nowMs, boolean partBreak) {
        if (broken || locked || (externalBreakWindow && !partBreak)) {
            return new GainResult(requested, 0.0, gauge, false, true);
        }
        double before = gauge;
        double after = Math.min(BossStanceRules.GAUGE_MAX, before + requested);
        double gained = after - before;
        gauge = after;
        // 凍結中（部位破壊のみ到達可）は上限到達でも崩しを発動しない。
        // 凍結解除後にゲージ 100 のまま受け付けた有効な蓄積呼び出しでは、
        // gained が 0 でもここで崩しを開始する（自動発動はしない）。
        boolean breakStarted = !externalBreakWindow && gauge >= BossStanceRules.GAUGE_MAX;
        if (breakStarted) {
            broken = true;
            brokenUntilMs = saturatingAdd(nowMs, tuning.breakDurationMs());
            locked = false;
            lockedUntilMs = 0L;
        }
        return new GainResult(requested, gained, gauge, breakStarted, false);
    }

    private GainResult invalidResult() {
        return new GainResult(0.0, 0.0, gauge, false, true);
    }

    /** 締切遷移。崩し終了時は締切基準でロックを開始し、遅延 tick でも期間が延びない。 */
    private void refresh(long nowMs) {
        lastUpdatedMs = nowMs;
        if (broken && nowMs >= brokenUntilMs) {
            long breakEndMs = brokenUntilMs;
            broken = false;
            brokenUntilMs = 0L;
            gauge = 0.0;
            locked = true;
            lockedUntilMs = saturatingAdd(breakEndMs, tuning.lockDurationMs());
        }
        if (locked && nowMs >= lockedUntilMs) {
            locked = false;
            lockedUntilMs = 0L;
        }
    }

    private static long msToNanosSaturated(long ms) {
        if (ms > Long.MAX_VALUE / 1_000_000L) {
            return Long.MAX_VALUE;
        }
        if (ms < Long.MIN_VALUE / 1_000_000L) {
            return Long.MIN_VALUE;
        }
        return ms * 1_000_000L;
    }

    private static long saturatingAdd(long a, long b) {
        long result = a + b;
        if (((a ^ result) & (b ^ result)) < 0L) {
            return a >= 0L ? Long.MAX_VALUE : Long.MIN_VALUE;
        }
        return result;
    }
}
