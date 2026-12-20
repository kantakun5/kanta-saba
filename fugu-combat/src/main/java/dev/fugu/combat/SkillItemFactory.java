package dev.fugu.combat;

import dev.fugu.combat.core.CombatEvolutions;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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
    private static final PlainTextComponentSerializer PLAIN_TEXT =
            PlainTextComponentSerializer.plainText();

    private final NamespacedKey skillIdKey;
    private final NamespacedKey skillLevelKey;
    private final NamespacedKey rarityKey;
    private final NamespacedKey uniqueTierKey;
    private final NamespacedKey evolvedKey;
    private final NamespacedKey statPrefix;
    private final Function<Material, ItemStack> stackFactory;

    public SkillItemFactory(JavaPlugin plugin) {
        this(plugin, ItemStack::new);
    }

    SkillItemFactory(JavaPlugin plugin, Function<Material, ItemStack> stackFactory) {
        this.stackFactory = stackFactory != null ? stackFactory : ItemStack::new;
        this.skillIdKey = key(plugin, "skill_id");
        this.skillLevelKey = key(plugin, "skill_level");
        this.rarityKey = key(plugin, "rarity");
        this.uniqueTierKey = key(plugin, "unique_tier");
        this.evolvedKey = key(plugin, "evolved");
        this.statPrefix = key(plugin, "stat_");
    }

    private static NamespacedKey key(JavaPlugin plugin, String key) {
        if (plugin != null) {
            return new NamespacedKey(plugin, key);
        }
        return NamespacedKey.fromString(EnchantBridgeContract.COMBAT_NAMESPACE + ":" + key);
    }

    public ItemStack create(SkillItem item) {
        if (item == null) {
            return null;
        }
        Optional<SkillDefinition> definition = CombatSkills.byId(item.skillId());
        if (definition.isEmpty()) {
            return null;
        }
        ItemStack stack =
                stackFactory.apply(definition.get().ultimate() ? Material.NETHER_STAR : Material.PAPER);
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
        int tier = item.uniqueTier();
        meta.lore(buildSkillLore(item, definition.get()));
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
        if (stack == null || CombatEnchantGuard.isAir(stack.getType()) || !stack.hasItemMeta()) {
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

    static List<Component> buildSkillLore(SkillItem item, SkillDefinition definition) {
        List<Component> lore = new ArrayList<>();
        String evolvedName = item.evolved() ? CombatEvolutions.name(item.skillId()) : null;
        String skillName = evolvedName == null ? definition.name() : evolvedName;
        ElementType element = ElementType.forSkill(item.skillId(), item.evolved());
        lore.add(
                line(
                        "属性: " + (element != null ? element.display() : definition.element()),
                        NamedTextColor.AQUA));
        lore.add(
                line(
                        "ソウル " + definition.soulCost() + " / CD " + formatSeconds(definition.cooldownSeconds()),
                        NamedTextColor.GRAY));
        String evolvedDescription =
                item.evolved() ? CombatEvolutions.description(item.skillId()) : null;
        lore.add(
                line(
                        evolvedDescription == null
                                ? definition.description()
                                : evolvedDescription,
                        NamedTextColor.WHITE));
        if (item.evolved()) {
            lore.add(line("進化: " + definition.name() + " → " + skillName, NamedTextColor.GOLD));
        }
        String unique = UniqueEffects.text(item.skillId(), item.uniqueTier());
        if (!unique.isBlank()) {
            lore.add(line(unique, NamedTextColor.GOLD));
        }
        for (Map.Entry<StatKey, Integer> entry : item.stats().entrySet()) {
            lore.add(line(statLine(entry.getKey(), entry.getValue()), NamedTextColor.GREEN));
        }
        lore.add(line("右クリックで発動（/combat で仮想ストレージ取込可）", NamedTextColor.DARK_GRAY));
        return lore;
    }

    static Set<String> legacySkillLorePlainLines(SkillItem item) {
        if (item == null) {
            return Set.of();
        }
        Optional<SkillDefinition> definition = CombatSkills.byId(item.skillId());
        if (definition.isEmpty()) {
            return Set.of();
        }
        Set<String> lines = new LinkedHashSet<>();
        for (Component component : buildSkillLore(item, definition.get())) {
            if (component != null) {
                lines.add(PLAIN_TEXT.serialize(component));
            }
        }
        return Set.copyOf(lines);
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color)
                .decoration(TextDecoration.ITALIC, false)
                .insertion(EnchantBridgeContract.LORE_INSERTION_COMBAT_SKILL);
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
