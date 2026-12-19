package dev.fugu.qol.feature.light;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * B-243a Wave 2 final-fix evidence for Q-03: the apply-started mark is taken before the
 * irreversible block rewrite (beginApply) and cleared only after the durable LIVE_APPLIED
 * transition (completeApplyDurable); failures leave the mark so Step 2c cannot blind-roll-back.
 */
class AnvilRepairRegistryTest {

    @Test
    void marksBeforeApplyAndClearsOnlyAfterDurableSuccess() {
        var registry = new ApplyStartedRegistry();
        var feature = new AnvilRepairFeature(() -> QolConfig.allDisabled(), LightQolPorts.Ports.FAIL_CLOSED);
        feature.setApplyStartedRegistry(registry);
        feature.beginApply("op-durable");
        assertTrue(registry.hasApplyStarted("op-durable"));
        feature.completeApplyDurable("op-durable");
        assertFalse(registry.hasApplyStarted("op-durable"), "durable LIVE_APPLIED clears the mark");
        // Failure residue: physical apply started but no durable completion -> mark remains.
        feature.beginApply("op-failed");
        assertTrue(registry.hasApplyStarted("op-failed"), "failed apply must keep its mark");
        assertTrue(registry.snapshot().contains("op-failed"));
        assertFalse(registry.snapshot().contains("op-durable"));
    }

    @Test
    void supplyingConstructorWiresRegistryAndSetterIsEquivalent() {
        var registry = new ApplyStartedRegistry();
        var supplied = new AnvilRepairFeature(
                null, () -> QolConfig.allDisabled(), LightQolPorts.Ports.FAIL_CLOSED,
                null, null, () -> true, registry);
        supplied.beginApply("op-ctor");
        assertTrue(registry.hasApplyStarted("op-ctor"));

        var viaSetter = new AnvilRepairFeature(() -> QolConfig.allDisabled(), LightQolPorts.Ports.FAIL_CLOSED);
        viaSetter.setApplyStartedRegistry(registry);
        viaSetter.beginApply("op-setter");
        assertTrue(registry.hasApplyStarted("op-setter"));
        assertEquals(Set.of("op-ctor", "op-setter"), registry.snapshot());
    }

    @Test
    void legacyFeatureWithoutRegistryStaysNullSafe() {
        var legacy = new AnvilRepairFeature(() -> QolConfig.allDisabled(), LightQolPorts.Ports.FAIL_CLOSED);
        // No registry wired: begin/complete are inert no-ops (feature is fail-closed anyway).
        legacy.beginApply("op-x");
        legacy.completeApplyDurable("op-x");
    }
}
