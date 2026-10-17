package dev.fugu.playerux;

import dev.fugu.api.economy.CashTopService;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

/** {@code /baltop} and {@code /okanemochi}. Reads {@link CashTopService} off the server thread. */
public final class MoneyTopCommand implements CommandExecutor {
    private final JavaPlugin plugin;
    private final MoneyTopCache cache;
    private final Set<String> excludePlayerIds;

    public MoneyTopCommand(JavaPlugin plugin, MoneyTopCache cache, Set<String> excludePlayerIds) {
        this.plugin = plugin;
        this.cache = cache;
        this.excludePlayerIds = excludePlayerIds == null ? Set.of() : Set.copyOf(excludePlayerIds);
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!sender.hasPermission("fugu.baltop.use")) {
            sender.sendMessage(Component.text("権限がありません（fugu.baltop.use）", NamedTextColor.RED));
            return true;
        }
        int scale = plugin.getConfig().getInt("currency-scale", 2);
        if (scale < 0) {
            scale = 2;
        }
        String viewerId = sender instanceof Player player ? player.getUniqueId().toString() : null;
        boolean excluded = viewerId != null && excludePlayerIds.contains(viewerId);
        long ttlMs =
                MoneyTopSettings.cacheSeconds(
                                plugin.getConfig().getInt("money-top-cache-seconds", MoneyTopSettings.DEFAULT_CACHE_SECONDS))
                        * 1000L;
        List<CashTopService.Row> cached = cache.fresh(System.currentTimeMillis(), ttlMs);
        if (cached != null) {
            deliver(sender, cached, viewerId, excluded, scale);
            return true;
        }
        CashTopService service = Bukkit.getServicesManager().load(CashTopService.class);
        if (service == null) {
            sender.sendMessage(Component.text("所持金ランキングはまだ使えません", NamedTextColor.RED));
            return true;
        }
        String currencyId = plugin.getConfig().getString("currency-id", "fugu_coin");
        int shownScale = scale;
        service.list(currencyId, excludePlayerIds)
                .whenComplete(
                        (rows, error) ->
                                PluginTasks.runSync(
                                        plugin,
                                        () -> {
                                            if (sender instanceof Player player && !player.isOnline()) {
                                                return;
                                            }
                                            if (error != null || rows == null) {
                                                Throwable cause = error;
                                                if (cause instanceof java.util.concurrent.CompletionException
                                                        && cause.getCause() != null) {
                                                    cause = cause.getCause();
                                                }
                                                if (cause != null) {
                                                    plugin.getLogger()
                                                            .warning(
                                                                    "cash top read failed: "
                                                                            + cause.getClass().getSimpleName());
                                                }
                                                sender.sendMessage(
                                                        Component.text(
                                                                "所持金ランキングを読み取れませんでした", NamedTextColor.RED));
                                                return;
                                            }
                                            cache.put(rows, System.currentTimeMillis());
                                            deliver(sender, rows, viewerId, excluded, shownScale);
                                        }));
        return true;
    }

    private static void deliver(
            CommandSender sender,
            List<CashTopService.Row> rows,
            String viewerId,
            boolean excluded,
            int scale) {
        for (String line :
                MoneyTopTexts.lines(
                        rows, viewerId, excluded, CashTopService.TOP_LIMIT, scale, MoneyTopCommand::nameOf)) {
            sender.sendMessage(Component.text(line, colorOf(line)));
        }
    }

    private static NamedTextColor colorOf(String line) {
        if (line.startsWith(MoneyTopTexts.HEADER)) {
            return NamedTextColor.GOLD;
        }
        if (line.startsWith("あなたの順位:")) {
            return NamedTextColor.AQUA;
        }
        if (MoneyTopTexts.EXCLUDED.equals(line)
                || MoneyTopTexts.UNRECORDED.equals(line)
                || MoneyTopTexts.EMPTY.equals(line)) {
            return NamedTextColor.GRAY;
        }
        return NamedTextColor.WHITE;
    }

    static String nameOf(String playerId) {
        if (playerId == null || playerId.isBlank()) {
            return playerId;
        }
        try {
            UUID id = UUID.fromString(playerId);
            OfflinePlayer offline = Bukkit.getOfflinePlayer(id);
            String name = offline.getName();
            if (name != null && !name.isBlank()) {
                return name;
            }
        } catch (IllegalArgumentException ignored) {
            return playerId;
        }
        return playerId;
    }
}
