package dev.fugu.bags;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Shell item: instance UUID in PDC. Contents never live in NBT. */
public final class BagItems {
    public static final NamespacedKey INSTANCE_KEY = NamespacedKey.fromString("fugu:bag_instance");
    public static final NamespacedKey RARITY_KEY = NamespacedKey.fromString("fugu:bag_rarity");
    public static final NamespacedKey GENERATION_KEY = NamespacedKey.fromString("fugu:bag_generation");

    private BagItems() {}

    public static ItemStack create(BagRarity rarity, UUID instanceId, int generation) {
        ItemStack stack = new ItemStack(Material.BUNDLE, 1);
        applyMeta(stack, rarity, instanceId, generation, true);
        return stack;
    }

    public static void refreshLore(ItemStack stack, BagInstance instance) {
        if (!isBag(stack) || instance == null) {
            return;
        }
        applyMeta(stack, instance.rarity(), instance.id(), instance.generation(), instance.isEmpty());
    }

    private static void applyMeta(
            ItemStack stack, BagRarity rarity, UUID instanceId, int generation, boolean empty) {
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.displayName(
                Component.text("バックパック", rarity.color())
                        .decoration(TextDecoration.ITALIC, false)
                        .append(Component.text(" [", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false))
                        .append(Component.text(rarity.jaName(), rarity.color()).decoration(TextDecoration.ITALIC, false))
                        .append(Component.text("]", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)));
        List<Component> bagLines = buildBagLore(rarity, empty);
        meta.lore(mergeBagLore(meta.lore(), bagLines));
        meta.setCustomModelData(rarity.customModelData());
        meta.setMaxStackSize(1);
        meta.getPersistentDataContainer().set(INSTANCE_KEY, PersistentDataType.STRING, instanceId.toString());
        meta.getPersistentDataContainer().set(RARITY_KEY, PersistentDataType.STRING, rarity.name());
        meta.getPersistentDataContainer().set(GENERATION_KEY, PersistentDataType.INTEGER, generation);
        stack.setItemMeta(meta);
        stack.setAmount(1);
    }

    static List<Component> buildBagLore(BagRarity rarity, boolean empty) {
        List<Component> lore = new ArrayList<>(7);
        lore.add(bagLoreLine("スロット " + rarity.slots(), NamedTextColor.GRAY));
        lore.add(bagLoreLine("1スタック上限 " + BagMath.formatCount(rarity.maxStack()), NamedTextColor.GRAY));
        lore.add(
                bagLoreLine(
                        empty ? "空" : "中身あり — 取引・チェスト不可",
                        empty ? NamedTextColor.DARK_GRAY : NamedTextColor.RED));
        lore.add(bagLoreLine("インベントリに置いたまま使える", NamedTextColor.YELLOW));
        lore.add(bagLoreLine("右クリック / インベントリ内右クリック で開く", NamedTextColor.YELLOW));
        lore.add(bagLoreLine("一度入れた種類は拾うと自動で入る", NamedTextColor.AQUA));
        lore.add(bagLoreLine("入れ子（袋・シュルカー等）は不可", NamedTextColor.DARK_GRAY));
        return lore;
    }

    private static Component bagLoreLine(String text, NamedTextColor color) {
        return Component.text(text, color)
                .decoration(TextDecoration.ITALIC, false)
                .insertion(EnchantBridgeContract.LORE_INSERTION_BAG);
    }

    /**
     * Replaces only FuguBags-owned lore lines while preserving foreign plugin lore
     * (Bridge stat lore, Crafting affixes, custom lore) and placing bag lore before Bridge/Affix.
     */
    static List<Component> mergeBagLore(List<Component> existing, List<Component> bagLines) {
        List<Component> taggedBag = new ArrayList<>();
        if (bagLines != null) {
            for (Component line : bagLines) {
                if (line == null) {
                    continue;
                }
                taggedBag.add(
                        EnchantBridgeContract.isBagLoreInsertion(line.insertion())
                                ? line
                                : line.insertion(EnchantBridgeContract.LORE_INSERTION_BAG));
            }
        }
        List<Component> preserved = new ArrayList<>();
        int firstBridgeOrAffixIdx = -1;
        int firstRemovedBagIdx = -1;
        if (existing != null) {
            for (Component line : existing) {
                if (line == null) {
                    continue;
                }
                if (isBagLoreLine(line)) {
                    if (firstRemovedBagIdx < 0) {
                        firstRemovedBagIdx = preserved.size();
                    }
                    continue;
                }
                if (firstBridgeOrAffixIdx < 0 && isBridgeOrAffixLine(line)) {
                    firstBridgeOrAffixIdx = preserved.size();
                }
                preserved.add(line);
            }
        }
        int insertAt;
        if (firstBridgeOrAffixIdx >= 0) {
            insertAt =
                    (firstRemovedBagIdx >= 0 && firstRemovedBagIdx <= firstBridgeOrAffixIdx)
                            ? firstRemovedBagIdx
                            : firstBridgeOrAffixIdx;
        } else if (firstRemovedBagIdx >= 0) {
            insertAt = firstRemovedBagIdx;
        } else {
            insertAt = 0;
        }
        List<Component> merged = new ArrayList<>(preserved.size() + taggedBag.size());
        merged.addAll(preserved.subList(0, insertAt));
        merged.addAll(taggedBag);
        merged.addAll(preserved.subList(insertAt, preserved.size()));
        return merged;
    }

    private static boolean isBridgeOrAffixLine(Component line) {
        String insertion = line.insertion();
        return EnchantBridgeContract.isBridgeLoreInsertion(insertion)
                || EnchantBridgeContract.isAffixLoreInsertion(insertion);
    }

    private static boolean isBagLoreLine(Component line) {
        String insertion = line.insertion();
        if (EnchantBridgeContract.isBagLoreInsertion(insertion)) {
            return true;
        }
        if (insertion != null) {
            return false;
        }
        String plain = PlainTextComponentSerializer.plainText().serialize(line);
        return isLegacyBagLoreText(plain);
    }

    private static boolean isLegacyBagLoreText(String plain) {
        if (plain == null || plain.isEmpty()) {
            return false;
        }
        return plain.startsWith("スロット ")
                || plain.startsWith("1スタック上限 ")
                || "空".equals(plain)
                || "中身あり — 取引・チェスト不可".equals(plain)
                || "インベントリに置いたまま使える".equals(plain)
                || "右クリック / インベントリ内右クリック で開く".equals(plain)
                || "一度入れた種類は拾うと自動で入る".equals(plain)
                || "入れ子（袋・シュルカー等）は不可".equals(plain);
    }

    public static boolean isBag(ItemStack stack) {
        return instanceId(stack).isPresent();
    }

    public static Optional<UUID> instanceId(ItemStack stack) {
        if (stack == null || BagCurseRules.isAir(stack.getType()) || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        String raw = stack.getItemMeta()
                .getPersistentDataContainer()
                .get(INSTANCE_KEY, PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(raw));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public static Optional<BagRarity> rarity(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        return BagRarity.parse(stack.getItemMeta()
                .getPersistentDataContainer()
                .get(RARITY_KEY, PersistentDataType.STRING));
    }

    public static int generation(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return 0;
        }
        Integer value = stack.getItemMeta()
                .getPersistentDataContainer()
                .get(GENERATION_KEY, PersistentDataType.INTEGER);
        return value == null ? 0 : value;
    }

    public static boolean cannotDeposit(ItemStack stack) {
        return isBag(stack)
                || NestedContainers.isContainer(stack)
                || BagCurseRules.hasBindingOrVanishingCurse(stack);
    }
}
