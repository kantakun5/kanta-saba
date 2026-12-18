package dev.fugu.gacha;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Common operation-right token for every gacha path (design contract 1.1): Companion, classic
 * GUI, {@code /gacha open10}, gokujo tickets, {@code /gacha claim} and manual resume all capture
 * {@code (playerUuid, loginEpoch, opAttemptId)} on the main thread and re-verify the epoch before
 * mutating inventory on return to the main thread.
 */
public final class LoginEpochRegistry implements Listener {
    private final ConcurrentHashMap<UUID, Long> epochs = new ConcurrentHashMap<>();
    private final AtomicLong sequencer = new AtomicLong(0L);

    /** Assigns the next monotonic epoch (&gt; 0) for a login and returns it. */
    public long registerLogin(UUID playerUuid) {
        if (playerUuid == null) {
            throw new IllegalArgumentException("playerUuid must not be null");
        }
        long epoch = sequencer.incrementAndGet();
        epochs.put(playerUuid, epoch);
        return epoch;
    }

    /** Alias used by join handling in Wave 1 wiring. */
    public long onJoin(UUID playerUuid) {
        return registerLogin(playerUuid);
    }

    public void remove(UUID playerUuid) {
        if (playerUuid != null) {
            epochs.remove(playerUuid);
        }
    }

    public void onQuit(UUID playerUuid) {
        remove(playerUuid);
    }

    /** Current epoch, or {@code 0} when the player has no live login token. */
    public long currentEpoch(UUID playerUuid) {
        if (playerUuid == null) {
            return 0L;
        }
        Long epoch = epochs.get(playerUuid);
        return epoch == null ? 0L : epoch;
    }

    public Optional<Long> epochOf(UUID playerUuid) {
        if (playerUuid == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(epochs.get(playerUuid));
    }

    public boolean matches(UUID playerUuid, long loginEpoch) {
        return loginEpoch > 0L && currentEpoch(playerUuid) == loginEpoch;
    }

    public boolean isOnline(UUID playerUuid) {
        return playerUuid != null && epochs.containsKey(playerUuid);
    }

    public Optional<OperationToken> capture(UUID playerUuid, String opAttemptId) {
        long epoch = currentEpoch(playerUuid);
        if (epoch <= 0L) {
            return Optional.empty();
        }
        return Optional.of(new OperationToken(playerUuid, epoch, opAttemptId == null ? "" : opAttemptId));
    }

    public OperationToken requireCapture(UUID playerUuid, String opAttemptId) {
        return capture(playerUuid, opAttemptId)
                .orElseThrow(() -> new IllegalStateException("no login epoch for player: " + playerUuid));
    }

    /** Re-verification performed immediately before a main-thread mutation. */
    public boolean verify(OperationToken token) {
        return token != null && matches(token.playerUuid(), token.loginEpoch());
    }

    public boolean verify(UUID playerUuid, long loginEpoch, String opAttemptId) {
        return matches(playerUuid, loginEpoch);
    }

    public void clearAll() {
        epochs.clear();
    }

    public int size() {
        return epochs.size();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (event != null && event.getPlayer() != null) {
            registerLogin(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null && event.getPlayer() != null) {
            remove(event.getPlayer().getUniqueId());
        }
    }

    /** Immutable operation token captured on the main thread. */
    public record OperationToken(UUID playerUuid, long loginEpoch, String opAttemptId) {
        public OperationToken {
            if (playerUuid == null) {
                throw new IllegalArgumentException("playerUuid must not be null");
            }
            if (loginEpoch <= 0L) {
                throw new IllegalArgumentException("loginEpoch must be > 0");
            }
            opAttemptId = opAttemptId == null ? "" : opAttemptId;
        }
    }
}
