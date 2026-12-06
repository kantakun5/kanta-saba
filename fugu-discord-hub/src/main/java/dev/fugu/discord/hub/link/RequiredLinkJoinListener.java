package dev.fugu.discord.hub.link;

import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

/**
 * Kick unlinked players when {@code link-required=true}.
 *
 * <p>B-134: Japanese-only wording plus a dedicated message while the Discord link service is
 * unreachable.
 */
public final class RequiredLinkJoinListener implements Listener {
    private final Logger logger;
    private final DiscordLinkGate gate;
    private final BooleanSupplier discordServiceOffline;

    public RequiredLinkJoinListener(Logger logger, DiscordLinkGate gate) {
        this(logger, gate, () -> false);
    }

    public RequiredLinkJoinListener(
            Logger logger, DiscordLinkGate gate, BooleanSupplier discordServiceOffline) {
        this.logger = Objects.requireNonNull(logger);
        this.gate = Objects.requireNonNull(gate);
        this.discordServiceOffline =
                discordServiceOffline == null ? () -> false : discordServiceOffline;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        UUID id = event.getUniqueId();
        DiscordLinkGate.Decision decision = gate.evaluate(id);
        if (decision == DiscordLinkGate.Decision.ALLOW) {
            return;
        }
        boolean offline = discordServiceOffline.getAsBoolean();
        logger.warning(
                "Discord link required — denying "
                        + id
                        + (offline ? " (DiscordSRV offline, no allowlist)" : ""));
        event.disallow(
                AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                Component.text(
                        offline ? LinkMessages.SERVICE_UNAVAILABLE : LinkMessages.KICK_REQUIRED,
                        NamedTextColor.RED));
    }
}
