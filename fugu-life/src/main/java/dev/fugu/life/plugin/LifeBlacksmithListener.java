package dev.fugu.life.plugin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import dev.fugu.life.activity.LifeBlacksmithRules;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Blacksmith activity capture (B-245b Slice 3): survival equipment/tool
 * crafts are forwarded to {@link LifeCompanionUiService#recordCraftingActivity}
 * on the DB executor — the main thread only captures immutable values and
 * submits, so queue saturation or a recording failure never blocks or crashes
 * the tick. Only the craft result decides rewardability
 * ({@link LifeBlacksmithRules#actionKeyFor}): metal-block conversions,
 * ingredients and other non-equipment results are excluded naturally.
 * Shift-click batches credit the craftable count derived from the crafting
 * matrix plus the free storage capacity for the result, capped at 16 per
 * event by the rules. Handler is MONITOR/ignoreCancelled=false and never
 * cancels or alters the craft: cancelled shift-clicks (the coexistence
 * path where another HIGHEST-priority handler cancels the vanilla craft
 * and performs its own shift craft) are instead credited by the measured
 * inventory delta two ticks later, capped at 16; other cancellations earn
 * nothing.
 */
public final class LifeBlacksmithListener implements Listener {

    private final JavaPlugin plugin;
    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;
    private final Logger logger;

    public LifeBlacksmithListener(JavaPlugin plugin, LifeCompanionUiService service,
                                  LifePluginRuntime runtime, Logger logger) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.service = Objects.requireNonNull(service, "service");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.logger = logger != null ? logger : Logger.getLogger(LifeBlacksmithListener.class.getName());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onCraft(CraftItemEvent event) {
        try {
            if (!(event.getWhoClicked() instanceof Player player)
                    || player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            ItemStack result = event.getInventory().getResult();
            if (result == null || result.getType() == null || result.getType().isAir()) {
                return;
            }
            String resultName = result.getType().name();
            if (LifeBlacksmithRules.actionKeyFor(resultName) == null) {
                return;
            }
            UUID playerId = player.getUniqueId();
            String worldId = player.getWorld().getUID().toString();
            if (event.isCancelled()) {
                if (!event.isShiftClick()) {
                    return;
                }
                Material resultType = result.getType();
                int baseline = countResultInStorage(player.getInventory().getStorageContents(), resultType);
                try {
                    plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                        try {
                            Player current = plugin.getServer().getPlayer(playerId);
                            if (current == null || !current.isOnline()) {
                                return;
                            }
                            int after = countResultInStorage(
                                    current.getInventory().getStorageContents(), resultType);
                            int delta = after - baseline;
                            if (delta > 0) {
                                int count = Math.min(delta, 16);
                                submitCrafting(playerId, resultName, worldId, count);
                            }
                        } catch (RuntimeException ex) {
                            logger.log(Level.FINE, "life crafting cancelled shift handling skipped", ex);
                        }
                    }, 2L);
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "life crafting cancelled shift scheduling failed", ex);
                }
                return;
            }
            int count;
            if (event.isShiftClick()) {
                ItemStack[] matrix = event.getInventory().getMatrix();
                List<Integer> amounts = new ArrayList<>();
                if (matrix != null) {
                    for (ItemStack stack : matrix) {
                        if (stack != null && stack.getType() != null && !stack.getType().isAir()
                                && stack.getAmount() > 0) {
                            amounts.add(stack.getAmount());
                        }
                    }
                }
                int[] matrixAmounts = new int[amounts.size()];
                for (int i = 0; i < amounts.size(); i++) {
                    matrixAmounts[i] = amounts.get(i).intValue();
                }
                int freeCapacityItems = freeCapacityItems(player, result);
                count = LifeBlacksmithRules.shiftCraftCount(matrixAmounts, result.getAmount(), freeCapacityItems);
            } else {
                count = LifeBlacksmithRules.normalCraftCount(result.getAmount());
            }
            if (count <= 0) {
                return;
            }
            submitCrafting(playerId, resultName, worldId, count);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life crafting handling skipped", ex);
        }
    }

    /**
     * Total number of result items the player's storage can still hold:
     * each empty/air slot contributes a full stack, each same-material
     * stack contributes its remaining headroom, everything else nothing.
     */
    private static int freeCapacityItems(Player player, ItemStack result) {
        int maxStack = result.getType().getMaxStackSize();
        int capacity = 0;
        ItemStack[] storage = player.getInventory().getStorageContents();
        if (storage == null) {
            return 0;
        }
        for (ItemStack stack : storage) {
            if (stack == null || stack.getType() == null || stack.getType().isAir()) {
                capacity += maxStack;
            } else if (stack.getType() == result.getType()) {
                capacity += Math.max(0, maxStack - stack.getAmount());
            }
        }
        return capacity;
    }

    /** Total amount of {@code resultType} held across the given storage slots. */
    private static int countResultInStorage(ItemStack[] storageContents, Material resultType) {
        int total = 0;
        if (storageContents == null) {
            return 0;
        }
        for (ItemStack stack : storageContents) {
            if (stack != null && stack.getType() == resultType && stack.getAmount() > 0) {
                total += stack.getAmount();
            }
        }
        return total;
    }

    private void submitCrafting(UUID playerId, String resultName, String worldId, int count) {
        Instant completedAt = Instant.now();
        boolean accepted;
        try {
            accepted = runtime.submitDbTask(() -> {
                try {
                    service.recordCraftingActivity(playerId, resultName, worldId, count, completedAt);
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, "life crafting activity recording skipped", ex);
                }
            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life crafting activity submit failed", ex);
            return;
        }
        if (!accepted) {
            logger.log(Level.FINE, "life crafting activity dropped (db queue saturated)");
        }
    }
}
