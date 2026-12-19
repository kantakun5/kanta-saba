package dev.fugu.qol.feature.light;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LightPortsAndProtectionTest {

    @Test
    void failClosedPortsNeverPermitAnything() {
        var ports = LightQolPorts.Ports.failClosed();
        UUID id = UUID.randomUUID();
        assertEquals(LightQolPorts.GuardVerdict.UNKNOWN, ports.guard().inspect(id));
        assertEquals(LightQolPorts.ProtectionVerdict.UNKNOWN, ports.protection().queryBlock(id, 0, 64, 0));
        assertEquals(LightQolPorts.ProtectionVerdict.UNKNOWN, ports.protection().queryEntity(id, "ZOMBIE"));
        assertEquals(LightQolPorts.GuardVerdict.UNKNOWN, ports.respawn().inspectRespawnAllowed(id));
        assertTrue(ports.combatExclusion().isPrimaryAttackExcluded(id), "excluded default keeps Q-05 inert");
        assertEquals(
                LightQolPorts.DurabilityPort.InspectionState.UNKNOWN,
                ports.durability().inspectPlayerSlot(id, 0).state());
        assertEquals(
                LightQolPorts.DurabilityPort.InspectionState.UNKNOWN,
                ports.durability().inspectMeleeDerivedReach(id).state());
        assertEquals(LightQolPorts.TriState.UNKNOWN, ports.durability().hasThornsReflection(id));
        assertEquals(LightQolPorts.TriState.UNKNOWN, ports.retaliation().inspectDamageRetaliation(id));
    }

    @Test
    void nullPortsCollapseToFailClosed() {
        var ports = new LightQolPorts.Ports(null, null, null, null, null, null);
        assertEquals(LightQolPorts.GuardVerdict.UNKNOWN, ports.guard().inspect(UUID.randomUUID()));
        assertEquals(LightQolPorts.ProtectionVerdict.UNKNOWN, ports.protection().queryBlock(UUID.randomUUID(), 1, 2, 3));
    }

    @Test
    void reachValidationRejectsAbnormalRadii() {
        assertTrue(LightQolPorts.DurabilityPort.Reach.ok(1.0, 2.0).isOk());
        assertTrue(LightQolPorts.DurabilityPort.Reach.ok(0.0, 64.0).isOk());
        assertFalse(LightQolPorts.DurabilityPort.Reach.ok(Double.NaN, 1.0).isOk());
        assertFalse(LightQolPorts.DurabilityPort.Reach.ok(-1.0, 1.0).isOk());
        assertFalse(LightQolPorts.DurabilityPort.Reach.ok(64.01, 1.0).isOk());
        assertFalse(LightQolPorts.DurabilityPort.Reach.ok(1.0, Double.POSITIVE_INFINITY).isOk());
        assertFalse(LightQolPorts.DurabilityPort.Reach.unknown().isOk());
    }

    @Test
    void inspectionRejectsOutOfRangeRatio() {
        assertTrue(LightQolPorts.DurabilityPort.Inspection.ok(0.0).isOk());
        assertTrue(LightQolPorts.DurabilityPort.Inspection.ok(1.0).isOk());
        assertFalse(LightQolPorts.DurabilityPort.Inspection.ok(1.01).isOk());
        assertFalse(LightQolPorts.DurabilityPort.Inspection.ok(Double.NaN).isOk());
    }

    @Test
    void petOwnerPdcRequiresOnlyNonBlankValue() {
        String owner = UUID.randomUUID().toString();
        assertTrue(DirectEntityProtection.hasPetOwnerPdc(Map.of("fuguplayerux:pet_owner", owner)));
        assertFalse(DirectEntityProtection.hasPetOwnerPdc(Map.of("fuguplayerux:pet_owner", "   ")));
        // Non-blank but not a UUID: still protected (parseability is not required).
        assertTrue(DirectEntityProtection.hasPetOwnerPdc(Map.of("fuguplayerux:pet_owner", "not-a-uuid")));
        assertFalse(DirectEntityProtection.hasPetOwnerPdc(Map.of()));
        assertFalse(DirectEntityProtection.hasPetOwnerPdc(null));
        assertTrue(DirectEntityProtection.hasParseablePetOwnerUuid(Map.of("fuguplayerux:pet_owner", owner)));
        assertFalse(DirectEntityProtection.hasParseablePetOwnerUuid(Map.of("fuguplayerux:pet_owner", "not-a-uuid")));
    }

    @Test
    void traderPdcKeyPresenceAloneProtects() {
        assertTrue(DirectEntityProtection.hasTraderPdc(Map.of("fuguvillagerbridge:trader_id", "ores")));
        assertTrue(DirectEntityProtection.hasTraderPdc(Map.of("fugutrader:trader_id", "x")));
        // Blank value: the key's mere presence (namespace-agnostic) already protects.
        assertTrue(DirectEntityProtection.hasTraderPdc(Map.of("fuguvillagerbridge:trader_id", " ")));
        assertTrue(DirectEntityProtection.hasTraderPdc(Map.of("otherns:trader_id", "")));
        assertFalse(DirectEntityProtection.hasTraderPdc(Map.of("other:key", "v")));
        assertFalse(DirectEntityProtection.hasTraderPdc(null));
    }

    @Test
    void unknownSnapshotIsProtected() {
        assertTrue(DirectEntityProtection.isDirectlyProtected(DirectEntityProtection.ProtectionSnapshot.unknownSnapshot()));
        assertTrue(DirectEntityProtection.isDirectlyProtected(
                new DirectEntityProtection.ProtectionSnapshot(Map.of(), false, false, false, true)));
    }

    @Test
    void throwingOrNullPortsCollapseToUnknown() {
        UUID id = UUID.randomUUID();
        var ports =
                new LightQolPorts.Ports(
                        pid -> {
                            throw new IllegalStateException("boom");
                        },
                        new LightQolPorts.ProtectedBlockPort() {
                            @Override
                            public LightQolPorts.ProtectionVerdict queryBlock(UUID worldId, int x, int y, int z) {
                                throw new RuntimeException("boom");
                            }

                            @Override
                            public LightQolPorts.ProtectionVerdict queryEntity(UUID entityId, String entityTypeName) {
                                return null;
                            }
                        },
                        new LightQolPorts.DurabilityPort() {
                            @Override
                            public LightQolPorts.DurabilityPort.Inspection inspectPlayerSlot(UUID playerId, int invSlot) {
                                throw new LinkageError("missing");
                            }

                            @Override
                            public LightQolPorts.DurabilityPort.Reach inspectMeleeDerivedReach(UUID playerId) {
                                return null;
                            }

                            @Override
                            public LightQolPorts.TriState hasThornsReflection(UUID playerId) {
                                return null;
                            }
                        },
                        pid -> {
                            throw new LinkageError("missing");
                        },
                        pid -> null,
                        entityId -> {
                            throw new IllegalStateException("boom");
                        },
                        () -> {
                            throw new IllegalStateException("boom");
                        });
        assertEquals(LightQolPorts.GuardVerdict.UNKNOWN, ports.guard().inspect(id));
        assertEquals(LightQolPorts.ProtectionVerdict.UNKNOWN, ports.protection().queryBlock(id, 0, 64, 0));
        assertEquals(LightQolPorts.ProtectionVerdict.UNKNOWN, ports.protection().queryEntity(id, "ZOMBIE"));
        assertTrue(ports.combatExclusion().isPrimaryAttackExcluded(id), "excluded=true on failure");
        assertEquals(LightQolPorts.GuardVerdict.UNKNOWN, ports.respawn().inspectRespawnAllowed(id));
        assertEquals(LightQolPorts.DurabilityPort.InspectionState.UNKNOWN, ports.durability().inspectPlayerSlot(id, 0).state());
        assertEquals(LightQolPorts.DurabilityPort.InspectionState.UNKNOWN, ports.durability().inspectMeleeDerivedReach(id).state());
        assertEquals(LightQolPorts.TriState.UNKNOWN, ports.durability().hasThornsReflection(id));
        assertEquals(LightQolPorts.TriState.UNKNOWN, ports.retaliation().inspectDamageRetaliation(id));
        assertEquals(-1L, ports.spiGenerationValue(), "throwing generation supplier reads UNKNOWN");
    }

    @Test
    void spiGenerationDefaultsToZeroWhenUnsupplied() {
        var ports = new LightQolPorts.Ports(null, null, null, null, null, null);
        assertEquals(0L, ports.spiGenerationValue());
        var supplied = new LightQolPorts.Ports(null, null, null, null, null, null, () -> 42L);
        assertEquals(42L, supplied.spiGenerationValue());
    }

    @Test
    void directProtectionCoversEveryMarker() {
        assertFalse(DirectEntityProtection.isDirectlyProtected(DirectEntityProtection.ProtectionSnapshot.empty()));
        assertFalse(DirectEntityProtection.isDirectlyProtected(
                (DirectEntityProtection.ProtectionSnapshot) null));
        assertTrue(
                DirectEntityProtection.isDirectlyProtected(
                        new DirectEntityProtection.ProtectionSnapshot(Map.of(), false, true, false)));
        assertTrue(
                DirectEntityProtection.isDirectlyProtected(
                        new DirectEntityProtection.ProtectionSnapshot(Map.of(), false, false, true)));
        assertTrue(
                DirectEntityProtection.isDirectlyProtected(
                        new DirectEntityProtection.ProtectionSnapshot(Map.of(), true, false, false)));
        assertTrue(
                DirectEntityProtection.isDirectlyProtected(
                        new DirectEntityProtection.ProtectionSnapshot(
                                Map.of("somens:trader_id", "smith"), false, false, false)));
        assertTrue(
                DirectEntityProtection.isDirectlyProtected(
                        new DirectEntityProtection.ProtectionSnapshot(
                                Map.of("fuguplayerux:pet_owner", UUID.randomUUID().toString()), false, false, false)));
    }
}
