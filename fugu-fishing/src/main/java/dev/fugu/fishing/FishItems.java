package dev.fugu.fishing;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * ItemStack builders and PDC contract codecs for custom fish, baits, and display kits.
 */
public final class FishItems {
    public static final String NAMESPACE = "fugu_fishing";

    public static final NamespacedKey KEY_FISH_ID = new NamespacedKey(NAMESPACE, "fish_id");
    public static final NamespacedKey KEY_RARITY = new NamespacedKey(NAMESPACE, "rarity");
    public static final NamespacedKey KEY_SIZE_CM = new NamespacedKey(NAMESPACE, "size_cm");
    public static final NamespacedKey KEY_WEIGHT_KG = new NamespacedKey(NAMESPACE, "weight_kg");
    public static final NamespacedKey KEY_CATCHER_UUID = new NamespacedKey(NAMESPACE, "catcher_uuid");
    public static final NamespacedKey KEY_CAUGHT_AT = new NamespacedKey(NAMESPACE, "caught_at");
    public static final NamespacedKey KEY_CATCHER_NAME = new NamespacedKey(NAMESPACE, "catcher_name");
    public static final NamespacedKey KEY_MINIGAME_BONUS = new NamespacedKey(NAMESPACE, "minigame_bonus");
    public static final NamespacedKey KEY_BAIT_ID = new NamespacedKey(NAMESPACE, "bait_id");
    public static final NamespacedKey KEY_KIT_KIND = new NamespacedKey(NAMESPACE, "kit_kind");

    private FishItems() {}

    public static void applyFishItemModel(ItemMeta meta, FishSpecies species) {
        if (meta == null || species == null) {
            return;
        }
        NamespacedKey itemModelKey = species.itemModelKey();
        if (itemModelKey != null) {
            meta.setItemModel(itemModelKey);
        }
    }

    public static void writeFishPdc(PersistentDataContainer pdc, StoredFish fish) {
        Objects.requireNonNull(pdc, "pdc");
        Objects.requireNonNull(fish, "fish");
        pdc.set(KEY_FISH_ID, PersistentDataType.STRING, fish.fishId());
        pdc.set(KEY_RARITY, PersistentDataType.STRING, fish.rarity().name());
        pdc.set(KEY_SIZE_CM, PersistentDataType.DOUBLE, fish.sizeCm());
        pdc.set(KEY_WEIGHT_KG, PersistentDataType.DOUBLE, fish.weightKg());
        pdc.set(KEY_CATCHER_UUID, PersistentDataType.STRING, fish.catcherUuid().toString());
        pdc.set(KEY_CAUGHT_AT, PersistentDataType.LONG, fish.caughtAtMs());
        pdc.set(KEY_CATCHER_NAME, PersistentDataType.STRING, fish.catcherName());
        pdc.set(KEY_MINIGAME_BONUS, PersistentDataType.BYTE, (byte) (fish.minigameBonus() ? 1 : 0));
    }

    public static Optional<StoredFish> readFishPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return Optional.empty();
        }
        String fishId = pdc.get(KEY_FISH_ID, PersistentDataType.STRING);
        String rarityRaw = pdc.get(KEY_RARITY, PersistentDataType.STRING);
        Double sizeCm = pdc.get(KEY_SIZE_CM, PersistentDataType.DOUBLE);
        Double weightKg = pdc.get(KEY_WEIGHT_KG, PersistentDataType.DOUBLE);
        String catcherUuidRaw = pdc.get(KEY_CATCHER_UUID, PersistentDataType.STRING);
        Long caughtAt = pdc.get(KEY_CAUGHT_AT, PersistentDataType.LONG);
        if (fishId == null
                || rarityRaw == null
                || sizeCm == null
                || weightKg == null
                || catcherUuidRaw == null
                || caughtAt == null) {
            return Optional.empty();
        }
        Optional<FishRarity> rarity = FishRarity.parse(rarityRaw);
        if (rarity.isEmpty()) {
            return Optional.empty();
        }
        UUID catcherUuid;
        try {
            catcherUuid = UUID.fromString(catcherUuidRaw);
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
        String catcherName = pdc.get(KEY_CATCHER_NAME, PersistentDataType.STRING);
        Byte bonusByte = pdc.get(KEY_MINIGAME_BONUS, PersistentDataType.BYTE);
        boolean minigameBonus = bonusByte != null && bonusByte != 0;
        return Optional.of(
                new StoredFish(
                        fishId,
                        rarity.get(),
                        sizeCm,
                        weightKg,
                        catcherUuid,
                        catcherName == null ? "" : catcherName,
                        caughtAt,
                        minigameBonus));
    }

    public static boolean hasFishPdc(PersistentDataContainerView pdc) {
        return readFishPdc(pdc).isPresent();
    }

    public static void writeBaitPdc(PersistentDataContainer pdc, BaitType bait) {
        Objects.requireNonNull(pdc, "pdc");
        Objects.requireNonNull(bait, "bait");
        pdc.set(KEY_BAIT_ID, PersistentDataType.STRING, bait.id());
    }

    public static Optional<BaitType> readBaitPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return Optional.empty();
        }
        return BaitType.fromId(pdc.get(KEY_BAIT_ID, PersistentDataType.STRING));
    }

    public static void writeKitPdc(PersistentDataContainer pdc, DisplayKitKind kind) {
        Objects.requireNonNull(pdc, "pdc");
        Objects.requireNonNull(kind, "kind");
        pdc.set(KEY_KIT_KIND, PersistentDataType.STRING, kind.id());
    }

    public static Optional<DisplayKitKind> readKitPdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return Optional.empty();
        }
        return DisplayKitKind.fromId(pdc.get(KEY_KIT_KIND, PersistentDataType.STRING));
    }

    public static ItemStack createFishItem(StoredFish fish) {
        FishSpecies species =
                FishCatalog.find(fish.fishId())
                        .orElseThrow(() -> new IllegalArgumentException("Unknown fish_id: " + fish.fishId()));
        ItemStack stack = new ItemStack(species.material(), 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            NamedTextColor color = rarityColor(species.rarity());
            meta.displayName(
                    Component.text(species.jaName(), color)
                            .decoration(TextDecoration.ITALIC, false));
            long price = FishCatalog.calculateSellCoins(species, fish.sizeCm(), fish.minigameBonus());
            List<Component> lore = new ArrayList<>();
            lore.add(
                    Component.text("レア度: " + species.rarity().jaLabel(), color)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text(
                                    String.format(
                                            Locale.US,
                                            "サイズ: %.1f cm / %.2f kg",
                                            fish.sizeCm(),
                                            fish.weightKg()),
                                    NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false));
            lore.add(
                    Component.text("査定額: " + price + " コイン", NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false));
            if (!fish.catcherName().isBlank()) {
                lore.add(
                        Component.text("釣獲者: " + fish.catcherName(), NamedTextColor.DARK_GRAY)
                                .decoration(TextDecoration.ITALIC, false));
            }
            if (fish.minigameBonus()) {
                lore.add(
                        Component.text("★ 引き上げ成功 (+30%)", NamedTextColor.GREEN)
                                .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            applyFishItemModel(meta, species);
            writeFishPdc(meta.getPersistentDataContainer(), fish);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static Optional<StoredFish> readFish(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? Optional.empty() : readFishPdc(meta.getPersistentDataContainer());
    }

    public static boolean isCustomFish(ItemStack stack) {
        return readFish(stack).isPresent();
    }

    public static ItemStack createBaitItem(BaitType bait, int amount) {
        ItemStack stack = new ItemStack(bait.material(), Math.max(1, amount));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(bait.jaName(), NamedTextColor.AQUA)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text(bait.description(), NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("オフハンドまたはインベントリ所持で自動消費", NamedTextColor.DARK_GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            writeBaitPdc(meta.getPersistentDataContainer(), bait);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static Optional<BaitType> readBait(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? Optional.empty() : readBaitPdc(meta.getPersistentDataContainer());
    }

    public static ItemStack createDisplayKitItem(DisplayKitKind kind, int amount) {
        ItemStack stack = new ItemStack(kind.material(), Math.max(1, amount));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(
                    Component.text(kind.jaName(), NamedTextColor.GOLD)
                            .decoration(TextDecoration.ITALIC, false));
            meta.lore(
                    List.of(
                            Component.text(kind.description(), NamedTextColor.GRAY)
                                    .decoration(TextDecoration.ITALIC, false),
                            Component.text("設置後、右クリックで魚を展示 / Shift+左クリックで回収", NamedTextColor.DARK_GRAY)
                                    .decoration(TextDecoration.ITALIC, false)));
            writeKitPdc(meta.getPersistentDataContainer(), kind);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static Optional<DisplayKitKind> readDisplayKit(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        return meta == null ? Optional.empty() : readKitPdc(meta.getPersistentDataContainer());
    }

    private static NamedTextColor rarityColor(FishRarity rarity) {
        return switch (rarity) {
            case COMMON -> NamedTextColor.WHITE;
            case UNCOMMON -> NamedTextColor.GREEN;
            case RARE -> NamedTextColor.BLUE;
            case EPIC -> NamedTextColor.DARK_PURPLE;
            case LEGENDARY -> NamedTextColor.GOLD;
        };
    }
}
