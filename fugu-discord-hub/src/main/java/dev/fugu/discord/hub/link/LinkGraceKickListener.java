package dev.fugu.discord.hub.link;

import dev.fugu.discord.hub.identity.IdentityAdoptJoinListener;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

/**
 * Allows join so players can run {@code /discord link}, then kicks if still unlinked after grace.
 */
public final class LinkGraceKickListener implements Listener {
    private final Plugin plugin;
    private final Logger logger;
    private final DiscordLinkGate gate;
    private final int graceSeconds;
    private final IdentityAdoptJoinListener identityAdopt;

    public LinkGraceKickListener(
            Plugin plugin,
            Logger logger,
            DiscordLinkGate gate,
            int graceSeconds,
            IdentityAdoptJoinListener identityAdopt) {
        this.plugin = Objects.requireNonNull(plugin);
        this.logger = Objects.requireNonNull(logger);
        this.gate = Objects.requireNonNull(gate);
        this.graceSeconds = Math.max(15, graceSeconds);
        this.identityAdopt = Objects.requireNonNull(identityAdopt);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        enforcePlayer(event.getPlayer());
    }

    /** Enforces link requirement for an online player (used on join and on late DiscordSRV attach, BUG-057). */
    public void enforcePlayer(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID id = player.getUniqueId();
        if (gate.evaluate(id) == DiscordLinkGate.Decision.ALLOW) {
            return;
        }
        player.sendMessage(
                Component.text(
                        "Discord link required. Run /discord link, then finish in Discord within "
                                + graceSeconds
                                + "s.",
                        NamedTextColor.YELLOW));
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            if (gate.evaluate(id) == DiscordLinkGate.Decision.ALLOW) {
                                player.sendMessage(
                                        Component.text("Discord link OK.", NamedTextColor.GREEN));
                                identityAdopt.adoptFor(player);
                                return;
                            }
                            logger.warning("Kicking unlinked player after grace: " + id);
                            player.kick(
                                    Component.text(
                                            "Discord account link required. Link via /discord link then reconnect.",
                                            NamedTextColor.RED));
                        },
                        graceSeconds * 20L);
    }
}
