package dev.fugu.paper.pay;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Feeds {@link PayRuntime} on login/quit: delivers at most one pending notification, settles the
 * player's SENDING/UNKNOWN intents by same-key inquiry, and expires a waiting confirmation when the
 * sender leaves. All real work is queued off the main thread by the runtime.
 */
public final class PayLoginListener implements Listener {
    private final PayRuntime runtime;

    public PayLoginListener(PayRuntime runtime) {
        this.runtime = runtime;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        runtime.onJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        runtime.onQuit(event.getPlayer());
    }
}
