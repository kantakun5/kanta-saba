package dev.fugu.companion.bridge;

import org.bukkit.entity.Player;

/**
 * Bukkit service other plugins load to push a Companion FOV signal.
 * {@link #sendFov} returns false when the player has no Companion or an older client.
 */
public interface CompanionFovService {
    boolean sendFov(Player player, double multiplier, int fadeInTicks, int holdTicks, int fadeOutTicks);

    void resetFov(Player player);
}
