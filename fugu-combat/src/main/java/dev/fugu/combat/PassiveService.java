package dev.fugu.combat;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.plugin.java.JavaPlugin;

/** Applies artifact stats and the 5 P1 passives to vanilla attributes. */
public final class PassiveService {
    public static final String QUICK = "hunter_quick";
    public static final String CRIT = "hunter_crit";
    public static final String MARK = "hunter_mark";
    public static final String COMBO = "hunter_combo";
    public static final String RANGED = "hunter_ranged";

    private final JavaPlugin plugin;
    private final PlayerCombatStore store;
    private final CombatStatsService statsService;
    private final NamespacedKey hasteKey;
    private final NamespacedKey healthKey;
    private final NamespacedKey speedKey;

    public PassiveService(
            JavaPlugin plugin, PlayerCombatStore store, CombatStatsService statsService) {
        this.plugin = plugin;
        this.store = store;
        this.statsService = statsService;
        this.hasteKey = new NamespacedKey(plugin, "combat_haste");
        this.healthKey = new NamespacedKey(plugin, "combat_health");
        this.speedKey = new NamespacedKey(plugin, "combat_speed");
    }

    public boolean has(Player player, String passiveId) {
        if (player == null || passiveId == null) {
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        return data.hasPassive(passiveId);
    }

    public void apply(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        CombatStats stats = statsService.stats(player);
        boolean quick = has(player, QUICK);
        applyScalar(
                player,
                Attribute.ATTACK_SPEED,
                hasteKey,
                quick ? 0.10 : 0.0);
        applyScalar(
                player,
                Attribute.MAX_HEALTH,
                healthKey,
                stats.maxHealthPercent() / 100.0);
        applyScalar(
                player,
                Attribute.MOVEMENT_SPEED,
                speedKey,
                stats.moveSpeedPercent() / 100.0);
        if (player.getHealth() > player.getMaxHealth()) {
            player.setHealth(player.getMaxHealth());
        }
    }

    public void clear(Player player) {
        if (player == null) {
            return;
        }
        remove(player, Attribute.ATTACK_SPEED, hasteKey);
        remove(player, Attribute.MAX_HEALTH, healthKey);
        remove(player, Attribute.MOVEMENT_SPEED, speedKey);
    }

    private void applyScalar(Player player, Attribute attribute, NamespacedKey key, double amount) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance == null) {
            return;
        }
        instance.removeModifier(key);
        if (amount <= 0.0) {
            return;
        }
        instance.addModifier(
                new AttributeModifier(
                        key, amount, AttributeModifier.Operation.ADD_SCALAR, EquipmentSlotGroup.ANY));
    }

    private void remove(Player player, Attribute attribute, NamespacedKey key) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance != null) {
            instance.removeModifier(key);
        }
    }
}
