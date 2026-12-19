package dev.fugu.qol.feature.light;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SimpleFeaturesLogicTest {

    // ---- Q-02 totem ----

    @Test
    void totemScanIsAscendingAndBounded() {
        var slots = new java.util.ArrayList<>(java.util.Collections.nCopies(36, (String) null));
        slots.set(35, "TOTEM_OF_UNDYING");
        slots.set(3, "TOTEM_OF_UNDYING");
        assertEquals(3, TotemReplacerFeature.firstTotemSlot(slots));
        slots.set(3, null);
        assertEquals(35, TotemReplacerFeature.firstTotemSlot(slots));
        assertEquals(0, TotemReplacerFeature.remainingAfterSplit(1));
        assertEquals(4, TotemReplacerFeature.remainingAfterSplit(5));
        assertEquals(7, TotemReplacerFeature.totalTotems(java.util.Arrays.asList(1, null, 2, 0, 4)));
        assertEquals(-1, TotemReplacerFeature.firstTotemSlot(List.of("STONE")));
        assertEquals(-1, TotemReplacerFeature.firstTotemSlot(null));
    }

    // ---- Q-03 anvil ----

    @Test
    void anvilStageChain() {
        assertEquals("CHIPPED_ANVIL", AnvilRepairFeature.nextStage("DAMAGED_ANVIL"));
        assertEquals("ANVIL", AnvilRepairFeature.nextStage("CHIPPED_ANVIL"));
        assertEquals(null, AnvilRepairFeature.nextStage("ANVIL"));
        assertEquals(null, AnvilRepairFeature.nextStage("STONE"));
        assertEquals(null, AnvilRepairFeature.nextStage(null));
        assertTrue(AnvilRepairFeature.isDamagedAnvil("CHIPPED_ANVIL"));
        assertFalse(AnvilRepairFeature.isDamagedAnvil("ANVIL"));
        UUID world = UUID.randomUUID();
        assertEquals("anvil_repair:" + world + ":1:2:3", AnvilRepairFeature.targetKey(world, 1, 2, 3));
        assertTrue(AnvilRepairFeature.isReady(true, true, true));
        assertFalse(AnvilRepairFeature.isReady(false, true, true), "no plugin: fail-closed");
        assertFalse(AnvilRepairFeature.isReady(true, false, true), "no DB: fail-closed");
        assertFalse(AnvilRepairFeature.isReady(true, true, false), "no dat port: fail-closed");
    }

    // ---- Q-04 auto tool ----

    @Test
    void autoToolChoosesMaxWithLowestIndexTieBreak() {
        assertEquals(1, AutoToolFeature.chooseBestSlot(new float[] {1f, 5f, 5f, 2f}));
        assertEquals(0, AutoToolFeature.chooseBestSlot(new float[] {3f, 1f}));
        assertEquals(-1, AutoToolFeature.chooseBestSlot(new float[] {0f, 0f}));
        assertEquals(-1, AutoToolFeature.chooseBestSlot(new float[] {}));
        assertEquals(-1, AutoToolFeature.chooseBestSlot(null));
        assertEquals(1, AutoToolFeature.chooseBestSlot(new float[] {Float.NaN, 2f}));
    }

    @Test
    void autoToolProtectedHandNeedsEnchantAndSpeedAboveOne() {
        assertTrue(AutoToolFeature.isProtectedHand(true, false, 1.5f));
        assertTrue(AutoToolFeature.isProtectedHand(false, true, 2.0f));
        assertFalse(AutoToolFeature.isProtectedHand(true, false, 1.0f));
        assertFalse(AutoToolFeature.isProtectedHand(false, false, 9.0f));
        assertFalse(AutoToolFeature.isProtectedHand(true, true, Float.NaN));
    }

    // ---- Q-06 / Q-13 / Q-14 / Q-21 ----

    @Test
    void farmCatAxolotlEndermanPredicates() {
        assertTrue(FarmProtectFeature.isFarmland("FARMLAND"));
        assertFalse(FarmProtectFeature.isFarmland("DIRT"));
        assertTrue(CatnipFeature.shouldSuppress(false));
        assertFalse(CatnipFeature.shouldSuppress(true));
        assertTrue(NoMoreAxolotlDespawnsFeature.shouldPersist(15, 16));
        assertFalse(NoMoreAxolotlDespawnsFeature.shouldPersist(16, 16));
        assertFalse(NoMoreAxolotlDespawnsFeature.shouldPersist(0, 0));
        assertTrue(NoEndermanGriefFeature.isEnderman("ENDERMAN"));
        assertFalse(NoEndermanGriefFeature.isEnderman("ZOMBIE"));
    }

    // ---- Q-07 double doors ----

    @Test
    void twinOffsetsFollowHingeRotation() {
        assertArrayEquals(new int[] {1, 0}, DoubleDoorsFeature.twinOffset("NORTH", "LEFT"));
        assertArrayEquals(new int[] {-1, 0}, DoubleDoorsFeature.twinOffset("NORTH", "RIGHT"));
        assertArrayEquals(new int[] {0, 1}, DoubleDoorsFeature.twinOffset("EAST", "LEFT"));
        assertArrayEquals(new int[] {0, -1}, DoubleDoorsFeature.twinOffset("EAST", "RIGHT"));
        assertArrayEquals(new int[] {-1, 0}, DoubleDoorsFeature.twinOffset("SOUTH", "LEFT"));
        assertArrayEquals(new int[] {1, 0}, DoubleDoorsFeature.twinOffset("SOUTH", "RIGHT"));
        assertArrayEquals(new int[] {0, -1}, DoubleDoorsFeature.twinOffset("WEST", "LEFT"));
        assertArrayEquals(new int[] {0, 1}, DoubleDoorsFeature.twinOffset("WEST", "RIGHT"));
        assertEquals(null, DoubleDoorsFeature.twinOffset("UP", "LEFT"));
    }

    @Test
    void symmetricPairRequiresOppositeHinges() {
        var a = new DoubleDoorsFeature.DoorCell("OAK_DOOR", "NORTH", "LEFT", "BOTTOM", false, false);
        var b = new DoubleDoorsFeature.DoorCell("OAK_DOOR", "NORTH", "RIGHT", "BOTTOM", false, true);
        var sameHinge = new DoubleDoorsFeature.DoorCell("OAK_DOOR", "NORTH", "LEFT", "BOTTOM", false, false);
        var otherMat = new DoubleDoorsFeature.DoorCell("BIRCH_DOOR", "NORTH", "RIGHT", "BOTTOM", false, false);
        assertTrue(DoubleDoorsFeature.isSymmetricPair(a, b));
        assertFalse(DoubleDoorsFeature.isSymmetricPair(a, sameHinge));
        assertFalse(DoubleDoorsFeature.isSymmetricPair(a, otherMat));
        assertTrue(DoubleDoorsFeature.isIronDoor("IRON_DOOR"));
        assertFalse(DoubleDoorsFeature.isIronDoor("OAK_DOOR"));
    }

    @Test
    void doubleDoorsChunkClosureAndSpiGeneration() {
        // Cells straddling the x=16 chunk border plus their 6-face neighbours:
        // unique (cx,cz) = (0,0),(1,0),(0,-1),(1,-1).
        var coords = DoubleDoorsFeature.chunkCoordsForCells(new int[][] {{15, 64, 0}, {16, 64, 0}});
        assertEquals(4, coords.size());
        assertTrue(coords.stream().anyMatch(c -> c[0] == 1 && c[1] == -1));
        assertTrue(DoubleDoorsFeature.allChunksLoaded(new int[][] {{16, 64, 0}}, (cx, cz) -> true));
        assertFalse(DoubleDoorsFeature.allChunksLoaded(new int[][] {{16, 64, 0}}, (cx, cz) -> cx == 0));
        assertFalse(
                DoubleDoorsFeature.allChunksLoaded(
                        new int[][] {{16, 64, 0}},
                        (cx, cz) -> {
                            throw new IllegalStateException("boom");
                        }),
                "throwing chunk probe reads as unloaded");
        assertTrue(DoubleDoorsFeature.spiGenMatches(5L, 5L));
        assertFalse(DoubleDoorsFeature.spiGenMatches(5L, 6L));
        assertFalse(DoubleDoorsFeature.spiGenMatches(-1L, -1L), "UNKNOWN generation never matches");
    }

    // ---- Q-08 knock ----

    @Test
    void knockKindsAndCooldown() {
        assertEquals(KnockOnDoorFeature.KnockKind.METAL, KnockOnDoorFeature.knockKindOf("IRON_DOOR"));
        assertEquals(KnockOnDoorFeature.KnockKind.COPPER, KnockOnDoorFeature.knockKindOf("COPPER_DOOR"));
        assertEquals(KnockOnDoorFeature.KnockKind.BAMBOO, KnockOnDoorFeature.knockKindOf("BAMBOO_TRAPDOOR"));
        assertEquals(KnockOnDoorFeature.KnockKind.NETHER_WOOD, KnockOnDoorFeature.knockKindOf("CRIMSON_DOOR"));
        assertEquals(KnockOnDoorFeature.KnockKind.NETHER_WOOD, KnockOnDoorFeature.knockKindOf("WARPED_DOOR"));
        assertEquals(KnockOnDoorFeature.KnockKind.WOOD, KnockOnDoorFeature.knockKindOf("OAK_DOOR"));
        assertEquals(KnockOnDoorFeature.KnockKind.WOOD, KnockOnDoorFeature.knockKindOf("MANGROVE_TRAPDOOR"));
        assertTrue(KnockOnDoorFeature.isKnockable("IRON_TRAPDOOR"));
        assertFalse(KnockOnDoorFeature.isKnockable("STONE"));
        assertTrue(KnockOnDoorFeature.cooldownElapsed(-1L, 0L, 500L));
        assertFalse(KnockOnDoorFeature.cooldownElapsed(1_000L, 1_499L, 500L));
        assertTrue(KnockOnDoorFeature.cooldownElapsed(1_000L, 1_500L, 500L));
    }

    // ---- Q-09 attollo scan ----

    @Test
    void elevatorScanRespectsDistanceWindowAndOrder() {
        Set<Integer> sensors = Set.of(70, 80, 200);
        assertEquals(
                70,
                AttolloElevatorFeature.scanSensorY(64, true, -64, 320, sensors::contains));
        assertEquals(
                70,
                AttolloElevatorFeature.scanSensorY(80, false, -64, 320, sensors::contains));
        assertEquals(
                -1,
                AttolloElevatorFeature.scanSensorY(64, true, -64, 320, y -> y == 65),
                "distance 1 is too close");
        assertEquals(
                128,
                AttolloElevatorFeature.scanSensorY(64, true, -64, 320, y -> y == 128),
                "distance 64 is allowed");
        assertEquals(
                -1,
                AttolloElevatorFeature.scanSensorY(64, true, -64, 320, y -> y == 129),
                "distance 65 is out of range");
        assertEquals(
                -1,
                AttolloElevatorFeature.scanSensorY(64, true, -64, 320, null));
        // maxY - 2 cap: a sensor at maxY-1 (its head cell would leave the world) is excluded.
        assertEquals(318, AttolloElevatorFeature.effectiveMaxSensorY(320));
        assertEquals(
                -1,
                AttolloElevatorFeature.scanSensorY(
                        317, true, -64, AttolloElevatorFeature.effectiveMaxSensorY(320), y -> y == 319));
        assertEquals(
                318,
                AttolloElevatorFeature.scanSensorY(
                        316, true, -64, AttolloElevatorFeature.effectiveMaxSensorY(320), y -> y == 318));
    }

    @Test
    void elevatorStandingSensorResolvesPartialBlock() {
        // Partial block (daylight detector, 0.375 high): feet Y block is the sensor itself.
        assertEquals(120, AttolloElevatorFeature.resolveSensorY(120, Set.of(120)::contains));
        // Full-block style: sensor sits one block below the feet Y block.
        assertEquals(119, AttolloElevatorFeature.resolveSensorY(120, Set.of(119)::contains));
        // Feet block wins when both Y levels hold a detector.
        assertEquals(120, AttolloElevatorFeature.resolveSensorY(120, Set.of(119, 120)::contains));
        assertEquals(-1, AttolloElevatorFeature.resolveSensorY(120, y -> false));
        assertEquals(-1, AttolloElevatorFeature.resolveSensorY(120, null));
    }

    @Test
    void attolloTargetCellsRequireSpiProvenUnowned() {
        UUID world = UUID.randomUUID();
        var allUnowned =
                new LightQolPorts.ProtectedBlockPort() {
                    @Override
                    public LightQolPorts.ProtectionVerdict queryBlock(UUID worldId, int x, int y, int z) {
                        return LightQolPorts.ProtectionVerdict.PROVEN_UNOWNED;
                    }
                };
        assertTrue(AttolloElevatorFeature.targetCellsProvenUnowned(allUnowned, world, 10, 64, 10));
        var headUnknown =
                new LightQolPorts.ProtectedBlockPort() {
                    @Override
                    public LightQolPorts.ProtectionVerdict queryBlock(UUID worldId, int x, int y, int z) {
                        return y == 66
                                ? LightQolPorts.ProtectionVerdict.UNKNOWN
                                : LightQolPorts.ProtectionVerdict.PROVEN_UNOWNED;
                    }
                };
        assertFalse(AttolloElevatorFeature.targetCellsProvenUnowned(headUnknown, world, 10, 64, 10));
        assertFalse(AttolloElevatorFeature.targetCellsProvenUnowned(null, world, 10, 64, 10));
    }

    // ---- Q-18 announcements ----

    @Test
    void announcementCycling() {
        assertEquals(0, PeriodicAnnouncementsFeature.nextIndex(0, 0));
        assertEquals(1, PeriodicAnnouncementsFeature.nextIndex(0, 3));
        assertEquals(0, PeriodicAnnouncementsFeature.nextIndex(2, 3));
        assertEquals("b", PeriodicAnnouncementsFeature.messageAt(List.of("a", "b"), 3));
        assertEquals(null, PeriodicAnnouncementsFeature.messageAt(List.of(), 0));
        assertEquals(18_000L, PeriodicAnnouncementsFeature.intervalTicks(15));
    }

    // ---- Q-19 lightning ----

    @Test
    void lightningProbabilityAndDraw() {
        assertEquals(0.5, LightningBoostFeature.boostProbability(2.0));
        assertEquals(0.0, LightningBoostFeature.boostProbability(1.0));
        assertEquals(0.0, LightningBoostFeature.boostProbability(Double.NaN));
        assertTrue(LightningBoostFeature.shouldBoost(0.49, 2.0));
        assertFalse(LightningBoostFeature.shouldBoost(0.5, 2.0));
        assertFalse(LightningBoostFeature.shouldBoost(-0.1, 2.0));
        assertFalse(LightningBoostFeature.shouldBoost(1.0, 2.0));
    }

    @Test
    void lightningPrngStatisticsApproachTarget() {
        var rng = new Random(42L);
        int trials = 10_000;
        int hits = 0;
        for (int i = 0; i < trials; i++) {
            if (LightningBoostFeature.shouldBoost(rng.nextDouble(), 2.0)) {
                hits++;
            }
        }
        assertTrue(hits > 4500 && hits < 5500, "seeded 2.0x draw should land near 50%: hits=" + hits);
    }

    // ---- Q-20 stop drop n roll ----

    @Test
    void trackerNeedsThreeSneakStartsWithinWindow() {
        var tracker = new StopDropNRollFeature.Tracker();
        assertFalse(tracker.onSneakStart(0L, true));
        assertFalse(tracker.onSneakStart(1_000L, true));
        assertTrue(tracker.onSneakStart(2_000L, true));
    }

    @Test
    void trackerPrunesOldSneakStarts() {
        var tracker = new StopDropNRollFeature.Tracker();
        assertFalse(tracker.onSneakStart(0L, true));
        assertFalse(tracker.onSneakStart(3_100L, true));
        assertFalse(tracker.onSneakStart(3_200L, true), "first start fell out of the 3s window");
        assertEquals(2, tracker.sneakStartCount());
    }

    @Test
    void trackerAccumulatesRotationOnlyWhileSneakingAndBurning() {
        var tracker = new StopDropNRollFeature.Tracker();
        assertFalse(tracker.onViewSample(0L, 0f, true, true));
        assertFalse(tracker.onViewSample(100L, 90f, true, true));
        assertFalse(tracker.onViewSample(200L, 180f, true, true));
        assertTrue(tracker.onViewSample(300L, 270f, true, true));
    }

    @Test
    void trackerWrapsYawAndResetsOnRelease() {
        assertEquals(20.0, StopDropNRollFeature.wrapDeltaDegrees(-340.0));
        assertEquals(-20.0, StopDropNRollFeature.wrapDeltaDegrees(340.0));
        var tracker = new StopDropNRollFeature.Tracker();
        tracker.onViewSample(0L, 170f, true, true);
        tracker.onViewSample(100L, -170f, true, true); // +20 after wrap
        assertEquals(20.0, tracker.accumulatedDegrees());
        assertFalse(tracker.onViewSample(200L, 0f, false, true), "sneak release resets");
        assertEquals(0.0, tracker.accumulatedDegrees());
        assertFalse(tracker.onSneakStart(300L, false), "not burning never counts");
        assertEquals(0, tracker.sneakStartCount());
    }

    @Test
    void sneakReleaseKeepsSneakStartHistoryButResetsRotation() {
        var tracker = new StopDropNRollFeature.Tracker();
        assertFalse(tracker.onSneakStart(0L, true));
        assertFalse(tracker.onSneakStart(1_000L, true));
        // Some rotation accumulated while sneaking.
        tracker.onViewSample(1_100L, 0f, true, true);
        tracker.onViewSample(1_200L, 90f, true, true);
        assertEquals(90.0, tracker.accumulatedDegrees());
        // Sneak release while still burning (the onMove path): rotation resets, history kept.
        assertFalse(tracker.onViewSample(1_300L, 90f, false, true));
        assertEquals(0.0, tracker.accumulatedDegrees());
        assertEquals(2, tracker.sneakStartCount());
        // The third sneak-start within the window completes the rule despite the release.
        assertTrue(tracker.onSneakStart(2_000L, true));
    }

    @Test
    void resetRotationKeepsSneakStartsWhileResetClearsThem() {
        var tracker = new StopDropNRollFeature.Tracker();
        assertFalse(tracker.onSneakStart(0L, true));
        assertFalse(tracker.onSneakStart(500L, true));
        tracker.onViewSample(600L, 10f, true, true);
        tracker.onViewSample(700L, 100f, true, true);
        assertEquals(90.0, tracker.accumulatedDegrees());
        tracker.resetRotation();
        assertEquals(0.0, tracker.accumulatedDegrees());
        assertEquals(2, tracker.sneakStartCount());
        assertTrue(tracker.onSneakStart(1_000L, true));

        var cleared = new StopDropNRollFeature.Tracker();
        assertFalse(cleared.onSneakStart(0L, true));
        assertFalse(cleared.onSneakStart(500L, true));
        cleared.reset();
        assertEquals(0, cleared.sneakStartCount());
        assertFalse(cleared.onSneakStart(1_000L, true));
        assertEquals(1, cleared.sneakStartCount());
    }

    // ---- Q-23 inspect stick ----

    @Test
    void inspectAvailabilityAndAuthorization() {
        assertEquals(InspectStickBridgeFeature.Availability.NOT_INSTALLED,
                InspectStickBridgeFeature.evaluate(false, false, false));
        assertEquals(InspectStickBridgeFeature.Availability.UNKNOWN,
                InspectStickBridgeFeature.evaluate(true, false, true));
        assertEquals(InspectStickBridgeFeature.Availability.UNKNOWN,
                InspectStickBridgeFeature.evaluate(true, true, false));
        assertEquals(InspectStickBridgeFeature.Availability.AVAILABLE,
                InspectStickBridgeFeature.evaluate(true, true, true));
        var available = InspectStickBridgeFeature.Availability.AVAILABLE;
        assertTrue(InspectStickBridgeFeature.isAuthorized(available, true, true, true));
        assertFalse(InspectStickBridgeFeature.isAuthorized(available, false, true, true));
        assertFalse(InspectStickBridgeFeature.isAuthorized(available, true, false, true));
        assertFalse(InspectStickBridgeFeature.isAuthorized(available, true, true, false));
        assertFalse(InspectStickBridgeFeature.isAuthorized(
                InspectStickBridgeFeature.Availability.UNKNOWN, true, true, true));
        assertTrue(InspectStickBridgeFeature.isInspectStick(Map.of("fuguqol:inspect_stick", "1")));
        assertFalse(InspectStickBridgeFeature.isInspectStick(Map.of("fuguqol:inspect_stick", "0")));
        assertFalse(InspectStickBridgeFeature.isInspectStick(null));
    }

    @Test
    void inspectLookupSummaryFlattensAndCaps() {
        assertTrue(InspectStickBridgeFeature.summarizeLookupResult(null, 20).isEmpty());
        assertEquals(
                List.of("a | b", "c"),
                InspectStickBridgeFeature.summarizeLookupResult(
                        List.of(new String[] {"a", "b"}, new String[] {"c"}), 20));
        assertEquals(
                List.of("only"),
                InspectStickBridgeFeature.summarizeLookupResult(List.of("only", "dropped"), 1));
        assertEquals(
                List.of("2026-01-01 | Steve | placed"),
                InspectStickBridgeFeature.summarizeLookupResult(
                        new String[][] {{"2026-01-01", "Steve", "placed"}}, 20));
    }

    // ---- Q-15 snowball ----

    @Test
    void snowballPurityRequiresEveryFieldEmpty() {
        var pure = new SnowballFightFeature.SnowballSnapshot(true, 0, 0, false, 0, false, false);
        assertTrue(pure.isPureVanilla());
        assertFalse(new SnowballFightFeature.SnowballSnapshot(false, 0, 0, false, 0, false, false).isPureVanilla());
        assertFalse(new SnowballFightFeature.SnowballSnapshot(true, 1, 0, false, 0, false, false).isPureVanilla());
        assertFalse(new SnowballFightFeature.SnowballSnapshot(true, 0, 1, false, 0, false, false).isPureVanilla());
        assertFalse(new SnowballFightFeature.SnowballSnapshot(true, 0, 0, true, 0, false, false).isPureVanilla());
        assertFalse(new SnowballFightFeature.SnowballSnapshot(true, 0, 0, false, 1, false, false).isPureVanilla());
        assertFalse(new SnowballFightFeature.SnowballSnapshot(true, 0, 0, false, 0, true, false).isPureVanilla());
        assertFalse(new SnowballFightFeature.SnowballSnapshot(true, 0, 0, false, 0, false, true).isPureVanilla());
        assertTrue(SnowballFightFeature.isBlaze("BLAZE"));
        assertFalse(SnowballFightFeature.isBlaze("ZOMBIE"));
    }

    @Test
    void snowballShownOnceIsBoundedLru() {
        var tracker = new SnowballFightFeature.ShownOnceTracker();
        UUID first = UUID.randomUUID();
        assertTrue(tracker.tryMark(first));
        assertFalse(tracker.tryMark(first));
        for (int i = 0; i < SnowballFightFeature.SHOWN_CAPACITY; i++) {
            tracker.tryMark(UUID.randomUUID());
        }
        assertEquals(SnowballFightFeature.SHOWN_CAPACITY, tracker.size());
        assertTrue(tracker.tryMark(first), "eldest entry must have been evicted");
    }

    // ---- Q-05 pure helpers ----

    @Test
    void attackThroughPureHelpers() {
        assertTrue(AttackThroughFeature.isTransparentMaterial("SHORT_GRASS"));
        assertTrue(AttackThroughFeature.isTransparentMaterial("OXEYE_DAISY"), "spelling regression");
        assertTrue(AttackThroughFeature.isTransparentMaterial("OAK_LEAVES") == false);
        assertTrue(AttackThroughFeature.isTransparentMaterial("TWISTING_VINES"));
        assertFalse(AttackThroughFeature.isTransparentMaterial("STONE"));
        assertFalse(AttackThroughFeature.isTransparentMaterial("GLASS"));
        assertTrue(AttackThroughFeature.isWindBurstExcluded(true, 1.5));
        assertFalse(AttackThroughFeature.isWindBurstExcluded(true, 1.49));
        assertFalse(AttackThroughFeature.isWindBurstExcluded(false, 3.0));
        assertTrue(AttackThroughFeature.isGuardianType("GUARDIAN"));
        assertTrue(AttackThroughFeature.isGuardianType("ELDER_GUARDIAN"));
        assertTrue(AttackThroughFeature.hasThornsLevel(2));
        assertFalse(AttackThroughFeature.hasThornsLevel(0));
        var good = new AttackThroughFeature.ClosureInput(true, true, false, false, false, false);
        assertTrue(AttackThroughFeature.closurePasses(good));
        assertFalse(AttackThroughFeature.closurePasses(
                new AttackThroughFeature.ClosureInput(false, true, false, false, false, false)));
        assertFalse(AttackThroughFeature.closurePasses(
                new AttackThroughFeature.ClosureInput(true, false, false, false, false, false)));
        assertFalse(AttackThroughFeature.closurePasses(
                new AttackThroughFeature.ClosureInput(true, true, true, false, false, false)));
        assertFalse(AttackThroughFeature.closurePasses(
                new AttackThroughFeature.ClosureInput(true, true, false, true, false, false)));
        assertFalse(AttackThroughFeature.closurePasses(
                new AttackThroughFeature.ClosureInput(true, true, false, false, true, false)));
        assertFalse(AttackThroughFeature.closurePasses(
                new AttackThroughFeature.ClosureInput(true, true, false, false, false, true)));
        assertFalse(AttackThroughFeature.closurePasses(null));
    }

    @Test
    void attackThroughDiagonalUpProtectedEntityIsInsideS1() {
        // Regression: the S1 sweeping/piercing boxes used to cut height at ±1.0m, so a
        // protected entity diagonally above the attack line (within the radius on X/Z but
        // above +1.0m Y) escaped S1 and the delegation proceeded. The 3-axis box must cover it.
        var box = AttackThroughFeature.boxAroundCenter(0.0, 64.0, 0.0, 3.0);
        double px = 2.0;
        double py = 66.5; // +2.5m above the attacker, inside the 3m radius on every axis
        double pz = 2.0;
        assertTrue(
                AttackThroughFeature.pointInBox(
                        box.getMinX(), box.getMinY(), box.getMinZ(),
                        box.getMaxX(), box.getMaxY(), box.getMaxZ(), px, py, pz),
                "diagonally-up entity must be inside the 3-axis S1 box");
        assertFalse(
                AttackThroughFeature.pointInBox(-3.0, 63.0, -3.0, 3.0, 65.0, 3.0, px, py, pz),
                "the old ±1.0m height cut would have missed it");
        // With such a protected entity inside S1 the closure must not pass (no delegation).
        assertFalse(AttackThroughFeature.closurePasses(
                new AttackThroughFeature.ClosureInput(true, true, false, true, false, false)));
        // Chunk probe failures collapse to UNKNOWN (allChunksLoaded=false direction).
        assertFalse(AttackThroughFeature.allChunksLoaded(
                AttackThroughFeature.boxAroundCenter(0.0, 64.0, 0.0, 1.0),
                (cx, cz) -> {
                    throw new IllegalStateException("boom");
                }));
    }
}
