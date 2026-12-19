package dev.fugu.discord.hub.link;

import github.scarsz.discordsrv.api.ListenerPriority;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.AccountLinkedEvent;
import github.scarsz.discordsrv.api.events.AccountUnlinkedEvent;
import java.util.Objects;
import java.util.UUID;
import org.bukkit.OfflinePlayer;

/**
 * Isolated DiscordSRV bus subscriber for {@link AccountLinkedEvent} and {@link
 * AccountUnlinkedEvent}.
 *
 * <p>Registered via {@code DiscordSRV.api.subscribe(...)} only (never via Bukkit {@code
 * PluginManager#registerEvent}). The linked callback receives the event player plus the event
 * Discord user id (possibly blank when the user cannot be resolved); the unlinked callback is
 * observation-only and receives just the Minecraft UUID when the event carries a player. Null
 * events and callback failures are swallowed so DiscordSRV's event bus is never disrupted.
 */
public final class DiscordAccountLinkedHook {

    /** Bridge from DiscordSRV events to the plugin (main-thread scheduling is the caller's job). */
    public interface Callbacks {
        void onLinked(OfflinePlayer player, String discordId);

        void onUnlinked(UUID playerUuid);
    }

    private final Callbacks callbacks;

    public DiscordAccountLinkedHook(Callbacks callbacks) {
        this.callbacks = Objects.requireNonNull(callbacks, "callbacks");
    }

    @Subscribe(priority = ListenerPriority.MONITOR)
    public void onAccountLinked(AccountLinkedEvent event) {
        if (event == null) {
            return;
        }
        try {
            dispatchLinked(safePlayer(event), safeDiscordId(event), callbacks);
        } catch (RuntimeException | LinkageError ignored) {
            // Never disrupt DiscordSRV's event bus.
        }
    }

    @Subscribe(priority = ListenerPriority.MONITOR)
    public void onAccountUnlinked(AccountUnlinkedEvent event) {
        if (event == null) {
            return;
        }
        try {
            dispatchUnlinked(safePlayerUuid(event), callbacks);
        } catch (RuntimeException | LinkageError ignored) {
            // Never disrupt DiscordSRV's event bus.
        }
    }

    private static OfflinePlayer safePlayer(AccountLinkedEvent event) {
        try {
            return event.getPlayer();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static String safeDiscordId(AccountLinkedEvent event) {
        try {
            return event.getUser() == null ? null : event.getUser().getId();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static UUID safePlayerUuid(AccountUnlinkedEvent event) {
        try {
            OfflinePlayer player = event.getPlayer();
            return player == null ? null : player.getUniqueId();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    static void dispatchLinked(OfflinePlayer player, String discordId, Callbacks callbacks) {
        if (player == null || callbacks == null) {
            return;
        }
        String normalized = discordId == null ? "" : discordId.strip();
        try {
            callbacks.onLinked(player, normalized);
        } catch (RuntimeException | LinkageError ignored) {
            // Never disrupt DiscordSRV's event bus.
        }
    }

    static void dispatchUnlinked(UUID playerUuid, Callbacks callbacks) {
        if (playerUuid == null || callbacks == null) {
            return;
        }
        try {
            callbacks.onUnlinked(playerUuid);
        } catch (RuntimeException | LinkageError ignored) {
            // Never disrupt DiscordSRV's event bus.
        }
    }
}
