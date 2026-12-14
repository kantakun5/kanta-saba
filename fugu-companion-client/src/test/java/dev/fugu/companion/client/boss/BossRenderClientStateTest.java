package dev.fugu.companion.client.boss;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BossRenderClientStateTest {

    private static BossRenderSnapshot snap(
            UUID id,
            double x,
            float yawDeg,
            double hp,
            float shake,
            int eventSeq) {
        return new BossRenderSnapshot(
                true,
                id,
                "ashvald",
                "灰燼の覇王・アシュヴァルド",
                "★★★★★ 絶望",
                x,
                64.0,
                0.0,
                yawDeg,
                3.0f,
                hp,
                10000.0,
                hp <= 5500.0 ? 2 : 1,
                BossRenderSnapshot.MOTION_DELAYED_CLEAVE,
                200,
                1800,
                x + 4.0,
                64.0,
                0.0,
                shake,
                hp <= 5500.0 ? BossRenderSnapshot.FLAG_MOLTEN_IGNITED : 0,
                eventSeq);
    }

    @Test
    void awakeningWaitsForServerIgnitionEvenWhenTheClipAdvancesLocally() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();
        for (int flags : new int[] {0, BossRenderSnapshot.FLAG_MOLTEN_IGNITED}) {
            var frame = new BossRenderSnapshot(true, id, "ashvald", "アシュヴァルド", "溶鉄覚醒",
                    0, 64, 0, 0, 0, 5100, 10000, 2, BossRenderSnapshot.MOTION_PHASE2_IGNITE,
                    flags == 0 ? 900 : 1000, 2600, 0, 64, 0, 0, flags, flags + 1);
            state.acceptSnapshot(frame, 1000 + flags * 200L);
            var sample = state.sample(1150 + flags * 200L).orElseThrow();
            assertEquals(2, sample.phase());
            assertEquals(flags != 0, sample.moltenIgnited());
        }
    }

    @Test
    void interpolatesPositionAndShortestAngleYawSmoothly() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();

        state.acceptSnapshot(snap(id, 0.0, 350.0f, 10000.0, 0.0f, 1), 1_000L);
        state.acceptSnapshot(snap(id, 10.0, 10.0f, 10000.0, 0.0f, 2), 1_100L);

        var mid = state.sample(1_150L).orElseThrow();
        assertEquals(5.0, mid.renderX(), 1e-3);
        // Shortest path from 350 deg -> 10 deg passes through 0 deg
        assertEquals(0.0f, mid.renderYawDeg(), 1e-2f);
        assertTrue(state.shouldSuppressWorldEntity(id));
        assertFalse(state.shouldSuppressWorldEntity(UUID.randomUUID()));
    }

    @Test
    void tracksSoulslikeTrailHpAndCumulativeRecentDamageWindow() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();

        state.acceptSnapshot(snap(id, 0.0, 0.0f, 10000.0, 0.0f, 1), 1_000L);
        state.acceptSnapshot(snap(id, 0.0, 0.0f, 9200.0, 0.0f, 2), 1_200L);
        state.acceptSnapshot(snap(id, 0.0, 0.0f, 8500.0, 0.0f, 3), 2_000L);

        // During hold window, trailHp stays elevated and recentDamage is 800 + 700 = 1500
        var duringHold = state.sample(2_200L).orElseThrow();
        assertEquals(1500.0, duringHold.recentDamage(), 1e-3);
        assertTrue(duringHold.trailHp() > duringHold.currentHp());

        // After hold expires, trailHp decays toward currentHp
        var decaying = state.sample(3_000L).orElseThrow();
        assertTrue(decaying.trailHp() < duringHold.trailHp());
        assertTrue(decaying.trailHp() >= 8500.0);

        // After 3.5s from last hit (2000 + 3600 = 5600), recentDamage resets to 0
        var expired = state.sample(5_600L).orElseThrow();
        assertEquals(0.0, expired.recentDamage(), 1e-6);
        assertEquals(8500.0, expired.trailHp(), 1e-3);
    }

    @Test
    void decaysCameraShakeWithDistanceAndReduceMotionAndClearsCleanly() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();

        state.acceptSnapshot(snap(id, 0.0, 0.0f, 10000.0, 1.0f, 10), 5_000L);

        float fullClose = state.currentCameraShake(5_000L, 4.0, false);
        float reducedClose = state.currentCameraShake(5_000L, 4.0, true);
        float far = state.currentCameraShake(5_000L, 28.0, false);
        float outOfRange = state.currentCameraShake(5_000L, 60.0, false);
        float decayed = state.currentCameraShake(5_800L, 4.0, false);

        assertEquals(1.0f, fullClose, 1e-4f);
        assertEquals(0.25f, reducedClose, 1e-4f);
        assertTrue(far > 0.0f && far < fullClose);
        assertEquals(0.0f, outOfRange, 1e-6f);
        assertEquals(0.0f, decayed, 1e-6f);

        state.clear();
        assertFalse(state.isActive());
        assertFalse(state.shouldSuppressWorldEntity(id));
        assertTrue(state.sample(5_000L).isEmpty());
        assertEquals(0.0f, state.currentCameraShake(5_000L, 4.0, false), 1e-6f);
    }

    // --- Protocol v2 / stance / flashes (B-209 V3 班2) ---

    private static BossRenderSnapshot snapV2(
            UUID id, double x, double hp, int motionId, int flags, float stance, float maxStance, int eventSeq) {
        return new BossRenderSnapshot(
                true, id, "ashvald", "灰燼の覇王・アシュヴァルド", "★★★★★ 絶望",
                x, 64.0, 0.0, 0.0f, 3.0f, hp, 10000.0, 2, motionId, 200, 1800,
                x + 4.0, 64.0, 0.0, 0.0f, flags, eventSeq, stance, maxStance);
    }

    @Test
    void v1EncodingIsByteExactAndStanceDefaultsToZero() {
        BossRenderSnapshot original = snap(UUID.randomUUID(), 0.0, 0.0f, 10000.0, 0.0f, 7);
        byte[] viaEncode = BossRenderProtocolCodec.encode(original);
        byte[] viaV1 = BossRenderProtocolCodec.encodeV1(original);
        assertTrue(Arrays.equals(viaEncode, viaV1));
        assertEquals(1, viaEncode[4]);

        Optional<BossRenderSnapshot> decoded = BossRenderProtocolCodec.decode(viaEncode);
        assertTrue(decoded.isPresent());
        assertEquals(original, decoded.get());
        assertEquals(0.0f, decoded.get().stance(), 1e-6f);
        assertEquals(0.0f, decoded.get().maxStance(), 1e-6f);
        assertEquals(0.0f, decoded.get().stanceRatio(), 1e-6f);

        assertEquals(10, BossRenderSnapshot.MOTION_STAGGER_KNEEL);
        assertEquals(11, BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE);
        assertEquals(12, BossRenderSnapshot.MOTION_STOMP_THRUST);
        assertEquals(13, BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND);
        assertEquals(14, BossRenderSnapshot.MOTION_CROSS_REND);
        assertEquals(15, BossRenderSnapshot.MOTION_COUNT);
        assertEquals(16, BossRenderSnapshot.FLAG_PARRY_FLASH);
        assertEquals(32, BossRenderSnapshot.FLAG_STANCE_BROKEN);
        assertEquals(64, BossRenderSnapshot.FLAG_AIRBORNE);
        assertEquals(128, BossRenderSnapshot.FLAG_HIT_FLINCH);
        assertEquals(1, BossRenderProtocolCodec.PROTOCOL_VERSION);
        assertEquals(1, BossRenderProtocolCodec.VERSION_V1);
        assertEquals(2, BossRenderProtocolCodec.VERSION_V2);
    }

    @Test
    void v2RoundTripsStanceAndNewFlags() {
        UUID id = UUID.randomUUID();
        int flags = BossRenderSnapshot.FLAG_PARRY_FLASH
                | BossRenderSnapshot.FLAG_STANCE_BROKEN
                | BossRenderSnapshot.FLAG_AIRBORNE
                | BossRenderSnapshot.FLAG_HIT_FLINCH;
        BossRenderSnapshot original = snapV2(
                id, 12.5, 8000.0, BossRenderSnapshot.MOTION_STAGGER_KNEEL, flags, 750.0f, 1000.0f, 99);
        byte[] bytes = BossRenderProtocolCodec.encode(original);
        assertEquals(2, bytes[4]);
        assertEquals(BossRenderProtocolCodec.encodeV1(original).length + 8, bytes.length);

        BossRenderSnapshot decoded = BossRenderProtocolCodec.decode(bytes).orElseThrow();
        assertEquals(original, decoded);
        assertTrue(decoded.isParryFlash());
        assertTrue(decoded.isStanceBroken());
        assertTrue(decoded.isAirborne());
        assertTrue(decoded.isHitFlinch());
        assertEquals(0.75f, decoded.stanceRatio(), 1e-6f);

        // encodeV1 on a v2-carrying snapshot drops stance back to the v1 zero defaults.
        BossRenderSnapshot asV1 = BossRenderProtocolCodec.decode(BossRenderProtocolCodec.encodeV1(original)).orElseThrow();
        assertEquals(1, BossRenderProtocolCodec.encodeV1(original)[4]);
        assertEquals(0.0f, asV1.stance(), 1e-6f);
        assertEquals(0.0f, asV1.maxStance(), 1e-6f);
    }

    @Test
    void decodeRejectsMalformedV2ButKeepsV1ClearStrictness() throws Exception {
        BossRenderSnapshot base = snap(UUID.randomUUID(), 0.0, 0.0f, 10000.0, 0.0f, 1);

        // v2 header + v1 body truncated before the stance floats.
        byte[] truncated = BossRenderProtocolCodec.encodeV2(
                snapV2(UUID.randomUUID(), 0.0, 10000.0, 0, 0, 10.0f, 100.0f, 2));
        truncated = Arrays.copyOf(truncated, truncated.length - 1);
        assertTrue(BossRenderProtocolCodec.decode(truncated).isEmpty());

        // Hand-built v2 packet with a negative stance float must be rejected.
        byte[] v1 = BossRenderProtocolCodec.encodeV1(base);
        v1[4] = 2;
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        baos.write(v1);
        DataOutputStream out = new DataOutputStream(baos);
        out.writeFloat(-1.0f);
        out.writeFloat(100.0f);
        out.flush();
        assertTrue(BossRenderProtocolCodec.decode(baos.toByteArray()).isEmpty());

        // NaN stance likewise.
        ByteArrayOutputStream baos2 = new ByteArrayOutputStream();
        baos2.write(v1);
        DataOutputStream out2 = new DataOutputStream(baos2);
        out2.writeFloat(Float.NaN);
        out2.writeFloat(100.0f);
        out2.flush();
        assertTrue(BossRenderProtocolCodec.decode(baos2.toByteArray()).isEmpty());

        // CLEAR packets stay v1-only: a v2-headed clear is rejected (legacy strictness).
        byte[] clearV2 = BossRenderProtocolCodec.encodeClear();
        clearV2[4] = 2;
        assertTrue(BossRenderProtocolCodec.decode(clearV2).isEmpty());
    }

    @Test
    void parryFlashDecays320msWith200msHitstopOnRisingEdgeOnly() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();
        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 2, 0, 0.0f, 0.0f, 1), 1_000L);
        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 2, BossRenderSnapshot.FLAG_PARRY_FLASH, 0.0f, 0.0f, 2), 1_100L);

        assertEquals(1.0f, state.parryFlashAlpha(1_100L), 1e-6f);
        assertEquals(200L, state.parryHitstopRemainingMs(1_100L));
        assertEquals(0.5f, state.parryFlashAlpha(1_260L), 1e-6f);
        assertEquals(100L, state.parryHitstopRemainingMs(1_200L));
        assertEquals(0.0f, state.parryFlashAlpha(1_420L), 1e-6f);
        assertEquals(0L, state.parryHitstopRemainingMs(1_300L));

        // A level-held flag does not re-stamp: decay continues from the first edge.
        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 2, BossRenderSnapshot.FLAG_PARRY_FLASH, 0.0f, 0.0f, 3), 1_200L);
        assertEquals(0.0f, state.parryFlashAlpha(1_420L), 1e-6f);

        state.clear();
        assertEquals(0.0f, state.parryFlashAlpha(1_100L), 1e-6f);
        assertEquals(0L, state.parryHitstopRemainingMs(1_100L));
    }

    @Test
    void hitFlinchTriggersFromHpDropAndFromFlag() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();
        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 2, 0, 0.0f, 0.0f, 1), 1_000L);
        state.acceptSnapshot(snapV2(id, 0.0, 9000.0, 2, 0, 0.0f, 0.0f, 2), 2_000L);
        assertEquals(1.0f, state.hitFlinchAlpha(2_000L), 1e-6f);
        assertEquals(0.5f, state.hitFlinchAlpha(2_090L), 1e-6f);
        assertEquals(0.0f, state.hitFlinchAlpha(2_180L), 1e-6f);

        state.acceptSnapshot(snapV2(id, 0.0, 9000.0, 2, BossRenderSnapshot.FLAG_HIT_FLINCH, 0.0f, 0.0f, 3), 3_000L);
        assertEquals(1.0f, state.hitFlinchAlpha(3_000L), 1e-6f);
        assertEquals(0.0f, state.hitFlinchAlpha(3_180L), 1e-6f);
    }

    @Test
    void stanceAccessorsAndBrokenDerivation() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();
        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 10, 0, 750.0f, 1000.0f, 1), 1_000L);
        assertEquals(750.0f, state.stance(), 1e-6f);
        assertEquals(1000.0f, state.maxStance(), 1e-6f);
        assertEquals(0.75f, state.stanceRatio(), 1e-6f);
        assertFalse(state.isStanceBroken());

        // Full meter derives broken even without the wire flag.
        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 10, 0, 1000.0f, 1000.0f, 2), 1_100L);
        assertEquals(1.0f, state.stanceRatio(), 1e-6f);
        assertTrue(state.isStanceBroken());

        // Flag alone also reports broken on a fresh state.
        BossRenderClientState flagged = new BossRenderClientState();
        flagged.acceptSnapshot(
                snapV2(id, 0.0, 10000.0, 10, BossRenderSnapshot.FLAG_STANCE_BROKEN, 0.0f, 1000.0f, 1), 1_000L);
        assertTrue(flagged.isStanceBroken());
        assertFalse(new BossRenderClientState().isStanceBroken());
        assertEquals(0.0f, new BossRenderClientState().stanceRatio(), 1e-6f);
    }

    @Test
    void stanceBreakGaugeAndBannerTrackRisingEdgeHoldAndResolution() {
        // V3.16: gauge duration synced to the server's 3.0s stagger window.
        assertEquals(3_000L, BossRenderClientState.STANCE_BREAK_DURATION_MS);
        assertEquals(2_000L, BossRenderClientState.STANCE_BREAK_BANNER_MS);
        assertEquals(950L, BossRenderClientState.PARRY_BANNER_MS);

        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();
        // Idle queries before any break: everything reads zero.
        assertEquals(0.0f, state.stanceBreakRemainingRatio(1_000L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakBannerAlpha(1_000L), 1e-6f);
        assertEquals(0.0f, state.parryBannerAlpha(1_000L), 1e-6f);

        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 10, 0, 0.0f, 1000.0f, 1), 1_000L);
        assertEquals(0.0f, state.stanceBreakRemainingRatio(1_050L), 1e-6f);

        // Rising edge at t=1100 (wire flag): gauge full, banner fades in.
        state.acceptSnapshot(
                snapV2(id, 0.0, 10000.0, 10, BossRenderSnapshot.FLAG_STANCE_BROKEN, 0.0f, 1000.0f, 2), 1_100L);
        assertEquals(1.0f, state.stanceBreakRemainingRatio(1_100L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakBannerAlpha(1_100L), 1e-6f);
        assertEquals(0.5f, state.stanceBreakBannerAlpha(1_170L), 1e-6f);
        assertEquals(1.0f, state.stanceBreakBannerAlpha(1_240L), 1e-6f);
        // 3000ms gauge: half drained at +1500ms, fully drained at +3000ms.
        assertEquals(0.5f, state.stanceBreakRemainingRatio(2_600L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakRemainingRatio(4_100L), 1e-6f);
        // 2000ms banner: hold to +1400ms, half faded at +1700ms, gone at +2000ms.
        assertEquals(1.0f, state.stanceBreakBannerAlpha(2_500L), 1e-6f);
        assertEquals(0.5f, state.stanceBreakBannerAlpha(2_800L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakBannerAlpha(3_100L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakRemainingRatio(5_100L), 1e-6f);

        // A level-held flag must not re-stamp: gauge/banner still run from t=1100.
        state.acceptSnapshot(
                snapV2(id, 0.0, 10000.0, 10, BossRenderSnapshot.FLAG_STANCE_BROKEN, 0.0f, 1000.0f, 3), 2_000L);
        assertEquals(0.5f, state.stanceBreakRemainingRatio(2_600L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakBannerAlpha(3_100L), 1e-6f);

        // Resolution clears the stamp immediately.
        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 0, 0, 0.0f, 1000.0f, 4), 3_200L);
        assertEquals(0.0f, state.stanceBreakRemainingRatio(3_300L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakBannerAlpha(3_300L), 1e-6f);

        // A filled meter (no wire flag) is the same rising edge.
        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 10, 0, 1000.0f, 1000.0f, 5), 4_000L);
        assertTrue(state.isStanceBroken());
        assertEquals(1.0f, state.stanceBreakRemainingRatio(4_000L), 1e-6f);
        assertEquals(0.5f, state.stanceBreakBannerAlpha(4_070L), 1e-6f);
        assertEquals(0.75f, state.stanceBreakRemainingRatio(4_750L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakRemainingRatio(7_000L), 1e-6f);

        // Clear wipes the stamp along with the snapshot.
        state.clear();
        assertEquals(0.0f, state.stanceBreakRemainingRatio(4_000L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakBannerAlpha(4_000L), 1e-6f);
    }

    @Test
    void parryBannerFadesInHoldsAndOutOnRisingEdgeOnly() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();
        state.acceptSnapshot(snapV2(id, 0.0, 10000.0, 2, 0, 0.0f, 1000.0f, 1), 1_000L);
        assertEquals(0.0f, state.parryBannerAlpha(1_000L), 1e-6f);

        // Rising edge at t=1100; 950ms banner: hold to +650ms, half faded at
        // +800ms, gone at +950ms.
        state.acceptSnapshot(
                snapV2(id, 0.0, 10000.0, 2, BossRenderSnapshot.FLAG_PARRY_FLASH, 0.0f, 1000.0f, 2), 1_100L);
        assertEquals(0.0f, state.parryBannerAlpha(1_100L), 1e-6f);
        assertEquals(0.5f, state.parryBannerAlpha(1_145L), 1e-6f);
        assertEquals(1.0f, state.parryBannerAlpha(1_190L), 1e-6f);
        assertEquals(1.0f, state.parryBannerAlpha(1_700L), 1e-6f);
        assertEquals(0.5f, state.parryBannerAlpha(1_900L), 1e-6f);
        assertEquals(0.0f, state.parryBannerAlpha(2_050L), 1e-6f);

        // Level-held flag does not re-stamp the banner.
        state.acceptSnapshot(
                snapV2(id, 0.0, 10000.0, 2, BossRenderSnapshot.FLAG_PARRY_FLASH, 0.0f, 1000.0f, 3), 1_500L);
        assertEquals(0.0f, state.parryBannerAlpha(2_050L), 1e-6f);

        state.clear();
        assertEquals(0.0f, state.parryBannerAlpha(1_145L), 1e-6f);
    }

    @Test
    void entitySwitchResetsStaleFlashAndStanceStamps() {
        // B-209 V3.16 patrol P1: switching to a different entity must wipe the
        // previous boss's parry / hit-flinch (flag and damage) / stance-break
        // stamps, or in-flight decays bleed onto the fresh boss.
        BossRenderClientState state = new BossRenderClientState();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        state.acceptSnapshot(snapV2(first, 0.0, 10000.0, 10, 0, 0.0f, 1000.0f, 1), 1_000L);
        // One snapshot stamps every transient: HP drop -> damageFlinch, wire
        // flags -> parryFlash / hitFlinchFlag / stanceBroken.
        int flags = BossRenderSnapshot.FLAG_PARRY_FLASH
                | BossRenderSnapshot.FLAG_HIT_FLINCH
                | BossRenderSnapshot.FLAG_STANCE_BROKEN;
        state.acceptSnapshot(snapV2(first, 0.0, 9000.0, 10, flags, 0.0f, 1000.0f, 2), 1_100L);
        assertEquals(1.0f, state.parryFlashAlpha(1_100L), 1e-6f);
        assertEquals(200L, state.parryHitstopRemainingMs(1_100L));
        assertEquals(1.0f, state.hitFlinchAlpha(1_100L), 1e-6f);
        assertEquals(1.0f, state.stanceBreakRemainingRatio(1_100L), 1e-6f);
        assertEquals(1.0f, state.parryBannerAlpha(1_190L), 1e-6f);
        assertEquals(1.0f, state.stanceBreakBannerAlpha(1_240L), 1e-6f);

        // Switch to a different entity carrying none of the flags, still inside
        // every decay window: without the reset these would all read > 0.
        state.acceptSnapshot(snapV2(second, 5.0, 10000.0, 2, 0, 0.0f, 1000.0f, 1), 1_150L);
        assertFalse(state.isStanceBroken());
        assertEquals(0.0f, state.parryFlashAlpha(1_150L), 1e-6f);
        assertEquals(0L, state.parryHitstopRemainingMs(1_150L));
        assertEquals(0.0f, state.hitFlinchAlpha(1_150L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakRemainingRatio(1_150L), 1e-6f);
        assertEquals(0.0f, state.parryBannerAlpha(1_150L), 1e-6f);
        assertEquals(0.0f, state.stanceBreakBannerAlpha(1_150L), 1e-6f);

        // The new entity's own rising edge still stamps after the reset.
        state.acceptSnapshot(
                snapV2(second, 5.0, 10000.0, 2, BossRenderSnapshot.FLAG_PARRY_FLASH, 0.0f, 1000.0f, 2), 1_200L);
        assertEquals(1.0f, state.parryFlashAlpha(1_200L), 1e-6f);
        assertEquals(1.0f, state.parryBannerAlpha(1_290L), 1e-6f);
    }

    @Test
    void hermiteInterpolationKeepsConstantVelocityAndNeverOvershoots() {
        BossRenderClientState state = new BossRenderClientState();
        UUID id = UUID.randomUUID();
        state.acceptSnapshot(snap(id, 0.0, 0.0f, 10000.0, 0.0f, 1), 1_000L);
        state.acceptSnapshot(snap(id, 2.0, 0.0f, 10000.0, 0.0f, 2), 1_100L);
        assertEquals(1.0, state.sample(1_150L).orElseThrow().renderX(), 1e-3);

        state.acceptSnapshot(snap(id, 4.0, 0.0f, 10000.0, 0.0f, 3), 1_200L);
        assertEquals(3.0, state.sample(1_250L).orElseThrow().renderX(), 1e-3);

        state.acceptSnapshot(snap(id, 6.0, 0.0f, 10000.0, 0.0f, 4), 1_300L);
        assertEquals(5.0, state.sample(1_350L).orElseThrow().renderX(), 1e-3);
        // Segment endpoint is exact.
        assertEquals(6.0, state.sample(1_400L).orElseThrow().renderX(), 1e-3);

        // Abrupt stop: the boss halts at x=6, interpolation must pin there (no slide past).
        state.acceptSnapshot(snap(id, 6.0, 0.0f, 10000.0, 0.0f, 5), 1_400L);
        for (long t = 1_400L; t <= 1_600L; t += 25L) {
            double rx = state.sample(t).orElseThrow().renderX();
            assertTrue(rx >= 6.0 - 1e-6 && rx <= 6.0 + 1e-6, "overshoot at t=" + t + " x=" + rx);
        }

        // Reversal stays inside the segment bounds at every sample.
        state.acceptSnapshot(snap(id, 0.0, 0.0f, 10000.0, 0.0f, 6), 1_500L);
        for (long t = 1_500L; t <= 1_600L; t += 10L) {
            double rx = state.sample(t).orElseThrow().renderX();
            assertTrue(rx >= -1e-6 && rx <= 6.0 + 1e-6, "reversal overshoot at t=" + t + " x=" + rx);
        }
    }
}
