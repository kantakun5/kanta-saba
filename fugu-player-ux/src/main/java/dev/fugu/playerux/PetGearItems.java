package dev.fugu.playerux;

import com.google.common.collect.Multimap;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemAttributeModifiers;
import io.papermc.paper.persistence.PersistentDataContainerView;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Reads weapon attack and armor points from item attribute modifiers, then the vanilla material
 * table. The craft {@code affix_attack} modifier is skipped so {@code affix_body}'s attack percent
 * is applied once.
 */
public final class PetGearItems {
    public record ArmorBreakdown(
            double armorPoints,
            double armorToughness,
            int epfTotal,
            int affixDefensePct,
            int affixHealthPct,
            int affixKnockbackPct) {
        public static final ArmorBreakdown ZERO = new ArmorBreakdown(0, 0, 0, 0, 0, 0);
    }

    public record WeaponBreakdown(
            double baseAttack,
            double totalBonus,
            int affixAttackPct,
            int affixCritPct,
            boolean situational) {
        public static final WeaponBreakdown ZERO = new WeaponBreakdown(0, 0, 0, 0, false);
    }

    private PetGearItems() {}

    public static ArmorBreakdown armorBreakdown(ItemStack head, ItemStack chest, ItemStack legs) {
        double points = 0;
        double toughness = 0;
        int protection = 0;
        int def = 0;
        int hp = 0;
        int kb = 0;
        for (ItemStack piece : new ItemStack[] {head, chest, legs}) {
            if (piece == null || piece.isEmpty()) {
                continue;
            }
            PetArmorMath.Stats stats = armorStats(piece);
            points += stats.points();
            toughness += stats.toughness();
            protection += enchantLevel(piece, Enchantment.PROTECTION);
            String body = affixBody(piece);
            def += PetAffixBody.defensePercent(body);
            hp += PetAffixBody.healthPercent(body);
            kb += PetAffixBody.knockbackPercent(body);
        }
        int epfTotal = Math.min(20, Math.max(0, protection));
        return new ArmorBreakdown(
                points,
                toughness,
                epfTotal,
                Math.min(PetGearCombat.AFFIX_DEFENSE_CAP, def),
                hp,
                Math.min(100, kb));
    }

    public static WeaponBreakdown weaponBreakdown(ItemStack weapon, double fraction) {
        return weaponBreakdown(weapon, null, fraction);
    }

    public static WeaponBreakdown weaponBreakdown(ItemStack weapon, EntityType victim, double fraction) {
        if (weapon == null || weapon.isEmpty()) {
            return WeaponBreakdown.ZERO;
        }
        double base = attackDamage(weapon);
        String body = affixBody(weapon);
        int attackPct = PetAffixBody.attackPercent(body);
        int critPct = PetAffixBody.critPercent(body);
        double total = weaponBonus(weapon, victim, fraction);
        return new WeaponBreakdown(base, total, attackPct, critPct, situationalWeapon(weapon));
    }

    public static double attackDamage(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        try {
            Double custom = readAttack(stack);
            if (custom != null) {
                return custom;
            }
        } catch (RuntimeException ignored) {
            // Fall through to the vanilla table.
        }
        double vanilla = PetWeaponMath.vanillaTooltip(stack.getType());
        if (vanilla > 0) {
            return vanilla;
        }
        try {
            Double defaults = foldAttack(stack.getType().getDefaultAttributeModifiers(EquipmentSlot.HAND), false);
            return defaults == null ? 0 : defaults;
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    public static PetArmorMath.Stats armorStats(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return PetArmorMath.Stats.ZERO;
        }
        EquipmentSlot slot = armorSlot(stack.getType());
        try {
            Double points = readFlat(stack, Attribute.ARMOR, slot);
            Double toughness = readFlat(stack, Attribute.ARMOR_TOUGHNESS, slot);
            if (points != null || toughness != null) {
                return new PetArmorMath.Stats(points == null ? 0 : points, toughness == null ? 0 : toughness);
            }
        } catch (RuntimeException ignored) {
            // Vanilla material values, including copper and turtle.
        }
        return PetArmorMath.vanilla(stack.getType());
    }

    public static int enchantLevel(ItemStack stack, Enchantment enchantment) {
        if (stack == null || stack.isEmpty() || enchantment == null) {
            return 0;
        }
        try {
            if (stack.getType() == Material.ENCHANTED_BOOK) {
                return 0;
            }
            int base = Math.max(0, stack.getEnchantmentLevel(enchantment));
            String key = EnchantBridgeContract.normalizeEnchantKey(enchantment.getKey().getKey());
            if (key == null || !stack.hasItemMeta()) {
                return base;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return base;
            }
            return resolveEnchantLevel(key, base, meta.getPersistentDataContainer());
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    static int resolveEnchantLevel(
            String enchantKey, int baseLevel, PersistentDataContainerView pdc) {
        String norm = EnchantBridgeContract.normalizeEnchantKey(enchantKey);
        if (norm == null || pdc == null) {
            return Math.max(0, baseLevel);
        }
        Integer perEnchant = null;
        String trueKeyName = EnchantBridgeContract.trueEnchantPdcKey(norm);
        if (trueKeyName != null) {
            NamespacedKey trueKey =
                    NamespacedKey.fromString(EnchantBridgeContract.PDC_NAMESPACE + ":" + trueKeyName);
            if (trueKey != null && pdc.has(trueKey, PersistentDataType.INTEGER)) {
                perEnchant = pdc.get(trueKey, PersistentDataType.INTEGER);
            }
        }
        String legacyKey = DeathKeepPricing.extractLegacyTrueKey(pdc);
        Integer legacyLevel = DeathKeepPricing.extractLegacyTrueLevel(pdc);
        return EnchantBridgeContract.resolveLevel(norm, baseLevel, perEnchant, legacyKey, legacyLevel);
    }

    public static String affixBody(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        try {
            if (!stack.hasItemMeta()) {
                return null;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return null;
            }
            return meta.getPersistentDataContainer().get(PetAffixBody.KEY, PersistentDataType.STRING);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static double weaponBonus(ItemStack stack, EntityType victim, double fraction) {
        return PetWeaponMath.outgoing(
                attackDamage(stack),
                enchantLevel(stack, Enchantment.SHARPNESS),
                enchantLevel(stack, Enchantment.SMITE),
                enchantLevel(stack, Enchantment.BANE_OF_ARTHROPODS),
                victim != null && PetGearCombat.undead(victim),
                victim != null && PetGearCombat.arthropod(victim),
                PetAffixBody.attackPercent(affixBody(stack)),
                fraction);
    }

    public static boolean situationalWeapon(ItemStack stack) {
        return enchantLevel(stack, Enchantment.SMITE) > 0
                || enchantLevel(stack, Enchantment.BANE_OF_ARTHROPODS) > 0;
    }

    private static EquipmentSlot armorSlot(Material material) {
        if (material == null) {
            return null;
        }
        String name = material.name();
        if (name.endsWith("_HELMET")) {
            return EquipmentSlot.HEAD;
        }
        if (name.endsWith("_CHESTPLATE")) {
            return EquipmentSlot.CHEST;
        }
        if (name.endsWith("_LEGGINGS")) {
            return EquipmentSlot.LEGS;
        }
        return null;
    }

    private static Double readAttack(ItemStack stack) {
        try {
            if (stack.isDataOverridden(DataComponentTypes.ATTRIBUTE_MODIFIERS)) {
                Double fromComponent = attackFromComponent(stack);
                if (fromComponent != null) {
                    return fromComponent;
                }
            }
        } catch (RuntimeException ignored) {
            // Try item meta next.
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null && meta.hasAttributeModifiers()) {
            return foldAttack(meta.getAttributeModifiers(EquipmentSlot.HAND), true);
        }
        return null;
    }

    private static Double readFlat(ItemStack stack, Attribute attribute, EquipmentSlot slot) {
        try {
            if (stack.isDataOverridden(DataComponentTypes.ATTRIBUTE_MODIFIERS)) {
                Double fromComponent = flatFromComponent(stack, attribute, slot);
                if (fromComponent != null) {
                    return fromComponent;
                }
            }
        } catch (RuntimeException ignored) {
            // Try item meta next.
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || !meta.hasAttributeModifiers() || slot == null) {
            return null;
        }
        return foldFlat(meta.getAttributeModifiers(slot), attribute);
    }

    private static Double attackFromComponent(ItemStack stack) {
        ItemAttributeModifiers modifiers = stack.getData(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if (modifiers == null) {
            return null;
        }
        double add = 0;
        double scalar = 0;
        double product = 1;
        boolean any = false;
        for (ItemAttributeModifiers.Entry entry : modifiers.modifiers()) {
            if (entry.attribute() != Attribute.ATTACK_DAMAGE) {
                continue;
            }
            EquipmentSlotGroup group = entry.getGroup();
            if (group != null && !group.test(EquipmentSlot.HAND)) {
                continue;
            }
            AttributeModifier modifier = entry.modifier();
            if (isCraftAttack(modifier)) {
                continue;
            }
            any = true;
            switch (modifier.getOperation()) {
                case ADD_NUMBER -> add += modifier.getAmount();
                case ADD_SCALAR -> scalar += modifier.getAmount();
                case MULTIPLY_SCALAR_1 -> product *= (1.0d + modifier.getAmount());
            }
        }
        return any ? PetWeaponMath.tooltipFromModifiers(add, scalar, product) : null;
    }

    private static Double flatFromComponent(ItemStack stack, Attribute attribute, EquipmentSlot slot) {
        ItemAttributeModifiers modifiers = stack.getData(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if (modifiers == null || slot == null) {
            return null;
        }
        double add = 0;
        double scalar = 0;
        double product = 1;
        boolean any = false;
        for (ItemAttributeModifiers.Entry entry : modifiers.modifiers()) {
            if (entry.attribute() != attribute) {
                continue;
            }
            EquipmentSlotGroup group = entry.getGroup();
            if (group != null && !group.test(slot)) {
                continue;
            }
            any = true;
            switch (entry.modifier().getOperation()) {
                case ADD_NUMBER -> add += entry.modifier().getAmount();
                case ADD_SCALAR -> scalar += entry.modifier().getAmount();
                case MULTIPLY_SCALAR_1 -> product *= (1.0d + entry.modifier().getAmount());
            }
        }
        return any ? flat(add, scalar, product) : null;
    }

    private static Double foldAttack(Multimap<Attribute, AttributeModifier> modifiers, boolean skipCraftAttack) {
        if (modifiers == null || modifiers.isEmpty()) {
            return null;
        }
        double add = 0;
        double scalar = 0;
        double product = 1;
        boolean any = false;
        for (AttributeModifier modifier : modifiers.get(Attribute.ATTACK_DAMAGE)) {
            if (skipCraftAttack && isCraftAttack(modifier)) {
                continue;
            }
            any = true;
            switch (modifier.getOperation()) {
                case ADD_NUMBER -> add += modifier.getAmount();
                case ADD_SCALAR -> scalar += modifier.getAmount();
                case MULTIPLY_SCALAR_1 -> product *= (1.0d + modifier.getAmount());
            }
        }
        return any ? PetWeaponMath.tooltipFromModifiers(add, scalar, product) : null;
    }

    private static Double foldFlat(Multimap<Attribute, AttributeModifier> modifiers, Attribute attribute) {
        if (modifiers == null || modifiers.isEmpty()) {
            return null;
        }
        double add = 0;
        double scalar = 0;
        double product = 1;
        boolean any = false;
        for (AttributeModifier modifier : modifiers.get(attribute)) {
            any = true;
            switch (modifier.getOperation()) {
                case ADD_NUMBER -> add += modifier.getAmount();
                case ADD_SCALAR -> scalar += modifier.getAmount();
                case MULTIPLY_SCALAR_1 -> product *= (1.0d + modifier.getAmount());
            }
        }
        return any ? flat(add, scalar, product) : null;
    }

    /** Entity armor starts at 0, so the worn piece is {@code add * (1 + scalar) * product}. */
    private static double flat(double add, double scalar, double product) {
        double value = add;
        if (Double.isFinite(scalar)) {
            value *= 1.0d + scalar;
        }
        if (Double.isFinite(product)) {
            value *= product;
        }
        if (!Double.isFinite(value) || value < 0) {
            return 0;
        }
        return value;
    }

    private static boolean isCraftAttack(AttributeModifier modifier) {
        if (modifier == null) {
            return false;
        }
        try {
            NamespacedKey key = modifier.getKey();
            return PetAffixBody.ATTACK_MODIFIER.equals(key);
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
