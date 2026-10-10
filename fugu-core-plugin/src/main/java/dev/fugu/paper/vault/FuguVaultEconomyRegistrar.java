package dev.fugu.paper.vault;

import dev.fugu.contracts.control.ControlContext;
import dev.fugu.vault.VaultBridgeEconomy;
import java.util.function.Supplier;
import java.util.logging.Logger;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** Registers {@link FuguVaultEconomy} with Bukkit ServicesManager when Vault is present. */
public final class FuguVaultEconomyRegistrar {
    private FuguVaultEconomyRegistrar() {}

    public static FuguVaultEconomy register(
            JavaPlugin plugin,
            VaultBridgeEconomy bridge,
            Supplier<ControlContext> controlContext,
            int fractionalDigits,
            String currencyId) {
        if (Bukkit.getPluginManager().getPlugin("Vault") == null
                && Bukkit.getPluginManager().getPlugin("VaultUnlocked") == null) {
            plugin.getLogger().warning("Vault not present — skipped Economy registration");
            return null;
        }
        Logger logger = plugin.getLogger();
        FuguVaultEconomy economy =
                new FuguVaultEconomy(
                        bridge, controlContext, fractionalDigits, currencyId, currencyId, logger);
        Bukkit.getServicesManager()
                .register(Economy.class, economy, plugin, ServicePriority.Highest);
        logger.info("Registered FuguCore as Vault Economy provider (priority=Highest, sync writes fail-closed)");
        return economy;
    }

    public static void unregister(JavaPlugin plugin, FuguVaultEconomy economy) {
        if (economy != null) {
            economy.setEnabled(false);
            Bukkit.getServicesManager().unregister(Economy.class, economy);
            plugin.getLogger().info("Unregistered FuguCore Vault Economy provider");
        }
    }
}
