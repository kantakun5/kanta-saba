package dev.fugu.rpg;

import java.util.Set;
import java.util.function.Function;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * D-065 reach fork: ATK03/04 always, ATK05 sword-only.
 * Uses {@link Attribute#ENTITY_INTERACTION_RANGE} (Paper 1.20.5+).
 * ATK06/07 are handled by {@link AttackDirectionalReach} (forward / sweep).
 */
public final class AttackReachService {
    private final AttackTreeService attackTree;
    private final NamespacedKey keyBase;
    private final NamespacedKey keySword;
    private final double atk03;
    private final double atk04;
    private final double atk05Sword;
    private final double cap;
    private final Function<Player, AttributeInstance> attributeResolver;

    public AttackReachService(JavaPlugin plugin, AttackTreeService attackTree) {
        this.attackTree = attackTree;
        this.keyBase = new NamespacedKey(plugin, "atk_reach_base");
        this.keySword = new NamespacedKey(plugin, "atk_reach_sword");
        this.atk03 = plugin.getConfig().getDouble("reach.atk03", 0.25d);
        this.atk04 = plugin.getConfig().getDouble("reach.atk04", 0.25d);
        this.atk05Sword = plugin.getConfig().getDouble("reach.atk05-sword", 0.25d);
        this.cap = Math.max(0.0d, plugin.getConfig().getDouble("reach.cap", 1.0d));
        this.attributeResolver = p -> p.getAttribute(Attribute.ENTITY_INTERACTION_RANGE);
    }

    AttackReachService(
            AttackTreeService attackTree,
            Function<Player, AttributeInstance> attributeResolver) {
        this.attackTree = attackTree;
        this.keyBase = new NamespacedKey("fugurpg", "atk_reach_base");
        this.keySword = new NamespacedKey("fugurpg", "atk_reach_sword");
        this.atk03 = 0.25d;
        this.atk04 = 0.25d;
        this.atk05Sword = 0.25d;
        this.cap = 1.0d;
        this.attributeResolver = attributeResolver;
    }

    /** Pure: base reach from ATK03/04 (no sword). */
    public double baseBonus(Set<String> unlocked) {
        double b = 0.0d;
        if (unlocked.contains("ATK03")) {
            b += atk03;
        }
        if (unlocked.contains("ATK04")) {
            b += atk04;
        }
        return Math.min(b, cap);
    }

    /** Pure: extra when holding a sword and ATK05 unlocked. */
    public double swordBonus(Set<String> unlocked, boolean holdingSword) {
        if (!holdingSword || !unlocked.contains("ATK05")) {
            return 0.0d;
        }
        double room = Math.max(0.0d, cap - baseBonus(unlocked));
        return Math.min(atk05Sword, room);
    }

    public static boolean isSword(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        Material m = stack.getType();
        String name = m.name();
        return name.endsWith("_SWORD");
    }

    public void apply(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        AttributeInstance inst = attributeResolver.apply(player);
        if (inst == null) {
            return;
        }
        clearModifiers(inst);
        Set<String> unlocked = attackTree.unlocked(player.getUniqueId());
        double base = baseBonus(unlocked);
        if (base > 0.0d) {
            inst.addModifier(
                    new AttributeModifier(
                            keyBase,
                            base,
                            AttributeModifier.Operation.ADD_NUMBER,
                            EquipmentSlotGroup.ANY));
        }
        double sword =
                swordBonus(unlocked, isSword(player.getInventory().getItemInMainHand()));
        if (sword > 0.0d) {
            inst.addModifier(
                    new AttributeModifier(
                            keySword,
                            sword,
                            AttributeModifier.Operation.ADD_NUMBER,
                            EquipmentSlotGroup.ANY));
        }
    }

    public void clear(Player player) {
        if (player == null) {
            return;
        }
        AttributeInstance inst = attributeResolver.apply(player);
        if (inst != null) {
            clearModifiers(inst);
        }
    }

    private void clearModifiers(AttributeInstance inst) {
        AttributeModifier existingBase = inst.getModifier(keyBase);
        if (existingBase != null) {
            inst.removeModifier(existingBase);
        }
        AttributeModifier existingSword = inst.getModifier(keySword);
        if (existingSword != null) {
            inst.removeModifier(existingSword);
        }
    }

    public double currentBonus(Player player) {
        Set<String> unlocked = attackTree.unlocked(player.getUniqueId());
        return baseBonus(unlocked)
                + swordBonus(unlocked, isSword(player.getInventory().getItemInMainHand()));
    }
}
