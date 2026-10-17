package dev.fugu.minion;

import dev.fugu.api.economy.ItemTradeLogService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** Records a paid minion sale on the same log the price adjuster reads. */
final class MinionTradeLog {
    private MinionTradeLog() {}

    static void record(JavaPlugin plugin, String targetId, int quantity, long amountMinor) {
        try {
            ItemTradeLogService svc = Bukkit.getServicesManager().load(ItemTradeLogService.class);
            if (svc == null) {
                return;
            }
            svc.record(targetId, ItemTradeLogService.MINION, ItemTradeLogService.SELL, quantity, amountMinor);
        } catch (LinkageError ignored) {
            return;
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("minion trade log skipped: " + ex.getMessage());
        }
    }
}
