package dev.fugu.discord.hub.identity;

import github.scarsz.discordsrv.api.ListenerPriority;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.AccountUnlinkedEvent;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.bukkit.OfflinePlayer;

/**
 * Isolated DiscordSRV bus subscriber for {@link AccountUnlinkedEvent}.
 *
 * <p>Registered via {@code DiscordSRV.api.subscribe(...)} only (never via Bukkit {@code
 * PluginManager#registerEvent}).
 */
public final class DiscordSrvUnlinkHook {
    private final BiConsumer<UUID, String> onUnlink;

    public DiscordSrvUnlinkHook(BiConsumer<UUID, String> onUnlink) {
        this.onUnlink = Objects.requireNonNull(onUnlink, "onUnlink");
    }

    @Subscribe(priority = ListenerPriority.MONITOR)
    public void onAccountUnlinked(AccountUnlinkedEvent event) {
        if (event == null) {
            return;
        }
        try {
            OfflinePlayer player = event.getPlayer();
            UUID mcUuid = player == null ? null : player.getUniqueId();
            String discordId = event.getDiscordId();
            if ((discordId == null || discordId.isBlank()) && event.getDiscordUser() != null) {
                discordId = event.getDiscordUser().getId();
            }
            onUnlink.accept(mcUuid, discordId);
        } catch (RuntimeException ex) {
            // Never disrupt DiscordSRV's event bus.
        }
    }
}
