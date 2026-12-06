package dev.fugu.discord.hub.chat;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * D-067: notify other online players of inbound chat.
 *
 * <p>B-134: per-player preference is persisted to {@code chatsound-prefs.yml} and distinguishes
 * Minecraft chat from Discord chat. Minecraft-wide chat is quiet by default; Discord inbound keeps
 * the notification sound on.
 */
public final class ChatSoundService {
    private static final Logger LOG = Logger.getLogger("FuguDiscordHub");
    private static final String PREFS_ROOT = "players";

    /** Where the chat line came from. */
    public enum Source {
        MINECRAFT,
        DISCORD
    }

    /** Per-player notification mode. */
    public enum Mode {
        OFF("off"),
        BOTH("both"),
        MINECRAFT("mc"),
        DISCORD("discord");

        private final String key;

        Mode(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        public boolean allows(Source source) {
            return switch (this) {
                case OFF -> false;
                case BOTH -> true;
                case MINECRAFT -> source == Source.MINECRAFT;
                case DISCORD -> source == Source.DISCORD;
            };
        }

        public static Optional<Mode> parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            String normalized = raw.strip().toLowerCase(Locale.ROOT);
            for (Mode mode : values()) {
                if (mode.key.equals(normalized) || mode.name().equalsIgnoreCase(normalized)) {
                    return Optional.of(mode);
                }
            }
            return switch (normalized) {
                case "on", "true" -> Optional.of(BOTH);
                case "false" -> Optional.of(OFF);
                default -> Optional.empty();
            };
        }
    }

    private final long debounceMs;
    private final Path prefsFile;
    private final Mode defaultMode;
    private final Map<UUID, Mode> modes = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPlayMs = new ConcurrentHashMap<>();
    private final Object fileLock = new Object();

    /** In-memory only (legacy callers). */
    public ChatSoundService(long debounceMs) {
        this(debounceMs, null, true);
    }

    /**
     * @param prefsFile destination {@code chatsound-prefs.yml}, or {@code null} for memory only
     * @param minecraftChatSound default for Minecraft-wide chat (config {@code
     *     chat-sound-minecraft-chat})
     */
    public ChatSoundService(long debounceMs, Path prefsFile, boolean minecraftChatSound) {
        this.debounceMs = Math.max(0L, debounceMs);
        this.prefsFile = prefsFile;
        this.defaultMode = minecraftChatSound ? Mode.BOTH : Mode.DISCORD;
        load();
    }

    public Mode mode(UUID playerId) {
        return modes.getOrDefault(Objects.requireNonNull(playerId), defaultMode);
    }

    public Mode defaultMode() {
        return defaultMode;
    }

    public boolean isEnabled(UUID playerId) {
        return mode(playerId) != Mode.OFF;
    }

    public boolean shouldPlay(UUID playerId, Source source) {
        return mode(playerId).allows(source == null ? Source.MINECRAFT : source);
    }

    /** Legacy toggle: ON (default mode) ↔ OFF. */
    public boolean toggle(UUID playerId) {
        Mode next = isEnabled(playerId) ? Mode.OFF : defaultMode;
        setMode(playerId, next);
        return next != Mode.OFF;
    }

    public boolean setEnabled(UUID playerId, boolean on) {
        setMode(playerId, on ? defaultMode : Mode.OFF);
        return on;
    }

    public Mode setMode(UUID playerId, Mode mode) {
        Objects.requireNonNull(playerId, "playerId");
        Mode next = mode == null ? defaultMode : mode;
        modes.put(playerId, next);
        save();
        return next;
    }

    /**
     * Notify all online players except {@code senderId} (null = system). Legacy entry point treats
     * the event as Minecraft chat.
     */
    public void notifyOthers(UUID senderId) {
        notifyOthers(senderId, Source.MINECRAFT);
    }

    /** Notify all online players except {@code senderId} when their mode allows {@code source}. */
    public void notifyOthers(UUID senderId, Source source) {
        Source resolved = source == null ? Source.MINECRAFT : source;
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            if (senderId != null && senderId.equals(id)) {
                continue;
            }
            if (!shouldPlay(id, resolved)) {
                continue;
            }
            Long prev = lastPlayMs.get(id);
            if (prev != null && now - prev < debounceMs) {
                continue;
            }
            lastPlayMs.put(id, now);
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.4f, 1.6f);
        }
    }

    /** Number of explicitly stored player preferences (status/debug). */
    public int storedPreferenceCount() {
        return modes.size();
    }

    private void load() {
        if (prefsFile == null || !Files.isRegularFile(prefsFile)) {
            return;
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(prefsFile.toFile());
            ConfigurationSection root = yaml.getConfigurationSection(PREFS_ROOT);
            if (root == null) {
                return;
            }
            for (String key : root.getKeys(false)) {
                Mode.parse(root.getString(key))
                        .ifPresent(
                                mode -> {
                                    try {
                                        modes.put(UUID.fromString(key), mode);
                                    } catch (IllegalArgumentException ignored) {
                                        LOG.warning("chatsound prefs: bad uuid " + key);
                                    }
                                });
            }
        } catch (RuntimeException ex) {
            LOG.log(Level.WARNING, "chatsound prefs load failed: " + prefsFile, ex);
        }
    }

    private void save() {
        if (prefsFile == null) {
            return;
        }
        synchronized (fileLock) {
            try {
                Path parent = prefsFile.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                YamlConfiguration yaml = new YamlConfiguration();
                for (Map.Entry<UUID, Mode> entry : modes.entrySet()) {
                    yaml.set(PREFS_ROOT + "." + entry.getKey(), entry.getValue().key());
                }
                Path tmp =
                        prefsFile.resolveSibling(prefsFile.getFileName().toString() + ".tmp");
                yaml.save(tmp.toFile());
                moveIntoPlace(tmp);
            } catch (IOException | RuntimeException ex) {
                LOG.log(Level.WARNING, "chatsound prefs save failed: " + prefsFile, ex);
            }
        }
    }

    private void moveIntoPlace(Path tmp) throws IOException {
        try {
            Files.move(
                    tmp,
                    prefsFile,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, prefsFile, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
