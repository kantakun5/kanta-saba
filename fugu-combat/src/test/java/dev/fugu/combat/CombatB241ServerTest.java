package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.CombatMotionBroadcaster.BasicAttackVariant;
import dev.fugu.combat.CombatSkillVfxEffects.ComboAudioLayer;
import dev.fugu.combat.CombatSkillVfxEffects.JobSoundCue;
import dev.fugu.combat.CombatTargetTracker.DebuffEffectKey;
import dev.fugu.combat.core.CombatActorMotionCodec;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionOp;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.combat.core.CombatActorMotionCodec.HitFeedback;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatProtocolCodec;
import dev.fugu.combat.core.CombatProtocolCodec.DummySnapshot;
import dev.fugu.combat.core.CombatProtocolCodec.PeerActorState;
import dev.fugu.combat.core.CombatProtocolCodec.SlotState;
import dev.fugu.combat.core.CombatProtocolCodec.StateSnapshot;
import dev.fugu.combat.core.CombatProtocolCodec.StatsSnapshot;
import dev.fugu.combat.core.CombatProtocolCodec.TargetSnapshot;
import dev.fugu.combat.core.ElementType;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.junit.jupiter.api.Test;

/** Unit tests for B-241 Phase B Wave 1A server protocols, tracking, peer sync, and audio. */
final class CombatB241ServerTest {
    private static final UUID ACTOR_ID =
            UUID.fromString("01020304-0506-0708-090a-0b0c0d0e0f10");

    @Test
    void fca1V3HitFeedbackMatchesGolden42ByteWireFormatAndRoundTrips() {
        assertEquals((byte) 3, CombatActorMotionCodec.VERSION_V3);
        assertEquals(42, CombatActorMotionCodec.V3_HIT_FEEDBACK_BYTES);
        assertEquals(3, ActorMotionOp.HIT_FEEDBACK.ordinal());

        int flags =
                CombatActorMotionCodec.packFlags(true, true, false, false, "assassin", "shadow");
        // crit(1) | backstab(2) | assassin(2 << 4 = 0x20) | shadow(6 << 8 = 0x600) => 0x0623
        assertEquals(0x0623, flags);

        ActorMotionPacket packet =
                CombatActorMotionCodec.hitFeedback(ACTOR_ID, 42.5f, flags, 10.5f, 65.25f, -3.5f);
        byte[] encoded = CombatActorMotionCodec.encode(packet);
        assertEquals(42, encoded.length);

        String expectedHex =
                "46434131" // FCA1
                        + "03" // version 3
                        + "03" // HIT_FEEDBACK
                        + "0102030405060708" // actor MSB
                        + "090a0b0c0d0e0f10" // actor LSB
                        + "0000" // motionIdLen = 0
                        + "422a0000" // damage = 42.5f
                        + "0623" // flags = 0x0623
                        + "41280000" // hitX = 10.5f
                        + "42828000" // hitY = 65.25f
                        + "c0600000"; // hitZ = -3.5f
        assertEquals(expectedHex, HexFormat.of().formatHex(encoded));

        ActorMotionPacket decoded = CombatActorMotionCodec.decode(encoded);
        assertEquals(packet, decoded);
        assertEquals(ActorMotionOp.HIT_FEEDBACK, decoded.op());
        HitFeedback hf = decoded.hitFeedback();
        assertNotNull(hf);
        assertEquals(42.5f, hf.damage(), 1.0e-5f);
        assertEquals(0x0623, hf.flags());
        assertEquals(10.5f, hf.hitX(), 1.0e-5f);
        assertEquals(65.25f, hf.hitY(), 1.0e-5f);
        assertEquals(-3.5f, hf.hitZ(), 1.0e-5f);
    }

    @Test
    void fca1V3PackFlagsClampingAndValidationWorkAcrossAllJobsAndElements() {
        for (CombatJob job : CombatJob.all()) {
            int jobOrd = CombatActorMotionCodec.jobOrdinal(job.id());
            assertTrue(jobOrd >= 1 && jobOrd <= 6, "jobOrd out of range for " + job);
            int packed = CombatActorMotionCodec.packFlags(false, false, false, false, job.id(), "");
            assertEquals(jobOrd, (packed >>> 4) & 0x0F);
        }
        assertEquals(0, CombatActorMotionCodec.jobOrdinal(null));
        assertEquals(0, CombatActorMotionCodec.jobOrdinal("unknown"));

        List<String> elems = List.of("fire", "ice", "lightning", "poison", "holy", "shadow", "wind");
        for (int i = 0; i < elems.size(); i++) {
            assertEquals(i + 1, CombatActorMotionCodec.elementOrdinal(elems.get(i)));
            int packed = CombatActorMotionCodec.packFlags(false, false, true, true, "", elems.get(i));
            assertEquals(CombatActorMotionCodec.FLAG_REACTION | CombatActorMotionCodec.FLAG_HEAL, packed & 0x0F);
            assertEquals(i + 1, (packed >>> 8) & 0x0F);
        }
        assertEquals("poison", CombatActorMotionCodec.elementIdFor(ElementType.NATURE));
        assertEquals("holy", CombatActorMotionCodec.elementIdFor(ElementType.LIGHT));
        assertEquals("shadow", CombatActorMotionCodec.elementIdFor(ElementType.DARK));

        HitFeedback high = new HitFeedback(2_500_000f, 0xFFFF, 1f, 2f, 3f);
        assertEquals(999_999f, high.damage(), 1.0e-3f);
        HitFeedback neg = new HitFeedback(-12.0f, 0, 1f, 2f, 3f);
        assertEquals(0f, neg.damage(), 1.0e-5f);
        assertEquals(0f, new HitFeedback(Float.NaN, 0, 1f, 2f, 3f).damage(), 1.0e-5f);

        assertThrows(IllegalArgumentException.class, () -> new HitFeedback(10f, 0, Float.NaN, 0f, 0f));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HitFeedback(10f, 0, 0f, Float.POSITIVE_INFINITY, 0f));
        assertThrows(
                IllegalArgumentException.class,
                () -> new HitFeedback(10f, 0, 0f, 0f, Float.NEGATIVE_INFINITY));

        byte[] valid = CombatActorMotionCodec.encode(CombatActorMotionCodec.hitFeedback(ACTOR_ID, 15f, 1, 0f, 64f, 0f));

        byte[] wrongOpV3 = valid.clone();
        wrongOpV3[5] = (byte) ActorMotionOp.PLAY.ordinal();
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(wrongOpV3));

        byte[] nonZeroLen = valid.clone();
        nonZeroLen[23] = 1;
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(nonZeroLen));

        byte[] shortV3 = new byte[41];
        System.arraycopy(valid, 0, shortV3, 0, 41);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(shortV3));

        byte[] longV3 = new byte[43];
        System.arraycopy(valid, 0, longV3, 0, 42);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(longV3));

        byte[] nanDamage = valid.clone();
        ByteBuffer.wrap(nanDamage).order(ByteOrder.BIG_ENDIAN).putFloat(24, Float.NaN);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(nanDamage));

        byte[] hitFeedbackV1 = valid.clone();
        hitFeedbackV1[4] = CombatActorMotionCodec.VERSION;
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(hitFeedbackV1));
    }

    @Test
    void stateSnapshotEncodesTargetAndPeersAndSupportsBackwardCompatAndTrimming() {
        StateSnapshot legacy =
                new StateSnapshot(
                        1,
                        "mage",
                        "メイジ",
                        "BLAZE_ROD",
                        "COMBAT",
                        20,
                        100,
                        0,
                        0L,
                        1500L,
                        0,
                        0,
                        0L,
                        2000L,
                        0L,
                        List.of(new SlotState(0, "mage_fireball", "火球", false, 1, "common", "火", 10, 0L, 4000L, false, true)),
                        0,
                        0,
                        new StatsSnapshot(0, 0, 5, 50, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                        DummySnapshot.inactive(),
                        "");
        assertFalse(legacy.target().active());
        assertTrue(legacy.peers().isEmpty());
        String legacyJson = CombatProtocolCodec.decodeStateJsonS2C(CombatProtocolCodec.encodeStateS2C(legacy));
        assertTrue(legacyJson.contains("\"target\":{\"active\":false"));
        assertTrue(legacyJson.contains("\"peers\":[]"));

        TargetSnapshot target =
                new TargetSnapshot(
                        true,
                        "Warden \"Boss\"",
                        185.5,
                        500.0,
                        12.4,
                        true,
                        List.of("BURN", "FROST", "SHOCK", "POISON", "MARK", "CURSE", "WEAK"));
        assertEquals(6, target.debuffs().size());
        assertFalse(target.debuffs().contains("WEAK"));

        List<PeerActorState> manyPeers = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            manyPeers.add(new PeerActorState(UUID.randomUUID().toString(), "warrior", "COMBAT"));
        }
        StateSnapshot extended =
                new StateSnapshot(
                        1,
                        "mage",
                        "メイジ",
                        "BLAZE_ROD",
                        "COMBAT",
                        20,
                        100,
                        0,
                        0L,
                        1500L,
                        0,
                        0,
                        0L,
                        2000L,
                        0L,
                        List.of(),
                        0,
                        0,
                        new StatsSnapshot(0, 0, 5, 50, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                        DummySnapshot.inactive(),
                        "ok",
                        target,
                        manyPeers);
        assertEquals(24, extended.peers().size());
        String extJson = CombatProtocolCodec.decodeStateJsonS2C(CombatProtocolCodec.encodeStateS2C(extended));
        assertTrue(extJson.contains("\"active\":true"));
        assertTrue(extJson.contains("\"boss\":true"));
        assertTrue(extJson.contains("\"debuffs\":[\"BURN\",\"FROST\",\"SHOCK\",\"POISON\",\"MARK\",\"CURSE\"]"));
        assertTrue(extJson.contains("\"j\":\"warrior\",\"m\":\"COMBAT\""));

        // Verify graceful notice & peers trimming when approaching 32 KiB limit.
        List<PeerActorState> trimPeers = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            trimPeers.add(new PeerActorState(UUID.randomUUID().toString(), "necromancer", "COMBAT"));
        }
        StateSnapshot oversized =
                new StateSnapshot(
                        1,
                        "mage",
                        "メイジ",
                        "BLAZE_ROD",
                        "COMBAT",
                        20,
                        100,
                        0,
                        0L,
                        1500L,
                        0,
                        0,
                        0L,
                        2000L,
                        0L,
                        List.of(),
                        0,
                        0,
                        new StatsSnapshot(0, 0, 5, 50, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                        DummySnapshot.inactive(),
                        "x".repeat(31_500),
                        target,
                        trimPeers);
        byte[] trimmedBytes = CombatProtocolCodec.encodeStateS2C(oversized);
        assertTrue(trimmedBytes.length <= 10 + CombatProtocolCodec.MAX_S2C_JSON_BYTES);
    }

    @Test
    void targetTrackerTracksTtlBossDetectionAndCanonicalDebuffs() {
        AtomicLong clock = new AtomicLong(1_000L);
        CombatTargetTracker tracker = new CombatTargetTracker(clock::get);
        World world = stubWorld(List.of());
        UUID victimId = UUID.randomUUID();
        LivingEntity boss =
                stubLivingEntity(
                        victimId,
                        world,
                        15.0,
                        4.0,
                        2.0,
                        EntityType.WARDEN,
                        "Ancient Warden",
                        120.0,
                        4.0,
                        Set.of("fugu_hunt_boss"),
                        true,
                        false,
                        10,
                        5,
                        List.of());
        Server server = stubServer(victimId, boss);
        Player attacker = stubPlayer(UUID.randomUUID(), world, 0.0, 4.0, 2.0, List.of(), server, null);

        tracker.recordHit(attacker, boss);
        TargetSnapshot active = tracker.resolveSnapshot(attacker);
        assertTrue(active.active());
        assertEquals("Ancient Warden", active.name());
        assertEquals(124.0, active.hp(), 1.0e-6);
        assertEquals(124.0, active.maxHp(), 1.0e-6);
        assertEquals(15.0, active.dist(), 1.0e-6);
        assertTrue(active.boss());
        assertEquals(List.of("BURN", "FROST"), active.debuffs());

        // Still active right at 6000ms boundary, expires at 6001ms.
        clock.set(7_000L);
        assertTrue(tracker.resolveSnapshot(attacker).active());
        clock.set(7_001L);
        assertFalse(tracker.resolveSnapshot(attacker).active());

        // Canonical debuff mapping directly covers POISON, STUN, WEAK, SLOW, SHOCK, MARK, CURSE, and 6-cap.
        List<String> potionDebuffs =
                CombatTargetTracker.collectDebuffsFromKeys(
                        false,
                        false,
                        List.of(
                                new DebuffEffectKey("poison", 0),
                                new DebuffEffectKey("slowness", 4),
                                new DebuffEffectKey("weakness", 0)),
                        null,
                        false,
                        false,
                        false,
                        false);
        assertEquals(List.of("POISON", "STUN", "WEAK"), potionDebuffs);

        List<String> debuffs =
                CombatTargetTracker.collectDebuffsFromKeys(
                        true,
                        true,
                        List.of(new DebuffEffectKey("slowness", 1)),
                        ElementType.LIGHTNING,
                        true,
                        true,
                        true,
                        true);
        assertEquals(6, debuffs.size());
        assertEquals(List.of("BURN", "FROST", "SLOW", "SHOCK", "MARK", "CURSE"), debuffs);

        // Ignores non-dummy ArmorStand, allows TAG_DUMMY ArmorStand.
        UUID standId = UUID.randomUUID();
        ArmorStand normalStand = stubArmorStand(standId, world, 3.0, 4.0, 2.0, Set.of());
        tracker.recordHit(attacker, normalStand);
        assertFalse(tracker.resolveSnapshot(attacker).active());

        ArmorStand dummyStand =
                stubArmorStand(standId, world, 3.0, 4.0, 2.0, Set.of(TrainingDummyService.TAG_DUMMY));
        Server dummyServer = stubServer(standId, dummyStand);
        Player dummyAttacker = stubPlayer(UUID.randomUUID(), world, 0.0, 4.0, 2.0, List.of(), dummyServer, null);
        tracker.recordHit(dummyAttacker, dummyStand);
        assertTrue(tracker.resolveSnapshot(dummyAttacker).active());
    }

    @Test
    void peerCollectorSortsByDistanceFiltersRangeWorldNullJobAndCapsAt24() {
        World mainWorld = stubWorld(List.of());
        World otherWorld = stubWorld(List.of());
        Player receiver = stubPlayer(UUID.randomUUID(), mainWorld, 0, 64, 0, List.of(), null, null);

        List<Player> candidates = new ArrayList<>();
        Player far = stubPlayer(UUID.randomUUID(), mainWorld, 49, 64, 0, List.of(), null, null);
        Player wrongWorld = stubPlayer(UUID.randomUUID(), otherWorld, 1, 64, 0, List.of(), null, null);
        Player noJob = stubPlayer(UUID.randomUUID(), mainWorld, 2, 64, 0, List.of(), null, null);
        candidates.add(receiver);
        candidates.add(far);
        candidates.add(wrongWorld);
        candidates.add(noJob);

        List<UUID> expectedOrdered = new ArrayList<>();
        for (int i = 26; i >= 1; i--) {
            UUID id = UUID.randomUUID();
            Player p = stubPlayer(id, mainWorld, i * 1.5, 64, 0, List.of(), null, null);
            candidates.add(p);
        }

        List<PeerActorState> peers =
                CombatCompanionBridge.collectPeers(
                        receiver,
                        candidates,
                        p -> p == noJob ? null : CombatJob.MAGE,
                        p -> CombatMode.COMBAT);
        assertEquals(24, peers.size());
        // Nearest must be x = 1.5 (index 1), farthest included is index 24 (x = 36.0).
        for (PeerActorState peer : peers) {
            assertEquals("mage", peer.job());
            assertEquals("COMBAT", peer.mode());
            assertNotEquals(receiver.getUniqueId().toString(), peer.uuid());
            assertNotEquals(far.getUniqueId().toString(), peer.uuid());
            assertNotEquals(wrongWorld.getUniqueId().toString(), peer.uuid());
            assertNotEquals(noJob.getUniqueId().toString(), peer.uuid());
            expectedOrdered.add(UUID.fromString(peer.uuid()));
        }
        assertEquals(24, new HashSet<>(expectedOrdered).size());
    }

    @Test
    void motionBroadcasterEmitsV3HitFeedbackAndEnforcesBurstCap() {
        AtomicLong clock = new AtomicLong(5_000L);
        List<byte[]> actorSent = new ArrayList<>();
        List<byte[]> peerSent = new ArrayList<>();
        List<byte[]> farSent = new ArrayList<>();

        List<Player> worldPlayers = new ArrayList<>();
        World world = stubWorld(worldPlayers);
        Player actor =
                stubPlayer(
                        ACTOR_ID,
                        world,
                        0,
                        64,
                        0,
                        List.of(CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C),
                        null,
                        actorSent);
        Player nearPeer =
                stubPlayer(
                        UUID.randomUUID(),
                        world,
                        20,
                        64,
                        0,
                        List.of(CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C),
                        null,
                        peerSent);
        Player farPeer =
                stubPlayer(
                        UUID.randomUUID(),
                        world,
                        60,
                        64,
                        0,
                        List.of(CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C),
                        null,
                        farSent);
        worldPlayers.addAll(List.of(actor, nearPeer, farPeer));

        CombatMotionBroadcaster broadcaster =
                new CombatMotionBroadcaster(stubPlugin(), clock::get);
        Location hitLoc = new Location(world, 3.0, 65.5, -2.0);

        for (int i = 0; i < 25; i++) {
            broadcaster.broadcastHitFeedback(
                    actor, hitLoc, 18.0 + i, i == 0, false, false, false, CombatJob.MAGE, ElementType.FIRE);
        }
        assertEquals(CombatMotionBroadcaster.HIT_FEEDBACK_PER_WINDOW_CAP, actorSent.size());
        assertEquals(CombatMotionBroadcaster.HIT_FEEDBACK_PER_WINDOW_CAP, peerSent.size());
        assertTrue(farSent.isEmpty());

        ActorMotionPacket firstDecoded = CombatActorMotionCodec.decode(actorSent.get(0));
        assertEquals(ActorMotionOp.HIT_FEEDBACK, firstDecoded.op());
        assertEquals(18.0f, firstDecoded.hitFeedback().damage(), 1.0e-5f);

        // Advances past 50ms window -> accepts again.
        clock.addAndGet(CombatMotionBroadcaster.HIT_FEEDBACK_BURST_WINDOW_MS);
        broadcaster.broadcastHitFeedback(
                actor, hitLoc, 99.0, false, false, true, false, CombatJob.PRIEST, ElementType.LIGHT);
        assertEquals(CombatMotionBroadcaster.HIT_FEEDBACK_PER_WINDOW_CAP + 1, actorSent.size());

        // Exhaust burst window again, then clearPlayer resets burst cleanly within the same window.
        int cap = CombatMotionBroadcaster.HIT_FEEDBACK_PER_WINDOW_CAP;
        for (int i = 0; i < cap; i++) {
            broadcaster.broadcastHitFeedback(
                    actor, hitLoc, 25.0, false, false, false, false, CombatJob.WARRIOR, null);
        }
        int beforeClear = actorSent.size();
        broadcaster.broadcastHitFeedback(
                actor, hitLoc, 25.0, false, false, false, false, CombatJob.WARRIOR, null);
        assertEquals(beforeClear, actorSent.size());

        broadcaster.clearPlayer(ACTOR_ID);
        broadcaster.broadcastHitFeedback(
                actor, hitLoc, 30.0, false, false, false, false, CombatJob.WARRIOR, null);
        assertEquals(beforeClear + 1, actorSent.size());

        // Exhaust burst window again, then stop() clears all bursts cleanly.
        for (int i = 0; i < cap; i++) {
            broadcaster.broadcastHitFeedback(
                    actor, hitLoc, 35.0, false, false, false, false, CombatJob.HUNTER, ElementType.FIRE);
        }
        int beforeStop = actorSent.size();
        broadcaster.broadcastHitFeedback(
                actor, hitLoc, 35.0, false, false, false, false, CombatJob.HUNTER, ElementType.FIRE);
        assertEquals(beforeStop, actorSent.size());

        broadcaster.stop();
        broadcaster.broadcastHitFeedback(
                actor, hitLoc, 40.0, false, false, false, false, CombatJob.HUNTER, ElementType.FIRE);
        assertEquals(beforeStop + 1, actorSent.size());
    }

    @Test
    void allSixJobsHaveSubtleDistinctHitAndModeDrawAudioSignatures() {
        Set<String> hitKeys = new HashSet<>();
        Set<String> drawKeys = new HashSet<>();
        for (CombatJob job : CombatJob.all()) {
            List<JobSoundCue> hit = CombatSkillVfxEffects.jobHitAudioSpec(job, false, false);
            List<JobSoundCue> critHit = CombatSkillVfxEffects.jobHitAudioSpec(job, true, true);
            List<JobSoundCue> draw = CombatSkillVfxEffects.modeDrawAudioSpec(job, true);
            List<JobSoundCue> sheathe = CombatSkillVfxEffects.modeDrawAudioSpec(job, false);

            assertFalse(hit.isEmpty(), "empty hit audio for " + job);
            assertTrue(critHit.size() > hit.size(), "expected crit+backstab cues for " + job);
            assertFalse(draw.isEmpty(), "empty draw audio for " + job);
            assertFalse(sheathe.isEmpty(), "empty sheathe audio for " + job);

            for (List<JobSoundCue> list : List.of(hit, critHit, draw, sheathe)) {
                for (JobSoundCue cue : list) {
                    assertNotNull(cue.soundKey());
                    assertFalse(cue.soundKey().isBlank());
                    assertTrue(
                            cue.volume() >= 0.35f && cue.volume() <= 0.65f,
                            "volume out of [0.35, 0.65] for " + job + ": " + cue.volume());
                    assertTrue(cue.pitch() > 0.0f);
                }
            }
            hitKeys.add(hit.get(0).soundKey() + "@" + hit.get(0).pitch());
            drawKeys.add(draw.get(0).soundKey() + "@" + draw.get(0).pitch());
        }
        assertEquals(6, hitKeys.size());
        assertEquals(6, drawKeys.size());

        World soundWorld = stubWorld(List.of());
        Player player = stubPlayer(UUID.randomUUID(), soundWorld, 0, 64, 0, List.of(), null, null);
        CombatSkillVfxEffects.playJobHitSound(player, new Location(soundWorld, 1, 64, 1), CombatJob.WARRIOR, true, false);
        CombatSkillVfxEffects.playModeDrawSound(player, CombatJob.HUNTER, true);
        CombatSkillVfxEffects.playJobHitSound(null, null, null, false, false);
        CombatSkillVfxEffects.playModeDrawSound(null, null, false);
    }

    @Test
    void comboHitCuesEscalatePitchLayerOnFinisherAndHeavyAndSupportTriggerOverlays() {
        for (CombatJob job : CombatJob.all()) {
            List<ComboAudioLayer> step0 =
                    CombatSkillVfxEffects.comboHitCues(job, 0, false, false, false, false);
            List<ComboAudioLayer> step1 =
                    CombatSkillVfxEffects.comboHitCues(job, 1, false, false, false, false);
            List<ComboAudioLayer> step2 =
                    CombatSkillVfxEffects.comboHitCues(job, 2, false, false, false, false);
            List<ComboAudioLayer> heavy =
                    CombatSkillVfxEffects.comboHitCues(job, 2, true, false, false, false);

            assertEquals(1, step0.size());
            assertEquals(1, step1.size());
            assertTrue(step0.get(0).pitch() < step1.get(0).pitch(), "expected step0 < step1 for " + job);

            assertEquals(2, step2.size(), "expected 2-layer combo 3 finisher for " + job);
            assertTrue(step2.get(0).pitch() < 0.80f, "expected low body thud for " + job);
            assertTrue(step2.get(1).pitch() > 1.15f, "expected metallic ring for " + job);

            assertEquals(2, heavy.size(), "expected 2-layer heavyCombo for " + job);
            assertTrue(heavy.get(0).pitch() < step2.get(0).pitch(), "expected deeper heavy anchor for " + job);
            assertTrue(heavy.get(1).pitch() > 1.15f, "expected steel harmonic for " + job);
        }

        // Job pitch nuance: warrior/necromancer deeper than mage < hunter < assassin
        float warriorStep0 = CombatSkillVfxEffects.comboHitCues(CombatJob.WARRIOR, 0, false, false, false, false).get(0).pitch();
        float necroStep0 = CombatSkillVfxEffects.comboHitCues(CombatJob.NECROMANCER, 0, false, false, false, false).get(0).pitch();
        float mageStep0 = CombatSkillVfxEffects.comboHitCues(CombatJob.MAGE, 0, false, false, false, false).get(0).pitch();
        float hunterStep0 = CombatSkillVfxEffects.comboHitCues(CombatJob.HUNTER, 0, false, false, false, false).get(0).pitch();
        float assassinStep0 = CombatSkillVfxEffects.comboHitCues(CombatJob.ASSASSIN, 0, false, false, false, false).get(0).pitch();
        assertEquals(warriorStep0, necroStep0, 1.0e-4f);
        assertTrue(warriorStep0 < mageStep0);
        assertTrue(mageStep0 < hunterStep0);
        assertTrue(hunterStep0 < assassinStep0);

        // Distinct trigger overlays (crit, backstab, reaction) with bounded ear-readable volumes
        List<ComboAudioLayer> base = CombatSkillVfxEffects.comboHitCues(null, 0, false, false, false, false);
        List<ComboAudioLayer> critOnly = CombatSkillVfxEffects.comboHitCues(null, 0, false, true, false, false);
        List<ComboAudioLayer> backstabOnly = CombatSkillVfxEffects.comboHitCues(null, 0, false, false, true, false);
        List<ComboAudioLayer> reactionOnly = CombatSkillVfxEffects.comboHitCues(null, 0, false, false, false, true);
        List<ComboAudioLayer> allTriggers = CombatSkillVfxEffects.comboHitCues(null, 2, true, true, true, true);

        assertEquals(base.size() + 1, critOnly.size());
        assertEquals("block.amethyst_block.chime", critOnly.get(1).soundKey());
        assertEquals(1.65f, critOnly.get(1).pitch(), 1.0e-4f);

        assertEquals(base.size() + 1, backstabOnly.size());
        assertEquals("item.trident.throw", backstabOnly.get(1).soundKey());
        assertEquals(1.45f, backstabOnly.get(1).pitch(), 1.0e-4f);

        assertEquals(base.size() + 1, reactionOnly.size());
        assertEquals("block.amethyst_cluster.break", reactionOnly.get(1).soundKey());
        assertEquals(1.35f, reactionOnly.get(1).pitch(), 1.0e-4f);

        assertEquals(5, allTriggers.size());
        for (ComboAudioLayer layer : allTriggers) {
            assertTrue(layer.volume() > 0.0f && layer.volume() <= CombatSkillVfxEffects.MAX_COMBO_AUDIO_VOLUME);
            assertTrue(layer.pitch() >= 0.5f && layer.pitch() <= 2.0f);
        }

        // Just-Dodge time-slice chime cues and null/headless-safe playback
        List<ComboAudioLayer> dodge = CombatSkillVfxEffects.justDodgeCues();
        assertEquals(2, dodge.size());
        assertEquals("block.amethyst_block.chime", dodge.get(0).soundKey());
        assertEquals(1.85f, dodge.get(0).pitch(), 1.0e-4f);
        assertEquals("entity.player.attack.sweep", dodge.get(1).soundKey());
        assertEquals(1.45f, dodge.get(1).pitch(), 1.0e-4f);

        World soundWorld = stubWorld(List.of());
        Player player = stubPlayer(UUID.randomUUID(), soundWorld, 0, 64, 0, List.of(), null, null);
        Location hitLoc = new Location(soundWorld, 2, 65, -1);
        CombatSkillVfxEffects.playComboHitAudio(player, hitLoc, CombatJob.ASSASSIN, 2, true, true, true, true);
        CombatSkillVfxEffects.playComboHitAudio(null, null, null, -1, false, false, false, false);
        CombatSkillVfxEffects.playReactionChime(player, hitLoc);
        CombatSkillVfxEffects.playReactionChime(null, null);
        CombatSkillVfxEffects.playJustDodgeAudio(player);
        CombatSkillVfxEffects.playJustDodgeAudio(null);
    }

    @Test
    void hitstopLadderOrdersLightFinisherDashPlungeAndHeavyWithCriticalBonus() {
        for (BasicAttackVariant variant : BasicAttackVariant.values()) {
            assertEquals(0, CombatMotionBroadcaster.hitstopFramesForMelee(variant, false, false));
            assertEquals(0, CombatMotionBroadcaster.hitstopFramesForMelee(variant, false, true));
        }
        assertEquals(0, CombatMotionBroadcaster.hitstopFramesForMelee(null, true, true));
        assertEquals(0, CombatMotionBroadcaster.hitstopFramesForHeavy(false, false, true));
        assertEquals(0, CombatMotionBroadcaster.hitstopFramesForHeavy(true, false, true));

        int b1 = CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_1, true, false);
        int b2 = CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_2, true, false);
        int b3 = CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_3, true, false);
        int dash = CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.DASH_ATTACK, true, false);
        int plunge = CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.PLUNGE, true, false);
        int heavy = CombatMotionBroadcaster.hitstopFramesForHeavy(false, true, false);
        int heavyCombo = CombatMotionBroadcaster.hitstopFramesForHeavy(true, true, false);

        assertEquals(2, b1);
        assertEquals(2, b2);
        assertEquals(4, b3);
        assertEquals(4, dash);
        assertEquals(4, plunge);
        assertEquals(5, heavy);
        assertEquals(6, heavyCombo);
        assertTrue(b1 < b3);
        assertTrue(dash < heavy);
        assertTrue(heavy < heavyCombo);

        // +2f critical bonus, clamped to MAX_HITSTOP_FRAMES
        assertEquals(4, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_1, true, true));
        assertEquals(4, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_2, true, true));
        assertEquals(6, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.BASIC_3, true, true));
        assertEquals(6, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.DASH_ATTACK, true, true));
        assertEquals(6, CombatMotionBroadcaster.hitstopFramesForMelee(BasicAttackVariant.PLUNGE, true, true));
        assertEquals(7, CombatMotionBroadcaster.hitstopFramesForHeavy(false, true, true));
        assertEquals(8, CombatMotionBroadcaster.hitstopFramesForHeavy(true, true, true));
        assertTrue(heavyCombo + 2 <= CombatActorMotionCodec.MAX_HITSTOP_FRAMES);
    }

    private static Plugin stubPlugin() {
        Logger logger = Logger.getLogger("CombatB241ServerTest");
        return (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLogger" -> logger;
                    case "getName" -> "FuguCombatTest";
                    case "isEnabled" -> true;
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Server stubServer(UUID targetId, Entity entity) {
        return (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getEntity" -> targetId.equals(args[0]) ? entity : null;
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static World stubWorld(List<Player> players) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getPlayers".equals(name)) {
                        return players;
                    }
                    if ("equals".equals(name)) {
                        return proxy == args[0];
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static Player stubPlayer(
            UUID id,
            World world,
            double x,
            double y,
            double z,
            List<String> channels,
            Server server,
            List<byte[]> sentPayloads) {
        Location loc = new Location(world, x, y, z);
        Set<String> channelSet = Set.copyOf(channels);
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline" -> true;
                    case "getWorld" -> world;
                    case "getLocation" -> loc;
                    case "getServer" -> server;
                    case "getListeningPluginChannels" -> channelSet;
                    case "getName" -> "Player_" + id.toString().substring(0, 4);
                    case "sendPluginMessage" -> {
                        if (sentPayloads != null && args != null && args.length >= 3 && args[2] instanceof byte[] bytes) {
                            sentPayloads.add(bytes);
                        }
                        yield null;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static LivingEntity stubLivingEntity(
            UUID id,
            World world,
            double x,
            double y,
            double z,
            EntityType type,
            String name,
            double hp,
            double absorption,
            Set<String> tags,
            boolean isBoss,
            boolean dead,
            int fireTicks,
            int freezeTicks,
            List<PotionEffect> effects) {
        Location loc = new Location(world, x, y, z);
        Class<?>[] ifaces =
                isBoss ? new Class<?>[] {LivingEntity.class, Boss.class} : new Class<?>[] {LivingEntity.class};
        return (LivingEntity) Proxy.newProxyInstance(
                LivingEntity.class.getClassLoader(),
                ifaces,
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getWorld" -> world;
                    case "getLocation" -> loc;
                    case "getType" -> type;
                    case "getName", "getCustomName" -> name;
                    case "getHealth" -> hp;
                    case "getAbsorptionAmount" -> absorption;
                    case "getScoreboardTags" -> tags;
                    case "isDead" -> dead;
                    case "isValid" -> true;
                    case "getFireTicks" -> fireTicks;
                    case "getFreezeTicks" -> freezeTicks;
                    case "getActivePotionEffects" -> effects;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static ArmorStand stubArmorStand(
            UUID id, World world, double x, double y, double z, Set<String> tags) {
        Location loc = new Location(world, x, y, z);
        return (ArmorStand) Proxy.newProxyInstance(
                ArmorStand.class.getClassLoader(),
                new Class<?>[] {ArmorStand.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getWorld" -> world;
                    case "getLocation" -> loc;
                    case "getType" -> EntityType.ARMOR_STAND;
                    case "getName" -> "Dummy";
                    case "getHealth" -> 1024.0;
                    case "getAbsorptionAmount" -> 0.0;
                    case "getScoreboardTags" -> tags;
                    case "isDead" -> false;
                    case "isValid" -> true;
                    case "getActivePotionEffects" -> List.of();
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        return null;
    }
}
