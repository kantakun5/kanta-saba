package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Looting from main × off on mob deaths only. Player inventory must never be multiplied — vanilla
 * Looting does not apply to PvP either.
 */
public final class LootingEnchantListener implements Listener {
    static final int MAX_OVERFLOW_STACKS_PER_DROP = 64;

    private final EnchantBridgeConfig config;

    public LootingEnchantListener(EnchantBridgeConfig config) {
        this.config = config;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (!config.enabled()) {
            return;
        }
        // Never multiply a player's inventory / death drops.
        if (event.getEntity() instanceof Player) {
            return;
        }
        Player killer = LastPlayerDamager.resolve(event.getEntity());
        if (killer == null) {
            return;
        }

        int combined =
                EnchantHands.mainOffProduct(
                        killer, Enchantment.LOOTING, config.softCap(Enchantment.LOOTING));
        if (combined <= 0) {
            return;
        }

        ItemStack main = killer.getInventory().getItemInMainHand();
        int mainLoot =
                EnchantHands.soft(
                        EnchantLevels.level(main, Enchantment.LOOTING),
                        config.softCap(Enchantment.LOOTING));
        int bridgePower = combined;
        if (mainLoot > 0 && vanillaLootingWeapon(main)) {
            // Vanilla already rolled main-hand Looting into these drops.
            bridgePower = Math.max(0, combined - mainLoot);
        }
        if (bridgePower <= 0) {
            return;
        }

        int rolls = config.lootingRolls(bridgePower);
        event.setDroppedExp(saturatingAddExp(event.getDroppedExp(), rolls));

        List<ItemStack> overflow = new ArrayList<>();
        DoubleSupplier rng = () -> ThreadLocalRandom.current().nextDouble();
        for (ItemStack drop : event.getDrops()) {
            if (!lootingMultipliable(drop)) {
                continue;
            }
            int extras = rollExtras(rolls, rng);
            if (extras > 0) {
                applyExtrasBeyondStack(drop, extras, overflow);
            }
        }
        if (!overflow.isEmpty()) {
            event.getDrops().addAll(overflow);
        }
    }

    /** Stackable, non-enchanted mob drops only — never clone unique gear. */
    static boolean lootingMultipliable(ItemStack drop) {
        if (drop == null || drop.getType().isAir()) {
            return false;
        }
        if (drop.getMaxStackSize() <= 1) {
            return false;
        }
        return !EnchantLevels.hasAny(drop);
    }

    static int rollExtras(int rolls, DoubleSupplier rng) {
        if (rolls <= 0 || rng == null) {
            return 0;
        }
        int extras = 0;
        for (int i = 0; i < rolls; i++) {
            if (rng.getAsDouble() < 0.50) {
                extras++;
            }
        }
        return extras;
    }

    /**
     * Adds {@code extras} to {@code drop}, spilling past max stack size into {@code overflow} as
     * full additional stacks.
     */
    static void applyExtrasBeyondStack(ItemStack drop, int extras, List<ItemStack> overflow) {
        if (drop == null || extras <= 0 || overflow == null) {
            return;
        }
        int max = Math.max(1, drop.getMaxStackSize());
        long total = (long) drop.getAmount() + (long) extras;
        if (total <= max) {
            drop.setAmount((int) total);
            return;
        }
        drop.setAmount(max);
        long remaining = total - max;
        int addedStacks = 0;
        while (remaining > 0 && addedStacks < MAX_OVERFLOW_STACKS_PER_DROP) {
            int chunk = (int) Math.min(max, remaining);
            ItemStack extra = drop.clone();
            extra.setAmount(chunk);
            overflow.add(extra);
            remaining -= chunk;
            addedStacks++;
        }
    }

    static int saturatingAddExp(int baseExp, int bonusRolls) {
        long sum = (long) Math.max(0, baseExp) + (long) Math.max(0, bonusRolls);
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    private static boolean vanillaLootingWeapon(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        try {
            return Enchantment.LOOTING.canEnchantItem(stack);
        } catch (Throwable ignored) {
            String n = stack.getType().name();
            return n.contains("SWORD") || n.contains("AXE");
        }
    }
}
