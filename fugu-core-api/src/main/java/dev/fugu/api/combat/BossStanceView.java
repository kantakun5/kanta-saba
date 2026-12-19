package dev.fugu.api.combat;

/**
 * 体勢状態の不変スナップショット（B-275 §3.1）。
 *
 * <p>時刻系は単調ナノ秒（{@code System.nanoTime()} 基準）を前提とする。
 * {@link BossStanceTracker} のミリ秒時刻とは別単位のため、スナップショット変換では
 * 両方の時刻を呼び出し側が渡す（詳細は {@link BossStanceTracker#snapshot} の JavaDoc）。
 * 残り時間は「締切ナノ秒 − 現在ナノ秒」をミリ秒へ換算する。</p>
 *
 * <p>正本コンストラクタでも防御的に正規化する: {@code bossId} の null は空文字、
 * {@code maxProgress} が有限正値でなければ 100、{@code progress} は
 * NaN/無限なら 0、それ以外は 0..{@code maxProgress} へクランプする。
 * {@code weakness} は未知（非ボス等）の場合 {@code null} を許容する。
 * 締切（broken/lockedUntilNanos）の 0 は「なし」を表す。</p>
 *
 * @param bossId ボス ID（空 = 不明）
 * @param weakness 弱点属性（不明は {@code null} 可）
 * @param progress 現在ゲージ 0..{@code maxProgress}
 * @param maxProgress ゲージ上限（通常 100）
 * @param broken 崩し中か
 * @param displayOnly 表示専用か（アシュヴァルド可視化写像等）
 * @param publishedAtNanos 公開時刻（単調ナノ秒）
 * @param brokenUntilNanos 崩し終了締切（単調ナノ秒。0 = なし）
 * @param lockedUntilNanos ロック終了締切（単調ナノ秒。0 = なし）
 */
public record BossStanceView(
        String bossId,
        BossElement weakness,
        double progress,
        double maxProgress,
        boolean broken,
        boolean displayOnly,
        long publishedAtNanos,
        long brokenUntilNanos,
        long lockedUntilNanos) {

    public BossStanceView {
        bossId = bossId == null ? "" : bossId;
        if (!Double.isFinite(maxProgress) || maxProgress <= 0.0) {
            maxProgress = BossStanceRules.GAUGE_MAX;
        }
        if (!Double.isFinite(progress)) {
            progress = 0.0;
        } else {
            progress = Math.max(0.0, Math.min(progress, maxProgress));
        }
    }

    /** 崩し残り時間（ミリ秒）。締切なし・期限切れは 0。 */
    public long remainingBrokenMs(long nowNanos) {
        return remainingMs(brokenUntilNanos, nowNanos);
    }

    /** ロック残り時間（ミリ秒）。締切なし・期限切れは 0。 */
    public long remainingLockMs(long nowNanos) {
        return remainingMs(lockedUntilNanos, nowNanos);
    }

    /** 崩し残り時間（ナノ秒）。締切なし・期限切れは 0。 */
    public long remainingBrokenNanos(long nowNanos) {
        return remainingNanos(brokenUntilNanos, nowNanos);
    }

    /** ロック残り時間（ナノ秒）。締切なし・期限切れは 0。 */
    public long remainingLockNanos(long nowNanos) {
        return remainingNanos(lockedUntilNanos, nowNanos);
    }

    /**
     * 表示専用ビューの便利ファクトリ（上限 100・ロック締切なし）。
     *
     * @param bossId ボス ID（null は空文字）
     * @param weakness 弱点属性（null 可）
     * @param progress ゲージ値（0..100 へクランプ）
     * @param broken 崩し中か
     * @param publishedAtNanos 公開時刻（単調ナノ秒）
     * @param brokenUntilNanos 崩し終了締切（単調ナノ秒。なしは 0）
     */
    public static BossStanceView displayOnly(
            String bossId,
            BossElement weakness,
            double progress,
            boolean broken,
            long publishedAtNanos,
            long brokenUntilNanos) {
        return new BossStanceView(
                bossId, weakness, progress, BossStanceRules.GAUGE_MAX,
                broken, true, publishedAtNanos, brokenUntilNanos, 0L);
    }

    private static long remainingMs(long untilNanos, long nowNanos) {
        long remaining = remainingNanos(untilNanos, nowNanos);
        return remaining / 1_000_000L;
    }

    private static long remainingNanos(long untilNanos, long nowNanos) {
        if (untilNanos == 0L) {
            return 0L;
        }
        long diff = untilNanos - nowNanos;
        // 減算オーバーフロー時は符号で判定する（締切が遠未来／過去の極端ケース）。
        if (((untilNanos ^ nowNanos) & (untilNanos ^ diff)) < 0L) {
            return untilNanos > nowNanos ? Long.MAX_VALUE : 0L;
        }
        return Math.max(0L, diff);
    }
}
