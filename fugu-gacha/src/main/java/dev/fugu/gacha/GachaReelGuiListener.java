package dev.fugu.gacha;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Lifecycle listener for {@link GachaReelGui} (B-292). The chest GUI is gone, so there are
 * no inventory events left to handle — only the quit cleanup that drops the floating
 * presentation state (the durable session survives for {@code /gacha resume}).
 */
public final class GachaReelGuiListener implements Listener {
    private final GachaReelGui reelGui;

    public GachaReelGuiListener(GachaReelGui reelGui) {
        this.reelGui = reelGui;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event != null && reelGui != null) {
            reelGui.onPlayerQuit(event.getPlayer());
        }
    }
}
