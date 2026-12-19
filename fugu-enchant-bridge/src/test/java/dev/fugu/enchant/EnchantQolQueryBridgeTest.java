package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.BlockOwnershipQueryResult;
import dev.fugu.api.qol.DurabilitySnapshot;
import dev.fugu.api.qol.MeleeDerivedReach;
import dev.fugu.api.qol.MendingMetricsSnapshot;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.RespawnContext;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/**
 * Fail-closed contract tests for the QoL query bridge. With no placed-store/mending-store wired
 * the bridge is not ready, so every query must degrade to UNKNOWN/empty rather than guessing —
 * the same shapes used when stores are degraded at runtime.
 */
final class EnchantQolQueryBridgeTest {
    private EnchantQolQueryBridge notReadyBridge() {
        return new EnchantQolQueryBridge(
                null, new EnchantBridgeConfig(new YamlConfiguration()), null, null, null, null);
    }

    @Test
    void metadataContractNeverNullAndGenerationsMonotonic() {
        EnchantQolQueryBridge bridge = notReadyBridge();
        assertEquals("fugu-enchant-bridge", bridge.providerId());
        assertEquals("FuguEnchantBridge", bridge.pluginName());
        assertFalse(bridge.isReady());
        assertFalse(bridge.isExplicitlyDisabled());
        long before = bridge.registrationGeneration();
        bridge.bumpRegistrationGeneration();
        assertTrue(bridge.registrationGeneration() > before);
        assertTrue(bridge.loadGeneration() >= 0L);
        assertEquals(bridge.loadGeneration(), bridge.loadGeneration());
    }

    @Test
    void blockAndEntityQueriesFailClosedWhenNotReady() {
        EnchantQolQueryBridge bridge = notReadyBridge();
        UUID world = UUID.randomUUID();
        BlockOwnershipQueryResult block = bridge.queryBlock(world, 0, 64, 0);
        assertNotNull(block);
        assertEquals(OwnershipKind.UNKNOWN, block.kind());
        BlockOwnershipQueryResult entity = bridge.queryEntity(world, UUID.randomUUID());
        assertEquals(OwnershipKind.UNKNOWN, entity.kind());
        // Null inputs also fail closed instead of throwing.
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryBlock(null, 0, 0, 0).kind());
        assertEquals(OwnershipKind.UNKNOWN, bridge.queryEntity(world, null).kind());
    }

    @Test
    void actionGuardFailsClosedWhenNotReady() {
        EnchantQolQueryBridge bridge = notReadyBridge();
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                bridge.evaluateAction(UUID.randomUUID(), ActionKind.BETTER_MENDING, UUID.randomUUID()));
        assertEquals(
                RespawnRightDecision.UNKNOWN,
                bridge.evaluateRespawnRight(
                        UUID.randomUUID(), new RespawnContext(UUID.randomUUID(), 0, 64, 0, null, false, false)));
        assertEquals(RetaliationExposure.UNKNOWN, bridge.inspectDamageRetaliation(UUID.randomUUID()));
    }

    @Test
    void durabilityQueriesFailClosedWhenNotReady() {
        EnchantQolQueryBridge bridge = notReadyBridge();
        UUID player = UUID.randomUUID();
        DurabilitySnapshot slot = bridge.inspectPlayerSlot(player, 0);
        assertNotNull(slot);
        assertFalse(slot.known());
        assertEquals(DurabilitySnapshot.unknown().known(), slot.known());

        MeleeDerivedReach reach = bridge.inspectMeleeDerivedReach(player);
        assertNotNull(reach);
        assertFalse(reach.known());

        assertEquals(RetaliationExposure.UNKNOWN, bridge.hasThornsReflection(player));
        assertFalse(bridge.inspectPlayerSlot(null, 0).known());
    }

    @Test
    void explicitDisabledReflectsEnabledFalseConfig() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("enabled", false);
        EnchantQolQueryBridge disabled =
                new EnchantQolQueryBridge(null, new EnchantBridgeConfig(yaml), null, null, null, null);
        assertTrue(disabled.isExplicitlyDisabled());
        assertFalse(disabled.isReady());
    }

    @Test
    void mendingMetricsEmptyWhenStoreMissing() {
        EnchantQolQueryBridge bridge = notReadyBridge();
        MendingMetricsSnapshot metrics = bridge.mendingMetrics();
        assertNotNull(metrics);
        assertEquals(0L, metrics.totalOps());
        assertEquals(0L, metrics.txCount());
        assertFalse(metrics.dbHealthy());
    }

    @Test
    void meleeReachRecordRejectsOversizedRadiiFailClosed() {
        // Core-api record contract: radii above 64m (or NaN/negative) downgrade to unknown.
        MeleeDerivedReach oversized = MeleeDerivedReach.known(10, 100.0, 0, 0.0, false, 0);
        assertFalse(oversized.known());
        MeleeDerivedReach valid = MeleeDerivedReach.known(2048, 8.0, 2048, 16.0, true, 3);
        assertTrue(valid.known());
        assertEquals(8.0, valid.sweepingRadiusMeters(), 1e-9);
        assertEquals(16.0, valid.piercingMeters(), 1e-9);
    }
}
