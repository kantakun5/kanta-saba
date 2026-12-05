package dev.fugu.combat;

import dev.fugu.combat.core.CombatEvolutions;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Builds and reads skill item stacks. */
public final class SkillItemFactory {
    private final NamespacedKey skillIdKey;
    private final NamespacedKey skillLevelKey;
    private final NamespacedKey rarityKey;
    private final NamespacedKey uniqueTierKey;
    private final NamespacedKey evolvedKey;
    private final NamespacedKey statPrefix;

    public SkillItemFactory(JavaPlugin plugin) {
        this.skillIdKey = new NamespacedKey(plugin, "skill_id");
        this.skillLevelKey = new NamespacedKey(plugin, "skill_level");
        this.rarityKey = new NamespacedKey(plugin, "rarity");
        this.uniqueTierKey = new NamespacedKey(plugin, "unique_tier");
        this.evolvedKey = new NamespacedKey(plugin, "evolved");
        this.statPrefix = new NamespacedKey(plugin, "stat_");
    }

    public ItemStack create(SkillItem item) {
        if (item == null) {
            return null;
        }
        Optional<SkillDefinition> definition = CombatSkills.byId(item.skillId());
        if (definition.isEmpty()) {
            return null;
        }
        ItemStack stack = new ItemStack(definition.get().ultimate() ? Material.NETHER_STAR : Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        Rarity rarity = item.rarity();
        String evolvedName = item.evolved() ? CombatEvolutions.name(item.skillId()) : null;
        String skillName = evolvedName == null ? definition.get().name() : evolvedName;
        meta.displayName(
                Component.text(
                                "[" + rarity.display() + "] " + skillName + " Lv." + item.level(),
                                rarity.color())
                        .decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        ElementType element = ElementType.forSkill(item.skillId(), item.evolved());
        lore.add(
                line(
                        "属性: " + (element != null ? element.display() : definition.get().element()),
                        NamedTextColor.AQUA));
        lore.add(
                line(
                        "ソウル " + definition.get().soulCost() + " / CD " + formatSeconds(definition.get().cooldownSeconds()),
                        NamedTextColor.GRAY));
        String evolvedDescription =
                item.evolved() ? CombatEvolutions.description(item.skillId()) : null;
        lore.add(
                line(
                        evolvedDescription == null
                                ? definition.get().description()
                                : evolvedDescription,
                        NamedTextColor.WHITE));
        if (item.evolved()) {
            lore.add(line("進化: " + definition.get().name() + " → " + skillName, NamedTextColor.GOLD));
        }
        int tier = item.uniqueTier();
        String unique = UniqueEffects.text(item.skillId(), tier);
        if (!unique.isBlank()) {
            lore.add(line(unique, NamedTextColor.GOLD));
        }
        for (Map.Entry<StatKey, Integer> entry : item.stats().entrySet()) {
            lore.add(line(statLine(entry.getKey(), entry.getValue()), NamedTextColor.GREEN));
        }
        lore.add(line("右クリックで発動（/combat で仮想ストレージ取込可）", NamedTextColor.DARK_GRAY));
        meta.lore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        meta.setMaxStackSize(1);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(skillIdKey, PersistentDataType.STRING, item.skillId());
        pdc.set(skillLevelKey, PersistentDataType.INTEGER, item.level());
        pdc.set(rarityKey, PersistentDataType.STRING, rarity.id());
        pdc.set(uniqueTierKey, PersistentDataType.INTEGER, tier);
        pdc.set(evolvedKey, PersistentDataType.BYTE, item.evolved() ? (byte) 1 : (byte) 0);
        for (Map.Entry<StatKey, Integer> entry : item.stats().entrySet()) {
            pdc.set(statKey(entry.getKey()), PersistentDataType.INTEGER, entry.getValue());
        }
        stack.setItemMeta(meta);
        return stack;
    }

    public Optional<SkillItem> read(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String skillId = pdc.get(skillIdKey, PersistentDataType.STRING);
        if (skillId == null || skillId.isBlank()) {
            return Optional.empty();
        }
        int level = pdc.getOrDefault(skillLevelKey, PersistentDataType.INTEGER, 1);
        Rarity rarity = Rarity.fromId(pdc.get(rarityKey, PersistentDataType.STRING));
        int uniqueTier = pdc.getOrDefault(uniqueTierKey, PersistentDataType.INTEGER, rarity.uniqueTier());
        boolean evolved =
                pdc.getOrDefault(evolvedKey, PersistentDataType.BYTE, (byte) 0) != 0;
        Map<StatKey, Integer> stats = new LinkedHashMap<>();
        for (StatKey key : StatKey.values()) {
            Integer value = pdc.get(statKey(key), PersistentDataType.INTEGER);
            if (value != null && value > 0) {
                stats.put(key, value);
            }
        }
        return Optional.of(new SkillItem(skillId, level, rarity, uniqueTier, stats, evolved));
    }

    public boolean isSkillItem(ItemStack stack) {
        return read(stack).isPresent();
    }

    public String skillId(ItemStack stack) {
        return read(stack).map(SkillItem::skillId).orElse("");
    }

    private NamespacedKey statKey(StatKey key) {
        return new NamespacedKey(statPrefix.getNamespace(), statPrefix.getKey() + key.id());
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    private static String formatSeconds(double seconds) {
        if (seconds == Math.rint(seconds)) {
            return (long) seconds + "s";
        }
        return String.format(java.util.Locale.ROOT, "%.1fs", seconds);
    }

    private static String statLine(StatKey key, int value) {
        if (key.flat()) {
            return key.display() + " +" + value;
        }
        return key.display() + " +" + value + "%";
    }
}
