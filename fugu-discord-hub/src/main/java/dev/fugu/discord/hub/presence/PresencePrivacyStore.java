package dev.fugu.discord.hub.presence;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Per-player "publish my Discord presence" switch. Default is public.
 *
 * <p>Only opted-out players are stored, so a missing file means everyone is public. A damaged file
 * is treated as "everyone opted out" (fail-closed) and refuses writes until an operator fixes it,
 * because a partial rewrite would silently publish players whose entries were lost.
 *
 * <p>The store never copies this state into Core coordinate settings and never keeps a Discord id.
 * A write either replaces the file atomically or leaves both the file and the in-memory state
 * unchanged; a failed save is reported to the caller instead of pretending it succeeded.
 */
public final class PresencePrivacyStore {
    public enum Visibility {
        PUBLIC,
        HIDDEN
    }

    private static final String ROOT = "presence";
    private static final int FORMAT_VERSION = 1;

    private final Path file;
    private final Logger logger;
    private final Map<UUID, Boolean> hidden = new ConcurrentHashMap<>();
    private volatile boolean corrupt;

    public PresencePrivacyStore(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath();
        this.logger = Objects.requireNonNull(logger, "logger");
        load();
    }

    /** A null target or a damaged store is never published. */
    public Visibility visibility(UUID playerId) {
        if (playerId == null || corrupt) {
            return Visibility.HIDDEN;
        }
        return hidden.containsKey(playerId) ? Visibility.HIDDEN : Visibility.PUBLIC;
    }

    public boolean isPublic(UUID playerId) {
        return visibility(playerId) == Visibility.PUBLIC;
    }

    public boolean isCorrupt() {
        return corrupt;
    }

    public int hiddenCount() {
        return hidden.size();
    }

    /**
     * Persists one player's choice.
     *
     * @return false when the store is damaged or the file could not be replaced. In that case the
     *     previous state is kept, so callers must not report success.
     */
    public synchronized boolean setPublic(UUID playerId, boolean publicPresence) {
        Objects.requireNonNull(playerId, "playerId");
        if (corrupt) {
            logger.warning("presence-privacy store is damaged; refusing to change visibility");
            return false;
        }
        boolean currentlyPublic = !hidden.containsKey(playerId);
        if (currentlyPublic == publicPresence) {
            return true;
        }
        Map<UUID, Boolean> next = new HashMap<>(hidden);
        if (publicPresence) {
            next.remove(playerId);
        } else {
            next.put(playerId, Boolean.TRUE);
        }
        if (!write(next)) {
            return false;
        }
        hidden.clear();
        hidden.putAll(next);
        return true;
    }

    Path file() {
        return file;
    }

    private void load() {
        if (!Files.isRegularFile(file)) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(Files.readString(file));
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            corrupt = true;
            logger.log(
                    Level.WARNING,
                    "presence-privacy.yml is unreadable; Discord presence stays hidden for everyone",
                    ex);
            return;
        }
        Object root = yaml.get(ROOT);
        if (root == null) {
            return;
        }
        if (!(root instanceof org.bukkit.configuration.ConfigurationSection section)) {
            corrupt = true;
            logger.warning(
                    "presence-privacy.yml has a non-map 'presence' root; "
                            + "Discord presence stays hidden for everyone");
            return;
        }
        for (String key : section.getKeys(false)) {
            UUID playerId;
            try {
                playerId = UUID.fromString(key);
            } catch (IllegalArgumentException ex) {
                logger.warning("presence-privacy.yml has a non-UUID key; ignoring it");
                continue;
            }
            String raw = section.getString(key, "hidden");
            if ("public".equalsIgnoreCase(raw)) {
                continue;
            }
            // Anything that is not an explicit "public" stays hidden (fail-closed).
            hidden.put(playerId, Boolean.TRUE);
        }
    }

    private boolean write(Map<UUID, Boolean> next) {
        try {
            Path dir = file.getParent();
            if (dir == null) {
                throw new IOException("presence-privacy.yml has no parent directory");
            }
            Files.createDirectories(dir);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.options().setHeader(
                    java.util.List.of(
                            "Per-player Discord presence publication.",
                            "Only opted-out players are listed. Missing entry = public.",
                            "Default is public. Written by /discordstatus toggle."));
            yaml.set("version", FORMAT_VERSION);
            for (UUID playerId : next.keySet()) {
                yaml.set(ROOT + "." + playerId, "hidden");
            }
            Path tmp = Files.createTempFile(dir, "presence-privacy.yml.", ".tmp");
            try {
                yaml.save(tmp.toFile());
                try {
                    Files.move(
                            tmp,
                            file,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to save presence-privacy.yml; state unchanged", ex);
            return false;
        }
    }
}
