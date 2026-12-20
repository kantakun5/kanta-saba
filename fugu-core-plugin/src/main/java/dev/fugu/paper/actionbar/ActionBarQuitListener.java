package dev.fugu.paper.actionbar;

import dev.fugu.api.actionbar.ActionBarService;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Feeds join/quit lifecycle facts into the action-bar connection tracker (B-272).
 *
 * <p>On join the tracker mints a new login generation and any displaced previous session is
 * cleared in the arbiter. On quit only the exited connection's generation is cleared: the
 * tracker first confirms the event's {@code Player} is the tracked instance, so a delayed quit
 * notification processed after a reconnect cannot erase the new connection's lease.
 */
public final class ActionBarQuitListener implements Listener {
    private final ActionBarConnectionTracker tracker;
    private final ActionBarService service;

    public ActionBarQuitListener(ActionBarConnectionTracker tracker, ActionBarService service) {
        this.tracker = tracker;
        this.service = service;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        ActionBarConnectionTracker.JoinResult result =
                tracker.onJoin(event.getPlayer().getUniqueId(), event.getPlayer());
        result.displaced().ifPresent(service::clear);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        tracker
                .onQuit(event.getPlayer().getUniqueId(), event.getPlayer())
                .ifPresent(service::clear);
    }
}
