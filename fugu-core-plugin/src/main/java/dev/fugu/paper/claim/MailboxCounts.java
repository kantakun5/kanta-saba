package dev.fugu.paper.claim;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Off-main-thread cache for the mailbox badge. The GUI never waits for SQLite: it reads the last
 * known count, and a miss returns {@link #UNKNOWN} while a refresh runs in the background.
 */
public final class MailboxCounts {
    public static final int UNKNOWN = -1;
    private static final long DEFAULT_TTL_MS = 30_000L;

    private record Value(int count, long fetchedAtMs) {}

    private final JavaPlugin plugin;
    private final ToIntFunction<UUID> loader;
    private final long ttlMillis;
    private final ConcurrentHashMap<UUID, Value> cache = new ConcurrentHashMap<>();
    private final Set<UUID> inflight = ConcurrentHashMap.newKeySet();
    private int taskId = -1;

    public MailboxCounts(JavaPlugin plugin, ToIntFunction<UUID> loader, long ttlMillis) {
        this.plugin = plugin;
        this.loader = loader;
        this.ttlMillis = Math.max(1_000L, ttlMillis);
    }

    public MailboxCounts(JavaPlugin plugin, ToIntFunction<UUID> loader) {
        this(plugin, loader, DEFAULT_TTL_MS);
    }

    /** Refreshes online players every ttl/2 so /menu is warm before it is opened. */
    public void start() {
        if (taskId != -1) {
            return;
        }
        long periodTicks = Math.max(20L, (ttlMillis / 2L) / 50L);
        taskId =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    for (Player player : Bukkit.getOnlinePlayers()) {
                                        refreshAsync(player.getUniqueId());
                                    }
                                },
                                periodTicks,
                                periodTicks)
                        .getTaskId();
    }

    public void stop() {
        if (taskId != -1) {
            Bukkit.getScheduler().cancelTask(taskId);
            taskId = -1;
        }
        cache.clear();
        inflight.clear();
    }

    /**
     * @return the last known count, or {@link #UNKNOWN} when it has not been read yet. A call
     *     always schedules a background refresh when the value is stale.
     */
    public int count(UUID playerId) {
        if (playerId == null) {
            return UNKNOWN;
        }
        Value value = cache.get(playerId);
        long now = System.currentTimeMillis();
        if (value != null && value.count() != UNKNOWN && now - value.fetchedAtMs() < ttlMillis) {
            return value.count();
        }
        refreshAsync(playerId);
        return value == null ? UNKNOWN : value.count();
    }

    /** Drops the cached value after a claim or delivery so the next read reloads it. */
    public void invalidate(UUID playerId) {
        if (playerId == null) {
            return;
        }
        cache.remove(playerId);
        refreshAsync(playerId);
    }

    public void refreshAsync(UUID playerId) {
        if (playerId == null || !plugin.isEnabled()) {
            return;
        }
        if (!inflight.add(playerId)) {
            return;
        }
        try {
            Bukkit.getScheduler()
                    .runTaskAsynchronously(
                            plugin,
                            () -> {
                                int count = UNKNOWN;
                                try {
                                    count = loader.applyAsInt(playerId);
                                } catch (RuntimeException ex) {
                                    plugin.getLogger()
                                            .log(Level.FINE, "mailbox count failed", ex);
                                } finally {
                                    cache.put(
                                            playerId,
                                            new Value(count, System.currentTimeMillis()));
                                    inflight.remove(playerId);
                                }
                            });
        } catch (RuntimeException ex) {
            inflight.remove(playerId);
        }
    }
}
