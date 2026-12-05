package dev.fugu.paper.vault;

import dev.fugu.vault.VaultAmountConverter;
import java.util.UUID;
import java.util.function.Function;
import org.bukkit.OfflinePlayer;

/**
 * Pure validation and lookup helpers for {@link FuguVaultEconomy}, kept free of Vault types so
 * unit tests run without VaultUnlocked on the test runtime classpath.
 */
public final class FuguVaultPolicy {
    private FuguVaultPolicy() {}

    public static boolean isValidNonNegativeAmount(double amount) {
        return Double.isFinite(amount) && amount >= 0.0d;
    }

    public static boolean hasSufficientBalance(double balance, double amount) {
        if (!isValidNonNegativeAmount(amount)) {
            return false;
        }
        return balance >= amount;
    }

    public static String syncWriteFailureMessage(String api, double amount, int fractionalDigits) {
        try {
            VaultAmountConverter.fromDoubleExact(amount, fractionalDigits);
        } catch (IllegalArgumentException ex) {
            return "inexact amount: " + amount;
        }
        // Validate-only then fail closed (D-017).
        return "Fugu refuses sync " + api + " (D-017); use Core async reward/ops";
    }

    public static UUID resolveCachedUuid(
            String playerName,
            Function<String, OfflinePlayer> onlineLookup,
            Function<String, OfflinePlayer> cachedOfflineLookup) {
        if (playerName == null || playerName.isBlank()) {
            return null;
        }
        OfflinePlayer online = onlineLookup.apply(playerName);
        if (online != null) {
            return online.getUniqueId();
        }
        OfflinePlayer offline = cachedOfflineLookup.apply(playerName);
        if (offline != null && offline.getUniqueId() != null) {
            return offline.getUniqueId();
        }
        return null;
    }
}
