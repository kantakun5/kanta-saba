package dev.fugu.jukebox.service;

import dev.fugu.jukebox.service.MobHeadbangBeatAnalysis.BeatView;

import java.util.Locale;
import java.util.UUID;

/**
 * Pure choreography for Mob Headbang (B-260 L1): entity-type groups,
 * per-mob phase seed, head pose computation, and micro-hop cooldowns.
 *
 * <p>All numeric parameters are fixed by the B-260 plan (2026-12-19).
 * Note: WARDEN classifies as HEAVY here, but it is a denied entity type in
 * {@link MobHeadbangFilter} and therefore never becomes eligible.</p>
 */
public final class MobHeadbangChoreography {

    public enum MobGroup {
        QUAD(1.00, 1.00, 10.0, 1.00, 0.35),
        HUMANOID(1.15, 1.00, 14.0, 1.00, 0.35),
        ARTHROPOD(0.90, 1.00, 18.0, 1.10, 0.35),
        SMALL(1.10, 1.15, 12.0, 0.80, 0.30),
        SLIME(0.85, 1.00, 6.0, 0.70, 0.30),
        FLOATING(0.80, 1.00, 8.0, 1.20, 0.40),
        HEAVY(0.75, 0.85, 5.0, 1.50, 0.50),
        DEFAULT(1.00, 1.00, 10.0, 1.00, 0.35);

        private final double ampMul;
        private final double freqMul;
        private final double yawMaxDeg;
        private final double hopCdMul;
        // Stored as float so the comparison against the float bassEnergy01
        // holds at exact float boundary values (e.g. 0.35f >= 0.35f).
        private final float hopEnergyThreshold;

        MobGroup(double ampMul, double freqMul, double yawMaxDeg, double hopCdMul, double hopEnergyThreshold) {
            this.ampMul = ampMul;
            this.freqMul = freqMul;
            this.yawMaxDeg = yawMaxDeg;
            this.hopCdMul = hopCdMul;
            this.hopEnergyThreshold = (float) hopEnergyThreshold;
        }

        /** Pitch amplitude multiplier. */
        public double ampMul() {
            return ampMul;
        }

        /** Frequency multiplier applied to the continuous phase. */
        public double freqMul() {
            return freqMul;
        }

        /** Maximum yaw offset in degrees (before the final ±18° clamp). */
        public double yawMaxDeg() {
            return yawMaxDeg;
        }

        /** Hop cooldown multiplier (base 350ms). */
        public double hopCdMul() {
            return hopCdMul;
        }

        /** Raw bassEnergy01 threshold for hopping (float, matching BeatView.bassEnergy01). */
        public float hopEnergyThreshold() {
            return hopEnergyThreshold;
        }
    }

    public record Pose(float pitchDeg, float yawOffsetDeg) {
    }

    private static final Pose ZERO_POSE = new Pose(0.0f, 0.0f);
    private static final double MAX_SPREAD_MS = 250.0;
    private static final double HOP_BASE_MS = 350.0;

    private MobHeadbangChoreography() {
    }

    /**
     * Classifies an entity type name into a group. Matching is done after
     * {@code toUpperCase(Locale.ROOT)} normalization; null, blank, and any
     * name not listed in the B-260 classification table yield DEFAULT.
     */
    public static MobGroup classify(String entityTypeName) {
        if (entityTypeName == null) {
            return MobGroup.DEFAULT;
        }
        String trimmed = entityTypeName.trim();
        if (trimmed.isEmpty()) {
            return MobGroup.DEFAULT;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        return switch (upper) {
            // SMALL > ARTHROPOD > FLOATING > SLIME > HEAVY > HUMANOID > QUAD
            // (the table entries are disjoint; order documents the priority).
            case "SILVERFISH", "ENDERMITE", "RABBIT", "CHICKEN", "CAT", "OCELOT",
                 "FOX", "BEE", "FROG", "TADPOLE", "BAT", "PARROT", "ARMADILLO", "ALLAY" -> MobGroup.SMALL;
            case "SPIDER", "CAVE_SPIDER" -> MobGroup.ARTHROPOD;
            case "GHAST", "BLAZE", "PHANTOM", "VEX", "BREEZE", "HAPPY_GHAST",
                 "SHULKER", "ENDERMAN" -> MobGroup.FLOATING;
            case "SLIME", "MAGMA_CUBE" -> MobGroup.SLIME;
            case "IRON_GOLEM", "RAVAGER", "HOGLIN", "ZOGLIN", "POLAR_BEAR",
                 "SNIFFER", "WARDEN" -> MobGroup.HEAVY;
            case "ZOMBIE", "ZOMBIE_VILLAGER", "HUSK", "DROWNED", "SKELETON",
                 "STRAY", "BOGGED", "PILLAGER", "VINDICATOR", "EVOKER", "WITCH",
                 "VILLAGER", "WANDERING_TRADER", "ZOMBIFIED_PIGLIN", "PIGLIN",
                 "PIGLIN_BRUTE", "ILLUSIONER", "GIANT" -> MobGroup.HUMANOID;
            case "PIG", "COW", "SHEEP", "HORSE", "DONKEY", "MULE", "LLAMA",
                 "TRADER_LLAMA", "GOAT", "WOLF", "CAMEL", "MOOSHROOM", "PANDA",
                 "AXOLOTL", "STRIDER", "TURTLE" -> MobGroup.QUAD;
            default -> MobGroup.DEFAULT;
        };
    }

    /**
     * Deterministic per-mob seed in [0.0, 1.0) (SplitMix64-style mixing,
     * 53-bit precision). Null yields 0.0.
     */
    public static double hash01(UUID mobUuid) {
        if (mobUuid == null) {
            return 0.0;
        }
        long z = mobUuid.getMostSignificantBits() * 0x9E3779B97F4A7C15L + mobUuid.getLeastSignificantBits();
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        return (z >>> 11) * 0x1.0p-53;
    }

    /**
     * Computes the head pose for one mob at one tick.
     *
     * <p>Invalid input (null group/beat/mobUuid, non-finite bass/overall,
     * or {@code posMs < 0}) yields the zero pose. A non-finite or
     * non-positive bpm is treated as 120 (not the zero pose); a non-finite
     * {@code spreadMs} is treated as 0 and a finite one is clamped to
     * 0..250. NaN never propagates to the result.</p>
     */
    public static Pose pose(MobGroup group, BeatView beat, long posMs, UUID mobUuid, double spreadMs) {
        if (group == null || beat == null || mobUuid == null || posMs < 0
                || !Float.isFinite(beat.bassEnergy01())
                || !Float.isFinite(beat.overallEnergy01())) {
            return ZERO_POSE;
        }

        double seed = clamp01(hash01(mobUuid));
        double spreadBase = Double.isFinite(spreadMs)
                ? Math.max(0.0, Math.min(MAX_SPREAD_MS, spreadMs))
                : 0.0;
        double spread = spreadBase * (beat.hype() ? 0.35 : 1.0);
        long effectivePosMs = posMs + (long) (seed * spread);

        boolean shiftedOnBeat = beat.vizPresent()
                ? MobHeadbangBeatAnalysis.isBeatNear(
                        beat.beatTimesMs(), effectivePosMs, MobHeadbangBeatAnalysis.BEAT_WINDOW_MS)
                : Math.floorMod(effectivePosMs, 500L) < 110L;

        double bpm = effectiveBpm(beat.bpm());
        double beatPeriodMs = 60000.0 / Math.max(60.0, bpm);
        double continuousPhase = 2.0 * Math.PI * (double) effectivePosMs / beatPeriodMs;

        double pitchEnergy = Math.max(0.55, (double) beat.bassEnergy01());
        double basePitch = shiftedOnBeat
                ? (26.0 + pitchEnergy * 14.0)
                : (-24.0 * Math.sin(continuousPhase * group.freqMul()) * pitchEnergy);

        boolean hype = beat.hype();
        boolean calm = beat.vizPresent() && beat.overallEnergy01() < 0.35f;
        double hypeMulPitch = hype ? 1.20 : 1.0;
        double calmMulPitch = calm ? 0.80 : 1.0;
        double pitchDeg = clamp(basePitch * group.ampMul() * hypeMulPitch * calmMulPitch, -40.0, 40.0);

        double hypeMulYaw = hype ? 1.25 : 1.0;
        double calmMulYaw = calm ? 0.70 : 1.0;
        double yawRaw = Math.sin(continuousPhase * group.freqMul() + seed * 2.0 * Math.PI)
                * group.yawMaxDeg() * hypeMulYaw * calmMulYaw;
        double yawOffsetDeg = clamp(yawRaw, -18.0, 18.0);

        return new Pose((float) pitchDeg, (float) yawOffsetDeg);
    }

    /** Hop cooldown interval in ms; null inputs yield the 350ms base. */
    public static double hopIntervalMs(MobGroup group, BeatView beat) {
        if (group == null || beat == null) {
            return HOP_BASE_MS;
        }
        return Math.max(HOP_BASE_MS,
                HOP_BASE_MS * group.hopCdMul() * (beat.hype() ? 0.70 : 1.0));
    }

    /**
     * True iff the shared (unshifted) beat is active, the raw
     * {@code bassEnergy01} meets the group threshold, and the elapsed time
     * since the last hop reaches the group cooldown. Null inputs are false.
     */
    public static boolean shouldHop(MobGroup group, BeatView beat, long elapsedSinceLastHopMs) {
        if (group == null || beat == null) {
            return false;
        }
        if (!beat.onBeat()) {
            return false;
        }
        float bass = beat.bassEnergy01();
        if (!Float.isFinite(bass) || bass < group.hopEnergyThreshold()) {
            return false;
        }
        return (double) elapsedSinceLastHopMs >= hopIntervalMs(group, beat);
    }

    private static double effectiveBpm(float bpm) {
        if (!Float.isFinite(bpm) || bpm <= 0.0f) {
            return 120.0;
        }
        return (double) bpm;
    }

    private static double clamp01(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static double clamp(double value, double min, double max) {
        if (Double.isNaN(value)) {
            return 0.0;
        }
        return Math.max(min, Math.min(max, value));
    }
}
