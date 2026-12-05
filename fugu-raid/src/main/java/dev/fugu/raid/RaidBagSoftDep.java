package dev.fugu.raid;

import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Soft-dependency bridge for FuguBags. Never directly references package-private BagGui.Holder
 * and never touches bags owned by other players.
 */
public final class RaidBagSoftDep {
    private static final String BAG_GUI_HOLDER_CLASS = "dev.fugu.bags.BagGui$Holder";

    private RaidBagSoftDep() {}

    public static boolean available() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguBags");
        return plugin != null && plugin.isEnabled();
    }

    public static boolean isBag(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !available()) {
            return false;
        }
        try {
            return Bridge.isBag(stack);
        } catch (LinkageError | RuntimeException ignored) {
            return false;
        }
    }

    public static boolean isBagGui(Inventory inventory) {
        if (inventory == null) {
            return false;
        }
        InventoryHolder holder = inventory.getHolder();
        return holder != null && BAG_GUI_HOLDER_CLASS.equals(holder.getClass().getName());
    }

    /** Normal close when entering the raid while a BagGui was already open. */
    public static void closeOpenBagOnEntry(Player player) {
        if (player == null) {
            return;
        }
        var openView = player.getOpenInventory();
        if (openView != null && isBagGui(openView.getTopInventory())) {
            player.closeInventory();
        }
    }

    /**
     * Unlocks Lock.OPEN only for bags present in this player's own 42 inventory/cursor slots.
     * Invoked inside try/finally after cancelling InventoryOpenEvent on BagGui$Holder.
     */
    public static void unlockPlayerCarriedBags(Player player) {
        if (player == null || !available()) {
            return;
        }
        try {
            ItemStack[] slots = RaidInventorySlots.snapshot42(player);
            for (ItemStack stack : slots) {
                if (stack == null || stack.getType().isAir() || !Bridge.isBag(stack)) {
                    continue;
                }
                UUID instanceId = Bridge.instanceId(stack);
                if (instanceId != null) {
                    Bridge.closeOpenView(instanceId);
                }
            }
        } catch (LinkageError | RuntimeException ignored) {
            // Safe fail-closed when FuguBags is unavailable
        }
    }

    private static final class Bridge {
        private Bridge() {}

        static boolean isBag(ItemStack stack) {
            dev.fugu.bags.BagQueryService svc =
                    Bukkit.getServicesManager().load(dev.fugu.bags.BagQueryService.class);
            return svc != null && svc.isBag(stack);
        }

        static UUID instanceId(ItemStack stack) {
            dev.fugu.bags.BagQueryService svc =
                    Bukkit.getServicesManager().load(dev.fugu.bags.BagQueryService.class);
            return svc == null ? null : svc.instanceId(stack);
        }

        static void closeOpenView(UUID instanceId) {
            dev.fugu.bags.BagQueryService svc =
                    Bukkit.getServicesManager().load(dev.fugu.bags.BagQueryService.class);
            if (svc != null) {
                svc.closeOpenView(instanceId);
            }
        }
    }
}
