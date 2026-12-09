package dev.fugu.rpg.tab;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Per-player TAB preferences owned by FuguRpg: lifetime XP visibility, AFK visibility, and the one
 * representative Jobs job.
 *
 * <p>Reads happen from the TAB provider, so after {@link #load()} every getter is memory only.
 * The map is a volatile immutable snapshot: a write builds a new map and swaps it, exactly like
 * {@link JobsTabCache}. A reader that races with an update sees either the complete old snapshot or
 * the complete new one, never a half-applied map. An old {@link PlayerPreferences} record stays
 * immutable and safe to use.
 *
 * <p>{@link #save()} writes a temporary file and moves it into place to avoid a half-written file.
 *
 * <p>When the file is structurally broken, every player falls back to the non-public side. A
 * broken store must never make private values public.
 */
public final class TabRpgPreferences {
    private static final String ROOT = "players";

    /** One player's preferences. Missing keys mean public, and an empty job means "first job". */
    public record PlayerPreferences(
            boolean lifetimeXpPublic, boolean afkPublic, String representativeJob) {
        public PlayerPreferences {
            representativeJob = representativeJob == null ? "" : representativeJob.trim();
        }

        public static final PlayerPreferences DEFAULT =
                new PlayerPreferences(true, true, "");

        public PlayerPreferences withLifetimeXpPublic(boolean visible) {
            return new PlayerPreferences(visible, afkPublic, representativeJob);
        }

        public PlayerPreferences withAfkPublic(boolean visible) {
            return new PlayerPreferences(lifetimeXpPublic, visible, representativeJob);
        }

        public PlayerPreferences withRepresentativeJob(String jobName) {
            return new PlayerPreferences(lifetimeXpPublic, afkPublic, jobName);
        }
    }

    /**
     * One immutable store snapshot. Swapping this single reference makes the map and the corrupt
     * flag change together, so a concurrent reader cannot observe "new map + old corrupt state".
     */
    private record State(Map<UUID, PlayerPreferences> prefs, boolean corrupt) {
        private State {
            prefs = Map.copyOf(prefs);
        }
    }

    private final Path file;
    private final Logger logger;
    private volatile State state = new State(Map.of(), false);

    public TabRpgPreferences(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public synchronized void load() {
        if (!Files.isRegularFile(file)) {
            state = new State(Map.of(), false);
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file.toFile());
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            state = new State(Map.of(), true);
            logger.log(Level.WARNING, "tab-rpg.yml unreadable; TAB privacy falls back to hidden", ex);
            return;
        }
        Map<UUID, PlayerPreferences> next = new HashMap<>();
        boolean nextCorrupt = false;
        ConfigurationSection players = yaml.getConfigurationSection(ROOT);
        if (players == null) {
            if (!yaml.getKeys(false).isEmpty()) {
                nextCorrupt = true;
                logger.warning("tab-rpg.yml has no players section; TAB privacy falls back to hidden");
            }
            state = new State(Map.of(), nextCorrupt);
            return;
        }
        for (String key : players.getKeys(false)) {
            UUID id;
            try {
                id = UUID.fromString(key);
            } catch (IllegalArgumentException ex) {
                nextCorrupt = true;
                logger.warning("tab-rpg.yml has a non-UUID player key; TAB privacy falls back to hidden");
                continue;
            }
            ConfigurationSection section = players.getConfigurationSection(key);
            if (section == null) {
                nextCorrupt = true;
                continue;
            }
            next.put(
                    id,
                    new PlayerPreferences(
                            readPublic(section, "lifetime-xp"),
                            readPublic(section, "afk"),
                            section.getString("representative-job", "")));
        }
        // One swap after the whole file is parsed: readers never observe a partially loaded map.
        state = new State(next, nextCorrupt);
    }

    /** Public is the default; an unknown token is hidden so a typo cannot leak a value. */
    private static boolean readPublic(ConfigurationSection section, String key) {
        String raw = section.getString(key);
        if (raw == null) {
            return true;
        }
        return "public".equalsIgnoreCase(raw.trim());
    }

    public boolean corrupt() {
        return state.corrupt();
    }

    public PlayerPreferences effective(UUID playerId) {
        // One volatile read: map and corrupt flag are one immutable snapshot.
        State snapshot = state;
        if (snapshot.corrupt()) {
            return new PlayerPreferences(false, false, "");
        }
        PlayerPreferences found = playerId == null ? null : snapshot.prefs().get(playerId);
        return found == null ? PlayerPreferences.DEFAULT : found;
    }

    public boolean lifetimeXpPublic(UUID playerId) {
        return effective(playerId).lifetimeXpPublic();
    }

    public boolean afkPublic(UUID playerId) {
        return effective(playerId).afkPublic();
    }

    /** Empty means "no explicit choice"; the first joined job is used for display. */
    public String representativeJob(UUID playerId) {
        return effective(playerId).representativeJob();
    }

    public synchronized void setLifetimeXpPublic(UUID playerId, boolean visible) {
        update(playerId, effective(playerId).withLifetimeXpPublic(visible));
    }

    public synchronized void setAfkPublic(UUID playerId, boolean visible) {
        update(playerId, effective(playerId).withAfkPublic(visible));
    }

    public synchronized void setRepresentativeJob(UUID playerId, String jobName) {
        update(playerId, effective(playerId).withRepresentativeJob(jobName));
    }

    public synchronized void clearRepresentativeJob(UUID playerId) {
        update(playerId, effective(playerId).withRepresentativeJob(""));
    }

    private void update(UUID playerId, PlayerPreferences next) {
        if (playerId == null) {
            return;
        }
        State current = state;
        Map<UUID, PlayerPreferences> copy = new HashMap<>(current.prefs());
        if (next.equals(PlayerPreferences.DEFAULT)) {
            copy.remove(playerId);
        } else {
            copy.put(playerId, next);
        }
        // Swap a complete immutable snapshot. A reader racing with this sees old or new, never
        // partial, and a successful explicit change also repairs the corrupt flag in one step.
        state = new State(copy, false);
        save();
    }

    public synchronized void save() {
        Map<UUID, PlayerPreferences> snapshot = state.prefs();
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, PlayerPreferences> entry : snapshot.entrySet()) {
            String base = ROOT + "." + entry.getKey();
            PlayerPreferences value = entry.getValue();
            yaml.set(base + ".lifetime-xp", value.lifetimeXpPublic() ? "public" : "hidden");
            yaml.set(base + ".afk", value.afkPublic() ? "public" : "hidden");
            if (!value.representativeJob().isEmpty()) {
                yaml.set(base + ".representative-job", value.representativeJob());
            }
        }
        Path parent = file.getParent();
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            yaml.save(temp.toFile());
            try {
                Files.move(
                        temp,
                        file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "tab-rpg.yml save failed", ex);
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // best effort
            }
        }
    }

    /** Test/diagnostics hook. */
    public int size() {
        return state.prefs().size();
    }
}
