package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Material;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

/**
 * Q-02 TotemReplacer (B-243a §3.1): after a totem resurrection, if the offhand is empty, move
 * exactly one totem from the first matching stack in slots {@code 0..35} (ascending) into the
 * offhand on the next tick. A stack of 1 becomes {@code null}; a larger stack loses one. The
 * inventory-internal total is re-read after the move and must be unchanged (no duplication, no
 * loss); any conflict or exception aborts and rolls the two touched slots back best-effort.
 */
public final class TotemReplacerFeature implements Listener {

    static final String TOTEM = Material.TOTEM_OF_UNDYING.name();
    static final int SCAN_FROM = 0;
    static final int SCAN_TO_INCLUSIVE = 35;

    /** First slot in {@code [0,35]} holding a totem, or {@code -1}. Pure (material names, null = empty). */
    public static int firstTotemSlot(List<String> materialNamesBySlot) {
        if (materialNamesBySlot == null) {
            return -1;
        }
        int to = Math.min(materialNamesBySlot.size() - 1, SCAN_TO_INCLUSIVE);
        for (int i = SCAN_FROM; i <= to; i++) {
            if (TOTEM.equals(materialNamesBySlot.get(i))) {
                return i;
            }
        }
        return -1;
    }

    /** Total totem count across the given stacks (null/AIR-safe slot view). */
    public static int totalTotems(List<Integer> totemAmountsBySlot) {
        int total = 0;
        if (totemAmountsBySlot != null) {
            for (Integer amount : totemAmountsBySlot) {
                if (amount != null && amount > 0) {
                    total += amount;
                }
            }
        }
        return total;
    }

    /** Remaining amount after separating one totem: {@code 1 -> 0} (slot cleared), else {@code n-1}. */
    public static int remainingAfterSplit(int amount) {
        return amount <= 1 ? 0 : amount - 1;
    }

    private final Plugin plugin;
    private final Supplier<QolConfig> configSupplier;
    private final PlayerPrefsStore prefs;
    private final LightQolPorts.Ports ports;
    private final BooleanSupplier intakeOpenSupplier;

    public TotemReplacerFeature(
            Plugin plugin, Supplier<QolConfig> configSupplier, PlayerPrefsStore prefs, LightQolPorts.Ports ports) {
        this(plugin, configSupplier, prefs, ports, () -> true);
    }

    /** Intake-supplying variant: both the resurrect hook and the next-tick replenish check it. */
    public TotemReplacerFeature(
            Plugin plugin,
            Supplier<QolConfig> configSupplier,
            PlayerPrefsStore prefs,
            LightQolPorts.Ports ports,
            BooleanSupplier intakeOpenSupplier) {
        this.plugin = plugin;
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.prefs = prefs;
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onResurrect(EntityResurrectEvent event) {
        LivingEntity entity = event.getEntity();
        if (!(entity instanceof Player player)) {
            return;
        }
        if (!LightFeatureSupport.isActive(
                configSupplier, prefs, QolConfig.Feature.Q02_TOTEM_REPLACER, player.getUniqueId(), player.getWorld().getName(), intakeOpenSupplier)) {
            return;
        }
        java.util.UUID playerId = player.getUniqueId();
        LightFeatureSupport.runNextTick(plugin, () -> replenish(playerId));
    }

    void replenish(java.util.UUID playerId) {
        Player player = org.bukkit.Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return;
        }
        // Next-tick gate re-check: config/world/pref/intake may have changed since resurrect.
        String worldName;
        try {
            worldName = player.getWorld() == null ? null : player.getWorld().getName();
        } catch (RuntimeException | LinkageError ex) {
            return;
        }
        if (!LightFeatureSupport.isActive(
                configSupplier, prefs, QolConfig.Feature.Q02_TOTEM_REPLACER, playerId, worldName, intakeOpenSupplier)) {
            return;
        }
        if (!ports.guard().inspect(playerId).isAllowed()) {
            return;
        }
        PlayerInventory inventory = player.getInventory();
        ItemStack offhand = inventory.getItemInOffHand();
        if (offhand != null && offhand.getType() != Material.AIR) {
            return;
        }
        int slot = -1;
        int totalBefore = 0;
        for (int i = SCAN_FROM; i <= SCAN_TO_INCLUSIVE; i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack != null && stack.getType() == Material.TOTEM_OF_UNDYING) {
                if (slot < 0) {
                    slot = i;
                }
                totalBefore += stack.getAmount();
            }
        }
        if (slot < 0) {
            return;
        }
        ItemStack sourceBefore = inventory.getItem(slot).clone();
        ItemStack offhandBefore = offhand == null ? null : offhand.clone();
        try {
            int remaining = remainingAfterSplit(sourceBefore.getAmount());
            if (remaining == 0) {
                inventory.setItem(slot, null);
            } else {
                ItemStack shrunk = sourceBefore.clone();
                shrunk.setAmount(remaining);
                inventory.setItem(slot, shrunk);
            }
            inventory.setItemInOffHand(new ItemStack(Material.TOTEM_OF_UNDYING, 1));
            int totalAfter = 0;
            for (int i = SCAN_FROM; i <= SCAN_TO_INCLUSIVE; i++) {
                ItemStack stack = inventory.getItem(i);
                if (stack != null && stack.getType() == Material.TOTEM_OF_UNDYING) {
                    totalAfter += stack.getAmount();
                }
            }
            ItemStack offhandAfter = inventory.getItemInOffHand();
            if (offhandAfter != null && offhandAfter.getType() == Material.TOTEM_OF_UNDYING) {
                totalAfter += offhandAfter.getAmount();
            }
            // Invariant: source lost exactly 1 and offhand gained exactly 1 -> total unchanged.
            boolean offhandOk =
                    offhandAfter != null
                            && offhandAfter.getType() == Material.TOTEM_OF_UNDYING
                            && offhandAfter.getAmount() == 1;
            if (!offhandOk || totalAfter != totalBefore) {
                rollback(inventory, slot, sourceBefore, offhandBefore);
            }
        } catch (RuntimeException ex) {
            rollback(inventory, slot, sourceBefore, offhandBefore);
        }
    }

    private static void rollback(
            PlayerInventory inventory, int slot, ItemStack sourceBefore, ItemStack offhandBefore) {
        try {
            inventory.setItem(slot, sourceBefore == null ? null : sourceBefore.clone());
            inventory.setItemInOffHand(offhandBefore == null ? null : offhandBefore.clone());
        } catch (RuntimeException ignored) {
            // Best effort only; the move itself is never retried automatically.
        }
    }
}
