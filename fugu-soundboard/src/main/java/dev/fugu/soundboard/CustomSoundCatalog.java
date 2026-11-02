package dev.fugu.soundboard;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Sounds that are not in the vanilla registry, stored under {@code custom/}.
 * The resource pack builder turns this into {@code fugu_soundboard:<id>}.
 */
final class CustomSoundCatalog {
    static final String NAMESPACE = "fugu_soundboard";
    private static final int MAX_ID = 64;
    private static final int MAX_NAME = 64;
    private static final int MAX_DESCRIPTION = 128;

    record Entry(String id, String name, String description, Path file) {
        String key() {
            return NAMESPACE + ":" + id;
        }
    }

    private final Path folder;
    private final Path manifest;
    private final Logger logger;
    private final List<Entry> entries;
    private final Map<String, Entry> byKey;

    private CustomSoundCatalog(
            Path folder, Path manifest, Logger logger, List<Entry> entries, Map<String, Entry> byKey) {
        this.folder = folder;
        this.manifest = manifest;
        this.logger = logger;
        this.entries = List.copyOf(entries);
        this.byKey = Map.copyOf(byKey);
    }

    static CustomSoundCatalog load(Path dataFolder, Logger logger) {
        Path folder = dataFolder.resolve("custom").normalize();
        Path manifest = folder.resolve("sounds.yml").normalize();
        List<Entry> entries = new ArrayList<>();
        Map<String, Entry> byKey = new LinkedHashMap<>();
        if (!Files.isRegularFile(manifest)) {
            return new CustomSoundCatalog(folder, manifest, logger, entries, byKey);
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(manifest.toFile());
        for (Map<?, ?> raw : yaml.getMapList("sounds")) {
            String id = text(raw.get("id"));
            String name = text(raw.get("name"));
            String description = text(raw.get("description"));
            String file = text(raw.get("file"));
            if (!validId(id) || name == null || name.isBlank() || name.length() > MAX_NAME) {
                logger.warning("Skipping custom sound with invalid id/name: " + id);
                continue;
            }
            if (description != null && description.length() > MAX_DESCRIPTION) {
                description = description.substring(0, MAX_DESCRIPTION);
            }
            if (!validFile(file)) {
                logger.warning("Skipping custom sound " + id + ": invalid file");
                continue;
            }
            Path soundFile = folder.resolve(file).normalize();
            if (!soundFile.startsWith(folder) || !Files.isRegularFile(soundFile)) {
                logger.warning("Skipping custom sound " + id + ": missing " + file);
                continue;
            }
            try {
                if (Files.size(soundFile) <= 0L) {
                    logger.warning("Skipping custom sound " + id + ": empty " + file);
                    continue;
                }
            } catch (IOException ex) {
                logger.warning("Skipping custom sound " + id + ": unreadable " + file);
                continue;
            }
            Entry entry = new Entry(id, name, description == null ? "" : description, soundFile);
            if (byKey.putIfAbsent(entry.key(), entry) != null) {
                logger.warning("Skipping duplicate custom sound id: " + id);
                continue;
            }
            entries.add(entry);
        }
        return new CustomSoundCatalog(folder, manifest, logger, entries, byKey);
    }

    List<Entry> entries() {
        return entries;
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    boolean known(String key) {
        return key != null && byKey.containsKey(key);
    }

    String displayName(String key) {
        Entry entry = byKey.get(key);
        return entry == null ? null : entry.name();
    }

    String description(String key) {
        Entry entry = byKey.get(key);
        return entry == null ? null : entry.description();
    }

    Path folder() {
        return folder;
    }

    Path manifest() {
        return manifest;
    }

    void save(List<Entry> next) {
        try {
            Files.createDirectories(folder);
            YamlConfiguration yaml = new YamlConfiguration();
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Entry entry : next) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", entry.id());
                row.put("name", entry.name());
                if (!entry.description().isBlank()) {
                    row.put("description", entry.description());
                }
                row.put("file", entry.file().getFileName().toString());
                rows.add(row);
            }
            yaml.set("sounds", rows);
            Path tmp = Files.createTempFile(folder, "sounds.yml.", ".tmp");
            try {
                yaml.save(tmp.toFile());
                try {
                    Files.move(
                            tmp,
                            manifest,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, manifest, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException ex) {
            logger.warning("Failed to save custom sounds manifest: " + ex.getClass().getSimpleName());
        }
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value).trim();
    }

    private static boolean validId(String id) {
        if (id == null || id.isEmpty() || id.length() > MAX_ID) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '_'
                    || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static boolean validFile(String file) {
        if (file == null || !file.toLowerCase(Locale.ROOT).endsWith(".ogg")) {
            return false;
        }
        for (int i = 0; i < file.length(); i++) {
            char c = file.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '_'
                    || c == '-'
                    || c == '.';
            if (!ok) {
                return false;
            }
        }
        return !file.contains("..");
    }
}
