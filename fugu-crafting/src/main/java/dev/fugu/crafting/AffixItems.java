package dev.fugu.crafting;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.google.common.collect.Multimap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

final class AffixItems {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private final Plugin plugin;
    private final CraftKeys keys;
    private final Set<Material> warnedDefaults = new HashSet<>();

    AffixItems(Plugin plugin, CraftKeys keys) {
        this.plugin = plugin;
        this.keys = keys;
    }

    boolean has(ItemStack stack) {
        return read(stack) != null;
    }

    AffixRecord read(ItemStack stack) {
        ItemMeta meta = meta(stack);
        if (meta == null) {
            return null;
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        String rarity = data.get(keys.rarity, PersistentDataType.STRING);
        String body = data.get(keys.body, PersistentDataType.STRING);
        return AffixRecord.decode(rarity, body);
    }

    boolean matches(ItemStack stack, AffixRecord record) {
        AffixRecord current = read(stack);
        if (record == null || current == null || !current.equals(record)) {
            return false;
        }
        ItemMeta meta = meta(stack);
        return meta != null && loreMatches(meta, record) && attributesMatch(meta, stack.getType(), record);
    }

    void apply(ItemStack stack, AffixRecord record) {
        if (stack == null || stack.getType().isAir() || record == null) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.set(keys.version, PersistentDataType.INTEGER, CraftKeys.VERSION);
        data.set(keys.rarity, PersistentDataType.STRING, record.rarity().id());
        data.set(keys.body, PersistentDataType.STRING, record.encodeBody());
        data.set(keys.loreMark, PersistentDataType.STRING, EnchantBridgeContract.LORE_INSERTION_AFFIX);
        writeAttributes(meta, stack.getType(), record);
        writeLore(meta, record);
        stack.setItemMeta(meta);
    }

    void strip(ItemStack stack) {
        ItemMeta meta = meta(stack);
        if (meta == null) {
            return;
        }
        removeOurModifiers(meta);
        List<Component> kept = keptComponents(meta);
        meta.lore(kept.isEmpty() ? null : kept);
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.remove(keys.version);
        data.remove(keys.rarity);
        data.remove(keys.body);
        data.remove(keys.loreTail);
        data.remove(keys.loreStamp);
        data.remove(keys.loreMark);
        stack.setItemMeta(meta);
    }

    private boolean loreMatches(ItemMeta meta, AffixRecord record) {
        List<String> expected = AffixLore.lines(record);
        Integer tail = meta.getPersistentDataContainer().get(keys.loreTail, PersistentDataType.INTEGER);
        String stamp = meta.getPersistentDataContainer().get(keys.loreStamp, PersistentDataType.STRING);
        if (tail == null || tail != expected.size() || !AffixLore.stampOf(expected).equals(stamp)) {
            return false;
        }
        List<String> texts = plain(meta.lore());
        if (texts.size() < tail) {
            return false;
        }
        return texts.subList(texts.size() - tail, texts.size()).equals(expected);
    }

    private boolean attributesMatch(ItemMeta meta, Material type, AffixRecord record) {
        GearKind gear = GearKind.fromMaterialName(type.name());
        for (RolledAffix affix : record.affixes()) {
            AffixEffects.AttributeBinding binding = AffixEffects.binding(affix.kind(), gear);
            if (binding == null) {
                continue;
            }
            if (!hasModifier(meta, binding, affix.percent())) {
                return false;
            }
        }
        return true;
    }

    private boolean hasModifier(ItemMeta meta, AffixEffects.AttributeBinding binding, int percent) {
        Attribute attribute = attribute(binding.attribute());
        Collection<AttributeModifier> modifiers = meta.getAttributeModifiers(attribute);
        if (modifiers == null) {
            return false;
        }
        NamespacedKey key = keys.modifier(binding.key());
        for (AttributeModifier modifier : modifiers) {
            if (!key.equals(modifier.getKey())) {
                continue;
            }
            return modifier.getOperation() == operation(binding.operation())
                    && slotGroup(binding.slotGroup()).equals(modifier.getSlotGroup())
                    && Double.compare(modifier.getAmount(), AffixEffects.scalar(percent)) == 0;
        }
        return false;
    }

    private void writeAttributes(ItemMeta meta, Material type, AffixRecord record) {
        GearKind gear = GearKind.fromMaterialName(type.name());
        boolean any = false;
        for (RolledAffix affix : record.affixes()) {
            if (AffixEffects.binding(affix.kind(), gear) != null) {
                any = true;
                break;
            }
        }
        removeOurModifiers(meta);
        if (!any) {
            return;
        }
        ensureDefaults(meta, type);
        for (RolledAffix affix : record.affixes()) {
            AffixEffects.AttributeBinding binding = AffixEffects.binding(affix.kind(), gear);
            if (binding == null) {
                continue;
            }
            AttributeModifier modifier =
                    new AttributeModifier(
                            keys.modifier(binding.key()),
                            AffixEffects.scalar(affix.percent()),
                            operation(binding.operation()),
                            slotGroup(binding.slotGroup()));
            if (!meta.addAttributeModifier(attribute(binding.attribute()), modifier)) {
                plugin.getLogger().warning("Could not add affix modifier " + binding.key() + " to " + type);
            }
        }
    }

    private void ensureDefaults(ItemMeta meta, Material type) {
        if (meta.hasAttributeModifiers()) {
            return;
        }
        boolean any = false;
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            Multimap<Attribute, AttributeModifier> defaults = type.getDefaultAttributeModifiers(slot);
            if (defaults == null || defaults.isEmpty()) {
                continue;
            }
            any = true;
            for (Map.Entry<Attribute, AttributeModifier> entry : defaults.entries()) {
                meta.addAttributeModifier(entry.getKey(), entry.getValue());
            }
        }
        if (!any && warnedDefaults.add(type)) {
            plugin.getLogger().warning("No default attribute modifiers for " + type + " while adding an affix");
        }
    }

    private void removeOurModifiers(ItemMeta meta) {
        removeKey(meta, Attribute.ATTACK_DAMAGE, keys.attack);
        removeKey(meta, Attribute.BLOCK_BREAK_SPEED, keys.mining);
        removeKey(meta, Attribute.MOVEMENT_SPEED, keys.moveLegs);
        removeKey(meta, Attribute.MOVEMENT_SPEED, keys.moveFeet);
    }

    private void removeKey(ItemMeta meta, Attribute attribute, NamespacedKey key) {
        Collection<AttributeModifier> modifiers = meta.getAttributeModifiers(attribute);
        if (modifiers == null || modifiers.isEmpty()) {
            return;
        }
        for (AttributeModifier modifier : List.copyOf(modifiers)) {
            if (key.equals(modifier.getKey())) {
                meta.removeAttributeModifier(attribute, modifier);
            }
        }
    }

    private void writeLore(ItemMeta meta, AffixRecord record) {
        List<Component> next = keptComponents(meta);
        String marker = marker(meta);
        for (List<CraftTexts.ColoredSpan> spans : CraftTexts.loreSpans(record)) {
            next.add(line(spans, marker));
        }
        List<String> affixLines = AffixLore.lines(record);
        meta.lore(next);
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.set(keys.loreTail, PersistentDataType.INTEGER, affixLines.size());
        data.set(keys.loreStamp, PersistentDataType.STRING, AffixLore.stampOf(affixLines));
    }

    private List<Component> keptComponents(ItemMeta meta) {
        List<Component> current = meta.lore();
        if (current == null) {
            current = List.of();
        }
        List<String> texts = new ArrayList<>();
        List<String> insertions = new ArrayList<>();
        for (Component component : current) {
            if (component == null) {
                texts.add("");
                insertions.add(null);
                continue;
            }
            texts.add(PLAIN.serialize(component));
            insertions.add(component.insertion());
        }
        Integer tail = meta.getPersistentDataContainer().get(keys.loreTail, PersistentDataType.INTEGER);
        String stamp = meta.getPersistentDataContainer().get(keys.loreStamp, PersistentDataType.STRING);
        List<Integer> kept =
                AffixLore.keptIndices(texts, insertions, marker(meta), tail == null ? 0 : tail, stamp);
        ArrayList<Component> components = new ArrayList<>();
        for (int index : kept) {
            Component component = current.get(index);
            if (component != null) {
                components.add(component);
            }
        }
        return components;
    }

    private String marker(ItemMeta meta) {
        String stored = meta.getPersistentDataContainer().get(keys.loreMark, PersistentDataType.STRING);
        return stored == null || stored.isEmpty() ? EnchantBridgeContract.LORE_INSERTION_AFFIX : stored;
    }

    private static Component line(List<CraftTexts.ColoredSpan> spans, String marker) {
        CraftTexts.ColoredSpan first = spans.get(0);
        Component component = text(first);
        for (int i = 1; i < spans.size(); i++) {
            component = component.append(text(spans.get(i)));
        }
        return component.insertion(marker);
    }

    private static Component text(CraftTexts.ColoredSpan span) {
        return Component.text(span.text(), color(span.color())).decoration(TextDecoration.ITALIC, false);
    }

    private static NamedTextColor color(String name) {
        return switch (name) {
            case "GREEN" -> NamedTextColor.GREEN;
            case "AQUA" -> NamedTextColor.AQUA;
            case "LIGHT_PURPLE" -> NamedTextColor.LIGHT_PURPLE;
            case "GOLD" -> NamedTextColor.GOLD;
            case "WHITE" -> NamedTextColor.WHITE;
            default -> NamedTextColor.GRAY;
        };
    }

    private static List<String> plain(List<Component> lore) {
        if (lore == null) {
            return List.of();
        }
        ArrayList<String> texts = new ArrayList<>();
        for (Component component : lore) {
            texts.add(component == null ? "" : PLAIN.serialize(component));
        }
        return texts;
    }

    private static ItemMeta meta(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        return stack.getItemMeta();
    }

    private static Attribute attribute(String name) {
        return switch (name) {
            case "attack_damage" -> Attribute.ATTACK_DAMAGE;
            case "block_break_speed" -> Attribute.BLOCK_BREAK_SPEED;
            case "movement_speed" -> Attribute.MOVEMENT_SPEED;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static AttributeModifier.Operation operation(String name) {
        return switch (name) {
            case "add_scalar" -> AttributeModifier.Operation.ADD_SCALAR;
            case "multiply_scalar_1" -> AttributeModifier.Operation.MULTIPLY_SCALAR_1;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static EquipmentSlotGroup slotGroup(String name) {
        return switch (name) {
            case "mainhand" -> EquipmentSlotGroup.MAINHAND;
            case "legs" -> EquipmentSlotGroup.LEGS;
            case "feet" -> EquipmentSlotGroup.FEET;
            default -> throw new IllegalArgumentException(name);
        };
    }
}
