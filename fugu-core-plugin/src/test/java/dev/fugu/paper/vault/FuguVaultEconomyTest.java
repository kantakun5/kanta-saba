package dev.fugu.paper.vault;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;

class FuguVaultEconomyTest {
    private static final UUID PLAYER_UUID =
            UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f");

    @Test
    void hasRejectsNegativeAndNonFiniteAmounts() {
        assertFalse(FuguVaultPolicy.isValidNonNegativeAmount(-1.0d));
        assertFalse(FuguVaultPolicy.isValidNonNegativeAmount(-0.01d));
        assertFalse(FuguVaultPolicy.isValidNonNegativeAmount(Double.NaN));
        assertFalse(FuguVaultPolicy.isValidNonNegativeAmount(Double.POSITIVE_INFINITY));
        assertFalse(FuguVaultPolicy.isValidNonNegativeAmount(Double.NEGATIVE_INFINITY));

        assertFalse(FuguVaultPolicy.hasSufficientBalance(0.0d, -1.0d));
        assertFalse(FuguVaultPolicy.hasSufficientBalance(100.0d, -0.01d));
        assertFalse(FuguVaultPolicy.hasSufficientBalance(100.0d, Double.NaN));
        assertFalse(FuguVaultPolicy.hasSufficientBalance(100.0d, Double.POSITIVE_INFINITY));
        assertFalse(FuguVaultPolicy.hasSufficientBalance(100.0d, Double.NEGATIVE_INFINITY));

        assertTrue(FuguVaultPolicy.hasSufficientBalance(100.0d, 0.0d));
        assertTrue(FuguVaultPolicy.hasSufficientBalance(100.0d, 100.0d));
        assertFalse(FuguVaultPolicy.hasSufficientBalance(100.0d, 100.01d));
    }

    @Test
    void writeMethodsRejectNegativeAndInexactAmountsStrictly() {
        String negWithdraw = FuguVaultPolicy.syncWriteFailureMessage("withdrawPlayer", -5.0d, 2);
        assertTrue(negWithdraw.contains("inexact amount"));

        String negDeposit = FuguVaultPolicy.syncWriteFailureMessage("depositPlayer", -1.0d, 2);
        assertTrue(negDeposit.contains("inexact amount"));

        String negZero = FuguVaultPolicy.syncWriteFailureMessage("withdrawPlayer", -0.0d, 2);
        assertTrue(negZero.contains("inexact amount"));

        String nanWrite = FuguVaultPolicy.syncWriteFailureMessage("depositPlayer", Double.NaN, 2);
        assertTrue(nanWrite.contains("inexact amount"));

        String validFailClosed = FuguVaultPolicy.syncWriteFailureMessage("depositPlayer", 1.0d, 2);
        assertTrue(validFailClosed.contains("D-017"));
    }

    @Test
    void resolveCachedUuidReturnsNullWithoutBlockingUncachedLookup() {
        OfflinePlayer cached = fakeOfflinePlayer(PLAYER_UUID, "CachedPlayer");
        AtomicInteger cachedLookups = new AtomicInteger(0);

        assertNull(FuguVaultPolicy.resolveCachedUuid(null, n -> null, n -> null));
        assertNull(FuguVaultPolicy.resolveCachedUuid("   ", n -> null, n -> null));
        assertEquals(
                PLAYER_UUID,
                FuguVaultPolicy.resolveCachedUuid(
                        "CachedPlayer",
                        n -> null,
                        n -> {
                            cachedLookups.incrementAndGet();
                            return "CachedPlayer".equals(n) ? cached : null;
                        }));
        assertNull(
                FuguVaultPolicy.resolveCachedUuid(
                        "UnknownGhostPlayer",
                        n -> null,
                        n -> {
                            cachedLookups.incrementAndGet();
                            return null;
                        }));
        assertEquals(2, cachedLookups.get());
    }

    private static OfflinePlayer fakeOfflinePlayer(UUID uuid, String name) {
        return (OfflinePlayer)
                Proxy.newProxyInstance(
                        OfflinePlayer.class.getClassLoader(),
                        new Class<?>[] {OfflinePlayer.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> uuid;
                                    case "getName" -> name;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> null;
                                });
    }
}
