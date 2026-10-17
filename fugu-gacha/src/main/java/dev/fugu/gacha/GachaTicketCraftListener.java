package dev.fugu.gacha;

import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.plugin.java.JavaPlugin;

/** Workbench: 9 same tickets → 1 up; 1 ticket alone → 9 down. */
public final class GachaTicketCraftListener implements Listener {
    private final JavaPlugin plugin;
    private final NamespacedKey upgradeKey;
    private final NamespacedKey downgradeKey;

    public GachaTicketCraftListener(JavaPlugin plugin, NamespacedKey upgradeKey, NamespacedKey downgradeKey) {
        this.plugin = plugin;
        this.upgradeKey = upgradeKey;
        this.downgradeKey = downgradeKey;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPrepare(PrepareItemCraftEvent event) {
        Recipe recipe = event.getRecipe();
        if (isUpgrade(recipe)) {
            prepareUpgrade(event);
        } else if (isDowngrade(recipe)) {
            prepareDowngrade(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        Recipe recipe = event.getRecipe();
        if (isUpgrade(recipe)) {
            craftUpgrade(event);
        } else if (isDowngrade(recipe)) {
            craftDowngrade(event);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        event.getPlayer().discoverRecipe(upgradeKey);
        event.getPlayer().discoverRecipe(downgradeKey);
    }

    private void prepareUpgrade(PrepareItemCraftEvent event) {
        Optional<GachaTicketItems.Rarity> next =
                GachaTicketUpgrade.resultFromMatrix(event.getInventory().getMatrix());
        if (next.isEmpty()) {
            event.getInventory().setResult(null);
            return;
        }
        event.getInventory().setResult(GachaTicketItems.create(next.get(), 1));
    }

    private void prepareDowngrade(PrepareItemCraftEvent event) {
        Optional<GachaTicketItems.Rarity> lower =
                GachaTicketUpgrade.downgradeFromMatrix(event.getInventory().getMatrix());
        if (lower.isEmpty()) {
            event.getInventory().setResult(null);
            return;
        }
        event.getInventory().setResult(GachaTicketItems.create(lower.get(), GachaTicketUpgrade.INPUT_COUNT));
    }

    private void craftUpgrade(CraftItemEvent event) {
        Optional<GachaTicketItems.Rarity> next =
                GachaTicketUpgrade.resultFromMatrix(event.getInventory().getMatrix());
        if (next.isEmpty()) {
            event.setCancelled(true);
            event.getInventory().setResult(null);
            return;
        }
        event.getInventory().setResult(GachaTicketItems.create(next.get(), 1));
        if (event.getWhoClicked() instanceof Player player) {
            player.sendMessage("§aクラフト: §r" + next.get().rarityLabel() + "§a チケット ×1");
            GachaFx.ticketAcquired(player, next.get(), plugin);
            LifeNotes.ticket(player.getUniqueId(), player.getName(), next.get());
        }
    }

    private void craftDowngrade(CraftItemEvent event) {
        Optional<GachaTicketItems.Rarity> lower =
                GachaTicketUpgrade.downgradeFromMatrix(event.getInventory().getMatrix());
        if (lower.isEmpty()) {
            event.setCancelled(true);
            event.getInventory().setResult(null);
            return;
        }
        event.getInventory().setResult(GachaTicketItems.create(lower.get(), GachaTicketUpgrade.INPUT_COUNT));
        if (event.getWhoClicked() instanceof Player player) {
            player.sendMessage(
                    "§a分解: §r" + lower.get().rarityLabel() + "§a チケット ×" + GachaTicketUpgrade.INPUT_COUNT);
            LifeNotes.ticket(player.getUniqueId(), player.getName(), lower.get());
        }
    }

    private boolean isUpgrade(Recipe recipe) {
        return recipe instanceof ShapedRecipe shaped && upgradeKey.equals(shaped.getKey());
    }

    private boolean isDowngrade(Recipe recipe) {
        return recipe instanceof ShapedRecipe shaped && downgradeKey.equals(shaped.getKey());
    }

    public static NamespacedKey registerUpgradeRecipe(JavaPlugin plugin) {
        NamespacedKey key = new NamespacedKey(plugin, "gacha_ticket_upgrade");
        ShapedRecipe recipe = new ShapedRecipe(key, new ItemStack(Material.PAPER));
        recipe.shape("AAA", "AAA", "AAA");
        recipe.setIngredient('A', Material.PAPER);
        plugin.getServer().addRecipe(recipe);
        return key;
    }

    public static NamespacedKey registerDowngradeRecipe(JavaPlugin plugin) {
        NamespacedKey key = new NamespacedKey(plugin, "gacha_ticket_downgrade");
        ShapedRecipe recipe = new ShapedRecipe(key, new ItemStack(Material.PAPER, GachaTicketUpgrade.INPUT_COUNT));
        recipe.shape("   ", " A ", "   ");
        recipe.setIngredient('A', Material.PAPER);
        plugin.getServer().addRecipe(recipe);
        return key;
    }
}
