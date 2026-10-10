package dev.fugu.discord.hub.link;

import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

/** Kick unlinked players when {@code link-required=true}. */
public final class RequiredLinkJoinListener implements Listener {
    private final Logger logger;
    private final DiscordLinkGate gate;

    public RequiredLinkJoinListener(Logger logger, DiscordLinkGate gate) {
        this.logger = Objects.requireNonNull(logger);
        this.gate = Objects.requireNonNull(gate);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        UUID id = event.getUniqueId();
        DiscordLinkGate.Decision decision = gate.evaluate(id);
        if (decision == DiscordLinkGate.Decision.ALLOW) {
            return;
        }
        logger.warning("Discord link required — denying " + id);
        event.disallow(
                AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                Component.text(
                        "Discord account link required. Link via DiscordSRV then reconnect.",
                        NamedTextColor.RED));
    }
}
