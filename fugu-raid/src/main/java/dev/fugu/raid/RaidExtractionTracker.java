package dev.fugu.raid;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure-Java monotonic-clock per-player extraction channel tracker
 * (default 5s within radius 3.0m and |dy| <= 2.5).
 */
public final class RaidExtractionTracker {
    public static final double DEFAULT_MAX_DELTA_Y = 2.5;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    public enum Status {
        IDLE,
        IN_PROGRESS,
        INTERRUPTED,
        COMPLETED
    }

    public record Update(
            Status status,
            RaidExtractPoint point,
            int elapsedSeconds,
            int remainingSeconds,
            long remainingNanos) {
        public Update(Status status, RaidExtractPoint point, int elapsedSeconds, int remainingSeconds) {
            this(status, point, elapsedSeconds, remainingSeconds, remainingSeconds * NANOS_PER_SECOND);
        }
    }

    public record ActiveProgress(RaidExtractPoint point, int remainingMs, int totalMs) {}

    private record Progress(
            RaidExtractPoint point, long startedNanos, long deadlineNanos, long requiredNanos) {}

    private final int primarySeconds;
    private final long primaryNanos;
    private final int secondarySeconds;
    private final long secondaryNanos;
    private final double primaryRadiusSquared;
    private final double secondaryRadiusSquared;
    private final double maxDeltaY;
    private final Map<UUID, Progress> progressByPlayer = new HashMap<>();

    public RaidExtractionTracker(int requiredSeconds, double radius) {
        this(requiredSeconds, requiredSeconds, radius, radius, DEFAULT_MAX_DELTA_Y);
    }

    public RaidExtractionTracker(int requiredSeconds, double radius, double maxDeltaY) {
        this(requiredSeconds, requiredSeconds, radius, radius, maxDeltaY);
    }

    public RaidExtractionTracker(
            int primarySeconds,
            int secondarySeconds,
            double primaryRadius,
            double secondaryRadius,
            double maxDeltaY) {
        if (primarySeconds < 1 || secondarySeconds < 1) {
            throw new IllegalArgumentException("extract seconds must be >= 1");
        }
        if (Double.isNaN(primaryRadius)
                || Double.isInfinite(primaryRadius)
                || primaryRadius <= 0.0
                || Double.isNaN(secondaryRadius)
                || Double.isInfinite(secondaryRadius)
                || secondaryRadius <= 0.0) {
            throw new IllegalArgumentException("radius must be > 0");
        }
        if (Double.isNaN(maxDeltaY) || Double.isInfinite(maxDeltaY) || maxDeltaY < 0.0) {
            throw new IllegalArgumentException("maxDeltaY must be >= 0");
        }
        this.primarySeconds = primarySeconds;
        this.primaryNanos = primarySeconds * NANOS_PER_SECOND;
        this.secondarySeconds = secondarySeconds;
        this.secondaryNanos = secondarySeconds * NANOS_PER_SECOND;
        this.primaryRadiusSquared = primaryRadius * primaryRadius;
        this.secondaryRadiusSquared = secondaryRadius * secondaryRadius;
        this.maxDeltaY = maxDeltaY;
    }

    public Update update(
            UUID playerId,
            double playerX,
            double playerY,
            double playerZ,
            List<RaidExtractPoint> points) {
        return update(playerId, -1, playerX, playerY, playerZ, System.nanoTime(), points);
    }

    public Update update(
            UUID playerId,
            double playerX,
            double playerY,
            double playerZ,
            long nowNanos,
            List<RaidExtractPoint> points) {
        return update(playerId, -1, playerX, playerY, playerZ, nowNanos, points);
    }

    public synchronized Update update(
            UUID playerId,
            int playerFloor,
            double playerX,
            double playerY,
            double playerZ,
            long nowNanos,
            List<RaidExtractPoint> points) {
        Objects.requireNonNull(playerId, "playerId");
        RaidExtractPoint matched = findMatch(playerFloor, playerX, playerY, playerZ, points);
        Progress previous = progressByPlayer.get(playerId);

        if (matched == null) {
            if (previous != null) {
                progressByPlayer.remove(playerId);
                return new Update(Status.INTERRUPTED, previous.point(), 0, 0, 0L);
            }
            return new Update(Status.IDLE, null, 0, 0, 0L);
        }

        if (previous == null || !previous.point().id().equals(matched.id())) {
            int reqSec = matched.isSecondary() ? secondarySeconds : primarySeconds;
            long reqNanos = matched.isSecondary() ? secondaryNanos : primaryNanos;
            long deadline = nowNanos + reqNanos;
            progressByPlayer.put(playerId, new Progress(matched, nowNanos, deadline, reqNanos));
            return new Update(Status.IN_PROGRESS, matched, 0, reqSec, reqNanos);
        }

        long reqNanos = previous.requiredNanos();
        int reqSec = matched.isSecondary() ? secondarySeconds : primarySeconds;
        long elapsedNanos = Math.max(0L, nowNanos - previous.startedNanos());
        if (nowNanos >= previous.deadlineNanos() || elapsedNanos >= reqNanos) {
            progressByPlayer.remove(playerId);
            return new Update(Status.COMPLETED, matched, reqSec, 0, 0L);
        }
        long remainingNanos = previous.deadlineNanos() - nowNanos;
        int elapsedSec = (int) (elapsedNanos / NANOS_PER_SECOND);
        int remainingSec =
                (int) Math.max(1L, (remainingNanos + NANOS_PER_SECOND - 1L) / NANOS_PER_SECOND);
        return new Update(Status.IN_PROGRESS, matched, elapsedSec, remainingSec, remainingNanos);
    }

    public synchronized boolean isInProgress(UUID playerId) {
        return playerId != null && progressByPlayer.containsKey(playerId);
    }

    public synchronized RaidExtractPoint activePoint(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        Progress progress = progressByPlayer.get(playerId);
        return progress == null ? null : progress.point();
    }

    public synchronized ActiveProgress activeProgress(UUID playerId, long nowNanos) {
        if (playerId == null) {
            return null;
        }
        Progress progress = progressByPlayer.get(playerId);
        if (progress == null) {
            return null;
        }
        long remNanos = Math.max(0L, progress.deadlineNanos() - nowNanos);
        int remMs = (int) Math.min(Integer.MAX_VALUE, remNanos / 1_000_000L);
        int totalMs = (int) Math.min(Integer.MAX_VALUE, progress.requiredNanos() / 1_000_000L);
        return new ActiveProgress(progress.point(), remMs, totalMs);
    }

    public synchronized boolean isWithinZone(
            int playerFloor,
            double playerX,
            double playerY,
            double playerZ,
            List<RaidExtractPoint> points) {
        return findMatch(playerFloor, playerX, playerY, playerZ, points) != null;
    }

    public synchronized int elapsedSeconds(UUID playerId) {
        return elapsedSeconds(playerId, System.nanoTime());
    }

    public synchronized int elapsedSeconds(UUID playerId, long nowNanos) {
        if (playerId == null) {
            return 0;
        }
        Progress progress = progressByPlayer.get(playerId);
        if (progress == null) {
            return 0;
        }
        int cap = progress.point().isSecondary() ? secondarySeconds : primarySeconds;
        long elapsedNanos = Math.max(0L, nowNanos - progress.startedNanos());
        return (int) Math.min(cap, elapsedNanos / NANOS_PER_SECOND);
    }

    /** Cancels active progress for {@code playerId}; returns true if progress was active. */
    public synchronized boolean reset(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        return progressByPlayer.remove(playerId) != null;
    }

    public synchronized void clear() {
        progressByPlayer.clear();
    }

    private RaidExtractPoint findMatch(
            int playerFloor,
            double playerX,
            double playerY,
            double playerZ,
            List<RaidExtractPoint> points) {
        if (points == null || points.isEmpty()) {
            return null;
        }
        RaidExtractPoint best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (RaidExtractPoint point : points) {
            if (point == null) {
                continue;
            }
            if (playerFloor >= 0 && point.floor() != playerFloor) {
                continue;
            }
            double dy = Math.abs(playerY - point.centerY());
            if (dy > maxDeltaY) {
                continue;
            }
            double dx = playerX - point.centerX();
            double dz = playerZ - point.centerZ();
            double horizDistSq = dx * dx + dz * dz;
            double limitSq = point.isSecondary() ? secondaryRadiusSquared : primaryRadiusSquared;
            if (horizDistSq <= limitSq) {
                double totalDistSq = horizDistSq + dy * dy;
                if (totalDistSq < bestDistSq) {
                    bestDistSq = totalDistSq;
                    best = point;
                }
            }
        }
        return best;
    }
}
