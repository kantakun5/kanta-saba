package dev.fugu.discord.hub.chat;

import dev.fugu.discord.hub.summary.SummaryIo;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;

/**
 * D-067: notify other online players of inbound chat. Default ON; 0.5s debounce. Supports atomic
 * TSV persistence and Wave 2 Companion channel cue with server-side sound fallback.
 */
public final class ChatSoundService implements AutoCloseable {
    private final long debounceMs;
    private final Path prefsFile;
    private final Logger logger;
    private final Map<UUID, Boolean> enabled = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPlayMs = new ConcurrentHashMap<>();
    private final Object fileLock = new Object();
    private final ExecutorService saveExecutor;
    private final Consumer<Player> serverSoundPlayer;
    private volatile boolean closed;

    public ChatSoundService(long debounceMs) {
        this(debounceMs, null, Logger.getLogger(ChatSoundService.class.getName()));
    }

    public ChatSoundService(long debounceMs, Path prefsFile, Logger logger) {
        this(debounceMs, prefsFile, logger, null);
    }

    ChatSoundService(
            long debounceMs,
            Path prefsFile,
            Logger logger,
            Consumer<Player> serverSoundPlayer) {
        this.debounceMs = Math.max(0L, debounceMs);
        this.prefsFile = prefsFile;
        this.logger = logger == null ? Logger.getLogger(ChatSoundService.class.getName()) : logger;
        this.serverSoundPlayer =
                serverSoundPlayer == null
                        ? ChatSoundService::playDefaultServerSound
                        : serverSoundPlayer;
        this.saveExecutor =
                prefsFile == null
                        ? null
                        : Executors.newSingleThreadExecutor(
                                r -> {
                                    Thread t = new Thread(r, "fugu-chatsound-io");
                                    t.setDaemon(true);
                                    return t;
                                });
    }

    private static void playDefaultServerSound(Player player) {
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.4f, 1.6f);
    }

    public void load() {
        if (prefsFile == null || !Files.exists(prefsFile)) {
            return;
        }
        synchronized (fileLock) {
            try {
                List<String> lines = Files.readAllLines(prefsFile, StandardCharsets.UTF_8);
                for (String line : lines) {
                    if (line == null || line.isBlank()) {
                        continue;
                    }
                    int tab = line.indexOf('\t');
                    if (tab <= 0 || tab >= line.length() - 1) {
                        continue;
                    }
                    try {
                        UUID id = UUID.fromString(line.substring(0, tab).strip());
                        String flag = line.substring(tab + 1).strip();
                        if ("1".equals(flag)) {
                            enabled.put(id, Boolean.TRUE);
                        } else if ("0".equals(flag)) {
                            enabled.put(id, Boolean.FALSE);
                        }
                    } catch (IllegalArgumentException ignored) {
                        // Skip malformed UUID line.
                    }
                }
            } catch (IOException ex) {
                logger.log(Level.WARNING, "Failed to load chatsound prefs", ex);
            }
        }
    }

    public boolean isEnabled(UUID playerId) {
        return enabled.getOrDefault(Objects.requireNonNull(playerId), Boolean.TRUE);
    }

    public boolean toggle(UUID playerId) {
        UUID id = Objects.requireNonNull(playerId);
        boolean next = !isEnabled(id);
        enabled.put(id, next);
        scheduleSave();
        return next;
    }

    public void setEnabled(UUID playerId, boolean on) {
        enabled.put(Objects.requireNonNull(playerId), on);
        scheduleSave();
    }

    /** Notify all online players except {@code senderId} (null = Discord/system). */
    public void notifyOthers(UUID senderId) {
        notifyOthers(senderId, null, null);
    }

    /**
     * Notify all online players except {@code senderId}, dispatching to Paper's main thread when
     * needed.
     */
    public void notifyOthers(
            UUID senderId, Plugin plugin, Consumer<Player> wave2CompanionCue) {
        if (plugin != null) {
            if (!plugin.isEnabled()) {
                return;
            }
            if (Bukkit.getServer() != null && !Bukkit.isPrimaryThread()) {
                try {
                    Bukkit.getScheduler()
                            .runTask(plugin, () -> dispatchNotify(senderId, wave2CompanionCue));
                } catch (IllegalPluginAccessException ignored) {
                    // Plugin disabled concurrently between check and schedule.
                }
                return;
            }
        }
        dispatchNotify(senderId, wave2CompanionCue);
    }

    public void forget(UUID playerId) {
        if (playerId != null) {
            lastPlayMs.remove(playerId);
        }
    }

    int trackedDebounceCount() {
        return lastPlayMs.size();
    }

    private void dispatchNotify(UUID senderId, Consumer<Player> wave2CompanionCue) {
        if (Bukkit.getServer() == null) {
            return;
        }
        dispatchToPlayers(
                Bukkit.getOnlinePlayers(), senderId, System.currentTimeMillis(), wave2CompanionCue);
    }

    void dispatchToPlayers(
            Collection<? extends Player> players,
            UUID senderId,
            long now,
            Consumer<Player> wave2CompanionCue) {
        if (lastPlayMs.size() > 64) {
            long staleAfterMs = Math.max(debounceMs * 4L, 60_000L);
            lastPlayMs.entrySet().removeIf(e -> now - e.getValue() > staleAfterMs);
        }
        for (Player player : players) {
            UUID id = player.getUniqueId();
            if (senderId != null && senderId.equals(id)) {
                continue;
            }
            if (!isEnabled(id)) {
                continue;
            }
            Long prev = lastPlayMs.get(id);
            if (prev != null && now - prev < debounceMs) {
                continue;
            }
            lastPlayMs.put(id, now);
            boolean cueSent = false;
            if (wave2CompanionCue != null
                    && player.getListeningPluginChannels().contains(DiscordEmojiWireCodec.CHANNEL)) {
                try {
                    wave2CompanionCue.accept(player);
                    cueSent = true;
                } catch (RuntimeException ex) {
                    logger.log(
                            Level.FINE,
                            "Companion chat sound cue failed; falling back to server sound",
                            ex);
                }
            }
            if (!cueSent) {
                serverSoundPlayer.accept(player);
            }
        }
    }

    private void scheduleSave() {
        if (saveExecutor == null || closed) {
            return;
        }
        try {
            saveExecutor.execute(this::flushSync);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to schedule chatsound save", ex);
        }
    }

    public void flushSync() {
        if (prefsFile == null) {
            return;
        }
        List<Map.Entry<UUID, Boolean>> snapshot = new ArrayList<>(enabled.entrySet());
        snapshot.sort(Comparator.comparing(e -> e.getKey().toString()));
        StringBuilder content = new StringBuilder(snapshot.size() * 40);
        for (Map.Entry<UUID, Boolean> entry : snapshot) {
            content.append(entry.getKey())
                    .append('\t')
                    .append(Boolean.TRUE.equals(entry.getValue()) ? '1' : '0')
                    .append('\n');
        }
        synchronized (fileLock) {
            SummaryIo.writeAtomically(
                    prefsFile, content.toString(), logger, "chatsound prefs");
        }
    }

    @Override
    public void close() {
        closed = true;
        if (saveExecutor != null) {
            saveExecutor.shutdown();
            try {
                saveExecutor.awaitTermination(2L, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        flushSync();
    }
}
