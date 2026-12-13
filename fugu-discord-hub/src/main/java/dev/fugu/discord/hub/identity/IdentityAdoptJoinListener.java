package dev.fugu.discord.hub.identity;

import dev.fugu.discord.hub.HubTexts;
import dev.fugu.discord.hub.link.DiscordLinkSource;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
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
    private final BiConsumer<UUID, String> onConflictKick;

    public IdentityAdoptJoinListener(
            Logger logger,
            DiscordLinkSource linkSource,
            LinkIdentityAdopter adopter,
            boolean kickOnConflict) {
        this(logger, linkSource, adopter, kickOnConflict, (uuid, discordId) -> {});
    }

    public IdentityAdoptJoinListener(
            Logger logger,
            DiscordLinkSource linkSource,
            LinkIdentityAdopter adopter,
            boolean kickOnConflict,
            BiConsumer<UUID, String> onConflictKick) {
        this.logger = Objects.requireNonNull(logger);
        this.linkSource = Objects.requireNonNull(linkSource);
        this.adopter = Objects.requireNonNull(adopter);
        this.kickOnConflict = kickOnConflict;
        this.onConflictKick = onConflictKick == null ? (uuid, discordId) -> {} : onConflictKick;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        adoptFor(event.getPlayer());
    }

    public LinkIdentityAdopter.Result adoptFor(Player player) {
        UUID id = player.getUniqueId();
        Optional<String> discordId = linkSource.discordId(id);
        LinkIdentityAdopter.Result result = adopter.adopt(id, discordId);
        if (result.outcome() == LinkIdentityAdopter.Outcome.CONFLICT && kickOnConflict) {
            logger.warning("Kicking identity conflict player=" + id);
            player.kick(Component.text(HubTexts.IDENTITY_CONFLICT_KICK, NamedTextColor.RED));
            try {
                onConflictKick.accept(id, discordId.orElse(null));
            } catch (RuntimeException ignored) {
                // Revocation notification must not break join flow.
            }
        }
        return result;
    }
}
