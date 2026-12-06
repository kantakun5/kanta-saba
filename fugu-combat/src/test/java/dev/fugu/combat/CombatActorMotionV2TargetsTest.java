package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatActorMotionCodec;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionOp;
import dev.fugu.combat.core.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.combat.core.CombatActorMotionCodec.TargetPoint;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

final class CombatActorMotionV2TargetsTest {
    private static final UUID ACTOR_ID =
            UUID.fromString("01020304-0506-0708-090a-0b0c0d0e0f10");

    @Test
    void emptyTargetsEmitByteExactV1FrameAndRoundTrip() {
        assertEquals((byte) 1, CombatActorMotionCodec.VERSION);
        assertEquals((byte) 2, CombatActorMotionCodec.VERSION_V2);
        assertEquals(6, CombatActorMotionCodec.MAX_TARGETS);

        ActorMotionPacket v1Play = CombatActorMotionCodec.play(ACTOR_ID, "hunter_ult", 1.25f, 5);
        ActorMotionPacket emptyTargeted =
                CombatActorMotionCodec.playTargeted(ACTOR_ID, "hunter_ult", 1.25f, 5, List.of());
        ActorMotionPacket nullTargeted =
                CombatActorMotionCodec.playTargeted(ACTOR_ID, "hunter_ult", 1.25f, 5, null);

        byte[] encodedV1 = CombatActorMotionCodec.encode(v1Play);
        byte[] encodedEmpty = CombatActorMotionCodec.encode(emptyTargeted);
        byte[] encodedNull = CombatActorMotionCodec.encode(nullTargeted);

        String expectedHex =
                "46434131" // FCA1
                        + "01" // version 1
                        + "00" // PLAY
                        + "0102030405060708" // uuidMSB
                        + "090a0b0c0d0e0f10" // uuidLSB
                        + "000a" // utf8Len = 10
                        + "68756e7465725f756c74" // "hunter_ult"
                        + "3fa00000" // speed = 1.25f
                        + "0005"; // hitstopFrames = 5

        assertEquals(expectedHex, HexFormat.of().formatHex(encodedV1));
        assertArrayEquals(encodedV1, encodedEmpty);
        assertArrayEquals(encodedV1, encodedNull);
        assertEquals(CombatActorMotionCodec.VERSION, encodedV1[4]);

        ActorMotionPacket decoded = CombatActorMotionCodec.decode(encodedEmpty);
        assertEquals(v1Play, decoded);
        assertTrue(decoded.targets().isEmpty());

        // Non-PLAY packet with targets still emits exact v1 frame without target suffix.
        ActorMotionPacket stopWithTargets =
                new ActorMotionPacket(
                        ActorMotionOp.STOP,
                        ACTOR_ID,
                        "",
                        1.0f,
                        0,
                        List.of(new TargetPoint(1.0f, 2.0f, 3.0f)));
        byte[] stopWire = CombatActorMotionCodec.encode(stopWithTargets);
        assertEquals(CombatActorMotionCodec.VERSION, stopWire[4]);
        assertEquals(CombatActorMotionCodec.MIN_FRAME_BYTES, stopWire.length);
        assertEquals(CombatActorMotionCodec.stop(ACTOR_ID), CombatActorMotionCodec.decode(stopWire));
    }

    @Test
    void roundTripsV2FramesWithOneFourAndSixTargets() {
        List<TargetPoint> oneTarget = List.of(new TargetPoint(12.5f, 65.25f, -34.75f));
        List<TargetPoint> fourTargets =
                List.of(
                        new TargetPoint(10.0f, 65.0f, 20.0f),
                        new TargetPoint(14.5f, 65.5f, 23.0f),
                        new TargetPoint(18.25f, 66.0f, 19.75f),
                        new TargetPoint(22.0f, 64.5f, 24.5f));
        List<TargetPoint> sixTargets =
                List.of(
                        new TargetPoint(1.0f, 64.0f, 1.0f),
                        new TargetPoint(2.0f, 65.0f, -2.0f),
                        new TargetPoint(-3.5f, 66.25f, 4.5f),
                        new TargetPoint(5.25f, 67.0f, -6.75f),
                        new TargetPoint(0.0f, 128.0f, 0.0f),
                        new TargetPoint(-19.5f, -32.0f, 39.25f));

        for (List<TargetPoint> targets : List.of(oneTarget, fourTargets, sixTargets)) {
            List<TargetPoint> mutable = new ArrayList<>(targets);
            ActorMotionPacket packet =
                    CombatActorMotionCodec.playTargeted(
                            ACTOR_ID, "mage_chain_lightning", 1.15f, 3, mutable);
            mutable.clear();
            assertEquals(targets, packet.targets());
            assertThrows(UnsupportedOperationException.class, () -> packet.targets().clear());

            byte[] encoded = CombatActorMotionCodec.encode(packet);
            int expectedLen =
                    CombatActorMotionCodec.MIN_FRAME_BYTES
                            + "mage_chain_lightning".getBytes(StandardCharsets.UTF_8).length
                            + 1
                            + targets.size() * CombatActorMotionCodec.TARGET_POINT_BYTES;
            assertEquals(expectedLen, encoded.length);
            assertEquals(CombatActorMotionCodec.VERSION_V2, encoded[4]);

            ActorMotionPacket decoded = CombatActorMotionCodec.decode(encoded);
            assertEquals(packet, decoded);
            assertEquals(targets, decoded.targets());
        }

        // v2 frame with explicit targetCount = 0 decodes cleanly to empty targets.
        byte[] v2ZeroTargets = buildRawV2Frame(ActorMotionOp.PLAY, "priest_smite", 0, new float[0]);
        ActorMotionPacket decodedZero = CombatActorMotionCodec.decode(v2ZeroTargets);
        assertEquals(ActorMotionOp.PLAY, decodedZero.op());
        assertEquals("priest_smite", decodedZero.motionId());
        assertTrue(decodedZero.targets().isEmpty());
    }

    @Test
    void rejectsOverflowTargetsTruncatedV2TrailingBytesAndNonFiniteCoordinates() {
        // > 6 targets rejected in constructor.
        List<TargetPoint> sevenTargets =
                List.of(
                        new TargetPoint(0, 0, 0),
                        new TargetPoint(1, 0, 0),
                        new TargetPoint(2, 0, 0),
                        new TargetPoint(3, 0, 0),
                        new TargetPoint(4, 0, 0),
                        new TargetPoint(5, 0, 0),
                        new TargetPoint(6, 0, 0));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        CombatActorMotionCodec.playTargeted(
                                ACTOR_ID, "mage_chain_lightning", 1.0f, 0, sevenTargets));

        // Null TargetPoint element rejected.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        CombatActorMotionCodec.playTargeted(
                                ACTOR_ID,
                                "mage_chain_lightning",
                                1.0f,
                                0,
                                Arrays.asList(new TargetPoint(1, 2, 3), null)));

        // Non-finite TargetPoint constructor checks.
        assertThrows(IllegalArgumentException.class, () -> new TargetPoint(Float.NaN, 0f, 0f));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TargetPoint(0f, Float.POSITIVE_INFINITY, 0f));
        assertThrows(
                IllegalArgumentException.class,
                () -> new TargetPoint(0f, 0f, Float.NEGATIVE_INFINITY));

        // Raw wire targetCount = 7 rejected.
        float[] sevenFloats = new float[7 * 3];
        byte[] rawSeven = buildRawV2Frame(ActorMotionOp.PLAY, "mage_chain_lightning", 7, sevenFloats);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(rawSeven));

        // Raw wire targetCount = 255 rejected.
        byte[] raw255 = buildRawV2Frame(ActorMotionOp.PLAY, "mage_chain_lightning", 255, new float[0]);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(raw255));

        // Truncated v2: missing targetCount byte altogether.
        byte[] validV2 =
                CombatActorMotionCodec.encode(
                        CombatActorMotionCodec.playTargeted(
                                ACTOR_ID,
                                "hunter_rain",
                                1.0f,
                                0,
                                List.of(new TargetPoint(1f, 2f, 3f), new TargetPoint(4f, 5f, 6f))));
        byte[] missingCount = Arrays.copyOf(validV2, validV2.length - 1 - 24);
        assertThrows(
                IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(missingCount));

        // Truncated v2: missing last 4 bytes of second TargetPoint.
        byte[] partialPoint = Arrays.copyOf(validV2, validV2.length - 4);
        assertThrows(
                IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(partialPoint));

        // Truncated v2: declared 2 targets, only 1 target present.
        byte[] oneShort = Arrays.copyOf(validV2, validV2.length - 12);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(oneShort));

        // Trailing bytes on v2 (with targets and with targetCount = 0).
        byte[] trailingV2 = Arrays.copyOf(validV2, validV2.length + 1);
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(trailingV2));

        byte[] v2ZeroTrailing = buildRawV2Frame(ActorMotionOp.PLAY, "priest_smite", 0, new float[0]);
        v2ZeroTrailing = Arrays.copyOf(v2ZeroTrailing, v2ZeroTrailing.length + 1);
        byte[] finalV2ZeroTrailing = v2ZeroTrailing;
        assertThrows(
                IllegalArgumentException.class,
                () -> CombatActorMotionCodec.decode(finalV2ZeroTrailing));

        // Raw wire NaN / +Infinity / -Infinity coordinates rejected.
        byte[] rawNan =
                buildRawV2Frame(
                        ActorMotionOp.PLAY, "priest_smite", 1, new float[] {Float.NaN, 64f, 0f});
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(rawNan));

        byte[] rawPosInf =
                buildRawV2Frame(
                        ActorMotionOp.PLAY,
                        "priest_smite",
                        1,
                        new float[] {0f, Float.POSITIVE_INFINITY, 0f});
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(rawPosInf));

        byte[] rawNegInf =
                buildRawV2Frame(
                        ActorMotionOp.PLAY,
                        "priest_smite",
                        1,
                        new float[] {0f, 64f, Float.NEGATIVE_INFINITY});
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(rawNegInf));

        // Unsupported version 3 rejected.
        byte[] v3 = validV2.clone();
        v3[4] = 3;
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(v3));
    }

    @Test
    void rejectsNonPlayV2FramesWithZeroOrNonZeroTargetsAndEnforces256ByteLimit() {
        assertEquals(256, CombatActorMotionCodec.MAX_PACKET_BYTES);
        byte[] stopZero = buildRawV2Frame(ActorMotionOp.STOP, "", 0, new float[0]);
        byte[] stopOne = buildRawV2Frame(ActorMotionOp.STOP, "", 1, new float[] {1f, 64f, 2f});
        byte[] hitstopZero = buildRawV2Frame(ActorMotionOp.HITSTOP, "", 0, new float[0]);
        byte[] hitstopOne = buildRawV2Frame(ActorMotionOp.HITSTOP, "", 1, new float[] {3f, 65f, 4f});

        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(stopZero));
        assertThrows(IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(stopOne));
        assertThrows(
                IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(hitstopZero));
        assertThrows(
                IllegalArgumentException.class, () -> CombatActorMotionCodec.decode(hitstopOne));
    }

    @Test
    void broadcasterFiltersNullFarOtherWorldAndNonFiniteTargetsAndFallsBackToV1() {
        List<Player> worldPlayers = new ArrayList<>();
        World mainWorld = stubWorld(worldPlayers, null, List.of(), null);
        World otherWorld = stubWorld(List.of(), null, List.of(), null);

        List<byte[]> actorSent = new ArrayList<>();
        List<byte[]> nearbySent = new ArrayList<>();
        List<byte[]> farSent = new ArrayList<>();

        Location actorLoc = new Location(mainWorld, 100.0, 64.0, 100.0);
        Player actor = stubPlayer(ACTOR_ID, true, mainWorld, actorLoc, true, actorSent);
        Player nearby =
                stubPlayer(
                        UUID.randomUUID(),
                        true,
                        mainWorld,
                        new Location(mainWorld, 115.0, 64.0, 100.0),
                        true,
                        nearbySent);
        Player farViewer =
                stubPlayer(
                        UUID.randomUUID(),
                        true,
                        mainWorld,
                        new Location(mainWorld, 200.0, 64.0, 100.0),
                        true,
                        farSent);
        worldPlayers.addAll(List.of(actor, nearby, farViewer));

        CombatMotionBroadcaster broadcaster = new CombatMotionBroadcaster(stubPlugin());

        List<Location> mixedTargets =
                Arrays.asList(
                        null,
                        new Location(otherWorld, 105.0, 65.0, 100.0),
                        new Location(null, 105.0, 65.0, 100.0),
                        new Location(mainWorld, 141.0, 64.0, 100.0), // 41 blocks away -> rejected
                        new Location(mainWorld, Double.NaN, 65.0, 100.0),
                        new Location(mainWorld, 105.0, Double.POSITIVE_INFINITY, 100.0),
                        new Location(mainWorld, Double.MAX_VALUE, 65.0, 100.0), // overflows float
                        new Location(mainWorld, 104.0, 65.0, 100.0), // valid #1
                        new Location(mainWorld, 110.0, 66.0, 102.0), // valid #2
                        new Location(mainWorld, 140.0, 64.0, 100.0), // valid #3 (exact 40.0 boundary)
                        new Location(mainWorld, 108.0, 65.0, 104.0), // valid #4
                        new Location(mainWorld, 109.0, 65.0, 105.0), // valid #5
                        new Location(mainWorld, 111.0, 65.0, 106.0), // valid #6
                        new Location(mainWorld, 112.0, 65.0, 107.0)); // capped out (#7)

        broadcaster.broadcastPlayTargeted(actor, "mage_chain_lightning", 1.2f, 3, mixedTargets);

        assertEquals(1, actorSent.size());
        assertEquals(1, nearbySent.size());
        assertEquals(0, farSent.size());
        assertArrayEquals(actorSent.get(0), nearbySent.get(0));
        assertEquals(CombatActorMotionCodec.VERSION_V2, actorSent.get(0)[4]);

        ActorMotionPacket decoded = CombatActorMotionCodec.decode(actorSent.get(0));
        assertEquals(ActorMotionOp.PLAY, decoded.op());
        assertEquals(ACTOR_ID, decoded.actorId());
        assertEquals("mage_chain_lightning", decoded.motionId());
        assertEquals(1.2f, decoded.speed(), 1.0e-5f);
        assertEquals(3, decoded.hitstopFrames());
        assertEquals(
                List.of(
                        new TargetPoint(104.0f, 65.0f, 100.0f),
                        new TargetPoint(110.0f, 66.0f, 102.0f),
                        new TargetPoint(140.0f, 64.0f, 100.0f),
                        new TargetPoint(108.0f, 65.0f, 104.0f),
                        new TargetPoint(109.0f, 65.0f, 105.0f),
                        new TargetPoint(111.0f, 65.0f, 106.0f)),
                decoded.targets());

        // When every target is invalid/far/other-world, cleanly fall back to v1 frame.
        actorSent.clear();
        nearbySent.clear();
        broadcaster.broadcastPlayTargeted(
                actor,
                "hunter_rain",
                1.0f,
                0,
                Arrays.asList(
                        null,
                        new Location(otherWorld, 101.0, 64.0, 100.0),
                        new Location(mainWorld, 145.0, 64.0, 100.0)));

        assertEquals(1, actorSent.size());
        assertEquals(1, nearbySent.size());
        assertEquals(CombatActorMotionCodec.VERSION, actorSent.get(0)[4]);
        ActorMotionPacket fallbackDecoded = CombatActorMotionCodec.decode(actorSent.get(0));
        assertEquals("hunter_rain", fallbackDecoded.motionId());
        assertTrue(fallbackDecoded.targets().isEmpty());

        // Null or offline actors safely no-op.
        actorSent.clear();
        Player offlineActor = stubPlayer(ACTOR_ID, false, mainWorld, actorLoc, true, actorSent);
        assertDoesNotThrow(
                () ->
                        broadcaster.broadcastPlayTargeted(
                                null, "hunter_rain", 1.0f, 0, List.of(actorLoc)));
        assertDoesNotThrow(
                () ->
                        broadcaster.broadcastPlayTargeted(
                                offlineActor, "hunter_rain", 1.0f, 0, List.of(actorLoc)));
        assertEquals(0, actorSent.size());
    }

    @Test
    void skillServiceResolvesChainLightningMultiTargetsAndGroundAimSafely() {
        // Yaw 0 looks along +Z in Bukkit.
        List<Entity> nearbyEntities = new ArrayList<>();
        RayTraceResult[] entityTraceHolder = new RayTraceResult[1];
        RayTraceResult[] blockTraceHolder = new RayTraceResult[1];
        World world = stubWorld(List.of(), entityTraceHolder, nearbyEntities, blockTraceHolder);

        Location actorLoc = new Location(world, 0.0, 64.0, 0.0, 0.0f, 0.0f);
        Player caster = stubPlayer(ACTOR_ID, true, world, actorLoc, false, new ArrayList<>());

        LivingEntity enemyA = stubLiving(world, 0.0, 64.0, 8.0, 2.0, false, true, false, Set.of());
        LivingEntity enemyB = stubLiving(world, 4.0, 64.0, 10.0, 2.0, false, true, false, Set.of());
        LivingEntity enemyC = stubLiving(world, 8.0, 64.0, 11.0, 1.8, false, true, false, Set.of());
        LivingEntity enemyD = stubLiving(world, 12.0, 64.0, 12.0, 1.8, false, true, false, Set.of());
        LivingEntity enemyE = stubLiving(world, 15.0, 64.0, 12.0, 1.8, false, true, false, Set.of());
        LivingEntity tooFar = stubLiving(world, 30.0, 64.0, 30.0, 1.8, false, true, false, Set.of());
        LivingEntity deadMob = stubLiving(world, 1.0, 64.0, 8.0, 2.0, true, true, false, Set.of());
        LivingEntity invulnMob = stubLiving(world, 1.0, 64.0, 9.0, 2.0, false, true, true, Set.of());
        LivingEntity pet = stubTamedPet(world, 2.0, 64.0, 8.0);
        LivingEntity decoStand = stubArmorStand(world, 2.0, 64.0, 9.0, Set.of());
        LivingEntity minion =
                stubLiving(
                        world,
                        1.5,
                        64.0,
                        8.5,
                        1.8,
                        false,
                        true,
                        false,
                        Set.of(NecroMinionManager.TAG_MINION));

        nearbyEntities.addAll(
                List.of(
                        caster,
                        deadMob,
                        invulnMob,
                        pet,
                        decoStand,
                        minion,
                        enemyA,
                        enemyB,
                        enemyC,
                        enemyD,
                        enemyE,
                        tooFar));
        entityTraceHolder[0] = new RayTraceResult(new Vector(0.0, 65.0, 8.0), enemyA);

        List<Location> chain =
                SkillService.resolveSkillTargetLocations(caster, CombatSkills.MAGE_CHAIN_LIGHTNING);
        assertEquals(4, chain.size());
        assertEquals(0.0, chain.get(0).getX(), 1.0e-5);
        assertEquals(64.0 + 2.0 * 0.55, chain.get(0).getY(), 1.0e-5);
        assertEquals(8.0, chain.get(0).getZ(), 1.0e-5);
        assertEquals(4.0, chain.get(1).getX(), 1.0e-5);
        assertEquals(8.0, chain.get(2).getX(), 1.0e-5);
        assertEquals(12.0, chain.get(3).getX(), 1.0e-5);

        // Single-target skill returns only primary target chest point.
        List<Location> single =
                SkillService.resolveSkillTargetLocations(caster, CombatSkills.PRIEST_SMITE);
        assertEquals(1, single.size());
        assertEquals(64.0 + 2.0 * 0.55, single.get(0).getY(), 1.0e-5);

        // Cone fallback resolves training dummy when rayTraceEntities returns null.
        entityTraceHolder[0] = null;
        nearbyEntities.clear();
        LivingEntity dummy =
                stubArmorStand(world, 0.2, 64.0, 10.0, Set.of(TrainingDummyService.TAG_DUMMY));
        nearbyEntities.addAll(List.of(decoStand, dummy));
        List<Location> dummyTarget =
                SkillService.resolveSkillTargetLocations(caster, CombatSkills.MAGE_FIREBALL);
        assertEquals(1, dummyTarget.size());
        assertEquals(0.2, dummyTarget.get(0).getX(), 1.0e-5);
        assertEquals(10.0, dummyTarget.get(0).getZ(), 1.0e-5);

        // Ground-aim fallback when no entity is hit.
        nearbyEntities.clear();
        blockTraceHolder[0] = new RayTraceResult(new Vector(0.0, 64.0, 14.5));
        List<Location> groundAim =
                SkillService.resolveSkillTargetLocations(caster, HunterSkills.RAIN);
        assertEquals(1, groundAim.size());
        assertEquals(14.5, groundAim.get(0).getZ(), 1.0e-5);

        // Self-only skill returns empty even when aiming at ground/enemies.
        assertTrue(
                SkillService.resolveSkillTargetLocations(caster, CombatSkills.PRIEST_HEAL).isEmpty());

        // Null / blank / offline inputs never throw.
        assertTrue(SkillService.resolveSkillTargetLocations(null, HunterSkills.RAIN).isEmpty());
        assertTrue(SkillService.resolveSkillTargetLocations(caster, null).isEmpty());
        assertTrue(SkillService.resolveSkillTargetLocations(caster, "").isEmpty());
    }

    private static byte[] buildRawV2Frame(
            ActorMotionOp op, String motionId, int targetCount, float[] xyzTriples) {
        byte[] idBytes = motionId.getBytes(StandardCharsets.UTF_8);
        int total =
                CombatActorMotionCodec.MIN_FRAME_BYTES
                        + idBytes.length
                        + 1
                        + xyzTriples.length * 4;
        ByteBuffer buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(CombatActorMotionCodec.MAGIC);
        buf.put(CombatActorMotionCodec.VERSION_V2);
        buf.put((byte) op.ordinal());
        buf.putLong(ACTOR_ID.getMostSignificantBits());
        buf.putLong(ACTOR_ID.getLeastSignificantBits());
        buf.putShort((short) idBytes.length);
        buf.put(idBytes);
        buf.putFloat(1.0f);
        buf.putShort((short) 0);
        buf.put((byte) (targetCount & 0xFF));
        for (float f : xyzTriples) {
            buf.putFloat(f);
        }
        return buf.array();
    }

    private static Plugin stubPlugin() {
        Logger logger = Logger.getLogger("CombatActorMotionV2TargetsTest");
        return (Plugin)
                Proxy.newProxyInstance(
                        Plugin.class.getClassLoader(),
                        new Class<?>[] {Plugin.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getLogger" -> logger;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "toString" -> "StubPlugin";
                                    default -> null;
                                });
    }

    private static World stubWorld(
            List<Player> players,
            RayTraceResult[] entityTrace,
            List<Entity> nearby,
            RayTraceResult[] blockTrace) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getPlayers" -> players;
                                    case "rayTraceEntities" ->
                                            entityTrace == null ? null : entityTrace[0];
                                    case "rayTraceBlocks" ->
                                            blockTrace == null ? null : blockTrace[0];
                                    case "getNearbyEntities" -> nearby;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "toString" -> "StubWorld";
                                    default -> null;
                                });
    }

    private static Player stubPlayer(
            UUID id,
            boolean online,
            World world,
            Location location,
            boolean listening,
            List<byte[]> sentPayloads) {
        Set<String> channels =
                listening ? Set.of(CombatActorMotionCodec.CHANNEL_ACTOR_MOTION_S2C) : Set.of();
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            if ("sendPluginMessage".equals(method.getName())
                                    && args != null
                                    && args.length == 3
                                    && args[2] instanceof byte[] bytes) {
                                sentPayloads.add(bytes.clone());
                                return null;
                            }
                            return switch (method.getName()) {
                                case "getUniqueId" -> id;
                                case "isOnline" -> online;
                                case "isDead" -> false;
                                case "isValid" -> online;
                                case "isInvulnerable" -> false;
                                case "getWorld" -> world;
                                case "getLocation" -> location.clone();
                                case "getEyeLocation" -> location.clone().add(0.0, 1.62, 0.0);
                                case "getListeningPluginChannels" -> channels;
                                case "getName" -> "Player-" + id.toString().substring(0, 8);
                                case "equals" -> proxy == args[0];
                                case "hashCode" -> id.hashCode();
                                case "toString" -> "StubPlayer[" + id + "]";
                                default -> null;
                            };
                        });
    }

    private static LivingEntity stubLiving(
            World world,
            double x,
            double y,
            double z,
            double height,
            boolean dead,
            boolean valid,
            boolean invulnerable,
            Set<String> tags) {
        UUID id = UUID.randomUUID();
        Location loc = new Location(world, x, y, z);
        return (LivingEntity)
                Proxy.newProxyInstance(
                        LivingEntity.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getLocation" -> loc.clone();
                                    case "getWorld" -> world;
                                    case "getHeight" -> height;
                                    case "isDead" -> dead;
                                    case "isValid" -> valid;
                                    case "isInvulnerable" -> invulnerable;
                                    case "getScoreboardTags" -> tags;
                                    case "getPersistentDataContainer" -> null;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubLiving[" + x + "," + y + "," + z + "]";
                                    default -> null;
                                });
    }

    private static LivingEntity stubTamedPet(World world, double x, double y, double z) {
        UUID id = UUID.randomUUID();
        Location loc = new Location(world, x, y, z);
        return (LivingEntity)
                Proxy.newProxyInstance(
                        LivingEntity.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class, Tameable.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getLocation" -> loc.clone();
                                    case "getWorld" -> world;
                                    case "getHeight" -> 0.85;
                                    case "isDead" -> false;
                                    case "isValid" -> true;
                                    case "isInvulnerable" -> false;
                                    case "isTamed" -> true;
                                    case "getScoreboardTags" -> Set.of();
                                    case "getPersistentDataContainer" -> null;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubTamedPet";
                                    default -> null;
                                });
    }

    private static LivingEntity stubArmorStand(
            World world, double x, double y, double z, Set<String> tags) {
        UUID id = UUID.randomUUID();
        Location loc = new Location(world, x, y, z);
        return (LivingEntity)
                Proxy.newProxyInstance(
                        ArmorStand.class.getClassLoader(),
                        new Class<?>[] {ArmorStand.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getLocation" -> loc.clone();
                                    case "getWorld" -> world;
                                    case "getHeight" -> 1.975;
                                    case "isDead" -> false;
                                    case "isValid" -> true;
                                    case "isInvulnerable" -> false;
                                    case "getScoreboardTags" -> tags;
                                    case "getPersistentDataContainer" -> null;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    case "toString" -> "StubArmorStand";
                                    default -> null;
                                });
    }
}
