package dev.fugu.fishing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Material;

/**
 * Authoritative catalog of fishing baits and display kits available in the shop.
 */
public final class FishingShopCatalog {
    public static final String CATEGORY_BAIT = "BAIT";
    public static final String CATEGORY_DISPLAY = "DISPLAY";

    public record ShopItem(
            String id,
            String jaName,
            String category,
            Material material,
            long priceCoins,
            int bundleCount,
            String description,
            BaitType baitType,
            DisplayKitKind displayKitKind) {}

    private static final List<ShopItem> ALL;
    private static final Map<String, ShopItem> BY_ID;

    static {
        List<ShopItem> items = new ArrayList<>();
        for (BaitType bait : BaitType.values()) {
            items.add(
                    new ShopItem(
                            bait.id(),
                            bait.jaName(),
                            CATEGORY_BAIT,
                            bait.material(),
                            bait.priceCoins(),
                            bait.bundleCount(),
                            bait.description(),
                            bait,
                            null));
        }
        for (DisplayKitKind kit : DisplayKitKind.values()) {
            items.add(
                    new ShopItem(
                            kit.id(),
                            kit.jaName(),
                            CATEGORY_DISPLAY,
                            kit.material(),
                            kit.priceCoins(),
                            kit.bundleCount(),
                            kit.description(),
                            null,
                            kit));
        }
        ALL = Collections.unmodifiableList(items);
        Map<String, ShopItem> map = new LinkedHashMap<>();
        for (ShopItem item : items) {
            map.put(item.id(), item);
        }
        BY_ID = Collections.unmodifiableMap(map);
    }

    private FishingShopCatalog() {}

    public static List<ShopItem> all() {
        return ALL;
    }

    public static Optional<ShopItem> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id.trim().toLowerCase(Locale.ROOT)));
    }
}
