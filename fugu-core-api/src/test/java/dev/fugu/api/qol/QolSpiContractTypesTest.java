package dev.fugu.api.qol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QolSpiContractTypesTest {

    private static void assertMeleeUnknown(MeleeDerivedReach reach) {
        assertFalse(reach.known());
        assertEquals(0, reach.sweepingSoft());
        assertTrue(Double.isNaN(reach.sweepingRadiusMeters()));
        assertEquals(0, reach.piercingSoft());
        assertTrue(Double.isNaN(reach.piercingMeters()));
        assertFalse(reach.channelingActive());
        assertEquals(0, reach.windBurstLevel());
        assertFalse(reach.reason().isBlank());
    }

    private static void assertDurabilityUnknown(DurabilitySnapshot snapshot) {
        assertFalse(snapshot.known());
        assertFalse(snapshot.damageable());
        assertEquals(0, snapshot.currentDamage());
        assertEquals(0, snapshot.maxDurability());
        assertTrue(Double.isNaN(snapshot.remainingRatio()));
    }

    @Test
    void meleeDerivedReachValidValuesAreRetainedIncludingBoundary() {
        var reach = MeleeDerivedReach.known(3, 2.5, 1, 64.0, true, 2);
        assertTrue(reach.known());
        assertEquals(3, reach.sweepingSoft());
        assertEquals(2.5, reach.sweepingRadiusMeters(), 0.0);
        assertEquals(1, reach.piercingSoft());
        assertEquals(64.0, reach.piercingMeters(), 0.0);
        assertTrue(reach.channelingActive());
        assertEquals(2, reach.windBurstLevel());

        var zero = MeleeDerivedReach.known(0, 0.0, 0, 0.0, false, 0, "ok");
        assertTrue(zero.known());
        assertEquals("ok", zero.reason());
    }

    @Test
    void meleeDerivedReachInvalidValuesDowngradeToUnknown() {
        assertMeleeUnknown(MeleeDerivedReach.known(-1, 1.0, 0, 1.0, false, 0));
        assertMeleeUnknown(MeleeDerivedReach.known(0, -0.5, 0, 1.0, false, 0));
        assertMeleeUnknown(MeleeDerivedReach.known(0, Double.NaN, 0, 1.0, false, 0));
        assertMeleeUnknown(
                MeleeDerivedReach.known(0, 1.0, 0, Double.POSITIVE_INFINITY, false, 0));
        assertMeleeUnknown(MeleeDerivedReach.known(0, 1.0, 0, Double.NEGATIVE_INFINITY, false, 0));
        assertMeleeUnknown(MeleeDerivedReach.known(0, 64.0001, 0, 1.0, false, 0));
        assertMeleeUnknown(MeleeDerivedReach.known(0, 1.0, -2, 1.0, false, 0));
        assertMeleeUnknown(MeleeDerivedReach.known(0, 1.0, 0, 1.0, true, -1));
        // The canonical constructor applies the same fail-closed validation as the factory.
        assertMeleeUnknown(new MeleeDerivedReach(true, -1, 1.0, 0, 1.0, false, 0, "direct"));
        assertEquals(
                "direct",
                new MeleeDerivedReach(true, -1, 1.0, 0, 1.0, false, 0, "direct").reason());
        assertMeleeUnknown(MeleeDerivedReach.unknown("no data"));
        assertEquals("no data", MeleeDerivedReach.unknown("no data").reason());
        assertMeleeUnknown(new MeleeDerivedReach(false, 5, 3.0, 2, 4.0, true, 1, null));
    }

    @Test
    void durabilitySnapshotFactoriesAndNormalization() {
        var quarter = DurabilitySnapshot.known(25, 100);
        assertTrue(quarter.known());
        assertTrue(quarter.damageable());
        assertEquals(25, quarter.currentDamage());
        assertEquals(100, quarter.maxDurability());
        assertEquals(0.75, quarter.remainingRatio(), 1.0e-9);

        assertEquals(1.0, DurabilitySnapshot.known(0, 100).remainingRatio(), 1.0e-9);
        assertEquals(0.0, DurabilitySnapshot.known(100, 100).remainingRatio(), 1.0e-9);

        var notDamageable = DurabilitySnapshot.notDamageable();
        assertTrue(notDamageable.known());
        assertFalse(notDamageable.damageable());
        assertTrue(Double.isNaN(notDamageable.remainingRatio()));

        assertDurabilityUnknown(DurabilitySnapshot.unknown("gone"));
        assertEquals("gone", DurabilitySnapshot.unknown("gone").reason());

        assertDurabilityUnknown(DurabilitySnapshot.known(-1, 100));
        assertDurabilityUnknown(DurabilitySnapshot.known(101, 100));
        assertDurabilityUnknown(DurabilitySnapshot.known(1, 0));
        assertDurabilityUnknown(DurabilitySnapshot.known(1, -5));
        assertDurabilityUnknown(new DurabilitySnapshot(true, true, 50, 100, Double.NaN, "bad ratio"));
        assertEquals(
                "bad ratio",
                new DurabilitySnapshot(true, true, 50, 100, Double.NaN, "bad ratio").reason());
        // A stale caller-supplied ratio is recomputed canonically for valid snapshots.
        assertEquals(
                0.75,
                new DurabilitySnapshot(true, true, 25, 100, 0.1, "").remainingRatio(),
                1.0e-9);
        assertDurabilityUnknown(new DurabilitySnapshot(false, true, 9, 9, 0.5, null));
    }

    @Test
    void mendingMetricsSnapshotNormalizesNegativeAndNonFiniteValues() {
        var metrics =
                new MendingMetricsSnapshot(
                        10L, 8L, 1L, 1L, 2, 12.5, 40.0, 3.0, 9.0, 1.5, 4.0, true);
        assertEquals(10L, metrics.totalOps());
        assertEquals(12.5, metrics.txWriteP95Ms(), 0.0);
        assertTrue(metrics.dbHealthy());

        var sanitized =
                new MendingMetricsSnapshot(
                        -1L, -2L, -3L, -4L, -5, -1.0, Double.NaN, Double.POSITIVE_INFINITY, 0.0, 2.0, -0.1, false);
        assertEquals(0L, sanitized.totalOps());
        assertEquals(0L, sanitized.committedOps());
        assertEquals(0, sanitized.queueDepth());
        assertTrue(Double.isNaN(sanitized.txWriteP95Ms()));
        assertTrue(Double.isNaN(sanitized.txWriteMaxMs()));
        assertTrue(Double.isNaN(sanitized.datSaveWriteP95Ms()));
        assertEquals(0.0, sanitized.datSaveWriteMaxMs(), 0.0);
        assertTrue(Double.isNaN(sanitized.datSnapshotReadMaxMs()));

        var empty = MendingMetricsSnapshot.empty();
        assertEquals(0L, empty.totalOps());
        assertTrue(Double.isNaN(empty.txWriteP95Ms()));
        assertFalse(empty.dbHealthy());
    }

    @Test
    void blockOwnershipResultFactoriesEnforceInvariants() {
        var unowned = BlockOwnershipQueryResult.provenUnowned("checked");
        assertEquals(OwnershipKind.PROVEN_UNOWNED, unowned.kind());
        assertEquals("", unowned.ownerPlugin());
        assertEquals("checked", unowned.reason());

        var owned = BlockOwnershipQueryResult.owned("FuguCore", "forge");
        assertEquals(OwnershipKind.OWNED, owned.kind());
        assertEquals("FuguCore", owned.ownerPlugin());

        var unknown = BlockOwnershipQueryResult.unknown("store down");
        assertEquals(OwnershipKind.UNKNOWN, unknown.kind());
        assertEquals("", unknown.ownerPlugin());

        var ownerless = new BlockOwnershipQueryResult(OwnershipKind.OWNED, "  ", "");
        assertEquals(OwnershipKind.UNKNOWN, ownerless.kind(), "OWNED without owner must fail closed");

        var erased = new BlockOwnershipQueryResult(OwnershipKind.PROVEN_UNOWNED, "FuguCore", "");
        assertEquals("", erased.ownerPlugin());

        var nulls = new BlockOwnershipQueryResult(null, null, null);
        assertEquals(OwnershipKind.UNKNOWN, nulls.kind());
        assertEquals("", nulls.ownerPlugin());
        assertEquals("", nulls.reason());
    }

    @Test
    void respawnContextCarriesRespawnWorldIdAndAllowsNull() {
        UUID deathWorld = UUID.randomUUID();
        UUID respawnWorld = UUID.randomUUID();
        var context = new RespawnContext(deathWorld, 1, 2, 3, respawnWorld, true, false);
        assertEquals(deathWorld, context.deathWorldId());
        assertEquals(respawnWorld, context.respawnWorldId());
        assertEquals(1, context.deathX());
        assertTrue(context.bedSpawn());
        assertFalse(context.anchorSpawn());

        var unknownRespawnWorld = new RespawnContext(deathWorld, 1, 2, 3, null, false, true);
        assertEquals(null, unknownRespawnWorld.respawnWorldId());

        // Backwards-compatible constructor leaves respawnWorldId null.
        var legacy = new RespawnContext(deathWorld, 1, 2, 3, false, false);
        assertEquals(null, legacy.respawnWorldId());
    }

    @Test
    void mendingMetricsSnapshotCarriesTxCountClampedAndEmptyIsZero() {
        var metrics =
                new MendingMetricsSnapshot(
                        10L, 8L, 1L, 1L, 77L, 2, 12.5, 40.0, 3.0, 9.0, 1.5, 4.0, true);
        assertEquals(77L, metrics.txCount());

        var sanitized =
                new MendingMetricsSnapshot(
                        0L, 0L, 0L, 0L, -9L, 0, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                        Double.NaN, Double.NaN, false);
        assertEquals(0L, sanitized.txCount(), "negative txCount must clamp to 0");

        assertEquals(0L, MendingMetricsSnapshot.empty().txCount());
        // Backwards-compatible constructor without txCount defaults to 0.
        assertEquals(
                0L,
                new MendingMetricsSnapshot(
                                1L, 1L, 0L, 0L, 0, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                                Double.NaN, Double.NaN, true)
                        .txCount());
    }

    @Test
    void blockOwnershipOwnedWithNullOrBlankOwnerFailsClosed() {
        var nullOwner = BlockOwnershipQueryResult.owned(null);
        assertEquals(OwnershipKind.UNKNOWN, nullOwner.kind());
        assertEquals("ownerPlugin required", nullOwner.reason());
        assertEquals("", nullOwner.ownerPlugin());

        var blankOwner = BlockOwnershipQueryResult.owned("  ", "some reason");
        assertEquals(OwnershipKind.UNKNOWN, blankOwner.kind());
        assertEquals("ownerPlugin required", blankOwner.reason());

        var nullOwnerWithReason = BlockOwnershipQueryResult.owned(null, "some reason");
        assertEquals(OwnershipKind.UNKNOWN, nullOwnerWithReason.kind());
        assertEquals("ownerPlugin required", nullOwnerWithReason.reason());
    }

    @Test
    void knownProtectedPluginSetsHaveDeterministicSortedOrder() {
        assertEquals(
                List.of(
                        "fugucombat",
                        "fugucooking",
                        "fuguenchantbridge",
                        "fugufishing",
                        "fugugacha",
                        "fugujukebox",
                        "fugulounge",
                        "fugumarket",
                        "fugupotions",
                        "fuguraid",
                        "fugurpg",
                        "fugusignshop"),
                List.copyOf(QolKnownProtectedPlugins.EXISTING_PROVIDERS));
        assertEquals(
                List.of(
                        "fastasyncworldedit",
                        "fugublocks",
                        "fugucombat",
                        "fugucooking",
                        "fuguenchantbridge",
                        "fugufishing",
                        "fugufoundation",
                        "fugugacha",
                        "fuguhousing",
                        "fugujukebox",
                        "fugulife",
                        "fugulounge",
                        "fugumarket",
                        "fugupotions",
                        "fuguqol",
                        "fuguraid",
                        "fugurpg",
                        "fugusignshop",
                        "fugutv",
                        "worldedit",
                        "worldguard"),
                List.copyOf(QolKnownProtectedPlugins.KNOWN_PROTECTED_PLUGINS));
        assertEquals(
                List.of("fuguenchantbridge"),
                List.copyOf(QolKnownProtectedPlugins.ENCHANT_DURABILITY_OWNERS));
        assertThrows(
                UnsupportedOperationException.class,
                () -> QolKnownProtectedPlugins.EXISTING_PROVIDERS.add("x"));
        assertThrows(
                UnsupportedOperationException.class,
                () -> QolKnownProtectedPlugins.KNOWN_PROTECTED_PLUGINS.add("x"));
    }

    @Test
    void blockPosKeyRequiresWorldAndRespawnContextCarriesValues() {
        assertThrows(NullPointerException.class, () -> new BlockPosKey(null, 1, 2, 3));
        UUID world = UUID.randomUUID();
        var pos = new BlockPosKey(world, 1, 2, 3);
        assertEquals(world, pos.worldId());
        assertEquals(new BlockPosKey(world, 1, 2, 3), pos);

        var context = new RespawnContext(world, 10, 64, -5, true, false);
        assertEquals(world, context.deathWorldId());
        assertEquals(10, context.deathX());
        assertTrue(context.bedSpawn());
        assertFalse(context.anchorSpawn());
    }

    @Test
    void enumsMatchThePlannedVocabularyExactly() {
        assertArrayEquals(new HandKind[] {HandKind.MAIN_HAND, HandKind.OFF_HAND}, HandKind.values());
        assertArrayEquals(
                new InteractActionKind[] {
                    InteractActionKind.RIGHT_CLICK_AIR,
                    InteractActionKind.RIGHT_CLICK_BLOCK,
                    InteractActionKind.LEFT_CLICK_AIR,
                    InteractActionKind.LEFT_CLICK_BLOCK,
                    InteractActionKind.PHYSICAL,
                    InteractActionKind.INTERACT_ENTITY
                },
                InteractActionKind.values());
        assertEquals(13, ActionKind.values().length);
        assertArrayEquals(
                new ActionKind[] {
                    ActionKind.BETTER_MENDING,
                    ActionKind.TOTEM_REPLACE,
                    ActionKind.ANVIL_REPAIR,
                    ActionKind.AUTO_TOOL,
                    ActionKind.ATTACK_THROUGH,
                    ActionKind.DOUBLE_DOORS,
                    ActionKind.ATTOLLO_ELEVATOR,
                    ActionKind.CONCRETE_MIX,
                    ActionKind.INVISIBLE_FRAME_TOGGLE,
                    ActionKind.SNOWBALL_FIGHT,
                    ActionKind.LOADER_INTERACT,
                    ActionKind.INSPECT_STICK,
                    ActionKind.GENERIC_QOL
                },
                ActionKind.values());
        assertEquals(3, OwnershipKind.values().length);
        assertEquals(3, ActionGuardDecision.values().length);
        assertEquals(3, RetaliationExposure.values().length);
        assertEquals(3, RespawnRightDecision.values().length);
    }

    @Test
    void knownProtectedPluginSetsMatchThePlanExactly() {
        Set<String> existing12 =
                Set.of(
                        "fuguenchantbridge",
                        "fugupotions",
                        "fugusignshop",
                        "fugumarket",
                        "fugugacha",
                        "fugucombat",
                        "fuguraid",
                        "fugufishing",
                        "fugujukebox",
                        "fugulounge",
                        "fugucooking",
                        "fugurpg");
        Set<String> unintegrated8 =
                Set.of(
                        "fugublocks",
                        "fugulife",
                        "fugutv",
                        "fuguhousing",
                        "fugufoundation",
                        "worldguard",
                        "worldedit",
                        "fastasyncworldedit");

        assertEquals(existing12, QolKnownProtectedPlugins.EXISTING_PROVIDERS);
        assertEquals(13, QolKnownProtectedPlugins.PROTECTED_BLOCK_OWNERS.size());
        assertTrue(QolKnownProtectedPlugins.PROTECTED_BLOCK_OWNERS.containsAll(existing12));
        assertTrue(QolKnownProtectedPlugins.PROTECTED_BLOCK_OWNERS.contains("fuguqol"));
        assertEquals(
                Set.of(
                        "fuguenchantbridge",
                        "fugupotions",
                        "fugucombat",
                        "fuguraid",
                        "fugufishing",
                        "fugulounge",
                        "fugucooking",
                        "fugurpg"),
                QolKnownProtectedPlugins.PLAYER_ACTION_GUARD_OWNERS);
        assertEquals(Set.of("fuguenchantbridge"), QolKnownProtectedPlugins.ENCHANT_DURABILITY_OWNERS);
        assertEquals(unintegrated8, QolKnownProtectedPlugins.UNINTEGRATED_FAIL_CLOSED_PLUGINS);

        assertEquals(21, QolKnownProtectedPlugins.KNOWN_PROTECTED_PLUGINS.size());
        assertTrue(QolKnownProtectedPlugins.KNOWN_PROTECTED_PLUGINS.containsAll(existing12));
        assertTrue(QolKnownProtectedPlugins.KNOWN_PROTECTED_PLUGINS.containsAll(unintegrated8));
        assertTrue(QolKnownProtectedPlugins.KNOWN_PROTECTED_PLUGINS.contains("fuguqol"));
        assertEquals(
                QolKnownProtectedPlugins.KNOWN_PROTECTED_PLUGINS,
                QolKnownProtectedPlugins.ALL_KNOWN_PROTECTED_PLUGINS);

        assertTrue(QolKnownProtectedPlugins.isKnownProtectedPlugin("FUGUQOL"));
        assertTrue(QolKnownProtectedPlugins.isKnownProtectedPlugin(" WorldGuard "));
        assertFalse(QolKnownProtectedPlugins.isKnownProtectedPlugin("FuguQoLX"));
        assertFalse(QolKnownProtectedPlugins.isKnownProtectedPlugin(null));
        assertTrue(QolKnownProtectedPlugins.isProtectedBlockOwner("FuguQoL"));
        assertFalse(QolKnownProtectedPlugins.isProtectedBlockOwner("WorldGuard"));
        assertTrue(QolKnownProtectedPlugins.isPlayerActionGuardOwner("fugurpg"));
        assertFalse(QolKnownProtectedPlugins.isPlayerActionGuardOwner("FuguMarket"));
        assertTrue(QolKnownProtectedPlugins.isEnchantDurabilityOwner("FuguEnchantBridge"));
        assertFalse(QolKnownProtectedPlugins.isEnchantDurabilityOwner("FuguQoL"));
        assertTrue(QolKnownProtectedPlugins.isUnintegratedFailClosedPlugin("FastAsyncWorldEdit"));
        assertEquals("fugucore", QolKnownProtectedPlugins.normalize(" FuguCore "));
        assertEquals("", QolKnownProtectedPlugins.normalize(null));
    }

    @Test
    void spiDefaultsAndStubImplementationsSatisfyTheContracts() {
        UUID world = UUID.randomUUID();
        UUID player = UUID.randomUUID();

        ProtectedBlockQuerySpi blocks =
                new ProtectedBlockQuerySpi() {
                    @Override
                    public String providerId() {
                        return "stub-blocks";
                    }

                    @Override
                    public String pluginName() {
                        return "FuguQoL";
                    }

                    @Override
                    public long registrationGeneration() {
                        return 3L;
                    }

                    @Override
                    public long loadGeneration() {
                        return 2L;
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public BlockOwnershipQueryResult queryBlock(UUID worldId, int x, int y, int z) {
                        return BlockOwnershipQueryResult.provenUnowned();
                    }

                    @Override
                    public BlockOwnershipQueryResult queryEntity(UUID worldId, UUID entityId) {
                        // Store healthy + chunk loaded + non-target entity: PROVEN_UNOWNED.
                        return BlockOwnershipQueryResult.provenUnowned("not a protected entity");
                    }
                };
        assertFalse(blocks.isExplicitlyDisabled(), "default must be false");
        assertEquals(3L, blocks.registrationGeneration());
        assertEquals(
                OwnershipKind.PROVEN_UNOWNED,
                blocks.queryEntity(world, UUID.randomUUID()).kind());

        PlayerActionGuardSpi guard =
                new PlayerActionGuardSpi() {
                    @Override
                    public String providerId() {
                        return "stub-guard";
                    }

                    @Override
                    public String pluginName() {
                        return "FuguRaid";
                    }

                    @Override
                    public long registrationGeneration() {
                        return 1L;
                    }

                    @Override
                    public long loadGeneration() {
                        return 1L;
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public ActionGuardDecision evaluateAction(
                            UUID playerId, ActionKind actionKind, UUID worldId) {
                        return ActionGuardDecision.ALLOWED;
                    }

                    @Override
                    public RespawnRightDecision evaluateRespawnRight(
                            UUID playerId, RespawnContext context) {
                        return RespawnRightDecision.NOT_OVERRIDDEN;
                    }

                    @Override
                    public RetaliationExposure inspectDamageRetaliation(UUID entityOrPlayerId) {
                        return RetaliationExposure.NONE;
                    }
                };
        assertFalse(guard.isExplicitlyDisabled());
        assertEquals(
                RespawnRightDecision.NOT_OVERRIDDEN,
                guard.evaluateRespawnRight(player, new RespawnContext(world, 0, 64, 0, false, false)));

        EnchantDurabilityQuerySpi durability =
                new EnchantDurabilityQuerySpi() {
                    @Override
                    public String providerId() {
                        return "stub-durability";
                    }

                    @Override
                    public String pluginName() {
                        return "FuguEnchantBridge";
                    }

                    @Override
                    public long registrationGeneration() {
                        return 5L;
                    }

                    @Override
                    public long loadGeneration() {
                        return 4L;
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public DurabilitySnapshot inspectPlayerSlot(UUID playerId, int invSlot) {
                        return DurabilitySnapshot.known(10, 100);
                    }

                    @Override
                    public MeleeDerivedReach inspectMeleeDerivedReach(UUID attackerId) {
                        return MeleeDerivedReach.known(2, 3.0, 1, 4.0, false, 0);
                    }

                    @Override
                    public RetaliationExposure hasThornsReflection(UUID attackerId) {
                        return RetaliationExposure.ACTIVE;
                    }

                    @Override
                    public MendingMetricsSnapshot mendingMetrics() {
                        return MendingMetricsSnapshot.empty();
                    }
                };
        assertFalse(durability.isExplicitlyDisabled(), "default must be false");
        assertTrue(durability.inspectPlayerSlot(player, 0).known());
        assertTrue(durability.inspectMeleeDerivedReach(player).known());
        assertEquals(RetaliationExposure.ACTIVE, durability.hasThornsReflection(player));
    }
}
