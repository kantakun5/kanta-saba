package dev.fugu.proposal.bridge;

/** Shared single-flight / cooldown gate for manual and scheduled Jev pulls. */
final class PullGate {
    enum Decision {
        STARTED,
        BUSY,
        COOLDOWN
    }

    record Result(Decision decision, long retryAfterMs) {
        static Result started() {
            return new Result(Decision.STARTED, 0L);
        }

        static Result busy() {
            return new Result(Decision.BUSY, 0L);
        }

        static Result cooldown(long retryAfterMs) {
            return new Result(Decision.COOLDOWN, Math.max(0L, retryAfterMs));
        }
    }

    private boolean busy;
    private long lastStartedMs;

    synchronized Result tryBegin(long nowMs, long cooldownMs, long minGapMs) {
        if (busy) {
            return Result.busy();
        }
        long wait = Math.max(0L, Math.max(cooldownMs, minGapMs));
        if (lastStartedMs > 0 && nowMs - lastStartedMs < wait) {
            return Result.cooldown(wait - (nowMs - lastStartedMs));
        }
        busy = true;
        lastStartedMs = nowMs;
        return Result.started();
    }

    synchronized void end() {
        busy = false;
    }

    synchronized long lastStartedMs() {
        return lastStartedMs;
    }
}
