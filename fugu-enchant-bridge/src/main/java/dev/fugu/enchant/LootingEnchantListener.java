package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Looting from main × off on mob deaths only. Player inventory must never be multiplied — vanilla
 * Looting does not apply to PvP either.
 *
 * <p>B-248 / B222-D014: extras are generated independently by {@link LootingNativeLootPolicy}
 * (six design conditions, closed native-material table). {@code event.getDrops()} is never read
 * as a copy source, cleared, or rebuilt — vanilla drops/XP stay untouched, and loot the mob
 * picked up from the ground can never be duplicated.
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
        // Never multiply a player's inventory / death drops (killer pre-gate kept).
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
        if (rolls <= 0) {
            return;
        }
        LivingEntity entity = event.getEntity();
        LootingNativeLootPolicy.Snapshot snapshot = LootingNativeLootPolicy.fromEntity(entity);
        LootingNativeLootPolicy.Result result =
                LootingNativeLootPolicy.resolve(
                        snapshot,
                        config.lootingAllowedWorlds(),
                        rolls,
                        () -> ThreadLocalRandom.current().nextDouble());
        if (result.items().isEmpty() && result.addedXp() <= 0) {
            // Any of the six conditions failed: vanilla drops and XP are preserved as-is.
            return;
        }
        // Append only: existing (vanilla) drops are never cloned, removed, or multiplied.
        List<ItemStack> generated = new ArrayList<>();
        for (LootingNativeLootPolicy.DropAmount drop : result.items()) {
            int maxStack = Math.max(1, new ItemStack(drop.material()).getMaxStackSize());
            for (int chunk : packStackAmounts(drop.amount(), maxStack)) {
                generated.add(new ItemStack(drop.material(), chunk));
            }
        }
        event.getDrops().addAll(generated);
        event.setDroppedExp(event.getDroppedExp() + result.addedXp());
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
