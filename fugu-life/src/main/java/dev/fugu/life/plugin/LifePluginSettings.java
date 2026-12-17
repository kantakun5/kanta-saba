package dev.fugu.life.plugin;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Pure Wave 3 plugin settings: {@code database-file} (default {@code life.db})
 * and {@code verification-fixture} (production default {@code false}). The DB
 * file name is reduced to a plain file name so a configured absolute or
 * parent-relative path can never escape the plugin data folder.
 */
public record LifePluginSettings(String databaseFile, boolean verificationFixture) {

    public static final String DEFAULT_DATABASE_FILE = "life.db";
    public static final boolean DEFAULT_VERIFICATION_FIXTURE = false;

    public LifePluginSettings {
        databaseFile = sanitize(databaseFile);
    }

    public static LifePluginSettings defaults() {
        return new LifePluginSettings(DEFAULT_DATABASE_FILE, DEFAULT_VERIFICATION_FIXTURE);
    }

    public static LifePluginSettings of(String databaseFile, boolean verificationFixture) {
        return new LifePluginSettings(databaseFile, verificationFixture);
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
}
