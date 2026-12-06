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

    private static double clamp01(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }
}
