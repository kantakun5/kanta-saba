package dev.fugu.cooking.items;

import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.core.CookingKeys;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Zero-dependency reader for B-184 {@code fugu_fishing:*} PDC metadata with malformed-data resilience,
 * plus a test fish builder for {@code /cook admin givefish}.
 */
public final class FishingPdcReader {
    public record CaughtFishData(FishBonusLogic.FishInput fishInput, String catcherName) {}

    private FishingPdcReader() {}

    public static Optional<FishBonusLogic.FishInput> readFish(ItemStack stack) {
        return readCaughtFish(stack).map(CaughtFishData::fishInput);
    }

    /** headless 安全なエア判定。 */
    private static boolean isAirType(Material type) {
        if (type == null || type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR) {
            return type != null;
        }
        try {
            return type.isAir();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    public static Optional<String> readCatcherName(ItemStack stack) {
        if (stack == null || isAirType(stack.getType()) || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        String name = readSafeString(meta.getPersistentDataContainer(), CookingKeys.FISHING_CATCHER_NAME);
        return name.isEmpty() ? Optional.empty() : Optional.of(name);
    }

    public static Optional<CaughtFishData> readCaughtFish(ItemStack stack) {
        if (stack == null || isAirType(stack.getType()) || !stack.hasItemMeta()) {
            return Optional.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return Optional.empty();
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        String rawFishId = readSafeString(pdc, CookingKeys.FISHING_FISH_ID);
        if (rawFishId.isEmpty()) {
            return Optional.empty();
        }
        String fishId = rawFishId.toLowerCase(Locale.ROOT);
        String rawRarity = readSafeString(pdc, CookingKeys.FISHING_RARITY);
        FishBonusLogic.FishRarity rarity = resolveRarity(fishId, rawRarity);
        double sizeCm = readSafeDouble(pdc, CookingKeys.FISHING_SIZE_CM);
        double weightKg = readSafeDouble(pdc, CookingKeys.FISHING_WEIGHT_KG);
        String catcherUuid = readSafeString(pdc, CookingKeys.FISHING_CATCHER_UUID);
        String catcherName = readSafeString(pdc, CookingKeys.FISHING_CATCHER_NAME);
        long caughtAt = readSafeLong(pdc, CookingKeys.FISHING_CAUGHT_AT);

        FishBonusLogic.FishInput input = new FishBonusLogic.FishInput(
                fishId, rarity, sizeCm, weightKg, catcherUuid, catcherName, caughtAt);
        return Optional.of(new CaughtFishData(input, catcherName));
    }

    public static String formatFishCredit(FishBonusLogic.FishInput fish, String catcherName) {
        return FishBonusLogic.formatFishCredit(fish, catcherName);
    }

    public static ItemStack createTestFishItem(String fishId, double sizeCm, String catcherName) {
        return createTestFishItem(fishId, null, sizeCm, null, catcherName);
    }

    public static ItemStack createTestFishItem(
            String fishId,
            FishBonusLogic.FishRarity overrideRarity,
            double sizeCm,
            UUID catcherUuid,
            String catcherName) {
        String normId = (fishId == null || fishId.isBlank()) ? "torafugu" : fishId.strip().toLowerCase(Locale.ROOT);
        FishBonusLogic.FishRarity rarity = overrideRarity != null
                ? overrideRarity
                : FishBonusLogic.findSpecies(normId)
                        .map(FishBonusLogic.FishSpecies::rarity)
                        .orElse(FishBonusLogic.FishRarity.COMMON);
        double safeSize = Double.isFinite(sizeCm) && sizeCm > 0.0 ? sizeCm : 45.0;
        double weightKg = Math.round(safeSize * 0.12 * 10.0) / 10.0;
        String safeUuid = catcherUuid == null ? "" : catcherUuid.toString();
        String safeName = (catcherName == null || catcherName.isBlank()) ? "釣り師" : catcherName.strip();
        long now = System.currentTimeMillis();

        Material base = chooseFishMaterial(normId, rarity);
        ItemStack stack = new ItemStack(base, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(CookingKeys.FISHING_FISH_ID, PersistentDataType.STRING, normId);
            pdc.set(CookingKeys.FISHING_RARITY, PersistentDataType.STRING, rarity.name());
            pdc.set(CookingKeys.FISHING_SIZE_CM, PersistentDataType.DOUBLE, safeSize);
            pdc.set(CookingKeys.FISHING_WEIGHT_KG, PersistentDataType.DOUBLE, weightKg);
            pdc.set(CookingKeys.FISHING_CATCHER_UUID, PersistentDataType.STRING, safeUuid);
            pdc.set(CookingKeys.FISHING_CATCHER_NAME, PersistentDataType.STRING, safeName);
            pdc.set(CookingKeys.FISHING_CAUGHT_AT, PersistentDataType.LONG, now);

            String jpName = FishBonusLogic.displayNameFor(normId);
            meta.displayName(Component.text(jpName, rarityColor(rarity))
                    .decoration(TextDecoration.ITALIC, false));
            List<Component> lore = new ArrayList<>();
            lore.add(Component.text("レア度: " + rarity.name(), rarityColor(rarity))
                    .decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text(String.format(Locale.ROOT, "体長: %.1fcm / 重さ: %.1fkg", safeSize, weightKg),
                    NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
            lore.add(Component.text("釣り人: " + safeName, NamedTextColor.AQUA)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(lore);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static Material chooseFishMaterial(String fishId, FishBonusLogic.FishRarity rarity) {
        if (fishId.contains("fugu")) {
            return Material.PUFFERFISH;
        }
        if (fishId.contains("salmon")) {
            return Material.SALMON;
        }
        if (rarity == FishBonusLogic.FishRarity.COMMON) {
            return Material.COD;
        }
        return Material.TROPICAL_FISH;
    }

    private static NamedTextColor rarityColor(FishBonusLogic.FishRarity rarity) {
        return switch (rarity) {
            case LEGENDARY -> NamedTextColor.GOLD;
            case EPIC -> NamedTextColor.LIGHT_PURPLE;
            case RARE -> NamedTextColor.AQUA;
            case UNCOMMON -> NamedTextColor.GREEN;
            default -> NamedTextColor.WHITE;
        };
    }

    private static FishBonusLogic.FishRarity resolveRarity(String fishId, String rawRarity) {
        if (rawRarity != null && !rawRarity.isBlank()) {
            return FishBonusLogic.FishRarity.parse(rawRarity);
        }
        return FishBonusLogic.findSpecies(fishId)
                .map(FishBonusLogic.FishSpecies::rarity)
                .orElse(FishBonusLogic.FishRarity.COMMON);
    }

    private static String readSafeString(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            if (pdc.has(key, PersistentDataType.STRING)) {
                String val = pdc.get(key, PersistentDataType.STRING);
                return val == null ? "" : val.strip();
            }
        } catch (RuntimeException ignored) {
        }
        return "";
    }

    private static double readSafeDouble(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            if (pdc.has(key, PersistentDataType.DOUBLE)) {
                Double d = pdc.get(key, PersistentDataType.DOUBLE);
                return sanitizePositiveFinite(d == null ? 0.0 : d);
            }
            if (pdc.has(key, PersistentDataType.FLOAT)) {
                Float f = pdc.get(key, PersistentDataType.FLOAT);
                return sanitizePositiveFinite(f == null ? 0.0 : f.doubleValue());
            }
            if (pdc.has(key, PersistentDataType.INTEGER)) {
                Integer i = pdc.get(key, PersistentDataType.INTEGER);
                return i == null ? 0.0 : Math.max(0.0, i.doubleValue());
            }
            if (pdc.has(key, PersistentDataType.LONG)) {
                Long l = pdc.get(key, PersistentDataType.LONG);
                return l == null ? 0.0 : Math.max(0.0, l.doubleValue());
            }
            if (pdc.has(key, PersistentDataType.STRING)) {
                String s = pdc.get(key, PersistentDataType.STRING);
                if (s != null && !s.isBlank()) {
                    return sanitizePositiveFinite(Double.parseDouble(s.strip()));
                }
            }
        } catch (RuntimeException ignored) {
        }
        return 0.0;
    }

    private static long readSafeLong(PersistentDataContainer pdc, NamespacedKey key) {
        try {
            if (pdc.has(key, PersistentDataType.LONG)) {
                Long l = pdc.get(key, PersistentDataType.LONG);
                return l == null ? 0L : Math.max(0L, l);
            }
            if (pdc.has(key, PersistentDataType.INTEGER)) {
                Integer i = pdc.get(key, PersistentDataType.INTEGER);
                return i == null ? 0L : Math.max(0L, i.longValue());
            }
            if (pdc.has(key, PersistentDataType.STRING)) {
                String s = pdc.get(key, PersistentDataType.STRING);
                if (s != null && !s.isBlank()) {
                    return Math.max(0L, Long.parseLong(s.strip()));
                }
            }
        } catch (RuntimeException ignored) {
        }
        return 0L;
    }

    private static double sanitizePositiveFinite(double value) {
        return Double.isFinite(value) && value > 0.0 ? value : 0.0;
    }
}
