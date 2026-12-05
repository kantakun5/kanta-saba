package dev.fugu.mob;

import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.Drowned;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Pillager;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Rolls a subset of natural hostiles into glowing, named, enchanted "crazy" mobs. */
public final class CrazyMobSpawnListener implements Listener {
    static final String TAG = "fugu_crazy_mob";
    static final int VANILLA_ENCHANT_CAP = 255;
    static final int MAX_HELMET_UNBREAKING = 20;
    static final int MAX_ARMOR_PROTECTION = 20;

    private final MobBridgeConfig config;
    private final NamespacedKey crazyKey;

    public CrazyMobSpawnListener(MobBridgeConfig config, JavaPlugin plugin) {
        this.config = config;
        this.crazyKey = new NamespacedKey(plugin, "crazy_mob");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        if (!config.enabled()) {
            return;
        }
        // Pack spawner applies crazy directly on CUSTOM spawns.
        if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.CUSTOM) {
            return;
        }
        if (!(event.getEntity() instanceof Monster monster)) {
            return;
        }
        if (!MobSpawnFilters.eligibleMonster(
                event, monster, crazyKey, TAG, config.skipScoreboardTags())) {
            return;
        }
        if (monster.getScoreboardTags().contains(RainbowMobHandler.TAG)) {
            return;
        }
        if (ThreadLocalRandom.current().nextDouble() >= config.chance()) {
            return;
        }
        applyCrazy(monster);
    }

    public void applyCrazy(LivingEntity mob) {
        mob.getPersistentDataContainer().set(crazyKey, PersistentDataType.BYTE, (byte) 1);
        mob.addScoreboardTag(TAG);
        if (config.glow()) {
            mob.setGlowing(true);
        }
        mob.customName(
                Component.text("イカれ", NamedTextColor.RED, TextDecoration.BOLD)
                        .append(Component.text(" ", NamedTextColor.DARK_RED))
                        .append(
                                Component.translatable(mob.getType().translationKey())
                                        .color(NamedTextColor.GOLD)
                                        .decorate(TextDecoration.BOLD)));
        mob.setCustomNameVisible(config.nameVisible());

        EntityEquipment eq = mob.getEquipment();
        if (eq == null) {
            return;
        }

        int day = ServerDayAccess.cappedDay();
        int pctPerDay = ServerDayAccess.percentPerDay();

        ItemStack weapon = rollWeapon(mob, day, pctPerDay);
        eq.setItemInMainHand(weapon);
        eq.setHelmet(glowHelmet(day, pctPerDay));
        eq.setChestplate(dyedLeather(Material.LEATHER_CHESTPLATE, day, pctPerDay));
        eq.setLeggings(dyedLeather(Material.LEATHER_LEGGINGS, day, pctPerDay));
        eq.setBoots(dyedLeather(Material.LEATHER_BOOTS, day, pctPerDay));

        float drop = config.dropEquipment() ? 0.05f : 0.0f;
        eq.setItemInMainHandDropChance(drop);
        eq.setHelmetDropChance(drop);
        eq.setChestplateDropChance(drop);
        eq.setLeggingsDropChance(drop);
        eq.setBootsDropChance(drop);
        eq.setItemInOffHandDropChance(0.0f);

        try {
            eq.setDropChance(EquipmentSlot.HAND, drop);
            eq.setDropChance(EquipmentSlot.HEAD, drop);
            eq.setDropChance(EquipmentSlot.CHEST, drop);
            eq.setDropChance(EquipmentSlot.LEGS, drop);
            eq.setDropChance(EquipmentSlot.FEET, drop);
        } catch (NoSuchMethodError | UnsupportedOperationException ignored) {
            // Older API already covered above.
        }
    }

    private ItemStack rollWeapon(LivingEntity mob, int day, int pctPerDay) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        int base = rng.nextInt(config.enchantLevelMin(), config.enchantLevelMax() + 1);
        int level = ServerDayAccess.scaleEnchant(base, day, pctPerDay);

        if (mob instanceof Pillager) {
            ItemStack crossbow = new ItemStack(Material.CROSSBOW);
            enchant(crossbow, Enchantment.QUICK_CHARGE, Math.min(5, 1 + level / 5));
            enchant(crossbow, Enchantment.PIERCING, Math.min(20, level / 2));
            enchant(crossbow, Enchantment.MULTISHOT, 1);
            enchant(crossbow, Enchantment.UNBREAKING, Math.min(20, level));
            nameGear(crossbow, "イカれクロスボウ");
            return crossbow;
        }
        if (mob instanceof AbstractSkeleton && !(mob instanceof WitherSkeleton)) {
            ItemStack bow = new ItemStack(Material.BOW);
            enchant(bow, Enchantment.POWER, Math.min(20, level));
            enchant(bow, Enchantment.PUNCH, Math.min(10, 1 + level / 5));
            enchant(bow, Enchantment.FLAME, 1);
            enchant(bow, Enchantment.UNBREAKING, Math.min(20, level));
            nameGear(bow, "イカれ弓");
            return bow;
        }
        if (mob instanceof Drowned && rng.nextBoolean()) {
            ItemStack trident = new ItemStack(Material.TRIDENT);
            enchant(trident, Enchantment.IMPALING, Math.min(20, level));
            enchant(trident, Enchantment.LOYALTY, Math.min(5, 1 + level / 8));
            enchant(trident, Enchantment.CHANNELING, 1);
            nameGear(trident, "イカれトライデント");
            return trident;
        }

        Material blade =
                level >= 18
                        ? Material.NETHERITE_SWORD
                        : level >= 12 ? Material.DIAMOND_SWORD : Material.IRON_SWORD;
        ItemStack sword = new ItemStack(blade);
        enchant(sword, Enchantment.SHARPNESS, Math.min(30, level));
        if (rng.nextBoolean()) {
            enchant(sword, Enchantment.FIRE_ASPECT, Math.min(10, 1 + level / 5));
        }
        if (rng.nextBoolean()) {
            enchant(sword, Enchantment.KNOCKBACK, Math.min(10, 1 + level / 6));
        }
        enchant(sword, Enchantment.UNBREAKING, Math.min(20, level));
        nameGear(sword, "イカれ剣");
        return sword;
    }

    private static ItemStack glowHelmet(int day, int pctPerDay) {
        ItemStack helm = new ItemStack(Material.GOLDEN_HELMET);
        enchant(helm, Enchantment.UNBREAKING, helmetUnbreakingLevel(day, pctPerDay));
        enchant(helm, Enchantment.PROTECTION, helmetProtectionLevel(day, pctPerDay));
        nameGear(helm, "イカれ冠");
        return helm;
    }

    private static ItemStack dyedLeather(Material material, int day, int pctPerDay) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof LeatherArmorMeta leather) {
            leather.setColor(Color.fromRGB(255, 32, 160));
            leather.displayName(
                    Component.text("イカれ防具", NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD));
            stack.setItemMeta(leather);
        }
        enchant(stack, Enchantment.PROTECTION, leatherProtectionLevel(day, pctPerDay));
        return stack;
    }

    static int helmetUnbreakingLevel(int day, int pctPerDay) {
        return cappedArmorEnchant(5, MAX_HELMET_UNBREAKING, day, pctPerDay);
    }

    static int helmetProtectionLevel(int day, int pctPerDay) {
        return cappedArmorEnchant(5, MAX_ARMOR_PROTECTION, day, pctPerDay);
    }

    static int leatherProtectionLevel(int day, int pctPerDay) {
        return cappedArmorEnchant(4, MAX_ARMOR_PROTECTION, day, pctPerDay);
    }

    private static int cappedArmorEnchant(int baseLevel, int maxArmorCap, int day, int pctPerDay) {
        int cappedDay = ServerDayAccess.capMobDay(day);
        int scaled = ServerDayAccess.scaleEnchant(baseLevel, cappedDay, pctPerDay);
        return Math.min(VANILLA_ENCHANT_CAP, Math.min(maxArmorCap, scaled));
    }

    private static void enchant(ItemStack stack, Enchantment enchantment, int level) {
        int safeLevel = Math.min(VANILLA_ENCHANT_CAP, level);
        if (safeLevel <= 0) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.addEnchant(enchantment, safeLevel, true);
        stack.setItemMeta(meta);
    }

    private static void nameGear(ItemStack stack, String name) {
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.displayName(Component.text(name, NamedTextColor.RED, TextDecoration.BOLD));
        stack.setItemMeta(meta);
    }
}
