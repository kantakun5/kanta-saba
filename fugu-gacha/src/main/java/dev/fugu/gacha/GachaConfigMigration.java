package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * {@code config-schema-version: 2} migration (design contract 4.1). Only an unset key or a
 * provenance-proven legacy default {@code 90} migrates to {@code 50}; an explicit 90 whose
 * provenance cannot be proven independently is kept. Custom values (e.g. 75) are never rewritten.
 * Unknown versions/types fail closed without touching the file.
 */
public final class GachaConfigMigration {
    public static final String SCHEMA_VERSION_KEY = "config-schema-version";
    public static final String PITY_THRESHOLD_KEY = "pity-threshold";
    public static final int CURRENT_SCHEMA_VERSION = 2;
    public static final int NEW_DEFAULT_PITY_THRESHOLD = 50;
    public static final int LEGACY_DEFAULT_PITY_THRESHOLD = 90;
    public static final String BACKUP_SUFFIX = ".v1.bak";

    private GachaConfigMigration() {}

    public static final class MigrationException extends IllegalStateException {
        public MigrationException(String message) {
            super(message);
        }

        public MigrationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public enum Decision {
        MIGRATE_UNSET_TO_50,
        MIGRATE_PROVEN_90_TO_50,
        KEEP_VALUE_ADD_V2,
        ALREADY_V2,
        FAIL_CLOSED_UNKNOWN_VERSION,
        FAIL_CLOSED_UNKNOWN_TYPE;

        public boolean isFailClosed() {
            return this == FAIL_CLOSED_UNKNOWN_VERSION || this == FAIL_CLOSED_UNKNOWN_TYPE;
        }
    }

    public record MigrationResult(
            Decision decision, int effectivePityThreshold, boolean backupCreated, boolean changed) {
        public boolean isFailClosed() {
            return decision == Decision.FAIL_CLOSED_UNKNOWN_VERSION
                    || decision == Decision.FAIL_CLOSED_UNKNOWN_TYPE;
        }
    }

    /**
     * Pure decision. {@code rawVersion}/{@code rawPityThreshold} are {@code null} when the key is
     * absent. {@code provenanceProvenOldDefault90} must be true only when independent evidence
     * (not byte equality alone) proves the file still holds the untouched legacy default.
     */
    public static Decision decide(
            Object rawVersion,
            boolean hasPityThreshold,
            Object rawPityThreshold,
            boolean provenanceProvenOldDefault90) {
        Integer version = asInteger(rawVersion);
        if (rawVersion != null && version == null) {
            return Decision.FAIL_CLOSED_UNKNOWN_VERSION;
        }
        boolean unmigrated = version == null || version == 1;
        if (!unmigrated) {
            return version == CURRENT_SCHEMA_VERSION
                    ? Decision.ALREADY_V2
                    : Decision.FAIL_CLOSED_UNKNOWN_VERSION;
        }
        if (!hasPityThreshold) {
            return Decision.MIGRATE_UNSET_TO_50;
        }
        Integer pity = asInteger(rawPityThreshold);
        if (pity == null) {
            return Decision.FAIL_CLOSED_UNKNOWN_TYPE;
        }
        if (pity == LEGACY_DEFAULT_PITY_THRESHOLD && provenanceProvenOldDefault90) {
            return Decision.MIGRATE_PROVEN_90_TO_50;
        }
        return Decision.KEEP_VALUE_ADD_V2;
    }

    /** Effective threshold after migration logic, without mutating anything. */
    public static int effectiveThreshold(Decision decision, boolean hasPity, Object rawPity) {
        return switch (decision) {
            case MIGRATE_UNSET_TO_50, MIGRATE_PROVEN_90_TO_50 -> NEW_DEFAULT_PITY_THRESHOLD;
            case KEEP_VALUE_ADD_V2, ALREADY_V2 -> {
                Integer pity = hasPity ? asInteger(rawPity) : null;
                yield pity != null ? pity : NEW_DEFAULT_PITY_THRESHOLD;
            }
            default -> -1;
        };
    }

    /**
     * Applies migration to {@code configFile} through {@code config}. Fail-closed decisions leave
     * both the in-memory configuration and the file untouched.
     */
    public static MigrationResult migrate(
            YamlConfiguration config, File configFile, boolean provenanceProvenOldDefault90) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(configFile, "configFile");
        boolean hasPity = config.contains(PITY_THRESHOLD_KEY);
        Object rawPity = hasPity ? config.get(PITY_THRESHOLD_KEY) : null;
        Object rawVersion = config.contains(SCHEMA_VERSION_KEY) ? config.get(SCHEMA_VERSION_KEY) : null;
        Decision decision = decide(rawVersion, hasPity, rawPity, provenanceProvenOldDefault90);
        int effective = effectiveThreshold(decision, hasPity, rawPity);
        if (decision.isFailClosed()) {
            return new MigrationResult(decision, effective, false, false);
        }
        if (decision == Decision.ALREADY_V2) {
            return new MigrationResult(decision, effective, false, false);
        }
        boolean backupCreated = backupOnce(configFile);
        if (decision == Decision.MIGRATE_UNSET_TO_50
                || decision == Decision.MIGRATE_PROVEN_90_TO_50) {
            config.set(PITY_THRESHOLD_KEY, NEW_DEFAULT_PITY_THRESHOLD);
        }
        config.set(SCHEMA_VERSION_KEY, CURRENT_SCHEMA_VERSION);
        try {
            config.save(configFile);
        } catch (IOException ex) {
            throw new MigrationException("config migration save failed: " + configFile, ex);
        }
        return new MigrationResult(decision, effective, backupCreated, true);
    }

    /** Loads {@code configFile} (if present) and migrates it in one step. */
    public static MigrationResult migrateFile(File configFile, boolean provenanceProvenOldDefault90) {
        Objects.requireNonNull(configFile, "configFile");
        YamlConfiguration config = new YamlConfiguration();
        if (configFile.isFile()) {
            try {
                // Strict load: a broken YAML must fail closed untouched, never be treated
                // as an empty configuration and overwritten.
                config.load(configFile);
            } catch (Exception ex) {
                return new MigrationResult(Decision.FAIL_CLOSED_UNKNOWN_TYPE, -1, false, false);
            }
        }
        return migrate(config, configFile, provenanceProvenOldDefault90);
    }

    public static Path backupPath(Path configFile) {
        return Path.of(configFile.toString() + BACKUP_SUFFIX);
    }

    private static boolean backupOnce(File configFile) {
        if (!configFile.isFile()) {
            return false;
        }
        Path source = configFile.toPath();
        Path backup = backupPath(source);
        if (Files.exists(backup)) {
            return false;
        }
        try {
            Files.copy(source, backup, StandardCopyOption.COPY_ATTRIBUTES);
            return true;
        } catch (IOException ex) {
            throw new MigrationException("config .v1.bak backup failed: " + backup, ex);
        }
    }

    private static Integer asInteger(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            double d = number.doubleValue();
            if (Double.isNaN(d) || d != Math.floor(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                return null;
            }
            return number.intValue();
        }
        if (raw instanceof String text) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }
}
