package dev.fugu.companion.client.pet;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe client state holder for the pet terminal snapshot, companion mini HUD snapshot, and
 * local {@code config/fugu-companion/pet_hud.properties} visibility preference.
 */
public final class PetClientState {
    private static final PetClientState INSTANCE = new PetClientState();

    private final AtomicReference<PetSnapshot> snapshot = new AtomicReference<>(PetSnapshot.EMPTY);
    private final AtomicReference<PetHudSnapshot> hudSnapshot =
            new AtomicReference<>(PetHudSnapshot.EMPTY);
    private final AtomicLong snapshotRevision = new AtomicLong(0L);
    private final AtomicLong hudRevision = new AtomicLong(0L);

    private boolean hudLocallyEnabled = true;
    private Path settingsFile;
    private boolean settingsLoaded;

    public PetClientState() {}

    public static PetClientState get() {
        return INSTANCE;
    }

    public PetSnapshot snapshot() {
        return snapshot.get();
    }

    public PetHudSnapshot hudSnapshot() {
        return hudSnapshot.get();
    }

    public boolean hasSnapshot() {
        return snapshotRevision.get() > 0L;
    }

    public boolean hasHudSnapshot() {
        return hudRevision.get() > 0L;
    }

    public long snapshotRevision() {
        return snapshotRevision.get();
    }

    public long hudRevision() {
        return hudRevision.get();
    }

    public PetSnapshot onSnapshotBytes(byte[] payload) {
        PetSnapshot decoded = PetProtocolCodec.decodeSnapshotS2C(payload);
        snapshot.set(decoded);
        snapshotRevision.incrementAndGet();
        return decoded;
    }

    public PetHudSnapshot onHudBytes(byte[] payload) {
        PetHudSnapshot decoded = PetProtocolCodec.decodeHudS2C(payload);
        hudSnapshot.set(decoded);
        hudRevision.incrementAndGet();
        return decoded;
    }

    public void clear() {
        snapshot.set(PetSnapshot.EMPTY);
        hudSnapshot.set(PetHudSnapshot.EMPTY);
        snapshotRevision.set(0L);
        hudRevision.set(0L);
    }

    public void reset() {
        clear();
    }

    public synchronized void ensureLoaded(Path gameDir) {
        if (settingsLoaded || gameDir == null) {
            return;
        }
        Path target = gameDir.resolve("config").resolve("fugu-companion").resolve("pet_hud.properties");
        loadFromFile(target);
    }

    public synchronized void loadFromFile(Path propertiesFile) {
        this.settingsFile = propertiesFile;
        this.settingsLoaded = true;
        if (propertiesFile == null) {
            return;
        }
        try {
            Path parent = propertiesFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (!Files.isRegularFile(propertiesFile)) {
                writeSettingsFile();
                return;
            }
            Properties p = new Properties();
            try (Reader reader = Files.newBufferedReader(propertiesFile, StandardCharsets.UTF_8)) {
                p.load(reader);
            }
            hudLocallyEnabled = parseBoolean(p.getProperty("hudLocallyEnabled"), true);
        } catch (IOException ignored) {
            // Keep safe defaults on corrupt/unreadable config
        }
    }

    public synchronized boolean hudLocallyEnabled() {
        return hudLocallyEnabled;
    }

    public synchronized void setHudLocallyEnabled(boolean enabled) {
        if (this.hudLocallyEnabled != enabled) {
            this.hudLocallyEnabled = enabled;
            saveSettings();
        }
    }

    public synchronized boolean toggleHudLocallyEnabled() {
        this.hudLocallyEnabled = !this.hudLocallyEnabled;
        saveSettings();
        return this.hudLocallyEnabled;
    }

    public boolean shouldRenderHud() {
        PetHudSnapshot hud = hudSnapshot.get();
        return hudLocallyEnabled() && hud.visible() && !hud.entries().isEmpty();
    }

    private void saveSettings() {
        if (settingsFile == null) {
            return;
        }
        try {
            writeSettingsFile();
        } catch (IOException ignored) {
            // Non-fatal persistence failure
        }
    }

    private void writeSettingsFile() throws IOException {
        Path parent = settingsFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String body = "hudLocallyEnabled=" + hudLocallyEnabled + '\n';
        Files.writeString(settingsFile, body, StandardCharsets.UTF_8);
    }

    private static boolean parseBoolean(String raw, boolean fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(trimmed)) {
            return true;
        }
        if ("false".equals(trimmed)) {
            return false;
        }
        return fallback;
    }
}
