package dev.fugu.vault;

import dev.fugu.contracts.ids.CurrencyId;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Currency name registry for Vault callers. Unknown currencies are rejected (no base-currency fallback).
 */
public final class VaultCurrencyRegistry {
    public record RegisteredCurrency(CurrencyId currencyId, int scale, long maxSafeMinor) {
        public RegisteredCurrency {
            Objects.requireNonNull(currencyId, "currencyId");
            if (scale < 0) {
                throw new IllegalArgumentException("scale must be >= 0");
            }
            if (maxSafeMinor < 0) {
                throw new IllegalArgumentException("maxSafeMinor must be >= 0");
            }
            if (!VaultAmountConverter.isRoundTripSafeDouble(maxSafeMinor, scale)) {
                throw new IllegalArgumentException(
                        "maxSafeMinor outside double round-trip safety band: " + maxSafeMinor);
            }
        }
    }

    private final Map<String, RegisteredCurrency> byVaultName;

    public VaultCurrencyRegistry(Map<String, RegisteredCurrency> byVaultName) {
        this.byVaultName = Map.copyOf(Objects.requireNonNull(byVaultName, "byVaultName"));
    }

    public RegisteredCurrency require(String vaultCurrencyName) {
        return find(vaultCurrencyName)
                .orElseThrow(() -> new IllegalArgumentException("Unknown Vault currency: " + vaultCurrencyName));
    }

    public Optional<RegisteredCurrency> find(String vaultCurrencyName) {
        Objects.requireNonNull(vaultCurrencyName, "vaultCurrencyName");
        return Optional.ofNullable(byVaultName.get(vaultCurrencyName));
    }

    public boolean knows(CurrencyId currencyId) {
        return byVaultName.values().stream().anyMatch(c -> c.currencyId().equals(currencyId));
    }

    public long toMinorExact(String vaultCurrencyName, BigDecimal major) {
        RegisteredCurrency currency = require(vaultCurrencyName);
        long minor = VaultAmountConverter.toMinorExact(major, currency.scale());
        requireInBand(currency, minor);
        return minor;
    }

    public long fromLegacyDouble(String vaultCurrencyName, double major) {
        RegisteredCurrency currency = require(vaultCurrencyName);
        long minor = VaultAmountConverter.fromDoubleExact(major, currency.scale());
        requireInBand(currency, minor);
        if (!VaultAmountConverter.isRoundTripSafeDouble(minor, currency.scale())) {
            throw new IllegalArgumentException("legacy double outside round-trip safety band: " + major);
        }
        return minor;
    }

    private static void requireInBand(RegisteredCurrency currency, long minor) {
        if (minor < 0 || minor > currency.maxSafeMinor()) {
            throw new IllegalArgumentException("amount outside safety band: " + minor);
        }
    }
}
