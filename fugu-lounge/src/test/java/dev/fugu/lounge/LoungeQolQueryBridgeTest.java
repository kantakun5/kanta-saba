package dev.fugu.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.ActionGuardDecision;
import dev.fugu.api.qol.ActionKind;
import dev.fugu.api.qol.OwnershipKind;
import dev.fugu.api.qol.RespawnRightDecision;
import dev.fugu.api.qol.RetaliationExposure;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LoungeQolQueryBridgeTest {

    @Test
    void metadataAndNotReadyFailClosed() {
        LoungeQolQueryBridge bridge = new LoungeQolQueryBridge(null, null);
        assertEquals("fugu-lounge-qol", bridge.providerId());
        assertEquals("FuguLounge", bridge.pluginName());
        assertFalse(bridge.isReady());
        assertEquals(0L, bridge.loadGeneration());
        bridge.markRegistered();
        assertTrue(bridge.registrationGeneration() >= 2L);

        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryBlock(UUID.randomUUID(), 0, 64, 0).kind());
        assertEquals(
                OwnershipKind.UNKNOWN,
                bridge.queryEntity(UUID.randomUUID(), UUID.randomUUID()).kind());
        assertEquals(
                ActionGuardDecision.UNKNOWN,
                bridge.evaluateAction(UUID.randomUUID(), ActionKind.GENERIC_QOL, null));
        assertEquals(
                RespawnRightDecision.UNKNOWN,
                bridge.evaluateRespawnRight(UUID.randomUUID(), null));
        assertEquals(
                RetaliationExposure.UNKNOWN, bridge.inspectDamageRetaliation(UUID.randomUUID()));
    }

    @Test
    void participationRegistryIsPureRead() {
        LoungeParticipationRegistry registry = new LoungeParticipationRegistry();
        UUID player = UUID.randomUUID();
        assertFalse(registry.isParticipating(player));
        assertFalse(registry.isParticipating(null));
    }
}
