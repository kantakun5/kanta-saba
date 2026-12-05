package dev.fugu.mob;

import dev.fugu.enchant.EnchantBridgeConfig;
import dev.fugu.enchant.EnchantHands;
import dev.fugu.enchant.FuguEnchantBridgePlugin;
import dev.fugu.enchant.LastPlayerDamager;
import dev.fugu.gacha.FuguGachaPlugin;
import dev.fugu.gacha.GachaTicketItems;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

final class RainbowMobDrop {
    private final JavaPlugin plugin;

    RainbowMobDrop(MobBridgeConfig config, RainbowMobHandler rainbow, JavaPlugin plugin) {
        this.plugin = plugin;
    }

    Player resolveKiller(LivingEntity mob) {
        var enchant = plugin.getServer().getPluginManager().getPlugin("FuguEnchantBridge");
        if (enchant instanceof FuguEnchantBridgePlugin && enchant.isEnabled()) {
            return LastPlayerDamager.resolve(mob);
        }
        Player killer = mob.getKiller();
        return killer != null && killer.isOnline() ? killer : null;
    }

    void deliverTickets(Player killer) {
        var gachaPlugin = plugin.getServer().getPluginManager().getPlugin("FuguGacha");
        if (!(gachaPlugin instanceof FuguGachaPlugin gacha) || !gachaPlugin.isEnabled()) {
            return;
        }

        int lootingRolls = resolveLootingRolls(killer);
        int maxExtra =
                Math.max(
                        0,
                        plugin.getConfig()
                                .getInt(
                                        "rainbow-max-extra-tickets",
                                        RainbowMobLoot.DEFAULT_MAX_EXTRA_TICKETS));
        int count =
                RainbowMobLoot.ticketCount(
                        lootingRolls, maxExtra, () -> ThreadLocalRandom.current().nextDouble());
        int remaining = count;
        while (remaining > 0) {
            int batch = Math.min(64, remaining);
            ItemStack ticket = GachaTicketItems.create(GachaTicketItems.Rarity.MORIMORI, batch);
            gacha.pullService().deliverOrPending(killer, ticket);
            remaining -= batch;
        }
        killer.sendMessage(
                "§eモブチケット§r §2かんたもりもり" + (count > 1 ? " §7×" + count : ""));
    }

    /**
     * Full Looting power (same as {@code LootingEnchantListener} — vanilla sword Looting is not
     * subtracted).
     */
    private int resolveLootingRolls(Player killer) {
        var enchantPlugin = plugin.getServer().getPluginManager().getPlugin("FuguEnchantBridge");
        if (!(enchantPlugin instanceof FuguEnchantBridgePlugin enchant) || !enchantPlugin.isEnabled()) {
            return vanillaLootingRolls(killer);
        }
        if (!enchant.bridgeConfig().enabled()) {
            return vanillaLootingRolls(killer);
        }
        EnchantBridgeConfig bridgeConfig = enchant.bridgeConfig();
        int combined =
                EnchantHands.mainOffSum(
                        killer, Enchantment.LOOTING, bridgeConfig.softCap(Enchantment.LOOTING));
        if (combined <= 0) {
            return 0;
        }
        return bridgeConfig.lootingRolls(combined);
    }

    private static int vanillaLootingRolls(Player killer) {
        ItemStack main = killer.getInventory().getItemInMainHand();
        int level = main.getEnchantmentLevel(Enchantment.LOOTING);
        return Math.max(0, level);
    }
}
