package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Q-04 AutoTool (B-243a §3.1): when block breaking starts, switch the held hotbar slot
 * ({@code 0..8}) to the tool with the highest {@code block.getDestroySpeed(item)}
 * (Paper 26.2 name for the item-vs-block break speed; {@code getBreakSpeed} now takes a Player).
 *
 * <p>Protection rule: if the current main-hand item carries {@code SILK_TOUCH} or {@code FORTUNE}
 * and is appropriate for the block ({@code getBreakSpeed > 1.0f}), never switch away from it.
 * Only the held slot changes; unknown/broken states are a no-op (no retry).
 */
public final class AutoToolFeature implements Listener {

    /**
     * Index (into the speed array, normally hotbar {@code 0..8}) of the maximum finite speed;
     * ties keep the lowest index. {@code -1} when the array is null/empty or no finite positive
     * speed exists.
     */
    public static int chooseBestSlot(float[] breakSpeeds) {
        if (breakSpeeds == null || breakSpeeds.length == 0) {
            return -1;
        }
        int best = -1;
        float bestSpeed = 0.0f;
        for (int i = 0; i < breakSpeeds.length; i++) {
            float speed = breakSpeeds[i];
            if (!Float.isFinite(speed) || speed <= bestSpeed) {
                continue;
            }
            bestSpeed = speed;
            best = i;
        }
        return best;
    }

    /** True when the current hand must be protected from switching (Silk Touch / Fortune, speed &gt; 1). */
    public static boolean isProtectedHand(boolean hasSilkTouch, boolean hasFortune, float currentBreakSpeed) {
        return (hasSilkTouch || hasFortune) && Float.isFinite(currentBreakSpeed) && currentBreakSpeed > 1.0f;
    }

    private final Supplier<QolConfig> configSupplier;
    private final PlayerPrefsStore prefs;
    private final LightQolPorts.Ports ports;
    private final BooleanSupplier intakeOpenSupplier;

    public AutoToolFeature(
            Supplier<QolConfig> configSupplier, PlayerPrefsStore prefs, LightQolPorts.Ports ports) {
        this(configSupplier, prefs, ports, () -> true);
    }

    /** Intake-supplying variant: slot switching requires an open intake. */
    public AutoToolFeature(
            Supplier<QolConfig> configSupplier,
            PlayerPrefsStore prefs,
            LightQolPorts.Ports ports,
            BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.prefs = prefs;
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockDamage(BlockDamageEvent event) {
        Player player = event.getPlayer();
        if (!LightFeatureSupport.isActive(
                configSupplier, prefs, QolConfig.Feature.Q04_AUTO_TOOL, player.getUniqueId(), player.getWorld().getName(), intakeOpenSupplier)) {
            return;
        }
        if (!ports.guard().inspect(player.getUniqueId()).isAllowed()) {
            return;
        }
        Block block = event.getBlock();
        PlayerInventory inventory = player.getInventory();
        ItemStack current = null;
        try {
            current = inventory.getItemInMainHand();
        } catch (RuntimeException ignored) {
            return;
        }
        float[] speeds = new float[9];
        for (int i = 0; i < 9; i++) {
            speeds[i] = breakSpeed(block, inventory.getItem(i));
        }
        int currentSlot = inventory.getHeldItemSlot();
        boolean silk = hasEnchant(current, Enchantment.SILK_TOUCH);
        boolean fortune = hasEnchant(current, Enchantment.FORTUNE);
        float currentSpeed = currentSlot >= 0 && currentSlot < speeds.length ? speeds[currentSlot] : 0.0f;
        if (isProtectedHand(silk, fortune, currentSpeed)) {
            return;
        }
        int best = chooseBestSlot(speeds);
        if (best < 0 || best == currentSlot || speeds[best] <= currentSpeed) {
            return;
        }
        try {
            inventory.setHeldItemSlot(best);
        } catch (RuntimeException ignored) {
            // Slot switch is best-effort and never retried.
        }
    }

    private static float breakSpeed(Block block, ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return 0.0f;
        }
        try {
            float speed = block.getDestroySpeed(item);
            return Float.isFinite(speed) ? speed : 0.0f;
        } catch (RuntimeException ex) {
            return 0.0f;
        }
    }

    private static boolean hasEnchant(ItemStack item, Enchantment enchantment) {
        if (item == null || item.getType() == Material.AIR || enchantment == null) {
            return false;
        }
        try {
            return item.getItemMeta() != null && item.getItemMeta().hasEnchant(enchantment);
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
