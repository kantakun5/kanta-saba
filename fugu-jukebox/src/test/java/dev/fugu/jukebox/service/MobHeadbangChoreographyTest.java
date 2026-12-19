package dev.fugu.jukebox.service;

import dev.fugu.jukebox.service.MobHeadbangBeatAnalysis.BeatView;
import dev.fugu.jukebox.service.MobHeadbangChoreography.MobGroup;
import dev.fugu.jukebox.service.MobHeadbangChoreography.Pose;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MobHeadbangChoreographyTest {

    private static final UUID ZERO_UUID = new UUID(0L, 0L);
    private static final UUID UUID_1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID UUID_2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID UUID_3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID CLASSIC = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    private static BeatView beat(boolean vizPresent, boolean onBeat, float bass, float overall,
                                 boolean hype, long posMs, float bpm, int[] beats) {
        return new BeatView(vizPresent, onBeat, bass, overall, hype, posMs, bpm, beats);
    }

    private static BeatView fallbackBeat(boolean hype) {
        return beat(false, false, 0.35f, 0.5f, hype, 0L, 120.0f, new int[0]);
    }

    private static void assertZeroPose(Pose p) {
        assertNotNull(p);
        assertEquals(0.0f, p.pitchDeg(), 0.0f);
        assertEquals(0.0f, p.yawOffsetDeg(), 0.0f);
        assertTrue(Float.isFinite(p.pitchDeg()));
        assertTrue(Float.isFinite(p.yawOffsetDeg()));
    }

    // ---------- classify ----------

    @Test
    void classifyTableEveryEntry() {
        String[][] table = {
                {"SMALL", "SILVERFISH,ENDERMITE,RABBIT,CHICKEN,CAT,OCELOT,FOX,BEE,FROG,TADPOLE,BAT,PARROT,ARMADILLO,ALLAY"},
                {"ARTHROPOD", "SPIDER,CAVE_SPIDER"},
                {"FLOATING", "GHAST,BLAZE,PHANTOM,VEX,BREEZE,HAPPY_GHAST,SHULKER,ENDERMAN"},
                {"SLIME", "SLIME,MAGMA_CUBE"},
                {"HEAVY", "IRON_GOLEM,RAVAGER,HOGLIN,ZOGLIN,POLAR_BEAR,SNIFFER,WARDEN"},
                {"HUMANOID", "ZOMBIE,ZOMBIE_VILLAGER,HUSK,DROWNED,SKELETON,STRAY,BOGGED,PILLAGER,VINDICATOR,EVOKER,WITCH,VILLAGER,WANDERING_TRADER,ZOMBIFIED_PIGLIN,PIGLIN,PIGLIN_BRUTE,ILLUSIONER,GIANT"},
                {"QUAD", "PIG,COW,SHEEP,HORSE,DONKEY,MULE,LLAMA,TRADER_LLAMA,GOAT,WOLF,CAMEL,MOOSHROOM,PANDA,AXOLOTL,STRIDER,TURTLE"},
        };
        for (String[] row : table) {
            MobGroup expected = MobGroup.valueOf(row[0]);
            for (String name : row[1].split(",")) {
                assertEquals(expected, MobHeadbangChoreography.classify(name), name);
            }
        }
    }

    @Test
    void classifyDefaultsAndNormalization() {
        assertEquals(MobGroup.DEFAULT, MobHeadbangChoreography.classify(null));
        assertEquals(MobGroup.DEFAULT, MobHeadbangChoreography.classify(""));
        assertEquals(MobGroup.DEFAULT, MobHeadbangChoreography.classify("   "));
        assertEquals(MobGroup.DEFAULT, MobHeadbangChoreography.classify("CREEPER"));
        assertEquals(MobGroup.DEFAULT, MobHeadbangChoreography.classify("SQUID"));
        assertEquals(MobGroup.DEFAULT, MobHeadbangChoreography.classify("WITHER_SKELETON"));
        assertEquals(MobGroup.DEFAULT, MobHeadbangChoreography.classify("NOT_A_REAL_MOB"));
        assertEquals(MobGroup.DEFAULT, MobHeadbangChoreography.classify("MUSHROOM_COW"),
                "only the real MOOSHROOM name is listed");
        assertEquals(MobGroup.HEAVY, MobHeadbangChoreography.classify("WARDEN"),
                "WARDEN classifies HEAVY but is denied by MobHeadbangFilter");
        assertEquals(MobGroup.QUAD, MobHeadbangChoreography.classify("pig"));
        assertEquals(MobGroup.QUAD, MobHeadbangChoreography.classify("PiG"));
        assertEquals(MobGroup.HUMANOID, MobHeadbangChoreography.classify("zombie_villager"));
        assertEquals(MobGroup.SMALL, MobHeadbangChoreography.classify("bee"));
        assertEquals(MobGroup.SMALL, MobHeadbangChoreography.classify("RABBIT"));
    }

    @Test
    void groupParametersMatchPlanTable() {
        // group, ampMul, freqMul, yawMaxDeg, hopCdMul, hopEnergyThreshold
        Object[][] rows = {
                {MobGroup.QUAD, 1.00, 1.00, 10.0, 1.00, 0.35},
                {MobGroup.HUMANOID, 1.15, 1.00, 14.0, 1.00, 0.35},
                {MobGroup.ARTHROPOD, 0.90, 1.00, 18.0, 1.10, 0.35},
                {MobGroup.SMALL, 1.10, 1.15, 12.0, 0.80, 0.30},
                {MobGroup.SLIME, 0.85, 1.00, 6.0, 0.70, 0.30},
                {MobGroup.FLOATING, 0.80, 1.00, 8.0, 1.20, 0.40},
                {MobGroup.HEAVY, 0.75, 0.85, 5.0, 1.50, 0.50},
                {MobGroup.DEFAULT, 1.00, 1.00, 10.0, 1.00, 0.35},
        };
        for (Object[] r : rows) {
            MobGroup g = (MobGroup) r[0];
            assertEquals((Double) r[1], g.ampMul(), 0.0, g.name());
            assertEquals((Double) r[2], g.freqMul(), 0.0, g.name());
            assertEquals((Double) r[3], g.yawMaxDeg(), 0.0, g.name());
            assertEquals((Double) r[4], g.hopCdMul(), 0.0, g.name());
            assertEquals(((Double) r[5]).floatValue(), g.hopEnergyThreshold(), 0.0f, g.name());
        }
    }

    // ---------- hash01 ----------

    @Test
    void hash01FixedUuidExpectations() {
        assertEquals(0.0, MobHeadbangChoreography.hash01(null), 0.0);
        assertEquals(0.0, MobHeadbangChoreography.hash01(ZERO_UUID), 0.0);
        assertEquals(0.3381666012719897, MobHeadbangChoreography.hash01(UUID_1), 1e-12);
        assertEquals(0.8586764687735633, MobHeadbangChoreography.hash01(UUID_2), 1e-12);
        assertEquals(0.11845963771618584, MobHeadbangChoreography.hash01(UUID_3), 1e-12);
        assertEquals(0.6349204129498641, MobHeadbangChoreography.hash01(CLASSIC), 1e-12);
        assertEquals(0.6206267359283276,
                MobHeadbangChoreography.hash01(UUID.fromString("f47ac10b-58cc-4372-a567-0e02b2c3d479")), 1e-12);
        assertEquals(0.25800266018997287,
                MobHeadbangChoreography.hash01(UUID.fromString("550e8400-e29b-41d4-a716-446655440000")), 1e-12);
    }

    @Test
    void hash01RangeDeterminismAndVerifiedPairDifference() {
        for (long i = 0; i < 64; i++) {
            double v = MobHeadbangChoreography.hash01(new UUID(i, i * 31L + 7));
            assertTrue(v >= 0.0 && v < 1.0, "seed must be in [0,1): " + v);
        }
        assertEquals(MobHeadbangChoreography.hash01(CLASSIC),
                MobHeadbangChoreography.hash01(CLASSIC), 0.0);
        double a = MobHeadbangChoreography.hash01(UUID_2);
        double b = MobHeadbangChoreography.hash01(UUID_3);
        assertTrue(Math.abs(a - b) >= 0.5,
                "verified pair for the wave test: |seed2-seed3|=" + Math.abs(a - b));
        assertNotEquals(MobHeadbangChoreography.hash01(UUID_1), MobHeadbangChoreography.hash01(UUID_2), 0.0);
    }

    // ---------- pose: core formulas (seed 0 via ZERO_UUID) ----------

    @Test
    void poseOnBeatAndOffBeatFormulasAt120Bpm() {
        // Fallback pattern (viz absent): shiftedOnBeat = floorMod(eff,500) < 110.
        BeatView loud = beat(false, false, 0.65f, 0.5f, false, 0L, 120.0f, new int[0]);
        Pose at0 = MobHeadbangChoreography.pose(MobGroup.QUAD, loud, 0L, ZERO_UUID, 0.0);
        // pitchEnergy = max(0.55, 0.65); onBeat base = 26 + 0.65*14 = 35.1
        assertEquals(35.1f, at0.pitchDeg(), 1e-4f);
        assertEquals(0.0f, at0.yawOffsetDeg(), 1e-4f);

        BeatView quiet = beat(false, false, 0.35f, 0.5f, false, 0L, 120.0f, new int[0]);
        // pitchEnergy floor 0.55 kicks in below.
        Pose at125 = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 125L, ZERO_UUID, 0.0);
        // phase = pi/2, sin = 1 -> pitch = -24*1*0.55, yaw = sin(pi/2)*10 = 10
        assertEquals(-13.2f, at125.pitchDeg(), 1e-4f);
        assertEquals(10.0f, at125.yawOffsetDeg(), 1e-3f);

        Pose at375 = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 375L, ZERO_UUID, 0.0);
        assertEquals(13.2f, at375.pitchDeg(), 1e-3f);
        assertEquals(-10.0f, at375.yawOffsetDeg(), 1e-3f);

        // Fallback onBeat boundary: 109 on, 110 off (pitch drops from on-beat base to sine branch).
        Pose at109 = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 109L, ZERO_UUID, 0.0);
        assertEquals(33.7f, at109.pitchDeg(), 1e-3f); // 26 + 0.55*14
        Pose at110 = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 110L, ZERO_UUID, 0.0);
        assertTrue(at110.pitchDeg() < 0.0f, "110ms must take the off-beat sine branch, got " + at110.pitchDeg());
    }

    @Test
    void poseVizShiftedOnBeatUsesBeatArray() {
        BeatView withBeat = beat(true, false, 0.65f, 0.5f, false, 0L, 120.0f, new int[]{1000});
        // Exactly on the beat (window 110 inclusive).
        assertEquals(35.1f, MobHeadbangChoreography.pose(MobGroup.QUAD, withBeat, 1000L, ZERO_UUID, 0.0).pitchDeg(), 1e-4f);
        assertEquals(35.1f, MobHeadbangChoreography.pose(MobGroup.QUAD, withBeat, 1110L, ZERO_UUID, 0.0).pitchDeg(), 1e-4f);
        // 111ms away -> sine branch (negative at this phase).
        Pose off = MobHeadbangChoreography.pose(MobGroup.QUAD, withBeat, 1111L, ZERO_UUID, 0.0);
        assertTrue(off.pitchDeg() < 0.0f, "111ms from the beat must be off-beat");

        // Viz present but no beats: never shifted-on-beat.
        BeatView noBeats = beat(true, false, 0.65f, 0.5f, false, 0L, 120.0f, new int[0]);
        Pose p = MobHeadbangChoreography.pose(MobGroup.QUAD, noBeats, 125L, ZERO_UUID, 0.0);
        assertEquals(-15.6f, p.pitchDeg(), 1e-3f); // -24 * 1 * 0.65
    }

    @Test
    void poseGroupAmpFreqYawParameters() {
        BeatView quiet = beat(false, false, 0.35f, 0.5f, false, 0L, 120.0f, new int[0]);
        // HEAVY at 125ms: phase*pi/2 * 0.85 -> sin = 0.9723699.., amp 0.75, yawMax 5.
        Pose heavy = MobHeadbangChoreography.pose(MobGroup.HEAVY, quiet, 125L, ZERO_UUID, 0.0);
        assertEquals(-9.626462f, heavy.pitchDeg(), 1e-3f);
        assertEquals(4.861850f, heavy.yawOffsetDeg(), 1e-3f);
        // HUMANOID amp 1.15 on-beat pitch: (26 + 0.55*14) * 1.15 = 38.755 (below the 40 clamp).
        BeatView onBeatQuiet = beat(false, false, 0.35f, 0.5f, false, 0L, 120.0f, new int[0]);
        Pose humanoid = MobHeadbangChoreography.pose(MobGroup.HUMANOID, onBeatQuiet, 0L, ZERO_UUID, 0.0);
        assertEquals(38.755f, humanoid.pitchDeg(), 1e-3f);
    }

    @Test
    void poseUnwrappedPhaseAfterMultiplePeriods() {
        // SMALL freqMul=1.15. At pos=1625 (3 periods + 125ms at 120BPM) the unwrapped
        // phase sin(2*pi*3.25*1.15) is negative, while wrapped (pos%500) would be positive.
        Pose p1625 = MobHeadbangChoreography.pose(MobGroup.SMALL, fallbackBeat(false), 1625L, ZERO_UUID, 0.0);
        assertEquals(14.475240f, p1625.pitchDeg(), 1e-3f);
        assertEquals(-11.963008f, p1625.yawOffsetDeg(), 1e-3f);
        assertTrue(p1625.pitchDeg() > 0.0f, "must use unwrapped phase, not pos % period");
    }

    @Test
    void poseHypeAndCalmMultipliers() {
        // Same inputs except hype flag (spread=0 isolates the multipliers).
        Pose normal = MobHeadbangChoreography.pose(MobGroup.QUAD, fallbackBeat(false), 125L, ZERO_UUID, 0.0);
        Pose hype = MobHeadbangChoreography.pose(MobGroup.QUAD, fallbackBeat(true), 125L, ZERO_UUID, 0.0);
        assertEquals(-13.2f, normal.pitchDeg(), 1e-4f);
        assertEquals(-13.2f * 1.20f, hype.pitchDeg(), 1e-3f);
        assertEquals(10.0f, normal.yawOffsetDeg(), 1e-3f);
        assertEquals(12.5f, hype.yawOffsetDeg(), 1e-3f);

        // Calm: viz present + overall < 0.35 -> pitch x0.80, yaw x0.70.
        BeatView calm = beat(true, false, 0.35f, 0.34f, false, 0L, 120.0f, new int[0]);
        Pose calmPose = MobHeadbangChoreography.pose(MobGroup.QUAD, calm, 125L, ZERO_UUID, 0.0);
        assertEquals(-13.2f * 0.80f, calmPose.pitchDeg(), 1e-3f);
        assertEquals(7.0f, calmPose.yawOffsetDeg(), 1e-3f);

        // overall == 0.35 is NOT calm (strict <).
        BeatView edge = beat(true, false, 0.35f, 0.35f, false, 0L, 120.0f, new int[0]);
        Pose edgePose = MobHeadbangChoreography.pose(MobGroup.QUAD, edge, 125L, ZERO_UUID, 0.0);
        assertEquals(-13.2f, edgePose.pitchDeg(), 1e-3f);
        assertEquals(10.0f, edgePose.yawOffsetDeg(), 1e-3f);

        // Calm requires viz presence: fallback view with low overall is not calmed.
        BeatView fallbackLow = beat(false, false, 0.35f, 0.10f, false, 0L, 120.0f, new int[0]);
        Pose fbPose = MobHeadbangChoreography.pose(MobGroup.QUAD, fallbackLow, 125L, ZERO_UUID, 0.0);
        assertEquals(-13.2f, fbPose.pitchDeg(), 1e-3f);
    }

    @Test
    void poseClampsPitch40AndYaw18() {
        // On-beat pitch: (26 + 1.0*14) * 1.15 (HUMANOID amp) * 1.20 (hype) = 55.2 -> clamp 40.
        BeatView loudHype = beat(true, false, 1.0f, 0.9f, true, 0L, 120.0f, new int[]{0});
        Pose p = MobHeadbangChoreography.pose(MobGroup.HUMANOID, loudHype, 0L, ZERO_UUID, 0.0);
        assertEquals(40.0f, p.pitchDeg(), 0.0f);

        // Yaw: ARTHROPOD yawMax 18 * 1.25 (hype) with sin = 1 -> 22.5 -> clamp 18.
        BeatView hype = beat(true, false, 0.5f, 0.9f, true, 0L, 120.0f, new int[0]);
        Pose y = MobHeadbangChoreography.pose(MobGroup.ARTHROPOD, hype, 125L, ZERO_UUID, 0.0);
        assertEquals(18.0f, y.yawOffsetDeg(), 0.0f);

        // Negative extreme pitch also clamps at -40.
        BeatView neg = beat(false, false, 1.0f, 0.5f, true, 125L, 120.0f, new int[0]);
        Pose n = MobHeadbangChoreography.pose(MobGroup.HUMANOID, neg, 125L, ZERO_UUID, 0.0);
        // base = -24 * 1 * 1.0; x1.15 amp x1.2 hype = -33.12 (within range, exact check)
        assertEquals(-33.12f, n.pitchDeg(), 1e-3f);
    }

    // ---------- pose: phase spread ----------

    @Test
    void posePhaseSpreadDirectionAndTruncation() {
        BeatView quiet = fallbackBeat(false);
        double seed2 = MobHeadbangChoreography.hash01(UUID_2);
        long offset = (long) (seed2 * 90.0);
        Pose shifted = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_2, 90.0);
        Pose reference = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L + offset, ZERO_UUID, 0.0);
        assertEquals(reference.pitchDeg(), shifted.pitchDeg(), 0.0f,
                "pitch must follow effectivePosMs = posMs + (long)(seed*spread)");
        assertTrue(offset >= 0 && offset <= 90);

        // Two mobs with |Δseed| >= 0.5 receive clearly different phase offsets.
        Pose a = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_2, 90.0);
        Pose b = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_3, 90.0);
        assertNotEquals(a.pitchDeg(), b.pitchDeg(), 0.0f);

        // Determinism.
        Pose again = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_2, 90.0);
        assertEquals(a.pitchDeg(), again.pitchDeg(), 0.0f);
        assertEquals(a.yawOffsetDeg(), again.yawOffsetDeg(), 0.0f);
    }

    @Test
    void poseSpreadClampAndInvalidSpread() {
        BeatView quiet = fallbackBeat(false);
        double seed2 = MobHeadbangChoreography.hash01(UUID_2);
        long clampedOffset = (long) (seed2 * 250.0);
        Pose clamped = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_2, 1000.0);
        Pose reference = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L + clampedOffset, ZERO_UUID, 0.0);
        assertEquals(reference.pitchDeg(), clamped.pitchDeg(), 0.0f, "spread > 250 must clamp to 250");

        Pose zeroSpread = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_2, 0.0);
        assertEquals(zeroSpread.pitchDeg(),
                MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_2, -50.0).pitchDeg(), 0.0f,
                "negative spread clamps to 0");
        assertEquals(zeroSpread.pitchDeg(),
                MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_2, Double.NaN).pitchDeg(), 0.0f,
                "NaN spread is treated as 0");
        assertEquals(zeroSpread.pitchDeg(),
                MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_2, Double.POSITIVE_INFINITY).pitchDeg(), 0.0f,
                "infinite spread is treated as 0");
        assertEquals(zeroSpread.yawOffsetDeg(),
                MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 200L, UUID_2, Double.NaN).yawOffsetDeg(), 0.0f);
    }

    @Test
    void poseHypeShrinksSpreadBy035() {
        double seed2 = MobHeadbangChoreography.hash01(UUID_2);
        long hypeOffset = (long) (seed2 * 90.0 * 0.35);
        Pose hypePose = MobHeadbangChoreography.pose(MobGroup.QUAD, fallbackBeat(true), 200L, UUID_2, 90.0);
        Pose reference = MobHeadbangChoreography.pose(MobGroup.QUAD, fallbackBeat(true), 200L + hypeOffset, ZERO_UUID, 0.0);
        assertEquals(reference.pitchDeg(), hypePose.pitchDeg(), 0.0f,
                "hype must scale the phase spread by 0.35");
    }

    @Test
    void poseYawUsesSameSeedPhase() {
        // At pos=125 (phase pi/2) with CLASSIC seed, yaw = sin(pi/2 + seed*2pi) * 10.
        BeatView quiet = fallbackBeat(false);
        Pose p = MobHeadbangChoreography.pose(MobGroup.QUAD, quiet, 125L, CLASSIC, 0.0);
        assertEquals(-6.616869f, p.yawOffsetDeg(), 1e-3f);
        assertEquals(-13.2f, p.pitchDeg(), 1e-3f);
    }

    // ---------- pose: invalid inputs / bpm ----------

    @Test
    void poseInvalidInputsYieldZeroPoseWithoutNaN() {
        BeatView ok = fallbackBeat(false);
        assertZeroPose(MobHeadbangChoreography.pose(null, ok, 100L, UUID_1, 90.0));
        assertZeroPose(MobHeadbangChoreography.pose(MobGroup.QUAD, null, 100L, UUID_1, 90.0));
        assertZeroPose(MobHeadbangChoreography.pose(MobGroup.QUAD, ok, 100L, null, 90.0));
        assertZeroPose(MobHeadbangChoreography.pose(MobGroup.QUAD, ok, -1L, UUID_1, 90.0));

        assertZeroPose(MobHeadbangChoreography.pose(MobGroup.QUAD,
                beat(false, false, Float.NaN, 0.5f, false, 0L, 120f, new int[0]), 100L, UUID_1, 90.0));
        assertZeroPose(MobHeadbangChoreography.pose(MobGroup.QUAD,
                beat(false, false, Float.POSITIVE_INFINITY, 0.5f, false, 0L, 120f, new int[0]), 100L, UUID_1, 90.0));
        assertZeroPose(MobHeadbangChoreography.pose(MobGroup.QUAD,
                beat(false, false, 0.5f, Float.NaN, false, 0L, 120f, new int[0]), 100L, UUID_1, 90.0));
        assertZeroPose(MobHeadbangChoreography.pose(MobGroup.QUAD,
                beat(false, false, 0.5f, Float.NEGATIVE_INFINITY, false, 0L, 120f, new int[0]), 100L, UUID_1, 90.0));
    }

    @Test
    void poseInvalidBpmTreatedAs120NotZeroPose() {
        BeatView normal = beat(false, false, 0.35f, 0.5f, false, 0L, 120.0f, new int[0]);
        Pose expected = MobHeadbangChoreography.pose(MobGroup.QUAD, normal, 125L, ZERO_UUID, 0.0);
        assertEquals(-13.2f, expected.pitchDeg(), 1e-4f);

        for (float bad : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.0f, -30.0f}) {
            BeatView b = beat(false, false, 0.35f, 0.5f, false, 0L, bad, new int[0]);
            Pose p = MobHeadbangChoreography.pose(MobGroup.QUAD, b, 125L, ZERO_UUID, 0.0);
            assertEquals(expected.pitchDeg(), p.pitchDeg(), 0.0f, "bpm=" + bad);
            assertEquals(expected.yawOffsetDeg(), p.yawOffsetDeg(), 0.0f, "bpm=" + bad);
            assertTrue(Float.isFinite(p.pitchDeg()) && Float.isFinite(p.yawOffsetDeg()));
        }

        // A valid low bpm (30) uses beatPeriod = 60000/max(60,30) = 1000ms, not 120.
        BeatView slow = beat(false, false, 0.35f, 0.5f, false, 0L, 30.0f, new int[0]);
        Pose slowPose = MobHeadbangChoreography.pose(MobGroup.QUAD, slow, 250L, ZERO_UUID, 0.0);
        // phase = 2pi*250/1000 = pi/2 -> pitch -13.2 (fallback shiftedOnBeat at 250 is false)
        assertEquals(-13.2f, slowPose.pitchDeg(), 1e-3f);
    }

    // ---------- hop interval / shouldHop ----------

    private static BeatView hopBeat(boolean onBeat, float bass, boolean hype) {
        return beat(true, onBeat, bass, 0.9f, hype, 0L, 120.0f, new int[0]);
    }

    @Test
    void hopIntervalFormulaAndNullContract() {
        BeatView calm = hopBeat(true, 0.9f, false);
        BeatView hype = hopBeat(true, 0.9f, true);
        assertEquals(350.0, MobHeadbangChoreography.hopIntervalMs(null, calm), 0.0);
        assertEquals(350.0, MobHeadbangChoreography.hopIntervalMs(MobGroup.QUAD, null), 0.0);
        assertEquals(350.0, MobHeadbangChoreography.hopIntervalMs(null, null), 0.0);

        assertEquals(350.0, MobHeadbangChoreography.hopIntervalMs(MobGroup.QUAD, calm), 0.0);
        assertEquals(350.0, MobHeadbangChoreography.hopIntervalMs(MobGroup.QUAD, hype), 0.0,
                "350*1.0*0.70=245 must floor to 350");
        assertEquals(525.0, MobHeadbangChoreography.hopIntervalMs(MobGroup.HEAVY, calm), 0.0);
        assertEquals(367.5, MobHeadbangChoreography.hopIntervalMs(MobGroup.HEAVY, hype), 0.0);
        assertEquals(420.0, MobHeadbangChoreography.hopIntervalMs(MobGroup.FLOATING, calm), 1e-9);
        assertEquals(350.0, MobHeadbangChoreography.hopIntervalMs(MobGroup.FLOATING, hype), 0.0,
                "350*1.2*0.7=294 must floor to 350");
        assertEquals(385.0, MobHeadbangChoreography.hopIntervalMs(MobGroup.ARTHROPOD, calm), 1e-9);
        assertEquals(350.0, MobHeadbangChoreography.hopIntervalMs(MobGroup.SMALL, calm), 0.0);
        assertEquals(350.0, MobHeadbangChoreography.hopIntervalMs(MobGroup.SLIME, hype), 0.0);
    }

    @Test
    void shouldHopHeavyHypeBoundary367vs368() {
        BeatView hypeBeat = hopBeat(true, 0.5f, true);
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.HEAVY, hypeBeat, 367L));
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.HEAVY, hypeBeat, 368L));
        // QUAD boundary at exactly 350ms.
        BeatView plain = hopBeat(true, 0.35f, false);
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.QUAD, plain, 349L));
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.QUAD, plain, 350L));
    }

    @Test
    void shouldHopUsesRawBassThresholdsPerGroup() {
        long huge = 100_000L;
        // QUAD/HUMANOID/ARTHROPOD/DEFAULT threshold 0.35 (raw bass, not floored pitchEnergy).
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.QUAD, hopBeat(true, 0.34f, false), huge),
                "0.34 < 0.35 must not hop even though pitchEnergy floor is 0.55");
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.QUAD, hopBeat(true, 0.35f, false), huge));
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.HUMANOID, hopBeat(true, 0.35f, false), huge));
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.HUMANOID, hopBeat(true, 0.349f, false), huge));
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.ARTHROPOD, hopBeat(true, 0.35f, false), huge));
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.DEFAULT, hopBeat(true, 0.35f, false), huge));

        // SMALL/SLIME threshold 0.30.
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.SMALL, hopBeat(true, 0.29f, false), huge));
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.SMALL, hopBeat(true, 0.30f, false), huge));
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.SLIME, hopBeat(true, 0.299f, false), huge));
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.SLIME, hopBeat(true, 0.30f, false), huge));

        // FLOATING threshold 0.40.
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.FLOATING, hopBeat(true, 0.39f, false), huge));
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.FLOATING, hopBeat(true, 0.40f, false), huge));

        // HEAVY threshold 0.50.
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.HEAVY, hopBeat(true, 0.49f, false), huge));
        assertTrue(MobHeadbangChoreography.shouldHop(MobGroup.HEAVY, hopBeat(true, 0.50f, false), huge));
    }

    @Test
    void shouldHopRequiresSharedOnBeatAndNullSafety() {
        assertFalse(MobHeadbangChoreography.shouldHop(null, hopBeat(true, 1.0f, false), 100_000L));
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.QUAD, null, 100_000L));
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.QUAD, hopBeat(false, 1.0f, false), 100_000L),
                "off-beat never hops regardless of energy/elapsed");
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.QUAD, hopBeat(true, Float.NaN, false), 100_000L));
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.QUAD, hopBeat(true, 1.0f, false), -1L));
        assertFalse(MobHeadbangChoreography.shouldHop(MobGroup.QUAD, hopBeat(true, 1.0f, false), 0L),
                "first-hop elapsed=0 is below the 350ms cooldown (service passes infinity for first hop)");
    }
}
