package dev.fugu.companion.client.navigation;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumMap;
import java.util.Map;
import java.util.Properties;

/**
 * Client-side state for the vanilla station chips: persists each station's manual collapse
 * preference in {@code config/fugu-companion/station-chips.properties}.
 */
public final class VanillaStationChipState {
    private static final VanillaStationChipState INSTANCE = new VanillaStationChipState();

    private final Map<VanillaStationChipLayout.StationKind, Boolean> collapsedByKind =
            new EnumMap<>(VanillaStationChipLayout.StationKind.class);
    private Path file;
    private boolean loaded;

    public VanillaStationChipState() {
        for (VanillaStationChipLayout.StationKind kind :
                VanillaStationChipLayout.StationKind.values()) {
            collapsedByKind.put(kind, Boolean.FALSE);
        }
    }

    public static VanillaStationChipState get() {
        return INSTANCE;
    }

    public synchronized void ensureLoaded(Path gameDir) {
        if (loaded || gameDir == null) {
            return;
        }
        Path target =
                gameDir.resolve("config")
                        .resolve("fugu-companion")
                        .resolve("station-chips.properties");
        loadFromFile(target);
    }

    public synchronized void loadFromFile(Path propertiesFile) {
        this.file = propertiesFile;
        if (propertiesFile == null) {
            this.loaded = true;
            return;
        }
        try {
            Path parent = propertiesFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (!Files.isRegularFile(propertiesFile)) {
                writeFile();
                this.loaded = true;
                return;
            }
            Properties props = new Properties();
            try (Reader reader = Files.newBufferedReader(propertiesFile, StandardCharsets.UTF_8)) {
                props.load(reader);
            }
            for (VanillaStationChipLayout.StationKind kind :
                    VanillaStationChipLayout.StationKind.values()) {
                String raw = props.getProperty(propertyKey(kind));
                collapsedByKind.put(
                        kind, raw != null && "true".equalsIgnoreCase(raw.trim()));
            }
            // Only latch the loaded flag after the file was fully processed, so a failed
            // read leaves ensureLoaded() free to retry instead of pinning broken defaults.
            this.loaded = true;
        } catch (IOException | RuntimeException ignored) {
            // Keep in-memory defaults and loaded=false if the config file cannot be read/parsed.
        }
    }

    public synchronized boolean isCollapsed(VanillaStationChipLayout.StationKind kind) {
        if (kind == null) {
            return false;
        }
        return Boolean.TRUE.equals(collapsedByKind.get(kind));
    }

    public synchronized void setCollapsed(
            VanillaStationChipLayout.StationKind kind, boolean collapsed) {
        if (kind == null || isCollapsed(kind) == collapsed) {
            return;
        }
        collapsedByKind.put(kind, collapsed);
        writeFile();
    }

    public synchronized boolean toggleCollapsed(
            VanillaStationChipLayout.StationKind kind) {
        if (kind == null) {
            return false;
        }
        boolean next = !isCollapsed(kind);
        collapsedByKind.put(kind, next);
        writeFile();
        return next;
    }

    /** Full reset for unit tests. */
    public synchronized void resetForTest() {
        for (VanillaStationChipLayout.StationKind kind :
                VanillaStationChipLayout.StationKind.values()) {
            collapsedByKind.put(kind, Boolean.FALSE);
        }
        this.file = null;
        this.loaded = false;
    }

    private static String propertyKey(VanillaStationChipLayout.StationKind kind) {
        return switch (kind) {
            case ANVIL -> "anvil.collapsed";
            case BREWING_STAND -> "brewing.collapsed";
            case FURNACE_OR_SMOKER -> "furnace.collapsed";
        };
    }

    private void writeFile() {
        if (file == null) {
            return;
        }
        Path tmp = null;
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String content =
                    "# Fugu Companion Vanilla Station Chips\n"
                            + propertyKey(VanillaStationChipLayout.StationKind.ANVIL)
                            + "="
                            + isCollapsed(VanillaStationChipLayout.StationKind.ANVIL)
                            + "\n"
                            + propertyKey(VanillaStationChipLayout.StationKind.BREWING_STAND)
                            + "="
                            + isCollapsed(VanillaStationChipLayout.StationKind.BREWING_STAND)
                            + "\n"
                            + propertyKey(VanillaStationChipLayout.StationKind.FURNACE_OR_SMOKER)
                            + "="
                            + isCollapsed(VanillaStationChipLayout.StationKind.FURNACE_OR_SMOKER)
                            + "\n";
            // Per-call unique temp file in the same directory: concurrent writers never collide.
            Path dir = parent != null ? parent : Path.of(".").toAbsolutePath();
            tmp = Files.createTempFile(dir, "fugu-station-chips-", ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            try {
                Files.move(
                        tmp,
                        file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException cleanupIgnored) {
                    // Best-effort temp cleanup; persistence failure must never crash the UI.
                }
            }
        }
    }
}
