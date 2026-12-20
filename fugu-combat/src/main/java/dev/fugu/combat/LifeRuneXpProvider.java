package dev.fugu.combat;

import dev.fugu.api.combat.LifeRuneXpSpi;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * {@link LifeRuneXpSpi} provider backed by {@link CombatTreeService}.
 *
 * <p>Deduplication is in-memory and bounded: at most {@link #DEFAULT_MAX_DEDUP_ENTRIES}
 * {@code (playerId, operationId)} pairs are remembered, oldest-first (insertion order). When
 * the bound is exceeded the eldest entry is evicted, so a very old operation could be granted
 * again after eviction; callers keep their own idempotency (e.g. a persistent outbox key) as
 * the durable guard. Entries are recorded <em>before</em> granting (at-most-once), so a failed
 * grant is not retried under the same {@code operationId} and XP is never granted twice.
 * This method never throws to the caller.
 */
public final class LifeRuneXpProvider implements LifeRuneXpSpi {
    private static final Logger LOGGER = Logger.getLogger(LifeRuneXpProvider.class.getName());
    static final int DEFAULT_MAX_DEDUP_ENTRIES = 10_000;

    /** Test seam for online resolution / granting, replacing direct Bukkit access. */
    interface Sink {
        boolean isOnline(UUID playerId);

        void grantOnline(UUID playerId, long amount);

        void grantOffline(UUID playerId, long amount);
    }

    private record OpKey(UUID playerId, String operationId) {}

    private static final Sink NOOP_SINK =
            new Sink() {
                @Override
                public boolean isOnline(UUID playerId) {
                    return false;
                }

                @Override
                public void grantOnline(UUID playerId, long amount) {}

                @Override
                public void grantOffline(UUID playerId, long amount) {}
            };

    private final int maxDedupEntries;
    private final Sink sink;
    private final CombatTreeService treeService;
    private final Map<OpKey, Boolean> seen;

    public LifeRuneXpProvider(CombatTreeService treeService) {
        this(treeService, new BukkitSink(treeService), DEFAULT_MAX_DEDUP_ENTRIES);
    }

    LifeRuneXpProvider(Sink sink) {
        this(null, sink, DEFAULT_MAX_DEDUP_ENTRIES);
    }

    LifeRuneXpProvider(CombatTreeService treeService, Sink sink) {
        this(treeService, sink, DEFAULT_MAX_DEDUP_ENTRIES);
    }

    LifeRuneXpProvider(Sink sink, int maxDedupEntries) {
        this(null, sink, maxDedupEntries);
    }

    private LifeRuneXpProvider(CombatTreeService treeService, Sink sink, int maxDedupEntries) {
        this.treeService = treeService;
        this.sink =
                sink != null
                        ? sink
                        : (treeService != null ? new BukkitSink(treeService) : NOOP_SINK);
        this.maxDedupEntries = Math.max(1, maxDedupEntries);
        final int cap = this.maxDedupEntries;
        this.seen =
                Collections.synchronizedMap(
                        new LinkedHashMap<>(256, 0.75f, false) {
                            @Override
                            protected boolean removeEldestEntry(Map.Entry<OpKey, Boolean> eldest) {
                                // Bounded memory: evict the oldest (insertion-order) entry.
                                return size() > cap;
                            }
                        });
    }

    @Override
    public void grantLifeRuneXp(
            UUID playerId, long baseXp, String sourceKey, String operationId) {
        if (playerId == null
                || operationId == null
                || operationId.isBlank()
                || baseXp <= 0L) {
            return;
        }
        // Degraded combat store (production path via CombatTreeService): grant nothing and do
        // not consume the dedup entry, so the same operationId can be retried after recovery.
        // Sink-only test bridges (treeService == null) keep their previous behaviour.
        if (treeService != null && !treeService.isStoreHealthy()) {
            return;
        }
        // sourceKey is accepted for logging/future use only; the grant does not depend on it.
        OpKey key = new OpKey(playerId, operationId);
        synchronized (seen) {
            if (seen.containsKey(key)) {
                return;
            }
            seen.put(key, Boolean.TRUE);
        }
        try {
            if (sink.isOnline(playerId)) {
                sink.grantOnline(playerId, baseXp);
            } else {
                sink.grantOffline(playerId, baseXp);
            }
        } catch (Throwable failure) {
            // Fire-and-forget SPI: never throw to the caller. The dedup entry is kept
            // (at-most-once), so a retry under the same operationId does not double-grant.
            LOGGER.log(
                    Level.WARNING,
                    "LifeRuneXp grant failed playerId="
                            + playerId
                            + " sourceKey="
                            + sourceKey
                            + " operationId="
                            + operationId
                            + " baseXp="
                            + baseXp,
                    failure);
        }
    }

    /** Bukkit-backed sink: online resolution via {@link Bukkit#getPlayer(UUID)}. */
    private static final class BukkitSink implements Sink {
        private final CombatTreeService treeService;

        BukkitSink(CombatTreeService treeService) {
            this.treeService = treeService;
        }

        @Override
        public boolean isOnline(UUID playerId) {
            Player player = resolve(playerId);
            return player != null && player.isOnline();
        }

        @Override
        public void grantOnline(UUID playerId, long amount) {
            if (treeService == null) {
                return;
            }
            Player player = resolve(playerId);
            if (player != null) {
                treeService.grantLifeXp(player, amount);
            } else {
                // Player disconnected between the online check and the grant; fall back to
                // the UUID path so the grant is not lost.
                treeService.grantLifeXp(playerId, amount);
            }
        }

        @Override
        public void grantOffline(UUID playerId, long amount) {
            if (treeService != null) {
                treeService.grantLifeXp(playerId, amount);
            }
        }

        private static Player resolve(UUID playerId) {
            if (playerId == null) {
                return null;
            }
            try {
                return Bukkit.getPlayer(playerId);
            } catch (Throwable failure) {
                LOGGER.log(Level.WARNING, "LifeRuneXp online resolution failed", failure);
                return null;
            }
        }
    }
}
