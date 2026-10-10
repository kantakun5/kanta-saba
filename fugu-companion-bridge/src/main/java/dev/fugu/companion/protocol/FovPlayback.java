package dev.fugu.companion.protocol;

/** Tick timeline for a FOV signal. Returns 1.0 after the fade-out without a further message. */
public final class FovPlayback {
    private FovS2C message;
    private double startTick;
    private double origin = 1.0d;
    private boolean active;

    public void accept(FovS2C raw, double tick, boolean fovEffect, boolean reduceMotion) {
        if (!fovEffect || raw == null) {
            return;
        }
        double current = multiplierAt(tick, true, reduceMotion);
        this.message = raw;
        this.startTick = tick;
        this.origin = current;
        this.active = true;
    }

    public void clear() {
        message = null;
        active = false;
        origin = 1.0d;
        startTick = 0;
    }

    public double multiplierAt(double tick, boolean fovEffect, boolean reduceMotion) {
        if (!active || message == null || !fovEffect) {
            return 1.0d;
        }
        int fadeIn = message.fadeInTicks();
        int hold = message.holdTicks();
        int fadeOut = message.fadeOutTicks();
        double target = message.multiplier();
        if (reduceMotion) {
            target = 1.0d + (target - 1.0d) * 0.5d;
            fadeIn *= 2;
            fadeOut *= 2;
        }
        if (message.reset()) {
            target = 1.0d;
            fadeIn = 0;
            hold = 0;
        }
        double elapsed = tick - startTick;
        if (elapsed < 0) {
            elapsed = 0;
        }
        if (fadeIn > 0 && elapsed < fadeIn) {
            return lerp(origin, target, smooth(elapsed / fadeIn));
        }
        double afterIn = elapsed - fadeIn;
        if (afterIn < hold) {
            return target;
        }
        double afterHold = afterIn - hold;
        if (fadeOut <= 0 || afterHold >= fadeOut) {
            return 1.0d;
        }
        double fadeFrom = message.reset() ? origin : target;
        return lerp(fadeFrom, 1.0d, smooth(afterHold / fadeOut));
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static double smooth(double t) {
        if (t <= 0) {
            return 0;
        }
        if (t >= 1) {
            return 1;
        }
        return t * t * (3.0d - 2.0d * t);
    }
}
