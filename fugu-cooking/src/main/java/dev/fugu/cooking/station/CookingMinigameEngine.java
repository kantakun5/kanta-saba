package dev.fugu.cooking.station;

import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.QualityLogic;

/**
 * Pure deterministic minigame engine for cauldron heat-bar timing, skillet upward pitch-flick
 * flambé tosses, BMP-safe ActionBar rendering, and parabolic airborne flip animation.
 */
public final class CookingMinigameEngine {
    public static final double CAULDRON_BASE_SWEET_WIDTH = 0.24;
    public static final double CAULDRON_DEFAULT_SPEED_PER_TICK = 0.045;
    public static final int CAULDRON_MAX_HITS = 2;
    public static final int CAULDRON_BAR_SLOTS = 9;
    public static final long CAULDRON_TIMEOUT_MS = 8_000L;

    public static final float PITCH_UP_THRESHOLD_DEG = 12.0f;
    public static final long SKILLET_DURATION_MS = 5_500L;
    public static final int SKILLET_MAX_TOSSES = 3;
    public static final long SKILLET_BASE_WINDOW_MS = 1_100L;
    public static final double DEFAULT_TOSS_PEAK_HEIGHT = 0.75;
    private static final long[] SKILLET_WINDOW_STARTS_MS = {700L, 2_250L, 3_800L};

    // ---- B-185 v2: new 4 stations (§3) ----
    public static final long CUTTING_BOARD_DURATION_MS = 5_200L;
    public static final long CUTTING_BOARD_WINDOW_MS = 1_050L;
    public static final int CUTTING_BOARD_MAX_STEPS = 3;
    private static final long[] CUTTING_BOARD_WINDOW_STARTS_MS = {700L, 2_100L, 3_500L};

    public static final long STONE_OVEN_DURATION_MS = 6_500L;
    public static final double STONE_OVEN_GOLDEN_MIN = 0.48;
    public static final double STONE_OVEN_GOLDEN_MAX = 0.72;
    public static final double STONE_OVEN_GOOD_MIN = 0.35;
    public static final double STONE_OVEN_GOOD_MAX = 0.88;

    public static final long CAFE_COUNTER_DURATION_MS = 5_400L;
    public static final long CAFE_COUNTER_WINDOW_MS = 1_150L;
    public static final int CAFE_COUNTER_MAX_STEPS = 3;
    private static final long[] CAFE_COUNTER_WINDOW_STARTS_MS = {650L, 2_150L, 3_650L};
    public static final String[] CAFE_COUNTER_STEP_LABELS = {"シェイク！", "クリーム絞り！", "仕上げトッピング！"};

    public record CauldronHitResult(
            boolean hit, boolean finished, int hits, int attempts, double cursor01) {}

    public record AirbornePose(double yOffset, double rotationRad) {}

    public static final class CauldronSession {
        private final boolean soulCampfire;
        private final double speedPerTick;
        private final long startTick;
        private int attempts;
        private int hits;
        private boolean finished;
        private double lastCursor01;

        public CauldronSession(boolean soulCampfire, long startTick) {
            this(soulCampfire, startTick, CAULDRON_DEFAULT_SPEED_PER_TICK);
        }

        public CauldronSession(boolean soulCampfire, long startTick, double speedPerTick) {
            this.soulCampfire = soulCampfire;
            this.startTick = startTick;
            this.speedPerTick = Math.max(0.005, speedPerTick);
            this.lastCursor01 = 0.0;
        }

        public double cursorAt(long currentTick) {
            long delta = Math.max(0L, currentTick - startTick);
            lastCursor01 = cauldronCursorAtTick(delta, speedPerTick);
            return lastCursor01;
        }

        public void tick(long currentTick, long elapsedMs) {
            if (finished) {
                return;
            }
            cursorAt(currentTick);
            if (attempts >= CAULDRON_MAX_HITS || elapsedMs >= CAULDRON_TIMEOUT_MS) {
                finished = true;
            }
        }

        public CauldronHitResult registerClick(long currentTick) {
            double cursor = cursorAt(currentTick);
            if (finished) {
                return new CauldronHitResult(false, true, hits, attempts, cursor);
            }
            attempts++;
            boolean hit = isInSweetSpot(cursor, soulCampfire);
            if (hit) {
                hits++;
            }
            if (attempts >= CAULDRON_MAX_HITS) {
                finished = true;
            }
            return new CauldronHitResult(hit, finished, hits, attempts, cursor);
        }

        public boolean isSoulCampfire() {
            return soulCampfire;
        }

        public int attempts() {
            return attempts;
        }

        public int hits() {
            return hits;
        }

        public boolean isFinished() {
            return finished;
        }

        public double lastCursor01() {
            return lastCursor01;
        }

        public int scoreBonus() {
            return cauldronScoreBonus(hits);
        }

        public String renderActionBar() {
            return renderCauldronActionBar(lastCursor01, soulCampfire, hits, CAULDRON_MAX_HITS);
        }
    }

    public static final class SkilletSession {
        private final boolean soulCampfire;
        private final long windowDurationMs;
        private final boolean[] triggered = new boolean[SKILLET_MAX_TOSSES];
        private int successes;

        public SkilletSession(boolean soulCampfire) {
            this.soulCampfire = soulCampfire;
            this.windowDurationMs = skilletWindowDurationMs(soulCampfire);
        }

        public boolean isSoulCampfire() {
            return soulCampfire;
        }

        public long windowDurationMs() {
            return windowDurationMs;
        }

        public int successes() {
            return successes;
        }

        public int activeWindowIndex(long elapsedMs) {
            if (elapsedMs < 0L || elapsedMs >= SKILLET_DURATION_MS) {
                return -1;
            }
            for (int i = 0; i < SKILLET_WINDOW_STARTS_MS.length; i++) {
                long start = SKILLET_WINDOW_STARTS_MS[i];
                if (!triggered[i] && elapsedMs >= start && elapsedMs < start + windowDurationMs) {
                    return i;
                }
            }
            return -1;
        }

        public boolean tryToss(long elapsedMs) {
            int idx = activeWindowIndex(elapsedMs);
            if (idx < 0) {
                return false;
            }
            triggered[idx] = true;
            successes++;
            return true;
        }

        public boolean tryTossByPitch(long elapsedMs, float prevPitch, float currPitch) {
            if (!isUpwardPitchFlick(prevPitch, currPitch)) {
                return false;
            }
            return tryToss(elapsedMs);
        }

        public boolean isCompleted(long elapsedMs) {
            return elapsedMs >= SKILLET_DURATION_MS;
        }

        public int scoreBonus() {
            return skilletScoreBonus(successes);
        }

        public String renderActionBar(long elapsedMs) {
            return renderSkilletActionBar(activeWindowIndex(elapsedMs), successes, SKILLET_MAX_TOSSES, soulCampfire);
        }
    }

    /** §3.1 rhythm-chopping: 3 beats at [700,2100,3500]ms, 1050ms wide, 5200ms total. */
    public static final class CuttingBoardSession {
        private final boolean[] hit = new boolean[CUTTING_BOARD_MAX_STEPS];
        private int successes;
        private boolean finished;
        private long lastElapsedMs;

        public boolean registerChop(long elapsedMs) {
            lastElapsedMs = Math.max(0L, elapsedMs);
            if (finished) {
                return false;
            }
            if (elapsedMs >= CUTTING_BOARD_DURATION_MS) {
                finished = true;
                return false;
            }
            int idx = activeWindowIndex(elapsedMs);
            if (idx < 0) {
                return false;
            }
            hit[idx] = true;
            successes++;
            return true;
        }

        /** Alias for {@link #registerChop(long)} (right/left click or air swing). */
        public boolean registerClick(long elapsedMs) {
            return registerChop(elapsedMs);
        }

        public boolean tick(long elapsedMs) {
            lastElapsedMs = Math.max(0L, elapsedMs);
            if (elapsedMs >= CUTTING_BOARD_DURATION_MS) {
                finished = true;
            }
            return finished;
        }

        public int successes() {
            return successes;
        }

        public int hits() {
            return successes;
        }

        public boolean isFinished() {
            return finished;
        }

        public boolean isFinished(long elapsedMs) {
            tick(elapsedMs);
            return finished;
        }

        public boolean isCompleted(long elapsedMs) {
            return isFinished(elapsedMs);
        }

        public int activeWindowIndex(long elapsedMs) {
            if (elapsedMs < 0L || elapsedMs >= CUTTING_BOARD_DURATION_MS) {
                return -1;
            }
            for (int i = 0; i < CUTTING_BOARD_WINDOW_STARTS_MS.length; i++) {
                long start = CUTTING_BOARD_WINDOW_STARTS_MS[i];
                if (!hit[i] && elapsedMs >= start && elapsedMs < start + CUTTING_BOARD_WINDOW_MS) {
                    return i;
                }
            }
            return -1;
        }

        public int scoreBonus() {
            return cuttingBoardScoreBonus(successes);
        }

        public String renderActionBar(long elapsedMs) {
            return renderCuttingBoardActionBar(elapsedMs, successes);
        }

        public String renderActionBar() {
            return renderCuttingBoardActionBar(lastElapsedMs, successes);
        }
    }

    /** §3.2 stone-oven browning gauge: golden band [0.48,0.72] -> 2, good band -> 1, else 0 (no burn loss). */
    public static final class StoneOvenSession {
        private boolean finished;
        private int successes;
        private long lastElapsedMs;

        public double progress01(long elapsedMs) {
            return progress01For(elapsedMs);
        }

        public static double progress01For(long elapsedMs) {
            return clamp01(Math.max(0L, elapsedMs) / (double) STONE_OVEN_DURATION_MS);
        }

        public static int successesForProgress(double progress) {
            double p = clamp01(progress);
            if (p >= STONE_OVEN_GOLDEN_MIN && p <= STONE_OVEN_GOLDEN_MAX) {
                return 2;
            }
            if ((p >= STONE_OVEN_GOOD_MIN && p < STONE_OVEN_GOLDEN_MIN)
                    || (p > STONE_OVEN_GOLDEN_MAX && p <= STONE_OVEN_GOOD_MAX)) {
                return 1;
            }
            return 0;
        }

        public int successesForElapsed(long elapsedMs) {
            return successesForProgress(progress01(elapsedMs));
        }

        /** Immediate pull-out: completes now with the band successes for the current progress. */
        public int pullOut(long elapsedMs) {
            lastElapsedMs = Math.max(0L, elapsedMs);
            if (!finished) {
                successes = successesForElapsed(elapsedMs);
                finished = true;
            }
            return successes;
        }

        /** Timeout completes with 0 (never burns/loses the dish). */
        public boolean tick(long elapsedMs) {
            lastElapsedMs = Math.max(0L, elapsedMs);
            if (!finished && elapsedMs >= STONE_OVEN_DURATION_MS) {
                successes = 0;
                finished = true;
            }
            return finished;
        }

        public int successes() {
            return finished ? successes : successesForElapsed(lastElapsedMs);
        }

        public boolean isFinished() {
            return finished;
        }

        public boolean isFinished(long elapsedMs) {
            return tick(elapsedMs);
        }

        public boolean isCompleted(long elapsedMs) {
            return isFinished(elapsedMs);
        }

        public boolean inGoldenBand(long elapsedMs) {
            double p = progress01(elapsedMs);
            return p >= STONE_OVEN_GOLDEN_MIN && p <= STONE_OVEN_GOLDEN_MAX;
        }

        public int scoreBonus() {
            return stoneOvenScoreBonus(successes());
        }

        public String renderActionBar(long elapsedMs) {
            return renderStoneOvenActionBar(elapsedMs);
        }

        public String renderActionBar() {
            return renderStoneOvenActionBar(lastElapsedMs);
        }
    }

    /** §3.3 cafe counter: 3 steps [650,2150,3650]ms, 1150ms wide, 5400ms total. */
    public static final class CafeCounterSession {
        private final boolean[] done = new boolean[CAFE_COUNTER_MAX_STEPS];
        private int successes;
        private boolean finished;
        private long lastElapsedMs;

        public boolean registerStep(long elapsedMs) {
            return registerStep(elapsedMs, false);
        }

        /**
         * Registers one cafe step. A pitch flick counts only for the first step
         * (window 0, シェイク); steps 2 and 3 require a right click
         * ({@code fromPitchFlick == false}) and reject flicks without consuming the window.
         */
        public boolean registerStep(long elapsedMs, boolean fromPitchFlick) {
            lastElapsedMs = Math.max(0L, elapsedMs);
            if (finished) {
                return false;
            }
            if (elapsedMs >= CAFE_COUNTER_DURATION_MS) {
                finished = true;
                return false;
            }
            int idx = activeWindowIndex(elapsedMs);
            if (idx < 0) {
                return false;
            }
            if (fromPitchFlick && idx != 0) {
                return false;
            }
            done[idx] = true;
            successes++;
            return true;
        }

        public boolean registerClick(long elapsedMs) {
            return registerStep(elapsedMs);
        }

        public boolean tick(long elapsedMs) {
            lastElapsedMs = Math.max(0L, elapsedMs);
            if (elapsedMs >= CAFE_COUNTER_DURATION_MS) {
                finished = true;
            }
            return finished;
        }

        public int successes() {
            return successes;
        }

        public boolean isFinished() {
            return finished;
        }

        public boolean isFinished(long elapsedMs) {
            tick(elapsedMs);
            return finished;
        }

        public boolean isCompleted(long elapsedMs) {
            return isFinished(elapsedMs);
        }

        public int activeWindowIndex(long elapsedMs) {
            if (elapsedMs < 0L || elapsedMs >= CAFE_COUNTER_DURATION_MS) {
                return -1;
            }
            for (int i = 0; i < CAFE_COUNTER_WINDOW_STARTS_MS.length; i++) {
                long start = CAFE_COUNTER_WINDOW_STARTS_MS[i];
                if (!done[i] && elapsedMs >= start && elapsedMs < start + CAFE_COUNTER_WINDOW_MS) {
                    return i;
                }
            }
            return -1;
        }

        public int scoreBonus() {
            return cafeCounterScoreBonus(successes);
        }

        public String renderActionBar(long elapsedMs) {
            return renderCafeCounterActionBar(elapsedMs, successes);
        }

        public String renderActionBar() {
            return renderCafeCounterActionBar(lastElapsedMs, successes);
        }
    }

    /** §3.4 smoker aging stages and ★3-force rule (pure, wall-clock seconds). */
    public static final class SmokerAgingLogic {
        public static final int DEFAULT_STAGE1_SECONDS = 120;
        public static final int DEFAULT_STAGE2_SECONDS = 240;
        public static final int DEFAULT_STAGE3_SECONDS = 360;

        public enum SmokerStage {
            STAGE_0_AGING,
            STAGE_1_READY,
            STAGE_2_READY,
            STAGE_3_MASTER
        }

        private SmokerAgingLogic() {}

        public static SmokerStage evaluate(long elapsedSec, int stage1Sec, int stage2Sec, int stage3Sec) {
            long e = Math.max(0L, elapsedSec);
            int s1 = Math.max(0, stage1Sec);
            int s2 = Math.max(s1, stage2Sec);
            int s3 = Math.max(s2, stage3Sec);
            if (e >= s3 && s3 > 0) {
                return SmokerStage.STAGE_3_MASTER;
            }
            if (e >= s2 && s2 > 0 && s3 > 0) {
                // s3==0 means master stage disabled-ish; still honour s2 boundary below.
                return SmokerStage.STAGE_2_READY;
            }
            if (e >= s1 && s1 > 0) {
                return SmokerStage.STAGE_1_READY;
            }
            if (s3 <= 0 && e >= s2 && s2 > 0) {
                return SmokerStage.STAGE_2_READY;
            }
            if (s2 <= 0 && s3 <= 0 && e >= s1 && s1 > 0) {
                // Single-boundary configs keep simple monotonic behaviour.
                return SmokerStage.STAGE_1_READY;
            }
            return SmokerStage.STAGE_0_AGING;
        }

        public static SmokerStage evaluate(long elapsedSec) {
            return evaluate(elapsedSec, DEFAULT_STAGE1_SECONDS, DEFAULT_STAGE2_SECONDS, DEFAULT_STAGE3_SECONDS);
        }

        public static int minigameSuccessesForStage(SmokerStage stage) {
            if (stage == null) {
                return 0;
            }
            return switch (stage) {
                case STAGE_0_AGING -> 0;
                case STAGE_1_READY -> 0;
                case STAGE_2_READY -> 2;
                case STAGE_3_MASTER -> 2;
            };
        }

        public static boolean forcesThreeStars(SmokerStage stage) {
            return stage == SmokerStage.STAGE_3_MASTER;
        }

        public static long remainingToNextStageSec(long elapsedSec, int stage1Sec, int stage2Sec, int stage3Sec) {
            long e = Math.max(0L, elapsedSec);
            SmokerStage stage = evaluate(e, stage1Sec, stage2Sec, stage3Sec);
            return switch (stage) {
                case STAGE_0_AGING -> Math.max(0L, (long) Math.max(0, stage1Sec) - e);
                case STAGE_1_READY -> Math.max(0L, (long) Math.max(stage1Sec, stage2Sec) - e);
                case STAGE_2_READY -> Math.max(0L, (long) Math.max(stage2Sec, stage3Sec) - e);
                case STAGE_3_MASTER -> 0L;
            };
        }

        public static long remainingToNextStageSec(SmokerStage stage, long elapsedSec, int stage1Sec, int stage2Sec, int stage3Sec) {
            long e = Math.max(0L, elapsedSec);
            SmokerStage s = stage == null ? evaluate(e, stage1Sec, stage2Sec, stage3Sec) : stage;
            return switch (s) {
                case STAGE_0_AGING -> Math.max(0L, (long) Math.max(0, stage1Sec) - e);
                case STAGE_1_READY -> Math.max(0L, (long) Math.max(stage1Sec, stage2Sec) - e);
                case STAGE_2_READY -> Math.max(0L, (long) Math.max(stage2Sec, stage3Sec) - e);
                case STAGE_3_MASTER -> 0L;
            };
        }

        public static long remainingToNextStageSec(long elapsedSec) {
            return remainingToNextStageSec(elapsedSec, DEFAULT_STAGE1_SECONDS, DEFAULT_STAGE2_SECONDS, DEFAULT_STAGE3_SECONDS);
        }

        public static String formatStatusLabel(SmokerStage stage, long elapsedSec, int stage1Sec, int stage2Sec, int stage3Sec) {
            SmokerStage s = stage == null ? evaluate(elapsedSec, stage1Sec, stage2Sec, stage3Sec) : stage;
            long rem = remainingToNextStageSec(s, elapsedSec, stage1Sec, stage2Sec, stage3Sec);
            return switch (s) {
                case STAGE_0_AGING -> "燻製中… あと " + rem + " 秒で仕上がり";
                case STAGE_1_READY -> "仕上がり！回収可能（あと " + rem + " 秒で★2保証）";
                case STAGE_2_READY -> "★2保証！回収可能（あと " + rem + " 秒で★3確定）";
                case STAGE_3_MASTER -> "★3確定！回収可能";
            };
        }

        public static String formatStatusLabel(long elapsedSec, int stage1Sec, int stage2Sec, int stage3Sec) {
            return formatStatusLabel(evaluate(elapsedSec, stage1Sec, stage2Sec, stage3Sec), elapsedSec, stage1Sec, stage2Sec, stage3Sec);
        }

        public static String formatStatusLabel(SmokerStage stage) {
            return formatStatusLabel(stage, 0L, DEFAULT_STAGE1_SECONDS, DEFAULT_STAGE2_SECONDS, DEFAULT_STAGE3_SECONDS);
        }

        public static String formatStatusLabel(long elapsedSec) {
            return formatStatusLabel(elapsedSec, DEFAULT_STAGE1_SECONDS, DEFAULT_STAGE2_SECONDS, DEFAULT_STAGE3_SECONDS);
        }
    }

    private CookingMinigameEngine() {}

    public static double cauldronCursorAtTick(long tick, double speedPerTick) {
        long safeTick = Math.max(0L, tick);
        double safeSpeed = Math.max(0.0, speedPerTick);
        double raw = (safeTick * safeSpeed) % 2.0;
        double tri = raw <= 1.0 ? raw : 2.0 - raw;
        return clamp01(tri);
    }

    public static double sweetSpotWidth(boolean soulCampfire) {
        return Math.min(0.95, QualityLogic.effectiveMinigameTolerance(CAULDRON_BASE_SWEET_WIDTH, soulCampfire));
    }

    public static boolean isInSweetSpot(double cursor01, boolean soulCampfire) {
        double half = sweetSpotWidth(soulCampfire) / 2.0;
        return Math.abs(clamp01(cursor01) - 0.5) <= half + 1e-9;
    }

    public static int cauldronScoreBonus(int successes) {
        return QualityLogic.minigameScoreBonus(DishStation.CAULDRON, successes);
    }

    public static String renderCauldronActionBar(
            double cursor01, boolean soulCampfire, int hits, int maxHits) {
        double c = clamp01(cursor01);
        int cursorSlot = Math.min(CAULDRON_BAR_SLOTS - 1, (int) Math.floor(c * CAULDRON_BAR_SLOTS));
        StringBuilder bar = new StringBuilder(CAULDRON_BAR_SLOTS);
        for (int i = 0; i < CAULDRON_BAR_SLOTS; i++) {
            if (i == cursorSlot) {
                bar.append('▲');
            } else {
                double slotCenter = (i + 0.5) / CAULDRON_BAR_SLOTS;
                bar.append(isInSweetSpot(slotCenter, soulCampfire) ? '■' : '□');
            }
        }
        String soulTag = soulCampfire ? " [魂火+25%]" : "";
        return "火加減 [" + bar + "] 右クリックで調節 (" + hits + "/" + maxHits + ")" + soulTag;
    }

    public static long skilletWindowDurationMs(boolean soulCampfire) {
        return Math.round(QualityLogic.effectiveMinigameTolerance(SKILLET_BASE_WINDOW_MS, soulCampfire));
    }

    public static long[] skilletWindowStartsMs() {
        return SKILLET_WINDOW_STARTS_MS.clone();
    }

    public static boolean isUpwardPitchFlick(float prevPitch, float currPitch) {
        if (!Float.isFinite(prevPitch) || !Float.isFinite(currPitch)) {
            return false;
        }
        return (prevPitch - currPitch) >= PITCH_UP_THRESHOLD_DEG;
    }

    public static int skilletScoreBonus(int successes) {
        return QualityLogic.minigameScoreBonus(DishStation.SKILLET, successes);
    }

    public static AirbornePose airborneArc(double progress01) {
        return airborneArc(progress01, DEFAULT_TOSS_PEAK_HEIGHT);
    }

    public static AirbornePose airborneArc(double progress01, double peakHeight) {
        double p = clamp01(progress01);
        double safePeak = Math.max(0.0, peakHeight);
        double yOffset = 4.0 * safePeak * p * (1.0 - p);
        double rotationRad = 2.0 * Math.PI * p;
        return new AirbornePose(yOffset, rotationRad);
    }

    public static String renderSkilletActionBar(
            int activeWindowIndex, int successes, int totalTosses, boolean soulCampfire) {
        String soulTag = soulCampfire ? " [魂火+25%]" : "";
        if (activeWindowIndex >= 0) {
            return "鍋振り [◎ 今だ！視点を上に振れ！(or 右クリック)] (" + successes + "/" + totalTosses + ")" + soulTag;
        }
        return "鍋振り [□□□□□□□□□] 焼き中…合図を待とう (" + successes + "/" + totalTosses + ")" + soulTag;
    }

    // ---- B-185 v2 static helpers / renderers ----

    public static long[] cuttingBoardWindowStartsMs() {
        return CUTTING_BOARD_WINDOW_STARTS_MS.clone();
    }

    public static int cuttingBoardScoreBonus(int successes) {
        return QualityLogic.minigameScoreBonus(DishStation.CUTTING_BOARD, successes);
    }

    public static String renderCuttingBoardActionBar(long elapsedMs, int successes) {
        int active = -1;
        if (elapsedMs >= 0L && elapsedMs < CUTTING_BOARD_DURATION_MS) {
            for (int i = 0; i < CUTTING_BOARD_WINDOW_STARTS_MS.length; i++) {
                long start = CUTTING_BOARD_WINDOW_STARTS_MS[i];
                if (elapsedMs >= start && elapsedMs < start + CUTTING_BOARD_WINDOW_MS) {
                    active = i;
                    break;
                }
            }
        }
        return renderCuttingBoardActionBar(active, successes, CUTTING_BOARD_MAX_STEPS);
    }

    public static String renderCuttingBoardActionBar(int activeWindowIndex, int successes, int totalSteps) {
        int total = Math.max(1, totalSteps);
        if (activeWindowIndex >= 0 && activeWindowIndex < total) {
            return "リズム切り [◎ 今だ！右クリックで刻め！] (" + successes + "/" + total + ")";
        }
        return "リズム切り [□□□] 合図を待とう… (" + successes + "/" + total + ")";
    }

    public static double stoneOvenProgress01(long elapsedMs) {
        return StoneOvenSession.progress01For(elapsedMs);
    }

    public static int stoneOvenScoreBonus(int successes) {
        return QualityLogic.minigameScoreBonus(DishStation.STONE_OVEN, successes);
    }

    public static String renderStoneOvenActionBar(long elapsedMs) {
        return renderStoneOvenActionBar(stoneOvenProgress01(elapsedMs));
    }

    public static String renderStoneOvenActionBar(double progress01) {
        double p = clamp01(progress01);
        int slots = 9;
        int cursorSlot = Math.min(slots - 1, (int) Math.floor(p * slots));
        StringBuilder bar = new StringBuilder(slots);
        for (int i = 0; i < slots; i++) {
            double slotCenter = (i + 0.5) / slots;
            if (i == cursorSlot) {
                bar.append('▲');
            } else if (StoneOvenSession.successesForProgress(slotCenter) == 2) {
                bar.append('■');
            } else if (StoneOvenSession.successesForProgress(slotCenter) == 1) {
                bar.append('▣');
            } else {
                bar.append('□');
            }
        }
        int succ = StoneOvenSession.successesForProgress(p);
        String tag = succ == 2 ? " ■こんがり帯" : (succ == 1 ? " ▣グッド帯" : "");
        return "石窯焼き色 [" + bar + "] 右クリックで取り出す" + tag;
    }

    public static long[] cafeCounterWindowStartsMs() {
        return CAFE_COUNTER_WINDOW_STARTS_MS.clone();
    }

    public static int cafeCounterScoreBonus(int successes) {
        return QualityLogic.minigameScoreBonus(DishStation.CAFE_COUNTER, successes);
    }

    public static String renderCafeCounterActionBar(long elapsedMs, int successes) {
        int active = -1;
        if (elapsedMs >= 0L && elapsedMs < CAFE_COUNTER_DURATION_MS) {
            for (int i = 0; i < CAFE_COUNTER_WINDOW_STARTS_MS.length; i++) {
                long start = CAFE_COUNTER_WINDOW_STARTS_MS[i];
                if (elapsedMs >= start && elapsedMs < start + CAFE_COUNTER_WINDOW_MS) {
                    active = i;
                    break;
                }
            }
        }
        return renderCafeCounterActionBar(active, successes, CAFE_COUNTER_MAX_STEPS);
    }

    public static String renderCafeCounterActionBar(int activeWindowIndex, int successes, int totalSteps) {
        int total = Math.max(1, totalSteps);
        if (activeWindowIndex >= 0 && activeWindowIndex < total) {
            String label = (activeWindowIndex >= 0 && activeWindowIndex < CAFE_COUNTER_STEP_LABELS.length)
                    ? CAFE_COUNTER_STEP_LABELS[activeWindowIndex] : "ステップ！";
            return "盛り付け [◎ " + label + "] 右クリック！ (" + successes + "/" + total + ")";
        }
        return "盛り付け [□□□] 合図を待とう… (" + successes + "/" + total + ")";
    }

    private static double clamp01(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }
}
