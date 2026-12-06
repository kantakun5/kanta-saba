package dev.fugu.paper.pay;

import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Bukkit-backed {@link PayPresence}. Exact name only; no prefix matching, no last-seen guessing. */
public final class BukkitPayPresence implements PayPresence {
    @Override
    public Optional<UUID> onlineIdByName(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getName().equals(name)) {
                return Optional.of(online.getUniqueId());
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean isOnline(UUID playerId) {
        return playerId != null && Bukkit.getPlayer(playerId) != null;
    }
}
