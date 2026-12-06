package dev.fugu.companion.client.craft;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * Client-side state for the Crafting Table Companion side panel: holds the latest server snapshot
 * and persists the player's manual collapse preference in
 * {@code config/fugu-companion/workbench-panel.properties}.
 */
public final class WorkbenchPanelState {
    private static final WorkbenchPanelState INSTANCE = new WorkbenchPanelState();

    private volatile WorkbenchPanelSnapshot snapshot;
    private volatile boolean collapsed;
    private Path file;
    private boolean loaded;

    public WorkbenchPanelState() {}

    public static WorkbenchPanelState get() {
        return INSTANCE;
    }

    public synchronized void ensureLoaded(Path gameDir) {
        if (loaded || gameDir == null) {
            return;
        }
        Path target =
                gameDir.resolve("config")
                        .resolve("fugu-companion")
                        .resolve("workbench-panel.properties");
        loadFromFile(target);
    }

    public synchronized void loadFromFile(Path propertiesFile) {
        this.file = propertiesFile;
        this.loaded = true;
        if (propertiesFile == null) {
            return;
        }
        try {
            Path parent = propertiesFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (!Files.isRegularFile(propertiesFile)) {
                writeFile();
                return;
            }
            Properties props = new Properties();
            try (Reader reader = Files.newBufferedReader(propertiesFile, StandardCharsets.UTF_8)) {
                props.load(reader);
            }
            String raw = props.getProperty("collapsed");
            collapsed = raw != null && "true".equalsIgnoreCase(raw.trim());
        } catch (IOException ignored) {
            // Keep in-memory default if config file cannot be read.
        }
    }

    public boolean onS2cBytes(byte[] payload) {
        try {
            this.snapshot = WorkbenchProtocolCodec.decodeS2C(payload);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public WorkbenchPanelSnapshot snapshot() {
        return snapshot;
    }

    public boolean isCollapsed() {
        return collapsed;
    }

    public synchronized void setCollapsed(boolean value) {
        if (this.collapsed == value) {
            return;
        }
        this.collapsed = value;
        writeFile();
    }

    public synchronized boolean toggleCollapsed() {
        this.collapsed = !this.collapsed;
        writeFile();
        return this.collapsed;
    }

    /** Clears server-pushed snapshot on disconnect while preserving user collapse preference. */
    public void resetOnDisconnect() {
        this.snapshot = null;
    }

    /** Full reset for unit tests. */
    public synchronized void resetForTest() {
        this.snapshot = null;
        this.collapsed = false;
        this.file = null;
        this.loaded = false;
    }

    private void writeFile() {
        if (file == null) {
            return;
        }
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String content = "# Fugu Companion Crafting Table Side Panel\ncollapsed=" + collapsed + "\n";
            Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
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
            // Persistence failure must never crash the UI.
        }
    }
}
