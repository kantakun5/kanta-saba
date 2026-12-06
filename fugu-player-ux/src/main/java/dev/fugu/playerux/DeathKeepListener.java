package dev.fugu.playerux;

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
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class DeathKeepListener implements Listener {
    private final JavaPlugin plugin;
    private final DeathLocationStore deaths;
    private final DeathEscrowStore escrowStore;
    private final DeathKeepGui gui;
    private final DeathKeepService keepService;
    private final DeathKeepUpgradeStore upgradeStore;
    private final boolean enabled;

    public DeathKeepListener(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui gui) {
        this(plugin, deaths, escrowStore, gui, null, null);
    }

    public DeathKeepListener(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui gui,
            DeathKeepService keepService) {
        this(plugin, deaths, escrowStore, gui, keepService, null);
    }

    public DeathKeepListener(
            JavaPlugin plugin,
            DeathLocationStore deaths,
            DeathEscrowStore escrowStore,
            DeathKeepGui gui,
            DeathKeepService keepService,
            DeathKeepUpgradeStore upgradeStore) {
        this.plugin = plugin;
        this.deaths = deaths;
        this.escrowStore = escrowStore;
        this.gui = gui;
        this.keepService = keepService;
        this.upgradeStore = upgradeStore;
        this.enabled = plugin.getConfig().getBoolean("deathkeep-enabled", true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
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
        if (captured.isEmpty()) {
            return;
        }
        long ttlMs = escrowStore.baseTtlMs();
        if (upgradeStore != null) {
            DeathKeepUpgradeProfile profile = upgradeStore.get(player.getUniqueId());
            ttlMs = upgradeStore.config().effectiveTtlMs(ttlMs, profile.ttlLevel());
        }
        // Persist escrow synchronously BEFORE removing drops; if save fails, keep vanilla drops.
        DeathEscrow escrow = escrowStore.create(player, loc, captured, ttlMs);
        if (escrow == null) {
            plugin.getLogger()
                    .warning(
                            "deathkeep escrow persist failed for "
                                    + player.getUniqueId()
                                    + " — leaving vanilla drops intact");
            return;
        }
        event.getDrops().removeIf(stack -> !DeathKeepPricing.isEmpty(stack) && !hasVanishing(stack));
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
    public void onJoin(PlayerJoinEvent event) {
        if (!enabled || keepService == null) {
            return;
        }
        keepService.resumePendingDeliveries(event.getPlayer());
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
        if (keepService != null) {
            keepService.resumePendingDeliveries(player);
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

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldSave(WorldSaveEvent event) {
        if (!enabled || keepService == null || event == null || event.getWorld() == null) {
            return;
        }
        keepService.onWorldSaved(event.getWorld().getName());
    }

    static boolean hasVanishing(ItemStack stack) {
        return stack != null && stack.getEnchantmentLevel(Enchantment.VANISHING_CURSE) > 0;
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
