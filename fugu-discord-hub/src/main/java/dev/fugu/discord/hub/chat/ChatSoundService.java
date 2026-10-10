package dev.fugu.discord.hub.chat;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

/**
 * D-067: notify other online players of inbound chat. Default ON; 0.5s debounce.
 * Plays server-side sound (Companion can replace later).
 */
public final class ChatSoundService {
    private final long debounceMs;
    private final Map<UUID, Boolean> enabled = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPlayMs = new ConcurrentHashMap<>();

    public ChatSoundService(long debounceMs) {
        this.debounceMs = Math.max(0L, debounceMs);
    }

    public boolean isEnabled(UUID playerId) {
        return enabled.getOrDefault(Objects.requireNonNull(playerId), Boolean.TRUE);
    }

    public boolean toggle(UUID playerId) {
        boolean next = !isEnabled(playerId);
        enabled.put(playerId, next);
        return next;
    }

    public void setEnabled(UUID playerId, boolean on) {
        enabled.put(Objects.requireNonNull(playerId), on);
    }

    /** Notify all online players except {@code senderId} (null = system, notify all with prefs). */
    public void notifyOthers(UUID senderId) {
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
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
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.4f, 1.6f);
        }
    }
}
