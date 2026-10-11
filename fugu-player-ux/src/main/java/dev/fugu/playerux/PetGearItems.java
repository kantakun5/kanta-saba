package dev.fugu.playerux;

import com.google.common.collect.Multimap;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemAttributeModifiers;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.meta.ItemMeta;

/** Reads a weapon's tooltip attack damage from its attribute modifiers, then the vanilla table. */
public final class PetGearItems {
    private PetGearItems() {}

    public static double attackDamage(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        try {
            if (stack.isDataOverridden(DataComponentTypes.ATTRIBUTE_MODIFIERS)) {
                return fromComponent(stack);
            }
        } catch (RuntimeException ignored) {
            // Fall through to meta / the vanilla table.
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasAttributeModifiers()) {
                return fromMultimap(meta.getAttributeModifiers(EquipmentSlot.HAND));
            }
        } catch (RuntimeException ignored) {
            // Item meta is unavailable; use the vanilla table.
        }
        double vanilla = PetWeaponMath.vanillaTooltip(stack.getType());
        if (vanilla > 0) {
            return vanilla;
        }
        try {
            return fromMultimap(stack.getType().getDefaultAttributeModifiers(EquipmentSlot.HAND));
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    private static double fromComponent(ItemStack stack) {
        ItemAttributeModifiers modifiers = stack.getData(DataComponentTypes.ATTRIBUTE_MODIFIERS);
        if (modifiers == null) {
            return 0;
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
            any = true;
            switch (modifier.getOperation()) {
                case ADD_NUMBER -> add += modifier.getAmount();
                case ADD_SCALAR -> scalar += modifier.getAmount();
                case MULTIPLY_SCALAR_1 -> product *= (1.0d + modifier.getAmount());
            }
        }
        if (!any) {
            return 0;
        }
        return PetWeaponMath.tooltipFromModifiers(add, scalar, product);
    }

    private static double fromMultimap(Multimap<Attribute, AttributeModifier> modifiers) {
        if (modifiers == null || modifiers.isEmpty()) {
            return 0;
        }
        double add = 0;
        double scalar = 0;
        double product = 1;
        boolean any = false;
        for (AttributeModifier modifier : modifiers.get(Attribute.ATTACK_DAMAGE)) {
            any = true;
            switch (modifier.getOperation()) {
                case ADD_NUMBER -> add += modifier.getAmount();
                case ADD_SCALAR -> scalar += modifier.getAmount();
                case MULTIPLY_SCALAR_1 -> product *= (1.0d + modifier.getAmount());
            }
        }
        if (!any) {
            return 0;
        }
        return PetWeaponMath.tooltipFromModifiers(add, scalar, product);
    }
}
