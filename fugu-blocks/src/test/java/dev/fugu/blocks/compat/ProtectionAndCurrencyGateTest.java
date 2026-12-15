package dev.fugu.blocks.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ProtectionAndCurrencyGateTest {
    private static final ProtectionQuery QUERY = new ProtectionQuery("world", 10, 64, -5);

    @Test
    void absentPluginCannotObject() {
        OptionalProtectionAdapter adapter = new OptionalProtectionAdapter(
                "WorldGuard", OptionalPluginPresence.NOT_INSTALLED, q -> ProtectionDecision.DENY);
        assertEquals(ProtectionDecision.ALLOW, adapter.evaluate(QUERY));
        assertEquals("WorldGuard", adapter.pluginName());
    }

    @Test
    void enabledPluginDelegateVerdictPassesThrough() {
        OptionalProtectionAdapter deny = new OptionalProtectionAdapter(
                "FuguSignShop", OptionalPluginPresence.INSTALLED_ENABLED, q -> ProtectionDecision.DENY);
        assertEquals(ProtectionDecision.DENY, deny.evaluate(QUERY));
        OptionalProtectionAdapter allow = new OptionalProtectionAdapter(
                "FuguSignShop", OptionalPluginPresence.INSTALLED_ENABLED, q -> ProtectionDecision.ALLOW);
        assertTrue(allow.evaluate(QUERY).isAllow());
    }

    @Test
    void installedButUnusablePluginFailsClosed() {
        assertEquals(ProtectionDecision.UNKNOWN, new OptionalProtectionAdapter(
                "FuguSignShop", OptionalPluginPresence.INSTALLED_INVALID, q -> ProtectionDecision.ALLOW)
                .evaluate(QUERY));
        assertEquals(ProtectionDecision.UNKNOWN, new OptionalProtectionAdapter(
                "FuguSignShop", OptionalPluginPresence.INSTALLED_NOT_ENABLED, q -> ProtectionDecision.ALLOW)
                .evaluate(QUERY));
        assertEquals(ProtectionDecision.UNKNOWN, new OptionalProtectionAdapter(
                "FuguSignShop", OptionalPluginPresence.INSTALLED_ENABLED, null)
                .evaluate(QUERY));
    }

    @Test
    void delegateFailureModesBecomeUnknown() {
        OptionalProtectionAdapter throwing = new OptionalProtectionAdapter(
                "WorldGuard", OptionalPluginPresence.INSTALLED_ENABLED,
                q -> { throw new IllegalStateException("boom"); });
        assertEquals(ProtectionDecision.UNKNOWN, throwing.evaluate(QUERY));
        OptionalProtectionAdapter nullReturning = new OptionalProtectionAdapter(
                "WorldGuard", OptionalPluginPresence.INSTALLED_ENABLED, q -> null);
        assertEquals(ProtectionDecision.UNKNOWN, nullReturning.evaluate(QUERY));
        assertTrue(ProtectionDecision.UNKNOWN.isDenyOrUnknown());
        assertFalse(ProtectionDecision.ALLOW.isDenyOrUnknown());
    }

    @Test
    void currencyGateOpensOnlyOnExactSuppliedConfig() {
        assertEquals(CoreCurrencyConfigGate.Decision.ECONOMY_OPEN,
                CoreCurrencyConfigGate.classify(true, "fugu_coin", 2));
        assertTrue(CoreCurrencyConfigGate.isEconomyOpen(CoreCurrencyConfigGate.Decision.ECONOMY_OPEN));
        assertEquals(CoreCurrencyConfigGate.Decision.ECONOMY_CLOSED_FAIL_CLOSED,
                CoreCurrencyConfigGate.classify(false, "fugu_coin", 2));
        assertEquals(CoreCurrencyConfigGate.Decision.ECONOMY_CLOSED_FAIL_CLOSED,
                CoreCurrencyConfigGate.classify(true, "other_coin", 2));
        assertEquals(CoreCurrencyConfigGate.Decision.ECONOMY_CLOSED_FAIL_CLOSED,
                CoreCurrencyConfigGate.classify(true, null, 2));
        assertEquals(CoreCurrencyConfigGate.Decision.ECONOMY_CLOSED_FAIL_CLOSED,
                CoreCurrencyConfigGate.classify(true, "fugu_coin", 0));
        assertEquals(CoreCurrencyConfigGate.Decision.ECONOMY_CLOSED_FAIL_CLOSED,
                CoreCurrencyConfigGate.classify(true, "fugu_coin", 3));
    }
}
