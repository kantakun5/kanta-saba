package dev.fugu.combat;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Buffs naturally spawned crazy mobs; no dedicated boss/arena. */
public final class CrazyEliteService implements Listener {
    public static final String TAG_ELITE = "fugu_elite";
    public static final String TAG_BUFFED = "fugu_combat_crazy_elite";
    private static final List<EntityType> TEST_TYPES =
            List.of(
                    EntityType.ZOMBIE,
                    EntityType.SKELETON,
                    EntityType.PILLAGER,
                    EntityType.VINDICATOR);

    private final JavaPlugin plugin;
    private final CombatConfig config;
    private final NamespacedKey buffKey;
    private final NamespacedKey healthKey;
    private final NamespacedKey damageKey;
    private final NamespacedKey speedKey;

    public CrazyEliteService(JavaPlugin plugin, CombatConfig config) {
        this.plugin = plugin;
        this.config = config;
        this.buffKey = new NamespacedKey(plugin, "crazy_elite");
        this.healthKey = new NamespacedKey(plugin, "crazy_elite_hp");
        this.damageKey = new NamespacedKey(plugin, "crazy_elite_damage");
        this.speedKey = new NamespacedKey(plugin, "crazy_elite_speed");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        if (!(event.getEntity() instanceof LivingEntity living) || !(living instanceof Monster)) {
            return;
        }
        boolean maybeCrazy =
                living.getScoreboardTags().contains("fugu_crazy_mob")
                        || event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.CUSTOM;
        if (!maybeCrazy) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> buff(living));
    }

    /** Applies the buff once. Safe to call from the delayed task and test spawn. */
    public boolean buff(LivingEntity mob) {
        if (mob == null || mob.isDead() || !mob.isValid()) {
            return false;
        }
        if (!mob.getScoreboardTags().contains("fugu_crazy_mob")
                || mob.getScoreboardTags().contains("fugu_rainbow_mob")) {
            return false;
        }
        if (mob.getScoreboardTags().contains(TAG_BUFFED)
                || mob.getPersistentDataContainer().has(buffKey, PersistentDataType.BYTE)) {
            return false;
        }
        mob.getPersistentDataContainer().set(buffKey, PersistentDataType.BYTE, (byte) 1);
        mob.addScoreboardTag(TAG_BUFFED);
        mob.addScoreboardTag(TAG_ELITE);
        applyModifier(mob, Attribute.MAX_HEALTH, healthKey, config.crazyHealthPercent() / 100.0);
        applyModifier(mob, Attribute.ATTACK_DAMAGE, damageKey, config.crazyDamagePercent() / 100.0);
        applyModifier(mob, Attribute.MOVEMENT_SPEED, speedKey, config.crazySpeedPercent() / 100.0);
        mob.setHealth(mob.getMaxHealth());
        return true;
    }

    public boolean spawnTest(Player player) {
        EntityType type = TEST_TYPES.get(ThreadLocalRandom.current().nextInt(TEST_TYPES.size()));
        LivingEntity mob = spawnViaBridge(player, type);
        if (mob == null) {
            player.sendMessage("§cテスト湧きに失敗しました。");
            return false;
        }
        boolean buffed = buff(mob);
        player.sendMessage(
                buffed
                        ? "§a強化イカれモブを出しました: " + type.name()
                        : "§eイカれモブを出しました（強化は次tickで適用）: " + type.name());
        return true;
    }

    private LivingEntity spawnViaBridge(Player player, EntityType type) {
        Plugin mobPlugin = Bukkit.getPluginManager().getPlugin("FuguMobBridge");
        if (mobPlugin == null) {
            return null;
        }
        try {
            Method method =
                    mobPlugin.getClass().getMethod("spawnCrazy", Location.class, EntityType.class);
            Object result = method.invoke(mobPlugin, player.getLocation(), type);
            return result instanceof LivingEntity living ? living : null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            plugin.getLogger().warning("FuguMobBridge spawnCrazy failed: " + ex.getMessage());
            return null;
        }
    }

    public String describe() {
        return "自然湧きのイカれモブを全部強化: HP+"
                + config.crazyHealthPercent()
                + "% / 与ダメ+"
                + config.crazyDamagePercent()
                + "% / 移動+"
                + config.crazySpeedPercent()
                + "%";
    }

    private static void applyModifier(
            LivingEntity entity, Attribute attribute, NamespacedKey key, double amount) {
        AttributeInstance instance = entity.getAttribute(attribute);
        if (instance == null) {
            return;
        }
        instance.removeModifier(key);
        if (amount <= 0.0) {
            return;
        }
        instance.addModifier(
                new AttributeModifier(key, amount, AttributeModifier.Operation.ADD_SCALAR, EquipmentSlotGroup.ANY));
    }
}
