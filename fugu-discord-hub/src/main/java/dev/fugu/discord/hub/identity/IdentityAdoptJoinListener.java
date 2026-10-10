package dev.fugu.discord.hub.identity;

import dev.fugu.discord.hub.link.DiscordLinkSource;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Runs identity adopt after DiscordSRV link is visible for a joining player. */
public final class IdentityAdoptJoinListener implements Listener {
    private final Logger logger;
    private final DiscordLinkSource linkSource;
    private final LinkIdentityAdopter adopter;
    private final boolean kickOnConflict;

    public IdentityAdoptJoinListener(
            Logger logger,
            DiscordLinkSource linkSource,
            LinkIdentityAdopter adopter,
            boolean kickOnConflict) {
        this.logger = Objects.requireNonNull(logger);
        this.linkSource = Objects.requireNonNull(linkSource);
        this.adopter = Objects.requireNonNull(adopter);
        this.kickOnConflict = kickOnConflict;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        adoptFor(event.getPlayer());
    }

    public LinkIdentityAdopter.Result adoptFor(Player player) {
        UUID id = player.getUniqueId();
        LinkIdentityAdopter.Result result = adopter.adopt(id, linkSource.discordId(id));
        if (result.outcome() == LinkIdentityAdopter.Outcome.CONFLICT && kickOnConflict) {
            logger.warning("Kicking identity conflict player=" + id);
            player.kick(
                    Component.text(
                            "Fugu identity conflict: Minecraft and Discord map to different person_id. Contact staff.",
                            NamedTextColor.RED));
        }
        return result;
    }
}
