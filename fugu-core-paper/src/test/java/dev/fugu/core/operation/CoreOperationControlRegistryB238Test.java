package dev.fugu.core.operation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * B-238 registry regressions: emergency-switch epoch bumps, instance-aware provider replacement
 * epochs (design §3.2), and registered-principal owner lookup.
 */
class CoreOperationControlRegistryB238Test {

    @Test
    void globalEquipmentPurchasesToggleAdvancesCoreControlEpochOnlyOnChange() {
        var registry = new CoreOperationControlRegistry();
        assertFalse(registry.isGlobalEquipmentPurchasesEnabled());
        assertEquals(0L, registry.coreControlEpoch());

        registry.setGlobalEquipmentPurchasesEnabled(true);
        assertTrue(registry.isGlobalEquipmentPurchasesEnabled());
        assertEquals(1L, registry.coreControlEpoch());

        // Same value re-synced (config reload without a toggle): no epoch bump.
        registry.setGlobalEquipmentPurchasesEnabled(true);
        assertEquals(1L, registry.coreControlEpoch());

        // Emergency stop at runtime: value flips and the epoch advances, invalidating live tokens.
        registry.setGlobalEquipmentPurchasesEnabled(false);
        assertFalse(registry.isGlobalEquipmentPurchasesEnabled());
        assertEquals(2L, registry.coreControlEpoch());
    }

    @Test
    void providerReplacementWithDifferentInstanceAdvancesProviderEpoch() {
        var registry = new CoreOperationControlRegistry();
        Object firstInstance = new Object();
        Object replacementInstance = new Object();

        var first = registry.recordProviderInstance("fugu-lounge", firstInstance, true);
        assertTrue(first.active());
        assertEquals(1L, first.providerEpoch());

        // Same instance re-registered while already active: no bump.
        var sameAgain = registry.recordProviderInstance("fugu-lounge", firstInstance, true);
        assertEquals(1L, sameAgain.providerEpoch());

        // Replacement: different instance, same providerId, still active -> epoch must advance.
        var replaced = registry.recordProviderInstance("fugu-lounge", replacementInstance, true);
        assertTrue(replaced.active());
        assertEquals(2L, replaced.providerEpoch());
        assertTrue(registry.isProviderActive("fugu-lounge", 2L));
        assertFalse(registry.isProviderActive("fugu-lounge", 1L));

        // Stale unregister for the replaced instance must not kill the live replacement.
        var afterStaleUnregister = registry.recordProviderInstance("fugu-lounge", firstInstance, false);
        assertTrue(afterStaleUnregister.active());
        assertEquals(2L, afterStaleUnregister.providerEpoch());

        // Unregistering the tracked replacement deactivates with a bumped epoch.
        var unregistered = registry.recordProviderInstance("fugu-lounge", replacementInstance, false);
        assertFalse(unregistered.active());
        assertEquals(3L, unregistered.providerEpoch());

        // Reactivation of a fresh instance bumps again (monotonic).
        var reactivated = registry.recordProviderInstance("fugu-lounge", new Object(), true);
        assertTrue(reactivated.active());
        assertEquals(4L, reactivated.providerEpoch());
    }

    @Test
    void hasRegisteredPrincipalOwnerTracksRegistrationAndRevocation() {
        var registry = new CoreOperationControlRegistry();
        assertFalse(registry.hasRegisteredPrincipalOwner("FuguVillagerBridge"));

        var plugin = new B238RegistryFakePlugins.FuguVillagerBridgePlugin();
        var handle = registry.registerPrincipalVerified(plugin, B238RegistryFakePlugins.FuguVillagerBridgePlugin.class);
        assertTrue(registry.hasRegisteredPrincipalOwner("FuguVillagerBridge"));
        assertFalse(registry.hasRegisteredPrincipalOwner("FuguLounge"));

        registry.revokePrincipal(handle);
        assertFalse(registry.hasRegisteredPrincipalOwner("FuguVillagerBridge"));
    }

    /** Fake plugin classes whose simple names carry the owner fragments (no Bukkit getName). */
    static final class B238RegistryFakePlugins {
        private B238RegistryFakePlugins() {}

        public static final class FuguVillagerBridgePlugin {}
    }
}
