package dev.fugu.companion.client.forge;

import dev.fugu.companion.client.forge.ForgeSnapshot.ForgeSequence;

/**
 * Pure-Java deterministic 60fps evaluator for both:
 * 1) the AION 2-style single tug-of-war bar (0 = collapse/red <-> 100 = success/emerald-gold), and
 * 2) the synchronized 3D anvil hammering pose (used by the Forge Mixin & screen stage preview).
 */
public final class ForgeTugAnimator {
    public static final int[] DEFAULT_STRIKE_TIMES_MS = {420, 1020, 1620, 2240, 3250};
    public static final int DEFAULT_DURATION_MS = 3800;

    private ForgeTugAnimator() {}

    public record TugFrame(
            float tugValue,
            int completedStrikes,
            int totalStrikes,
            float strikeFlash,
            boolean inFinalCharge,
            float finalChargeProgress,
            float dangerIntensity,
            float triumphIntensity,
            float shakePx,
            float hammerAngleDeg,
            float mergeProgress,
            boolean finished) {}

    /**
     * 3D skeletal pose offsets in radians for the player hammering at the anvil.
     * Applied only when no combat motion is active.
     */
    public record HammerPose(
            boolean active,
            float rightArmXRot,
            float rightArmYRot,
            float rightArmZRot,
            float leftArmXRot,
            float leftArmYRot,
            float bodyXRot,
            float headXRot,
            float hammerGlow,
            float blendWeight) {
        public static final HammerPose INACTIVE =
                new HammerPose(false, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
    }

    public static TugFrame evaluateTug(ForgeSequence seq, long elapsedMs, boolean reduceMotion) {
        if (seq == null) {
            return new TugFrame(50f, 0, 5, 0f, false, 0f, 0f, 0f, 0f, 18f, 0f, false);
        }
        int totalMs = Math.max(1000, seq.totalDurationMs());
        int[] strikes = seq.strikeTimesCopy();
        if (strikes.length == 0) {
            strikes = DEFAULT_STRIKE_TIMES_MS;
        }
        int[] rawTugs = seq.tugPositionsCopy();
        int[] tugs;
        if (rawTugs.length >= strikes.length + 1) {
            tugs = rawTugs;
        } else {
            int endVal = seq.isWin() ? 100 : 0;
            tugs = new int[strikes.length + 1];
            for (int i = 0; i < strikes.length; i++) {
                if (i < rawTugs.length) {
                    tugs[i] = rawTugs[i];
                } else {
                    float f = (float) i / Math.max(1, strikes.length);
                    tugs[i] = Math.round(50f + (endVal - 50f) * f * 0.6f);
                }
            }
            tugs[strikes.length] = endVal;
        }
        long clampedElapsed = Math.max(0L, Math.min(totalMs, elapsedMs));
        boolean finished = clampedElapsed >= totalMs;

        int completed = 0;
        for (int s : strikes) {
            if (clampedElapsed >= s) {
                completed++;
            }
        }

        // Piece-wise tug interpolation with crisp hit surge + tug-of-war struggle oscillation
        float tugValue;
        if (completed == 0) {
            float preFrac = strikes[0] > 0 ? (float) clampedElapsed / strikes[0] : 0f;
            float wobble = reduceMotion ? 0f : (float) Math.sin(preFrac * Math.PI * 3.0) * 3.0f;
            tugValue = clamp(tugs[0] + wobble, 0f, 100f);
        } else if (completed >= strikes.length) {
            int prevPos = tugs[strikes.length - 1];
            int finalPos = tugs[strikes.length];
            long sinceFinal = clampedElapsed - strikes[strikes.length - 1];
            float surge = easeOutBack(Math.min(1f, sinceFinal / 240f));
            tugValue = clamp(prevPos + (finalPos - prevPos) * surge, 0f, 100f);
        } else {
            int prevStrikeMs = strikes[completed - 1];
            int nextStrikeMs = strikes[completed];
            int fromVal = tugs[completed - 1];
            int targetVal = tugs[completed];
            long dt = clampedElapsed - prevStrikeMs;
            int span = Math.max(120, nextStrikeMs - prevStrikeMs);
            float impactFrac = Math.min(1f, dt / 190f);
            float base = fromVal + (targetVal - fromVal) * easeOutCubic(impactFrac);
            // Live struggle between strikes: bar visibly strains back & forth like AION 2
            float postImpact = Math.max(0f, (float) (dt - 190L) / Math.max(1, span - 190));
            float amp = (completed == strikes.length - 1) ? 5.2f : 3.4f;
            float freq = (completed == strikes.length - 1) ? 17.0f : 11.0f;
            float struggle = reduceMotion ? 0f : (float) Math.sin(postImpact * Math.PI * freq * 0.45f) * amp * postImpact;
            tugValue = clamp(base + struggle, 2f, 98f);
        }

        // Compute flash, shake, and hammer angle around nearest strike
        float strikeFlash = 0f;
        for (int s : strikes) {
            long dt = clampedElapsed - s;
            if (dt >= 0L && dt <= 220L) {
                strikeFlash = Math.max(strikeFlash, 1f - (dt / 220f));
            }
        }

        boolean inFinalCharge =
                strikes.length >= 2
                        && clampedElapsed >= strikes[strikes.length - 2] + 220L
                        && clampedElapsed < strikes[strikes.length - 1];
        float finalChargeProgress = 0f;
        if (inFinalCharge) {
            long chargeStart = strikes[strikes.length - 2] + 220L;
            long chargeSpan = Math.max(1L, strikes[strikes.length - 1] - chargeStart);
            finalChargeProgress = clamp((float) (clampedElapsed - chargeStart) / chargeSpan, 0f, 1f);
        }

        float dangerIntensity = tugValue < 32f ? clamp((32f - tugValue) / 32f, 0f, 1f) : 0f;
        float triumphIntensity = tugValue > 72f ? clamp((tugValue - 72f) / 28f, 0f, 1f) : 0f;

        float shakePx = 0f;
        if (!reduceMotion) {
            if (strikeFlash > 0f) {
                float mag = (completed >= strikes.length) ? 4.5f : 2.6f;
                shakePx = (float) Math.sin(clampedElapsed * 0.14) * mag * strikeFlash;
            } else if (inFinalCharge) {
                shakePx = (float) Math.sin(clampedElapsed * 0.09) * 1.4f * finalChargeProgress;
            }
        }

        float hammerAngleDeg = compute2DHammerAngleDeg(clampedElapsed, strikes, finished, reduceMotion);
        float mergeProgress = clamp((float) clampedElapsed / Math.max(1, strikes[strikes.length - 1]), 0f, 1f);

        return new TugFrame(
                tugValue,
                completed,
                strikes.length,
                strikeFlash,
                inFinalCharge,
                finalChargeProgress,
                dangerIntensity,
                triumphIntensity,
                shakePx,
                hammerAngleDeg,
                mergeProgress,
                finished);
    }

    public static HammerPose evaluateHammerPose(
            long elapsedMs, int durationMs, int[] strikeTimesMs, String outcome, boolean reduceMotion) {
        int totalMs = Math.max(1000, durationMs);
        if (elapsedMs < 0L || elapsedMs > totalMs + 850L) {
            return HammerPose.INACTIVE;
        }
        int[] strikes =
                (strikeTimesMs == null || strikeTimesMs.length == 0)
                        ? DEFAULT_STRIKE_TIMES_MS
                        : strikeTimesMs;

        // Smooth fade-in (150ms) and fade-out after finish (450ms)
        float blend;
        if (elapsedMs < 150L) {
            blend = clamp(elapsedMs / 150f, 0f, 1f);
        } else if (elapsedMs > totalMs) {
            blend = clamp(1f - (elapsedMs - totalMs) / 450f, 0f, 1f);
        } else {
            blend = 1f;
        }
        if (blend <= 0.001f) {
            return HammerPose.INACTIVE;
        }

        // Determine strike phase: windup before strike -> explosive downswing -> follow-through
        float swing = 0f; // 0 = ready mid, -1 = high windup overhead, +1 = anvil impact
        float glow = 0.25f;
        int lastStrike = strikes[strikes.length - 1];
        if (elapsedMs > lastStrike + 180L) {
            // Post-final-strike celebration / recoil hold
            boolean win =
                    ForgeSnapshot.OUTCOME_GREAT_SUCCESS.equals(outcome)
                            || ForgeSnapshot.OUTCOME_SUCCESS.equals(outcome);
            float postFrac = clamp((elapsedMs - (lastStrike + 180L)) / 360f, 0f, 1f);
            if (win) {
                // Triumphant hammer raise!
                swing = -0.85f * easeOutCubic(postFrac);
                glow = ForgeSnapshot.OUTCOME_GREAT_SUCCESS.equals(outcome) ? 1.0f : 0.7f;
            } else {
                // Defeated slump over anvil
                swing = 0.55f * easeOutCubic(postFrac);
                glow = 0.1f;
            }
        } else {
            for (int i = 0; i < strikes.length; i++) {
                int s = strikes[i];
                boolean isFinal = (i == strikes.length - 1);
                int windupMs = isFinal ? 720 : 320;
                int impactMs = 95;
                int recoverMs = 170;
                if (elapsedMs >= s - windupMs && elapsedMs < s) {
                    float f = (float) (elapsedMs - (s - windupMs)) / windupMs;
                    float peak = isFinal ? -1.18f : -0.92f;
                    swing = peak * easeInOutQuad(f);
                    glow = isFinal ? (0.35f + 0.65f * f) : (0.25f + 0.35f * f);
                    break;
                } else if (elapsedMs >= s && elapsedMs < s + impactMs) {
                    float f = (float) (elapsedMs - s) / impactMs;
                    float start = isFinal ? -1.18f : -0.92f;
                    float end = isFinal ? 1.08f : 0.90f;
                    swing = start + (end - start) * easeOutCubic(f);
                    glow = 1.0f;
                    break;
                } else if (elapsedMs >= s + impactMs && elapsedMs < s + impactMs + recoverMs) {
                    float f = (float) (elapsedMs - (s + impactMs)) / recoverMs;
                    float from = isFinal ? 1.08f : 0.90f;
                    swing = from * (1f - easeOutCubic(f));
                    glow = 0.45f * (1f - f) + 0.25f;
                    break;
                }
            }
        }

        float scale = reduceMotion ? 0.55f : 1.0f;
        float sScaled = swing * scale;
        // Right arm: clear outward smithing swing (never tucked behind head)
        float rightArmX = -1.08f + sScaled * 0.78f;
        float rightArmY = -0.22f + Math.max(0f, sScaled) * 0.14f;
        float rightArmZ = 0.22f - Math.min(0f, sScaled) * 0.14f;
        // Left arm: holds tongs/workpiece steady over anvil
        float leftArmX = -0.82f + Math.max(0f, sScaled) * 0.10f;
        float leftArmY = 0.32f;
        // Body leans back slightly during windup, drives forward on impact
        float bodyX = 0.12f + sScaled * 0.18f;
        // Head looks down toward anvil surface
        float headX = 0.36f + sScaled * 0.08f;

        return new HammerPose(
                true, rightArmX, rightArmY, rightArmZ, leftArmX, leftArmY, bodyX, headX, glow, blend);
    }

    private static float compute2DHammerAngleDeg(
            long elapsedMs, int[] strikes, boolean finished, boolean reduceMotion) {
        // Pivot sits to the RIGHT of the anvil with the hammer head pointing up at (0, -30).
        // In MC 2D screen coords (+X right, +Y down), positive angles rotate back-right (windup)
        // and negative angles rotate left-down onto the anvil (strike impact).
        if (finished) {
            return 12f;
        }
        float motionScale = reduceMotion ? 0.30f : 1.0f;
        float rest = 18f;
        float raw = rest;
        for (int i = 0; i < strikes.length; i++) {
            int s = strikes[i];
            boolean isFinal = (i == strikes.length - 1);
            int windupMs = isFinal ? 720 : 300;
            if (elapsedMs >= s - windupMs && elapsedMs < s) {
                float f = (float) (elapsedMs - (s - windupMs)) / windupMs;
                raw = rest + (isFinal ? 54f : 38f) * easeInOutQuad(f);
                break;
            }
            if (elapsedMs >= s && elapsedMs < s + 110) {
                float f = (float) (elapsedMs - s) / 110f;
                float from = isFinal ? 72f : 56f;
                float impact = isFinal ? -56f : -46f;
                raw = from + (impact - from) * easeOutCubic(f);
                break;
            }
            if (elapsedMs >= s + 110 && elapsedMs < s + 260) {
                float f = (float) (elapsedMs - (s + 110)) / 150f;
                float impact = isFinal ? -56f : -46f;
                raw = impact + (rest - impact) * easeOutCubic(f);
                break;
            }
        }
        return rest + (raw - rest) * motionScale;
    }

    private static float easeOutCubic(float t) {
        float u = 1f - clamp(t, 0f, 1f);
        return 1f - u * u * u;
    }

    private static float easeInOutQuad(float t) {
        float x = clamp(t, 0f, 1f);
        return x < 0.5f ? 2f * x * x : 1f - (-2f * x + 2f) * (-2f * x + 2f) / 2f;
    }

    private static float easeOutBack(float t) {
        float x = clamp(t, 0f, 1f);
        float c1 = 1.70158f;
        float c3 = c1 + 1f;
        float u = x - 1f;
        return 1f + c3 * u * u * u + c1 * u * u;
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
