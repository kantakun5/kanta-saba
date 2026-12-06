package dev.fugu.crafting;

import com.google.common.collect.Multimap;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

final class AffixItems {
    record ModifierSpec(String attribute, String key, double amount, String operation, String slotGroup) {}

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
        if (!data.has(keys.rarity, PersistentDataType.STRING)
                || !data.has(keys.body, PersistentDataType.STRING)) {
            return null;
        }
        String rarity = data.get(keys.rarity, PersistentDataType.STRING);
        String body = data.get(keys.body, PersistentDataType.STRING);
        return AffixRecord.decode(rarity, body);
    }

    int readRerolls(ItemStack stack) {
        ItemMeta meta = meta(stack);
        if (meta == null) {
            return 0;
        }
        PersistentDataContainer data = meta.getPersistentDataContainer();
        if (!data.has(keys.rerolls, PersistentDataType.INTEGER)) {
            return 0;
        }
        Integer val = data.get(keys.rerolls, PersistentDataType.INTEGER);
        return val == null || val < 0 ? 0 : val;
    }

    void writeRerolls(ItemStack stack, int rerolls) {
        if (stack == null || stack.getType().isAir()) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        writeRerolls(meta.getPersistentDataContainer(), rerolls);
        stack.setItemMeta(meta);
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
        apply(stack, record, readRerolls(stack));
    }

    void apply(ItemStack stack, AffixRecord record, int rerolls) {
        if (stack == null || stack.getType().isAir() || record == null) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        applyToMeta(meta, stack.getType(), record, rerolls);
        stack.setItemMeta(meta);
    }

    void applyForMaterialChange(
            ItemStack stack, Material previousType, AffixRecord record, int rerolls) {
        if (stack == null || stack.getType().isAir() || record == null) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        removeOurModifiers(meta);
        if (previousType != null && previousType != stack.getType()) {
            removeDefaultModifiers(meta, previousType);
            if (meta.hasAttributeModifiers()
                    && !shouldClearAttributeModifiers(
                            toSpecs(meta.getAttributeModifiers()),
                            toSpecs(stack.getType().getDefaultAttributeModifiers()))) {
                ensureDefaults(meta, stack.getType());
            }
        }
        applyToMeta(meta, stack.getType(), record, rerolls);
        stack.setItemMeta(meta);
    }

    void strip(ItemStack stack) {
        stripForMaterialChange(stack, null);
    }

    void stripForMaterialChange(ItemStack stack, Material previousType) {
        ItemMeta meta = meta(stack);
        if (meta == null) {
            return;
        }
        removeOurModifiers(meta);
        if (previousType != null && previousType != stack.getType()) {
            removeDefaultModifiers(meta, previousType);
            if (meta.hasAttributeModifiers()
                    && !shouldClearAttributeModifiers(
                            toSpecs(meta.getAttributeModifiers()),
                            toSpecs(stack.getType().getDefaultAttributeModifiers()))) {
                ensureDefaults(meta, stack.getType());
            }
        }
        clearIfDefaultOrEmpty(meta, stack.getType());
        List<Component> kept = keptComponents(meta);
        meta.lore(kept.isEmpty() ? null : kept);
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.remove(keys.version);
        data.remove(keys.rarity);
        data.remove(keys.body);
        data.remove(keys.loreTail);
        data.remove(keys.loreStamp);
        data.remove(keys.loreMark);
        data.remove(keys.rerolls);
        stack.setItemMeta(meta);
    }

    private void applyToMeta(ItemMeta meta, Material type, AffixRecord record, int rerolls) {
        PersistentDataContainer data = meta.getPersistentDataContainer();
        data.set(keys.version, PersistentDataType.INTEGER, CraftKeys.VERSION);
        data.set(keys.rarity, PersistentDataType.STRING, record.rarity().id());
        data.set(keys.body, PersistentDataType.STRING, record.encodeBody());
        data.set(keys.loreMark, PersistentDataType.STRING, EnchantBridgeContract.LORE_INSERTION_AFFIX);
        writeRerolls(data, rerolls);
        writeAttributes(meta, type, record);
        writeLore(meta, record);
    }

    private void writeRerolls(PersistentDataContainer data, int rerolls) {
        if (rerolls > 0) {
            data.set(keys.rerolls, PersistentDataType.INTEGER, rerolls);
        } else {
            data.remove(keys.rerolls);
        }
    }

    private boolean loreMatches(ItemMeta meta, AffixRecord record) {
        List<String> expected = AffixLore.lines(record);
        PersistentDataContainer data = meta.getPersistentDataContainer();
        if (!data.has(keys.loreTail, PersistentDataType.INTEGER)
                || !data.has(keys.loreStamp, PersistentDataType.STRING)) {
            return false;
        }
        Integer tail = data.get(keys.loreTail, PersistentDataType.INTEGER);
        String stamp = data.get(keys.loreStamp, PersistentDataType.STRING);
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
            clearIfDefaultOrEmpty(meta, type);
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
        Multimap<Attribute, AttributeModifier> defaults = type.getDefaultAttributeModifiers();
        if (defaults == null || defaults.isEmpty()) {
            if (!meta.hasAttributeModifiers() && warnedDefaults.add(type)) {
                plugin.getLogger().warning("No default attribute modifiers for " + type + " while adding an affix");
            }
            return;
        }
        if (meta.hasAttributeModifiers() && hasAnyDefaultKey(meta, defaults)) {
            return;
        }
        for (Map.Entry<Attribute, AttributeModifier> entry : defaults.entries()) {
            Attribute attr = entry.getKey();
            AttributeModifier mod = entry.getValue();
            if (attr == null || mod == null || hasModifierKey(meta, attr, mod.getKey())) {
                continue;
            }
            meta.addAttributeModifier(attr, mod);
        }
    }

    private boolean hasAnyDefaultKey(ItemMeta meta, Multimap<Attribute, AttributeModifier> defaults) {
        for (Map.Entry<Attribute, AttributeModifier> entry : defaults.entries()) {
            if (entry.getKey() != null
                    && entry.getValue() != null
                    && hasModifierKey(meta, entry.getKey(), entry.getValue().getKey())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasModifierKey(ItemMeta meta, Attribute attribute, NamespacedKey key) {
        if (attribute == null || key == null) {
            return false;
        }
        Collection<AttributeModifier> existing = meta.getAttributeModifiers(attribute);
        if (existing == null || existing.isEmpty()) {
            return false;
        }
        for (AttributeModifier modifier : existing) {
            if (key.equals(modifier.getKey())) {
                return true;
            }
        }
        return false;
    }

    private void removeDefaultModifiers(ItemMeta meta, Material previousType) {
        if (previousType == null || !meta.hasAttributeModifiers()) {
            return;
        }
        Multimap<Attribute, AttributeModifier> prevDefaults = previousType.getDefaultAttributeModifiers();
        if (prevDefaults == null || prevDefaults.isEmpty()) {
            return;
        }
        for (Map.Entry<Attribute, AttributeModifier> entry : prevDefaults.entries()) {
            Attribute attr = entry.getKey();
            AttributeModifier defMod = entry.getValue();
            if (attr == null || defMod == null) {
                continue;
            }
            Collection<AttributeModifier> current = meta.getAttributeModifiers(attr);
            if (current == null || current.isEmpty()) {
                continue;
            }
            ModifierSpec defSpec = toSpec(attr, defMod);
            for (AttributeModifier existing : List.copyOf(current)) {
                if (sameModifierSpec(toSpec(attr, existing), defSpec)) {
                    meta.removeAttributeModifier(attr, existing);
                    break;
                }
            }
        }
        Multimap<Attribute, AttributeModifier> remaining = meta.getAttributeModifiers();
        if (remaining == null || remaining.isEmpty()) {
            meta.setAttributeModifiers(null);
        }
    }

    private void clearIfDefaultOrEmpty(ItemMeta meta, Material type) {
        Multimap<Attribute, AttributeModifier> current = meta.getAttributeModifiers();
        if (current == null || current.isEmpty()) {
            meta.setAttributeModifiers(null);
            return;
        }
        List<ModifierSpec> remaining = toSpecs(current);
        List<ModifierSpec> defaults = toSpecs(type.getDefaultAttributeModifiers());
        if (shouldClearAttributeModifiers(remaining, defaults)) {
            meta.setAttributeModifiers(null);
        }
    }

    static List<ModifierSpec> remainingAfterRemovingDefaults(
            List<ModifierSpec> current, List<ModifierSpec> previousDefaults) {
        if (current == null || current.isEmpty()) {
            return List.of();
        }
        if (previousDefaults == null || previousDefaults.isEmpty()) {
            return List.copyOf(current);
        }
        ArrayList<ModifierSpec> remaining = new ArrayList<>();
        boolean[] used = new boolean[previousDefaults.size()];
        for (ModifierSpec mod : current) {
            int matchIdx = -1;
            for (int i = 0; i < previousDefaults.size(); i++) {
                if (!used[i] && sameModifierSpec(mod, previousDefaults.get(i))) {
                    matchIdx = i;
                    break;
                }
            }
            if (matchIdx >= 0) {
                used[matchIdx] = true;
            } else {
                remaining.add(mod);
            }
        }
        return List.copyOf(remaining);
    }

    static boolean shouldClearAttributeModifiers(
            List<ModifierSpec> remaining, List<ModifierSpec> currentDefaults) {
        if (remaining == null || remaining.isEmpty()) {
            return true;
        }
        if (currentDefaults == null || remaining.size() != currentDefaults.size()) {
            return false;
        }
        boolean[] used = new boolean[currentDefaults.size()];
        for (ModifierSpec mod : remaining) {
            int matchIdx = -1;
            for (int i = 0; i < currentDefaults.size(); i++) {
                if (!used[i] && sameModifierSpec(mod, currentDefaults.get(i))) {
                    matchIdx = i;
                    break;
                }
            }
            if (matchIdx < 0) {
                return false;
            }
            used[matchIdx] = true;
        }
        return true;
    }

    static boolean sameModifierSpec(ModifierSpec a, ModifierSpec b) {
        if (a == null || b == null) {
            return false;
        }
        return Objects.equals(a.attribute(), b.attribute())
                && Objects.equals(a.key(), b.key())
                && Objects.equals(a.operation(), b.operation())
                && Objects.equals(a.slotGroup(), b.slotGroup())
                && (Double.compare(a.amount(), b.amount()) == 0
                        || Math.abs(a.amount() - b.amount()) <= 1.0e-12);
    }

    private static List<ModifierSpec> toSpecs(Multimap<Attribute, AttributeModifier> map) {
        if (map == null || map.isEmpty()) {
            return List.of();
        }
        ArrayList<ModifierSpec> list = new ArrayList<>(map.size());
        for (Map.Entry<Attribute, AttributeModifier> entry : map.entries()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                list.add(toSpec(entry.getKey(), entry.getValue()));
            }
        }
        return list;
    }

    private static ModifierSpec toSpec(Attribute attribute, AttributeModifier modifier) {
        return new ModifierSpec(
                attribute.getKey().toString(),
                modifier.getKey().toString(),
                modifier.getAmount(),
                modifier.getOperation().name(),
                modifier.getSlotGroup().toString());
    }

    private void removeOurModifiers(ItemMeta meta) {
        removeKey(meta, Attribute.ATTACK_DAMAGE, keys.attack);
        removeKey(meta, Attribute.BLOCK_BREAK_SPEED, keys.mining);
        removeKey(meta, Attribute.MOVEMENT_SPEED, keys.moveLegs);
        removeKey(meta, Attribute.MOVEMENT_SPEED, keys.moveFeet);
        removeKey(meta, Attribute.MAX_HEALTH, keys.healthHead);
        removeKey(meta, Attribute.MAX_HEALTH, keys.healthChest);
        removeKey(meta, Attribute.MAX_HEALTH, keys.healthLegs);
        removeKey(meta, Attribute.KNOCKBACK_RESISTANCE, keys.kbHead);
        removeKey(meta, Attribute.KNOCKBACK_RESISTANCE, keys.kbChest);
        removeKey(meta, Attribute.KNOCKBACK_RESISTANCE, keys.kbLegs);
        removeKey(meta, Attribute.ATTACK_SPEED, keys.haste);
        removeKey(meta, Attribute.BLOCK_INTERACTION_RANGE, keys.reach);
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
        PersistentDataContainer data = meta.getPersistentDataContainer();
        Integer tail = data.has(keys.loreTail, PersistentDataType.INTEGER)
                ? data.get(keys.loreTail, PersistentDataType.INTEGER)
                : null;
        String stamp = data.has(keys.loreStamp, PersistentDataType.STRING)
                ? data.get(keys.loreStamp, PersistentDataType.STRING)
                : null;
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
        PersistentDataContainer data = meta.getPersistentDataContainer();
        if (!data.has(keys.loreMark, PersistentDataType.STRING)) {
            return EnchantBridgeContract.LORE_INSERTION_AFFIX;
        }
        String stored = data.get(keys.loreMark, PersistentDataType.STRING);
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
            case "max_health" -> Attribute.MAX_HEALTH;
            case "knockback_resistance" -> Attribute.KNOCKBACK_RESISTANCE;
            case "attack_speed" -> Attribute.ATTACK_SPEED;
            case "block_interaction_range" -> Attribute.BLOCK_INTERACTION_RANGE;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static AttributeModifier.Operation operation(String name) {
        return switch (name) {
            case "add_number" -> AttributeModifier.Operation.ADD_NUMBER;
            case "add_scalar" -> AttributeModifier.Operation.ADD_SCALAR;
            case "multiply_scalar_1" -> AttributeModifier.Operation.MULTIPLY_SCALAR_1;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static EquipmentSlotGroup slotGroup(String name) {
        return switch (name) {
            case "mainhand" -> EquipmentSlotGroup.MAINHAND;
            case "head" -> EquipmentSlotGroup.HEAD;
            case "chest" -> EquipmentSlotGroup.CHEST;
            case "legs" -> EquipmentSlotGroup.LEGS;
            case "feet" -> EquipmentSlotGroup.FEET;
            default -> throw new IllegalArgumentException(name);
        };
    }
}
