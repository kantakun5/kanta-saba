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

        int softCap = config.softCap(Enchantment.LOOTING);
        int combined = EnchantHands.mainOffProduct(killer, Enchantment.LOOTING, softCap);
        if (combined <= 0) {
            return;
        }

        ItemStack main = killer.getInventory().getItemInMainHand();
        int vanillaMain =
                (main == null || main.getType().isAir())
                        ? 0
                        : EnchantHands.soft(
                                main.getEnchantmentLevel(Enchantment.LOOTING), softCap);
        int bridgePower = bridgeLootingPower(combined, vanillaMain, vanillaLootingWeapon(main));
        if (bridgePower <= 0) {
            return;
        }

        int rolls = config.lootingRolls(bridgePower);
        event.setDroppedExp(event.getDroppedExp() + rolls);

        List<ItemStack> drops = event.getDrops();
        if (drops.isEmpty()) {
            return;
        }
        DoubleSupplier rng = () -> ThreadLocalRandom.current().nextDouble();
        List<ItemStack> preserved = new ArrayList<>();
        List<DropGroup> groups = new ArrayList<>();
        for (ItemStack drop : drops) {
            if (!lootingMultipliable(drop)) {
                if (drop != null && !drop.getType().isAir()) {
                    preserved.add(drop);
                }
                continue;
            }
            if (drop.getAmount() <= 0) {
                continue;
            }
            DropGroup existing = null;
            for (DropGroup group : groups) {
                if (group.template.isSimilar(drop)) {
                    existing = group;
                    break;
                }
            }
            if (existing == null) {
                ItemStack template = drop.clone();
                template.setAmount(1);
                groups.add(new DropGroup(template, drop.getAmount()));
            } else {
                existing.amount += drop.getAmount();
            }
        }
        if (groups.isEmpty()) {
            return;
        }
        drops.clear();
        drops.addAll(preserved);
        for (DropGroup group : groups) {
            int extras = rollExtras(rolls, rng);
            long total = group.amount + (long) extras;
            for (int chunk : packStackAmounts(total, group.template.getMaxStackSize())) {
                ItemStack stack = group.template.clone();
                stack.setAmount(chunk);
                drops.add(stack);
            }
        }
    }

    private static final class DropGroup {
        final ItemStack template;
        long amount;

        DropGroup(ItemStack template, long amount) {
            this.template = template;
            this.amount = amount;
        }
    }

    static int bridgeLootingPower(
            int combinedSoft, int vanillaMainSoft, boolean vanillaLootingWeapon) {
        int combined = Math.max(0, combinedSoft);
        if (!vanillaLootingWeapon || vanillaMainSoft <= 0) {
            return combined;
        }
        return Math.max(0, combined - vanillaMainSoft);
    }

    static List<Integer> packStackAmounts(long total, int maxStackSize) {
        if (total <= 0L) {
            return List.of();
        }
        int max = Math.max(1, maxStackSize);
        List<Integer> chunks = new ArrayList<>();
        long remaining = total;
        while (remaining > 0L) {
            int chunk = (int) Math.min(max, remaining);
            chunks.add(chunk);
            remaining -= chunk;
        }
        return chunks;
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
        while (remaining > 0) {
            int chunk = (int) Math.min(max, remaining);
            ItemStack extra = drop.clone();
            extra.setAmount(chunk);
            overflow.add(extra);
            remaining -= chunk;
        }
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
