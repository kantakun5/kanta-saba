package dev.fugu.rpg.catchup;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Allay;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EvokerFangs;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Applies the catch-up bonus. Hunt-tagged mobs are skipped so hunt rewards stay on their own table. */
public final class CatchUpListener implements Listener {
    static final NamespacedKey PICKED_UP_KEY = new NamespacedKey("fugurpg", "catchup_picked_up");

    private static final Set<String> ALLOWED_MOB_DROPS =
            Set.of(
                    "ROTTEN_FLESH",
                    "BONE",
                    "ARROW",
                    "STRING",
                    "SPIDER_EYE",
                    "GUNPOWDER",
                    "ENDER_PEARL",
                    "BLAZE_ROD",
                    "GHAST_TEAR",
                    "MAGMA_CREAM",
                    "SLIME_BALL",
                    "PHANTOM_MEMBRANE",
                    "PRISMARINE_SHARD",
                    "PRISMARINE_CRYSTALS",
                    "BREEZE_ROD",
                    "LEATHER",
                    "BEEF",
                    "PORKCHOP",
                    "CHICKEN",
                    "MUTTON",
                    "RABBIT",
                    "RABBIT_HIDE",
                    "RABBIT_FOOT",
                    "FEATHER",
                    "INK_SAC",
                    "GLOW_INK_SAC",
                    "GOLD_NUGGET",
                    "COAL",
                    "BONE_MEAL",
                    "WHITE_WOOL");

    private final CatchUpBonus bonus;

    public CatchUpListener(CatchUpBonus bonus) {
        this.bonus = bonus;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        long now = bonus.now();
        bonus.markActive(player.getUniqueId(), now);
        CatchUpBonus.Snapshot snap = bonus.snapshot(player.getUniqueId(), now);
        if (snap.enabled && CatchUpTexts.showJoin(snap.fraction)) {
            player.sendMessage(CatchUpTexts.join(snap.fraction));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        bonus.clearActive(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() == null) {
            return;
        }
        if (event.getFrom().getWorld() != event.getTo().getWorld()) {
            bonus.markActive(event.getPlayer().getUniqueId(), bonus.now());
            return;
        }
        if (!bonus.countsAsMove(
                event.getTo().getX() - event.getFrom().getX(),
                event.getTo().getY() - event.getFrom().getY(),
                event.getTo().getZ() - event.getFrom().getZ())) {
            return;
        }
        bonus.markActive(event.getPlayer().getUniqueId(), bonus.now());
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwing(PlayerAnimationEvent event) {
        if (event.getAnimationType() != PlayerAnimationType.ARM_SWING) {
            return;
        }
        bonus.markActive(event.getPlayer().getUniqueId(), bonus.now());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        bonus.markActive(event.getPlayer().getUniqueId(), bonus.now());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHurt(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player player) || !mobSource(event.getDamager())) {
            return;
        }
        double damage = event.getDamage();
        double next = bonus.scaleMobDamage(player.getUniqueId(), damage, bonus.now());
        if (next < damage) {
            event.setDamage(next);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onExp(PlayerExpChangeEvent event) {
        int amount = event.getAmount();
        if (amount <= 0) {
            return;
        }
        double roll = ThreadLocalRandom.current().nextDouble();
        int next = bonus.applyXp(event.getPlayer().getUniqueId(), amount, bonus.now(), roll);
        if (next != amount) {
            event.setAmount(next);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityPickup(EntityPickupItemEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity instanceof Player || entity instanceof ArmorStand) {
            return;
        }
        markPickedUp(entity.getPersistentDataContainer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (entity instanceof Player || entity instanceof ArmorStand || huntTagged(entity)) {
            return;
        }
        Player killer = killerOf(entity);
        if (killer == null) {
            return;
        }
        long now = bonus.now();
        List<ItemStack> drops = event.getDrops();
        int n = drops.size();
        if (n > 0 && isEligibleEntityForDrops(entity)) {
            List<ItemStack> equipped = equippedItems(entity.getEquipment());
            int[] amounts = new int[n];
            double[] rolls = new double[n];
            for (int i = 0; i < n; i++) {
                ItemStack stack = drops.get(i);
                amounts[i] = isEligibleDrop(stack, equipped) ? stack.getAmount() : 0;
                rolls[i] = ThreadLocalRandom.current().nextDouble();
            }
            int[] extras = bonus.extraCounts(killer.getUniqueId(), amounts, now, rolls);
            for (int i = 0; i < n; i++) {
                if (extras[i] <= 0 || drops.get(i) == null) {
                    continue;
                }
                addCopies(drops, drops.get(i), extras[i]);
            }
        }
        bonus.creditKill(killer.getUniqueId(), event.getDroppedExp());
    }

    static void markPickedUp(PersistentDataContainer pdc) {
        if (pdc != null) {
            pdc.set(PICKED_UP_KEY, PersistentDataType.BYTE, (byte) 1);
        }
    }

    static boolean hasPickedUpMark(PersistentDataContainer pdc) {
        if (pdc == null) {
            return false;
        }
        return pdc.has(PICKED_UP_KEY, PersistentDataType.BYTE)
                || pdc.getKeys().contains(PICKED_UP_KEY);
    }

    static boolean isEligibleEntityForDrops(LivingEntity entity) {
        if (entity == null) {
            return false;
        }
        return isEligibleEntityFlags(
                entity instanceof InventoryHolder,
                entity instanceof AbstractHorse,
                entity instanceof Allay,
                hasPickedUpMark(entity.getPersistentDataContainer()));
    }

    /**
     * Excludes inventory-carrying mobs (donkey/mule/llama/piglin/villager/allay) and any mob
     * that previously picked up an item so player-supplied items cannot be duplicated (P0-2).
     */
    static boolean isEligibleEntityFlags(
            boolean isInventoryHolder,
            boolean isAbstractHorse,
            boolean isAllay,
            boolean hasPickedUpItem) {
        return !isInventoryHolder && !isAbstractHorse && !isAllay && !hasPickedUpItem;
    }

    static boolean isAllowedMobDropMaterial(Material type) {
        return type != null && ALLOWED_MOB_DROPS.contains(type.name());
    }

    static boolean isEligibleDrop(ItemStack stack, List<ItemStack> equipped) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        if (matchesEquipment(stack, equipped)) {
            return false;
        }
        return isEligibleDropAttributes(
                stack.getType(), stack.getAmount(), stack.getMaxStackSize(), stack.hasItemMeta());
    }

    /**
     * Pure eligibility check for catch-up drop duplication (ECO-C05 / P0-2).
     * Allows only plain, stackable whitelisted vanilla mob-drop materials without ItemMeta.
     */
    static boolean isEligibleDropAttributes(
            Material type, int amount, int maxStackSize, boolean hasItemMeta) {
        if (type == null || amount <= 0 || maxStackSize <= 1 || hasItemMeta) {
            return false;
        }
        String name = type.name();
        if ("AIR".equals(name) || "CAVE_AIR".equals(name) || "VOID_AIR".equals(name)) {
            return false;
        }
        return isAllowedMobDropMaterial(type);
    }

    static boolean isEligibleDropAttributes(
            Material type,
            int amount,
            int maxStackSize,
            boolean hasItemMeta,
            boolean matchesEquipment) {
        return !matchesEquipment
                && isEligibleDropAttributes(type, amount, maxStackSize, hasItemMeta);
    }

    private static List<ItemStack> equippedItems(EntityEquipment equipment) {
        if (equipment == null) {
            return List.of();
        }
        List<ItemStack> list = new ArrayList<>(6);
        addIfPresent(list, equipment.getItemInMainHand());
        addIfPresent(list, equipment.getItemInOffHand());
        ItemStack[] armor = equipment.getArmorContents();
        if (armor != null) {
            for (ItemStack piece : armor) {
                addIfPresent(list, piece);
            }
        }
        return list;
    }

    private static void addIfPresent(List<ItemStack> list, ItemStack stack) {
        if (stack != null && !stack.getType().isAir()) {
            list.add(stack);
        }
    }

    private static boolean matchesEquipment(ItemStack stack, List<ItemStack> equipped) {
        if (equipped == null || equipped.isEmpty()) {
            return false;
        }
        for (ItemStack eq : equipped) {
            if (eq != null && !eq.getType().isAir() && stack.isSimilar(eq)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A mob, or a projectile / cloud / fang that mob fired. Players, their projectiles, armor
     * stands, and non-entity causes (fall, lava) never reach this method.
     */
    static boolean mobSource(Entity damager) {
        if (damager == null || damager instanceof Player || damager instanceof ArmorStand) {
            return false;
        }
        if (damager instanceof Projectile projectile) {
            return livingMob(projectile.getShooter());
        }
        if (damager instanceof AreaEffectCloud cloud) {
            return livingMob(cloud.getSource());
        }
        if (damager instanceof EvokerFangs fangs) {
            return livingMob(fangs.getOwner());
        }
        return damager instanceof LivingEntity;
    }

    private static boolean livingMob(Object source) {
        return source instanceof LivingEntity living
                && !(living instanceof Player)
                && !(living instanceof ArmorStand);
    }

    private static boolean huntTagged(LivingEntity entity) {
        return entity.getScoreboardTags().contains("fugu_hunt_boss")
                || entity.getScoreboardTags().contains("fugu_hunt_add")
                || entity.getScoreboardTags().contains("fugu_hunt_encounter");
    }

    private static Player killerOf(LivingEntity entity) {
        Player killer = entity.getKiller();
        if (killer != null) {
            return killer;
        }
        if (!(entity.getLastDamageCause() instanceof EntityDamageByEntityEvent by)) {
            return null;
        }
        if (by.getDamager() instanceof Player player) {
            return player;
        }
        if (by.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof Player player) {
            return player;
        }
        return null;
    }

    private static void addCopies(List<ItemStack> drops, ItemStack template, int extra) {
        int max = Math.max(1, template.getMaxStackSize());
        int left = extra;
        while (left > 0) {
            ItemStack copy = template.clone();
            int n = Math.min(max, left);
            copy.setAmount(n);
            drops.add(copy);
            left -= n;
        }
    }
}
