package dev.fugu.life.plugin;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure plugin settings (Wave 3 base + B-245b Slice 1 payout wiring):
 * {@code database-file} (default {@code life.db}),
 * {@code verification-fixture} (production default {@code false}),
 * {@code currency-id} (default {@code fugu_coin}),
 * {@code payout-retry-ticks} (default {@code 100}; values below 1 clamp to
 * the default) and {@code explorer-allowed-worlds} (Slice 3; default empty,
 * fail-closed). The DB file name is reduced to a plain file name so a
 * configured absolute or parent-relative path can never escape the plugin
 * data folder.
 */
public record LifePluginSettings(String databaseFile, boolean verificationFixture,
                                 String currencyId, long payoutRetryTicks,
                                 Set<UUID> explorerAllowedWorlds) {

    public static final String DEFAULT_DATABASE_FILE = "life.db";
    public static final boolean DEFAULT_VERIFICATION_FIXTURE = false;
    public static final String DEFAULT_CURRENCY_ID = "fugu_coin";
    public static final long DEFAULT_PAYOUT_RETRY_TICKS = 100L;

    public LifePluginSettings {
        databaseFile = sanitize(databaseFile);
        currencyId = sanitizeCurrencyId(currencyId);
        if (payoutRetryTicks < 1L) {
            payoutRetryTicks = DEFAULT_PAYOUT_RETRY_TICKS;
        }
        if (explorerAllowedWorlds == null) {
            explorerAllowedWorlds = Set.of();
        } else {
            Set<UUID> copies = new HashSet<>();
            for (UUID worldId : explorerAllowedWorlds) {
                if (worldId != null) {
                    copies.add(worldId);
                }
            }
            explorerAllowedWorlds = Set.copyOf(copies);
        }
    }

    public LifePluginSettings(String databaseFile, boolean verificationFixture) {
        this(databaseFile, verificationFixture, DEFAULT_CURRENCY_ID,
                DEFAULT_PAYOUT_RETRY_TICKS, Set.of());
    }

    public LifePluginSettings(String databaseFile, boolean verificationFixture,
                              String currencyId, long payoutRetryTicks) {
        this(databaseFile, verificationFixture, currencyId,
                payoutRetryTicks, Set.of());
    }

    public static LifePluginSettings defaults() {
        return new LifePluginSettings(DEFAULT_DATABASE_FILE, DEFAULT_VERIFICATION_FIXTURE,
                DEFAULT_CURRENCY_ID, DEFAULT_PAYOUT_RETRY_TICKS, Set.of());
    }

    public static LifePluginSettings of(String databaseFile, boolean verificationFixture) {
        return new LifePluginSettings(databaseFile, verificationFixture);
    }

    public static LifePluginSettings of(String databaseFile, boolean verificationFixture,
                                        String currencyId, long payoutRetryTicks) {
        return new LifePluginSettings(databaseFile, verificationFixture, currencyId,
                payoutRetryTicks);
    }

    public static LifePluginSettings of(String databaseFile, boolean verificationFixture,
                                        String currencyId, long payoutRetryTicks,
                                        Set<UUID> explorerAllowedWorlds) {
        return new LifePluginSettings(databaseFile, verificationFixture, currencyId,
                payoutRetryTicks, explorerAllowedWorlds);
    }

    /** Resolves the DB path inside {@code dataFolder} using only the file name. */
    public Path resolveDatabaseFile(Path dataFolder) {
        Objects.requireNonNull(dataFolder, "dataFolder");
        return dataFolder.resolve(databaseFile);
    }

    private static String sanitize(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_DATABASE_FILE;
        }
        Path name = Path.of(value.trim()).getFileName();
        if (name == null || name.toString().isBlank() || ".".equals(name.toString())
                || "..".equals(name.toString())) {
            return DEFAULT_DATABASE_FILE;
        }
        return name.toString();
    }

    private static String sanitizeCurrencyId(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_CURRENCY_ID;
        }
        return value.trim();
    }
}
