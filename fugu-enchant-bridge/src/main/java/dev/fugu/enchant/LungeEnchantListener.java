package dev.fugu.enchant;

import io.papermc.paper.event.entity.EntityLungeEvent;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Sound;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.util.Vector;

/**
 * Paper 26.2 {@link Enchantment#LUNGE} 2048LV bridge: cancels vanilla Lv255 lunge (which causes
 * extreme exhaustion and kick-level velocity) and applies config-capped horizontal impulse,
 * exhaustion, durability wear, and sound. Also supports off-hand/consumed Lunge on melee hits.
 */
public final class LungeEnchantListener implements Listener {
    static final int MELEE_LUNGE_COOLDOWN_TICKS = 10;

    private final EnchantBridgeConfig config;
    private final Map<UUID, Integer> lastLungeTick = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> lastMeleeLungeTick = new ConcurrentHashMap<>();

    public LungeEnchantListener(EnchantBridgeConfig config) {
        this.config = config;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        lastLungeTick.remove(id);
        lastMeleeLungeTick.remove(id);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityLunge(EntityLungeEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        int soft = EnchantHands.mainOffProduct(player, Enchantment.LUNGE, config.softCap(Enchantment.LUNGE));
        if (soft <= 0) {
            return;
        }
        event.setCancelled(true);
        lastLungeTick.put(player.getUniqueId(), Bukkit.getCurrentTick());
        applyBridgeLunge(player, soft, true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMeleeLunge(EntityDamageByEntityEvent event) {
        if (!config.enabled()) {
            return;
        }
        if (!(event.getDamager() instanceof Player player)) {
            return;
        }
        if (event.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) {
            return;
        }
        if (player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        UUID id = player.getUniqueId();
        if (CombatReentryGuard.isActive(id)) {
            return;
        }
        int currentTick = Bukkit.getCurrentTick();
        Integer prevLunge = lastLungeTick.get(id);
        if (prevLunge != null && prevLunge == currentTick) {
            return;
        }
        Integer prevMelee = lastMeleeLungeTick.get(id);
        if (prevMelee != null && currentTick - prevMelee < MELEE_LUNGE_COOLDOWN_TICKS) {
            return;
        }
        ItemStack main = player.getInventory().getItemInMainHand();
        if (main != null && !main.getType().isAir() && main.getEnchantmentLevel(Enchantment.LUNGE) > 0) {
            return;
        }
        int soft = EnchantHands.mainOffProduct(player, Enchantment.LUNGE, config.softCap(Enchantment.LUNGE));
        if (soft <= 0) {
            return;
        }
        if (applyBridgeLunge(player, soft, false)) {
            lastMeleeLungeTick.put(id, currentTick);
            lastLungeTick.put(id, currentTick);
        }
    }

    boolean applyBridgeLunge(Player player, int soft, boolean damageMainHand) {
        if (player == null || soft <= 0) {
            return false;
        }
        if (!meetsLungeRequirements(
                player.isInsideVehicle(),
                player.isGliding(),
                player.isInWater(),
                player.getGameMode(),
                player.getFoodLevel())) {
            return false;
        }
        double impulse = config.lungeImpulse(soft);
        if (impulse <= 0.0) {
            return false;
        }
        Vector nextVelocity =
                computeLungeVelocity(
                        player.getVelocity(),
                        player.getLocation().getDirection(),
                        impulse,
                        config.lungeImpulseCap());
        if (nextVelocity == null) {
            return false;
        }
        player.setVelocity(nextVelocity);
        if (player.getGameMode() != GameMode.CREATIVE) {
            float exhaustion = (float) config.lungeExhaustion(soft);
            if (exhaustion > 0.0f) {
                player.setExhaustion(player.getExhaustion() + exhaustion);
            }
            if (damageMainHand) {
                ItemStack main = player.getInventory().getItemInMainHand();
                if (main != null
                        && !main.getType().isAir()
                        && main.getItemMeta() instanceof Damageable) {
                    player.damageItemStack(EquipmentSlot.HAND, 1);
                }
            }
        }
        player.getWorld().playSound(player.getLocation(), lungeSoundForLevel(soft), 1.0f, 1.0f);
        return true;
    }

    static boolean meetsLungeRequirements(
            boolean insideVehicle,
            boolean gliding,
            boolean inWater,
            GameMode gameMode,
            int foodLevel) {
        return !insideVehicle
                && !gliding
                && !inWater
                && gameMode != GameMode.SPECTATOR
                && (gameMode == GameMode.CREATIVE || foodLevel >= 7);
    }

    static Vector computeLungeVelocity(
            Vector currentVelocity, Vector lookDirection, double impulse, double impulseCap) {
        if (lookDirection == null || impulse <= 0.0) {
            return null;
        }
        Vector dir = lookDirection.clone().setY(0.0);
        if (dir.lengthSquared() < 1.0e-6) {
            return null;
        }
        dir.normalize();
        Vector next = currentVelocity == null ? new Vector() : currentVelocity.clone();
        next.add(dir.multiply(impulse));
        if (impulseCap > 0.0) {
            double cap = Math.max(impulse, impulseCap);
            double horizSq = next.getX() * next.getX() + next.getZ() * next.getZ();
            if (horizSq > cap * cap) {
                double scale = cap / Math.sqrt(horizSq);
                next.setX(next.getX() * scale);
                next.setZ(next.getZ() * scale);
            }
        }
        return next;
    }

    static int lungeSoundTier(int soft) {
        if (soft >= 3) {
            return 3;
        }
        if (soft == 2) {
            return 2;
        }
        return 1;
    }

    static Sound lungeSoundForLevel(int soft) {
        return switch (lungeSoundTier(soft)) {
            case 3 -> Sound.ITEM_SPEAR_LUNGE_3;
            case 2 -> Sound.ITEM_SPEAR_LUNGE_2;
            default -> Sound.ITEM_SPEAR_LUNGE_1;
        };
    }
}
