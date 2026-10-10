package dev.fugu.discord.hub.chat;

import java.util.Objects;
import java.util.logging.Logger;
import org.bukkit.plugin.Plugin;

/**
 * Discord→MC chat delivery is owned by DiscordSRV. Hub must not register DiscordSRV API events
 * through Bukkit {@code PluginManager#registerEvent} (no HandlerList → plugin disable).
 */
public final class DiscordSrvChatHook {
    private final Logger logger;

    public DiscordSrvChatHook(Logger logger, BidirectionalChatBridge bridge) {
        this.logger = Objects.requireNonNull(logger);
        Objects.requireNonNull(bridge, "bridge");
    }

    /** Always safe: never throws, never disables the hosting plugin. */
    public boolean tryRegister(Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        logger.info(
                "Chat relay left to DiscordSRV (no Bukkit HandlerList hook). Hub records MC chat + /fugudiscord inject only.");
        return false;
    }
}
