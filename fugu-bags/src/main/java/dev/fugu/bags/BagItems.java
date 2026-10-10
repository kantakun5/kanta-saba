package dev.fugu.bags;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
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
        meta.displayName(
                Component.text("バックパック", rarity.color())
                        .decoration(TextDecoration.ITALIC, false)
                        .append(Component.text(" [", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false))
                        .append(Component.text(rarity.jaName(), rarity.color()).decoration(TextDecoration.ITALIC, false))
                        .append(Component.text("]", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)));
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("スロット " + rarity.slots(), NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text(
                        "1スタック上限 " + BagMath.formatCount(rarity.maxStack()), NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text(empty ? "空" : "中身あり — 取引・チェスト不可", empty ? NamedTextColor.DARK_GRAY : NamedTextColor.RED)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("インベントリに置いたまま使える", NamedTextColor.YELLOW)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("右クリック / インベントリ内右クリック で開く", NamedTextColor.YELLOW)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("一度入れた種類は拾うと自動で入る", NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text("入れ子（袋・シュルカー等）は不可", NamedTextColor.DARK_GRAY)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        meta.setCustomModelData(rarity.customModelData());
        meta.setMaxStackSize(1);
        meta.getPersistentDataContainer().set(INSTANCE_KEY, PersistentDataType.STRING, instanceId.toString());
        meta.getPersistentDataContainer().set(RARITY_KEY, PersistentDataType.STRING, rarity.name());
        meta.getPersistentDataContainer().set(GENERATION_KEY, PersistentDataType.INTEGER, generation);
        stack.setItemMeta(meta);
        stack.setAmount(1);
    }

    public static boolean isBag(ItemStack stack) {
        return instanceId(stack).isPresent();
    }

    public static Optional<UUID> instanceId(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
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
        return isBag(stack) || NestedContainers.isContainer(stack);
    }
}
