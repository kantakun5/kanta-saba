package dev.fugu.cooking;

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

class CookingQolQueryBridgeTest {

    @Test
    void metadataAndNotReadyFailClosed() {
        CookingQolQueryBridge bridge =
                new CookingQolQueryBridge(null, null, null, null, null);
        assertEquals("fugu-cooking-qol", bridge.providerId());
        assertEquals("FuguCooking", bridge.pluginName());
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
}
