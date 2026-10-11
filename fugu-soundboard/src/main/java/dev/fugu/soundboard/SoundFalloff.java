package dev.fugu.soundboard;

import java.util.OptionalDouble;

/**
 * Packet volume for one listener so Minecraft's positional attenuation matches a linear falloff.
 *
 * <p>Client ({@code SoundEngine} in 26.2), ignoring the listener's own category slider:
 *
 * <pre>
 * maxDistance = max(packetVolume, 1) * attenuationBlocks
 * gain        = clamp(packetVolume, 0, 1)
 * heard       = 0                                      when distance &gt;= maxDistance
 *             = gain * (1 - distance / maxDistance)   otherwise
 * </pre>
 *
 * <p>OpenAL is linear: reference distance 0, rolloff 1, max distance as above. A packet volume of
 * 1 is silent at {@code attenuationBlocks} (16 for ordinary sounds). Volumes above 1 do not get
 * louder — gain is clamped to 1 — they only extend the radius ({@code volume * 16}).
 *
 * <p>Target loudness, before the category slider, is {@code (listenerVolume / 100) * (1 -
 * distance / rangeBlocks)}, and 0 at or beyond {@code rangeBlocks}. The returned packet volume is
 * the one whose {@code heard} equals that target. Listener volume 100 and range 32 with
 * attenuation 16 is packet volume 2 at every distance inside the range: the client then fades
 * linearly from full at the horn to silence at 32 blocks.
 */
public final class SoundFalloff {
    private SoundFalloff() {}

    public static OptionalDouble packetVolume(
            double distanceBlocks, int listenerVolume, double rangeBlocks, double attenuationBlocks) {
        if (!(rangeBlocks > 0.0d) || !(attenuationBlocks > 0.0d)) {
            return OptionalDouble.empty();
        }
        if (listenerVolume <= 0 || Double.isNaN(distanceBlocks)) {
            return OptionalDouble.empty();
        }
        if (distanceBlocks < 0.0d) {
            distanceBlocks = 0.0d;
        }
        if (distanceBlocks >= rangeBlocks) {
            return OptionalDouble.empty();
        }
        if (listenerVolume >= 100) {
            return OptionalDouble.of(rangeBlocks / attenuationBlocks);
        }
        double loudness = listenerVolume / 100.0d;
        double desired = loudness * (1.0d - distanceBlocks / rangeBlocks);
        if (!(desired > 0.0d)) {
            return OptionalDouble.empty();
        }
        double volume = solve(distanceBlocks, desired, attenuationBlocks, rangeBlocks);
        if (!Double.isFinite(volume) || !(volume > 0.0d)) {
            return OptionalDouble.empty();
        }
        return OptionalDouble.of(volume);
    }

    /**
     * Loudness the 26.2 client produces for a positional sound, before the category slider.
     */
    public static double clientHeard(double packetVolume, double distanceBlocks, double attenuationBlocks) {
        if (!(packetVolume > 0.0d) || !(attenuationBlocks > 0.0d) || Double.isNaN(distanceBlocks)) {
            return 0.0d;
        }
        if (distanceBlocks < 0.0d) {
            distanceBlocks = 0.0d;
        }
        double maxDistance = Math.max(packetVolume, 1.0d) * attenuationBlocks;
        if (distanceBlocks >= maxDistance) {
            return 0.0d;
        }
        double gain = Math.min(packetVolume, 1.0d);
        return gain * (1.0d - distanceBlocks / maxDistance);
    }

    private static double solve(
            double distance, double desired, double attenuationBlocks, double rangeBlocks) {
        if (distance <= 1.0e-8d) {
            if (desired >= 1.0d - 1.0e-9d) {
                return rangeBlocks / attenuationBlocks;
            }
            return desired;
        }
        double highBoundary = attenuationBlocks * (1.0d - desired);
        if (distance >= attenuationBlocks || distance >= highBoundary) {
            double denom = attenuationBlocks * (1.0d - desired);
            if (denom <= 1.0e-12d) {
                return rangeBlocks / attenuationBlocks;
            }
            return distance / denom;
        }
        double remain = 1.0d - distance / attenuationBlocks;
        if (remain <= 1.0e-12d) {
            return rangeBlocks / attenuationBlocks;
        }
        return desired / remain;
    }
}
