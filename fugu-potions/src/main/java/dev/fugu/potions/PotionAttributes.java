package dev.fugu.potions;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.plugin.java.JavaPlugin;

final class PotionAttributes {
    private final JavaPlugin plugin;
    private final PotionTuning tuning;
    private final Map<String, NamespacedKey> keys = new HashMap<>();
    private final Set<String> missingAttributes = new HashSet<>();

    PotionAttributes(JavaPlugin plugin, PotionTuning tuning) {
        this.plugin = plugin;
        this.tuning = tuning == null ? PotionTuning.defaults() : tuning;
    }

    void apply(Player player, PotionKind kind) {
        for (PotionLogic.ModifierSpec spec : tuning.modifiers(kind)) {
            ensure(player, spec);
        }
    }

    void clearKind(Player player, PotionKind kind) {
        for (PotionLogic.ModifierSpec spec : tuning.modifiers(kind)) {
            remove(player, spec.attribute(), spec.key());
        }
    }

    void clearAll(Player player) {
        for (String key : PotionLogic.allModifierKeys()) {
            String attribute = attributeName(key);
            if (attribute != null) {
                remove(player, attribute, key);
            }
        }
    }

    private void ensure(Player player, PotionLogic.ModifierSpec spec) {
        AttributeInstance inst = instance(player, spec.attribute());
        if (inst == null) {
            return;
        }
        NamespacedKey key = key(spec.key());
        AttributeModifier.Operation operation = operation(spec.operation());
        AttributeModifier existing = inst.getModifier(key);
        if (existing != null
                && existing.getOperation() == operation
                && Double.compare(existing.getAmount(), spec.amount()) == 0) {
            return;
        }
        if (existing != null) {
            inst.removeModifier(existing);
        }
        inst.addModifier(new AttributeModifier(key, spec.amount(), operation, EquipmentSlotGroup.ANY));
    }

    private void remove(Player player, String attribute, String keyName) {
        AttributeInstance inst = instance(player, attribute);
        if (inst == null) {
            return;
        }
        AttributeModifier existing = inst.getModifier(key(keyName));
        if (existing != null) {
            inst.removeModifier(existing);
        }
    }

    private AttributeInstance instance(Player player, String attribute) {
        Attribute resolved = attribute(attribute);
        if (resolved == null) {
            return null;
        }
        AttributeInstance inst = player.getAttribute(resolved);
        if (inst == null && missingAttributes.add(attribute)) {
            plugin.getLogger().warning("Missing attribute " + attribute);
        }
        return inst;
    }

    private NamespacedKey key(String name) {
        return keys.computeIfAbsent(name, value -> new NamespacedKey(plugin, value));
    }

    private static Attribute attribute(String name) {
        return switch (name) {
            case "gravity" -> Attribute.GRAVITY;
            case "safe_fall_distance" -> Attribute.SAFE_FALL_DISTANCE;
            case "scale" -> Attribute.SCALE;
            case "jump_strength" -> Attribute.JUMP_STRENGTH;
            case "movement_speed" -> Attribute.MOVEMENT_SPEED;
            case "step_height" -> Attribute.STEP_HEIGHT;
            case "luck" -> Attribute.LUCK;
            case "block_interaction_range" -> Attribute.BLOCK_INTERACTION_RANGE;
            default -> null;
        };
    }

    private static String attributeName(String key) {
        for (PotionKind kind : PotionKind.values()) {
            for (PotionLogic.ModifierSpec spec : PotionLogic.modifiers(kind)) {
                if (spec.key().equals(key)) {
                    return spec.attribute();
                }
            }
        }
        return null;
    }

    private static AttributeModifier.Operation operation(PotionLogic.Operation operation) {
        return switch (operation) {
            case ADD_NUMBER -> AttributeModifier.Operation.ADD_NUMBER;
            case ADD_SCALAR -> AttributeModifier.Operation.ADD_SCALAR;
        };
    }
}
