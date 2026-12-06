package dev.fugu.hub;

import dev.fugu.api.economy.PriceOracleService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/** {@code /bukka}: five Oracle prices, the basket total, a wage guide, and yesterday / last week. */
public final class PriceBasketCommand implements CommandExecutor {
    static final String PERMISSION = "fugu.bukka.use";

    private final JavaPlugin plugin;
    private final PriceBasketHistoryStore historyStore;

    public PriceBasketCommand(JavaPlugin plugin) {
        this(plugin, PriceBasketHistoryStore.open(plugin, loadSettings(plugin).settings().scale()));
    }

    public PriceBasketCommand(JavaPlugin plugin, PriceBasketHistoryStore historyStore) {
        this.plugin = plugin;
        this.historyStore = historyStore;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage(PriceBasketTexts.noPermission());
            return true;
        }
        try {
            for (String line : capture(plugin, historyStore).lines()) {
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
        PriceBasketSettings settings = loadSettings(plugin).settings();
        PriceBasketHistoryStore store = PriceBasketHistoryStore.open(plugin, settings.scale());
        try {
            capture(plugin, store);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("bukka snapshot: " + ex.getMessage());
        } finally {
            store.flushAndClose();
        }
    }

    public static void snapshot(JavaPlugin plugin, PriceBasketHistoryStore historyStore) {
        try {
            capture(plugin, historyStore);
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

    private static PriceBasketReport.Outcome capture(
            JavaPlugin plugin, PriceBasketHistoryStore historyStore) {
        PriceBasketSettings settings = loadSettings(plugin).settings();
        return captureStructured(settings, quotes(), historyStore, Instant.now()).outcome();
    }

    /**
     * Builds the structured basket report. History is read from and persisted through the shared
     * {@link PriceBasketHistoryStore}; a {@code null} store yields a read-only report without history.
     */
    static PriceBasketReport.StructuredReport captureStructured(
            PriceBasketSettings settings,
            PriceBasketOracle.Quotes quotes,
            PriceBasketHistoryStore historyStore,
            Instant now) {
        LocalDate today = PriceBasketDay.businessDay(now, settings.zone());
        PriceBasketOracle.Read read = PriceBasketOracle.read(quotes, settings.items());
        if (historyStore == null) {
            return PriceBasketReport.composeStructured(
                    settings, read, PriceBasketHistory.empty(), false, today);
        }
        synchronized (historyStore) {
            PriceBasketHistory.LoadedFile loaded = historyStore.current(settings.scale());
            PriceBasketReport.StructuredReport report =
                    PriceBasketReport.composeStructured(
                            settings, read, loaded.history(), loaded.writable(), today);
            if (report.outcome().save()) {
                historyStore.saveAsync(report.outcome().history(), settings.scale());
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
