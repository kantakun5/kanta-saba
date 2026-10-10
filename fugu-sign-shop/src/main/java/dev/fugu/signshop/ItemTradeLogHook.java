package dev.fugu.signshop;

import dev.fugu.api.economy.ItemTradeLogService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

final class ItemTradeLogHook {
    private ItemTradeLogHook() {}

    static void record(JavaPlugin plugin, SignTradeLogDecision.Row row) {
        try {
            ItemTradeLogService svc = Bukkit.getServicesManager().load(ItemTradeLogService.class);
            if (svc == null) {
                return;
            }
            svc.record(
                    row.targetId(),
                    ItemTradeLogService.SIGN_SHOP,
                    row.direction(),
                    row.quantity(),
                    row.amountMinor());
        } catch (LinkageError ignored) {
            return;
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("item trade log skipped: " + ex.getMessage());
        }
    }
}
