package dev.fugu.hub;

import dev.fugu.api.economy.PriceOracleService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/** {@code /bukka}: five Oracle prices, the basket total, a wage guide, and yesterday / last week. */
public final class PriceBasketCommand implements CommandExecutor {
    static final String PERMISSION = "fugu.bukka.use";

    private static final AtomicBoolean historyWarned = new AtomicBoolean();
    private static final Object HISTORY_LOCK = new Object();

    private final JavaPlugin plugin;

    public PriceBasketCommand(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage(PriceBasketTexts.noPermission());
            return true;
        }
        try {
            for (String line : capture(plugin).lines()) {
                sender.sendMessage(line);
            }
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("bukka: " + ex.getMessage());
            sender.sendMessage(PriceBasketTexts.failed());
        }
        return true;
    }

    /** Writes today's Oracle units when the service is up. Safe to call from the repeating task. */
    public static void snapshot(JavaPlugin plugin) {
        try {
            capture(plugin);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("bukka snapshot: " + ex.getMessage());
        }
    }

    public static PriceBasketSettings.Loaded loadSettings(JavaPlugin plugin) {
        return PriceBasketSettings.parse(
                plugin.getConfig().getInt("currency-scale", 2),
                plugin.getConfig().getString("day-zone", "Asia/Tokyo"),
                plugin.getConfig().getInt("history-days", 21),
                plugin.getConfig().getInt("snapshot-period-minutes", 20),
                mapRows(plugin, "items"),
                mapRows(plugin, "wage-guide"));
    }

    private static List<Map<String, Object>> mapRows(JavaPlugin plugin, String key) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<?, ?> raw : plugin.getConfig().getMapList(key)) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                if (entry.getKey() != null) {
                    row.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            rows.add(row);
        }
        return rows;
    }

    private static PriceBasketReport.Outcome capture(JavaPlugin plugin) {
        return captureStructured(plugin).outcome();
    }

    static PriceBasketReport.StructuredReport captureStructured(JavaPlugin plugin) {
        PriceBasketSettings settings = loadSettings(plugin).settings();
        Path path = plugin.getDataFolder().toPath().resolve(PriceBasketHistory.FILE_NAME);
        return captureStructured(settings, quotes(), path, Instant.now(), plugin.getLogger());
    }

    static PriceBasketReport.StructuredReport captureStructured(
            PriceBasketSettings settings,
            PriceBasketOracle.Quotes quotes,
            Path historyPath,
            Instant now,
            java.util.logging.Logger logger) {
        LocalDate today = PriceBasketDay.businessDay(now, settings.zone());
        PriceBasketOracle.Read read = PriceBasketOracle.read(quotes, settings.items());
        synchronized (HISTORY_LOCK) {
            PriceBasketHistory.LoadedFile loaded =
                    PriceBasketHistory.load(historyPath, settings.scale());
            if (!loaded.writable()
                    && historyPath != null
                    && Files.exists(historyPath)
                    && historyWarned.compareAndSet(false, true)
                    && logger != null) {
                logger.warning("bukka history: leave " + PriceBasketHistory.FILE_NAME + " as-is");
            }
            PriceBasketReport.StructuredReport report =
                    PriceBasketReport.composeStructured(
                            settings, read, loaded.history(), loaded.writable(), today);
            if (report.outcome().save() && historyPath != null) {
                try {
                    PriceBasketHistory.write(historyPath, report.outcome().history(), settings.scale());
                } catch (IOException ex) {
                    if (logger != null) {
                        logger.warning("bukka history: " + ex.getMessage());
                    }
                }
            }
            return report;
        }
    }

    static PriceBasketOracle.Quotes quotes() {
        if (Bukkit.getServer() == null) {
            return PriceBasketOracle.absent();
        }
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle == null) {
            return PriceBasketOracle.absent();
        }
        return new PriceBasketOracle.Quotes() {
            @Override
            public boolean servicePresent() {
                return true;
            }

            @Override
            public Double major(String id) {
                Optional<PriceOracleService.Quote> quote = oracle.getQuote(id);
                if (quote.isEmpty()) {
                    return null;
                }
                return quote.get().price();
            }
        };
    }
}
