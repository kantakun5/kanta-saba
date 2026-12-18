package dev.fugu.discord.hub.presence;

import dev.fugu.discord.hub.FuguDiscordHubPlugin;
import java.util.Locale;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** PlaceholderAPI: %fugudiscord_presence% %fugudiscord_discordid% */
public final class FuguDiscordExpansion extends PlaceholderExpansion {
    private final FuguDiscordHubPlugin plugin;

    public FuguDiscordExpansion(FuguDiscordHubPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "fugudiscord";
    }

    @Override
    public @NotNull String getAuthor() {
        return "Fugu";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public @Nullable String onPlaceholderRequest(Player player, @NotNull String params) {
        if (player == null || plugin.presenceBridge() == null) {
            return "";
        }
        String key = params.toLowerCase(Locale.ROOT);
        boolean hidden =
                plugin.presencePrivacy() != null
                        && !plugin.presencePrivacy().isPublic(player.getUniqueId());
        return switch (key) {
            case "presence", "status" -> {
                if (hidden) {
                    yield "hidden";
                }
                yield plugin.presenceBridge()
                        .get(player.getUniqueId())
                        .map(e -> e.presence().name().toLowerCase(Locale.ROOT))
                        .orElse("unknown");
            }
            case "discordid", "discord_id" ->
                    plugin.presenceBridge()
                            .get(player.getUniqueId())
                            .map(PresenceBridge.Entry::maskedDiscordId)
                            .orElse("");
            case "discordid_full", "discord_id_full" -> {
                if (!plugin.getConfig().getBoolean("expose-discord-id", false)) {
                    yield "";
                }
                yield plugin.presenceBridge()
                        .get(player.getUniqueId())
                        .map(PresenceBridge.Entry::discordId)
                        .orElse("");
            }
            default -> null;
        };
    }
}
