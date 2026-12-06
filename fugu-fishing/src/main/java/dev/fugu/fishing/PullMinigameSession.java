package dev.fugu.fishing;

import java.util.Locale;
import java.util.Objects;
import java.util.random.RandomGenerator;

/**
 * Pure deterministic state machine for the 15-cell ActionBar pull minigame.
 */
public final class PullMinigameSession {
    public static final int GAUGE_CELLS = 15;
    public static final int ZONE_WIDTH_RARE = 4;
    public static final int ZONE_WIDTH_HIGH = 3;
    public static final long HIT_DEBOUNCE_MS = 150L;
    public static final double BONUS_MIN_FRACTION = 0.15;
    public static final double BONUS_MAX_FRACTION = 0.35;

    public enum HitOutcome {
        HIT,
        MISS,
        DEBOUNCED,
        SUCCEEDED,
        TIMED_OUT
    }

    private final FishRarity rarity;
    private final int zoneWidth;
    private final int hitsRequired;
    private final long durationMs;
    private final long startedAtMs;
    private final long expiresAtMs;
    private final RandomGenerator rng;

    private int cursor = 0;
    private int direction = 1;
    private int zoneStart;
    private int hits = 0;
    private long lastAttemptMs = Long.MIN_VALUE / 4;
    private boolean finished = false;
    private boolean succeeded = false;
    private double sizeBonusFraction = 0.0;

    public PullMinigameSession(
            FishRarity rarity,
            int hitsRequired,
            double durationSec,
            long startedAtMs,
            RandomGenerator rng) {
        this.rarity = Objects.requireNonNull(rarity, "rarity");
        this.zoneWidth = rarity == FishRarity.RARE ? ZONE_WIDTH_RARE : ZONE_WIDTH_HIGH;
        this.hitsRequired = Math.max(1, hitsRequired);
        this.durationMs = Math.max(1000L, Math.round(durationSec * 1000.0));
        this.startedAtMs = startedAtMs;
        this.expiresAtMs = startedAtMs + this.durationMs;
        this.rng = Objects.requireNonNull(rng, "rng");
        this.zoneStart = pickZoneStart(-1);
    }

    public static int zoneWidthFor(FishRarity rarity) {
        return rarity == FishRarity.RARE ? ZONE_WIDTH_RARE : ZONE_WIDTH_HIGH;
    }

    public int cursor() {
        return cursor;
    }

    public int zoneStart() {
        return zoneStart;
    }

    public int zoneWidth() {
        return zoneWidth;
    }

    public int hits() {
        return hits;
    }

    public int hitsRequired() {
        return hitsRequired;
    }

    public boolean isFinished() {
        return finished;
    }

    public boolean isSucceeded() {
        return succeeded;
    }

    public double sizeBonusFraction() {
        return sizeBonusFraction;
    }

    public long expiresAtMs() {
        return expiresAtMs;
    }

    public boolean isCursorInZone() {
        return cursor >= zoneStart && cursor < zoneStart + zoneWidth;
    }

    public boolean isTimedOut(long nowMs) {
        return !finished && nowMs >= expiresAtMs;
    }

    public void advanceTick() {
        if (finished) {
            return;
        }
        cursor += direction;
        if (cursor >= GAUGE_CELLS - 1) {
            cursor = GAUGE_CELLS - 1;
            direction = -1;
        } else if (cursor <= 0) {
            cursor = 0;
            direction = 1;
        }
    }

    public HitOutcome attemptHit(long nowMs) {
        if (finished) {
            return succeeded ? HitOutcome.SUCCEEDED : HitOutcome.TIMED_OUT;
        }
        if (nowMs >= expiresAtMs) {
            finished = true;
            succeeded = false;
            return HitOutcome.TIMED_OUT;
        }
        if (nowMs - lastAttemptMs < HIT_DEBOUNCE_MS) {
            return HitOutcome.DEBOUNCED;
        }
        lastAttemptMs = nowMs;
        if (!isCursorInZone()) {
            return HitOutcome.MISS;
        }
        hits++;
        if (hits >= hitsRequired) {
            finished = true;
            succeeded = true;
            sizeBonusFraction =
                    BONUS_MIN_FRACTION + rng.nextDouble() * (BONUS_MAX_FRACTION - BONUS_MIN_FRACTION);
            return HitOutcome.SUCCEEDED;
        }
        zoneStart = pickZoneStart(zoneStart);
        return HitOutcome.HIT;
    }

    public void expire() {
        if (!finished) {
            finished = true;
            succeeded = false;
        }
    }

    public String renderActionBarGauge(long nowMs) {
        StringBuilder sb = new StringBuilder(96);
        sb.append(rarity.colorCode()).append("◆ 引き上げ! §7[");
        for (int i = 0; i < GAUGE_CELLS; i++) {
            boolean inZone = i >= zoneStart && i < zoneStart + zoneWidth;
            if (i == cursor) {
                sb.append(inZone ? "§e◆" : "§f◆");
            } else if (inZone) {
                sb.append("§a■");
            } else {
                sb.append("§8▪");
            }
        }
        double remSec = Math.max(0.0, (expiresAtMs - nowMs) / 1000.0);
        sb.append("§7] §f").append(hits).append('/').append(hitsRequired);
        sb.append(String.format(Locale.ROOT, " §7(%.1fs)", remSec));
        return sb.toString();
    }

    private int pickZoneStart(int avoidStart) {
        int minStart = 2;
        int maxStart = Math.max(minStart, GAUGE_CELLS - zoneWidth - 2);
        int span = maxStart - minStart + 1;
        if (span <= 1) {
            return minStart;
        }
        int picked = minStart + rng.nextInt(span);
        if (picked == avoidStart) {
            picked = minStart + ((picked - minStart + 1) % span);
        }
        return picked;
    }
}
