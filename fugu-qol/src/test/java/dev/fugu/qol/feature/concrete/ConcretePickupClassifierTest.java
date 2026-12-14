package dev.fugu.qol.feature.concrete;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ConcretePickupClassifierTest {

    @Test
    void vanillaVerified() {
        var d =
                ConcretePickupClassifier.classifyPickup(false, 12, Map.of(), null, false, 12, true);
        assertEquals(ConcretePickupClassifier.Channel.VANILLA_INVENTORY, d.channel());
        assertEquals(ConcretePickupClassifier.RecipientSaveState.VERIFIED, d.recipientSaveState());
    }

    @Test
    void vanillaWithoutDatProofIsUnknown() {
        var d =
                ConcretePickupClassifier.classifyPickup(false, 12, Map.of(), null, false, 12, false);
        assertEquals(ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN, d.channel());
        var partial =
                ConcretePickupClassifier.classifyPickup(false, 12, Map.of(), null, false, 3, true);
        assertEquals(ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN, partial.channel());
    }

    @Test
    void bagCancelledProvenByDeltas() {
        Map<String, Long> before = Map.of("bag-a", 5L, "bag-b", 2L);
        Map<String, Long> after = Map.of("bag-a", 17L, "bag-b", 2L);
        var d = ConcretePickupClassifier.classifyPickup(true, 12, before, after, true, 0, false);
        assertEquals(ConcretePickupClassifier.Channel.BAG_OR_CANCELLED_CONSUME, d.channel());
        assertEquals(ConcretePickupClassifier.RecipientSaveState.EXTERNAL_ASYNC_STORE, d.recipientSaveState());
        assertEquals(12L, d.bagDeltaSum());
        assertTrue(d.bagDeltasJson().contains("\"bag_instance_uuid\":\"bag-a\""));
        assertTrue(d.bagDeltasJson().contains("\"delta\":12"));
        assertTrue(d.bagDeltasJson().contains("\"before_count\":5"));
        assertTrue(d.bagDeltasJson().contains("\"after_count\":17"));
    }

    @Test
    void bagMismatchOrUnavailableIsUnknown() {
        Map<String, Long> before = Map.of("bag-a", 5L);
        Map<String, Long> after = Map.of("bag-a", 9L);
        var mismatch = ConcretePickupClassifier.classifyPickup(true, 12, before, after, true, 0, false);
        assertEquals(ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN, mismatch.channel());
        var unavailable =
                ConcretePickupClassifier.classifyPickup(true, 12, before, null, false, 0, false);
        assertEquals(ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN, unavailable.channel());
        assertNull(unavailable.bagDeltasJson());
    }

    @Test
    void allayRequiresAllConditions() {
        var ok = ConcretePickupClassifier.classifyAllayRemoval(true, true, 8, 8, true);
        assertEquals(ConcretePickupClassifier.Channel.ALLAY_OR_DIRECT_CONSUME, ok.channel());
        assertEquals(ConcretePickupClassifier.RecipientSaveState.VERIFIED, ok.recipientSaveState());
        // getEntity==null alone / non-PLUGIN cause is never proof
        var noCause = ConcretePickupClassifier.classifyAllayRemoval(false, true, 8, 8, true);
        assertEquals(ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN, noCause.channel());
        var noTrack = ConcretePickupClassifier.classifyAllayRemoval(true, false, 8, 8, true);
        assertEquals(ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN, noTrack.channel());
        var noDat = ConcretePickupClassifier.classifyAllayRemoval(true, true, 8, 0, false);
        assertEquals(ConcretePickupClassifier.Channel.ENTITY_REMOVED_UNKNOWN, noDat.channel());
    }

    @Test
    void bagDeltaSumGuardsMissingBags() {
        assertEquals(
                Long.MIN_VALUE,
                ConcretePickupClassifier.bagDeltaSum(Map.of("a", 1L, "b", 2L), Map.of("a", 3L)));
        assertEquals(
                4L,
                ConcretePickupClassifier.bagDeltaSum(Map.of("a", 1L), Map.of("a", 5L)));
        assertEquals(
                "[]",
                ConcretePickupClassifier.bagDeltasToJson(ConcretePickupClassifier.bagDeltas(Map.of("a", 1L), Map.of("a", 1L))));
    }
}
