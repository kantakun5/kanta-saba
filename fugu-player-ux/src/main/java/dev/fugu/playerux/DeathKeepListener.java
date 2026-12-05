package dev.fugu.playerux;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class DeathKeepListener implements Listener {
    private final JavaPlugin plugin;
    private final DeathLocationStore deaths;
    private final DeathEscrowStore escrowStore;
    private final DeathKeepGui gui;
    private final boolean enabled;

    public DeathKeepListener(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui gui) {
        this.plugin = plugin;
        this.deaths = deaths;
        this.escrowStore = escrowStore;
        this.gui = gui;
        this.enabled = plugin.getConfig().getBoolean("deathkeep-enabled", true);
    }

    /**
     * Runs at HIGHEST (after BindingCurseListener at NORMAL and VanishingCurseListener at HIGH)
     * and explicitly excludes Curse of Vanishing items from death escrow.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        var loc = player.getLocation();
        String display = DeathCoordMessages.worldDisplayName(loc.getWorld());
        String worldKey = loc.getWorld() == null ? "world" : loc.getWorld().getName();
        deaths.record(player.getUniqueId(), worldKey, display, loc.getX(), loc.getY(), loc.getZ());

        if (!enabled || event.getKeepInventory()) {
            return;
        }
        List<ItemStack> captured = new ArrayList<>();
        for (ItemStack stack : event.getDrops()) {
            if (DeathKeepPricing.isEmpty(stack) || hasVanishing(stack)) {
                continue;
            }
            captured.add(stack.clone());
        }
        event.getDrops().removeIf(stack -> !DeathKeepPricing.isEmpty(stack) && !hasVanishing(stack));
        if (captured.isEmpty()) {
            return;
        }
        DeathEscrow escrow = escrowStore.create(player, loc, captured);
        BagSoftDep.lockEscrow(captured);
        player.sendMessage(Component.text(
                "アイテム "
                        + countItems(escrow.items())
                        + " 個を escrow しました — /deathkeep で選択・買い戻し",
                NamedTextColor.GOLD));
        if (BagSoftDep.containsBag(captured)) {
            player.sendMessage(Component.text(
                    "バッグは中身ごと袋単位です。デスキープでは袋をクリックして買い戻してください",
                    NamedTextColor.AQUA));
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        deaths.last(player.getUniqueId())
                .ifPresent(
                        e -> player.sendMessage(
                                DeathCoordMessages.deathNotice(
                                        e.displayName(), e.x(), e.y(), e.z())));
        if (!enabled) {
            return;
        }
        escrowStore.openFor(player.getUniqueId()).ifPresent(escrow -> {
            PluginTasks.runLater(
                    plugin,
                    () -> {
                        if (!player.isOnline()) {
                            return;
                        }
                        gui.open(player, escrow);
                    },
                    20L);
        });
    }

    static boolean hasVanishing(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        if (stack.getEnchantmentLevel(Enchantment.VANISHING_CURSE) > 0) {
            return true;
        }
        return DeathKeepPricing.hasTrueEnchant(stack, "vanishing_curse");
    }

    static boolean hasVanishing(int vanillaVanishingLevel, PersistentDataContainerView pdc) {
        if (vanillaVanishingLevel > 0) {
            return true;
        }
        return DeathKeepPricing.hasTrueEnchant(pdc, "vanishing_curse");
    }

    private static int countItems(List<ItemStack> items) {
        int n = 0;
        for (ItemStack stack : items) {
            if (!DeathKeepPricing.isEmpty(stack)) {
                n++;
            }
        }
        return n;
    }
}
