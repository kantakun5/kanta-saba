package dev.fugu.discord.hub.link;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * DiscordSRV-backed link source via reflection so the hub still loads if the API surface drifts.
 */
public final class DiscordSrvLinkSource implements DiscordLinkSource {
    private final Logger logger;
    private final Object accountLinkManager;

    public DiscordSrvLinkSource(Logger logger, Object accountLinkManager) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.accountLinkManager = Objects.requireNonNull(accountLinkManager, "accountLinkManager");
    }

    public static Optional<DiscordLinkSource> tryCreate(Logger logger) {
        try {
            Class<?> api = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            Object plugin = api.getMethod("getPlugin").invoke(null);
            if (plugin == null) {
                return Optional.empty();
            }
            Object manager = plugin.getClass().getMethod("getAccountLinkManager").invoke(plugin);
            if (manager == null) {
                return Optional.empty();
            }
            return Optional.of(new DiscordSrvLinkSource(logger, manager));
        } catch (ReflectiveOperationException ex) {
            logger.warning("DiscordSRV link source unavailable: " + ex.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> discordId(UUID minecraftUuid) {
        try {
            Object id =
                    accountLinkManager
                            .getClass()
                            .getMethod("getDiscordId", UUID.class)
                            .invoke(accountLinkManager, minecraftUuid);
            if (id == null) {
                return Optional.empty();
            }
            String s = String.valueOf(id);
            return s.isBlank() ? Optional.empty() : Optional.of(s);
        } catch (ReflectiveOperationException ex) {
            logger.warning("DiscordSRV getDiscordId failed: " + ex.getMessage());
            return Optional.empty();
        }
    }
}
