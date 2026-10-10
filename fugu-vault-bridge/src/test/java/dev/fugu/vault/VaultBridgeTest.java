package dev.fugu.vault;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.ids.CurrencyId;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class VaultBridgeTest {
    @Test
    void convertsBigDecimalWithUnnecessaryAndLegacyDoubleSafetyBand() {
        VaultCurrencyRegistry registry = new VaultCurrencyRegistry(Map.of(
                "coin",
                new VaultCurrencyRegistry.RegisteredCurrency(new CurrencyId("fugu:coin"), 2, 1_000_000_00L)));
        assertEquals(12345L, registry.toMinorExact("coin", new BigDecimal("123.45")));
        assertEquals(100L, registry.fromLegacyDouble("coin", 1.00d));
        assertEquals(
                new BigDecimal("1.23"),
                VaultAmountConverter.toMajorExact(123L, 2));
        assertThrows(IllegalArgumentException.class, () -> registry.toMinorExact("coin", new BigDecimal("1.001")));
        assertThrows(IllegalArgumentException.class, () -> registry.fromLegacyDouble("coin", Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> registry.fromLegacyDouble("coin", -0.0d));
        assertThrows(IllegalArgumentException.class, () -> registry.fromLegacyDouble("coin", -1.0d));
        assertTrue(VaultAmountConverter.isRoundTripSafeDouble(29L, 2));
    }

    @Test
    void rejectsUnknownCurrencyAndSyncCommitWaitApis() {
        VaultCurrencyRegistry registry = new VaultCurrencyRegistry(Map.of(
                "coin",
                new VaultCurrencyRegistry.RegisteredCurrency(new CurrencyId("fugu:coin"), 2, 1_000_00L)));
        assertTrue(registry.find("coin").isPresent());
        assertThrows(IllegalArgumentException.class, () -> registry.require("diamond"));
        assertThrows(UnsupportedOperationException.class, VaultSyncWriteGuard::depositPlayerSyncForbidden);
        assertThrows(UnsupportedOperationException.class, VaultSyncWriteGuard::withdrawPlayerSyncForbidden);
        assertThrows(UnsupportedOperationException.class, VaultSyncWriteGuard::setBalanceOptimisticForbidden);
    }
}
