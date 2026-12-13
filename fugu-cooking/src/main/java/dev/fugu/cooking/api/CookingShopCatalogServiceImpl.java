package dev.fugu.cooking.api;

import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.items.CookingItems;
import java.util.List;
import org.bukkit.inventory.ItemStack;

/** B-240 shop catalog SPI backed by the live {@link CookingConfig} prices. */
public final class CookingShopCatalogServiceImpl implements CookingShopCatalogService {
    private final CookingConfig config;

    public CookingShopCatalogServiceImpl(CookingConfig config) {
        this.config = config == null ? CookingConfig.defaults() : config;
    }

    @Override
    public List<String> utensilIds() {
        return List.of(
                UtensilType.IRON_SKILLET.id(),
                UtensilType.CUTTING_BOARD.id(),
                UtensilType.STONE_OVEN.id(),
                UtensilType.CAFE_COUNTER.id(),
                UtensilType.SMOKER_HEARTH.id());
    }

    @Override
    public long priceCoins(String utensilId) {
        return UtensilType.byId(utensilId)
                .map(type -> config.utensilPriceCoins(type))
                .orElse(0L);
    }

    @Override
    public String displayName(String utensilId) {
        return UtensilType.byId(utensilId)
                .map(UtensilType::displayName)
                .orElse(utensilId == null ? "" : utensilId.strip());
    }

    @Override
    public String iconMaterial(String utensilId) {
        return UtensilType.byId(utensilId)
                .map(type -> switch (type) {
                    case IRON_SKILLET -> "IRON_INGOT";
                    case CUTTING_BOARD -> "OAK_SLAB";
                    case STONE_OVEN -> "FURNACE";
                    case CAFE_COUNTER -> "CAKE";
                    case SMOKER_HEARTH -> "SMOKER";
                })
                .orElse("PAPER");
    }

    @Override
    public List<String> loreLines(String utensilId) {
        return UtensilType.byId(utensilId)
                .map(type -> List.of(
                        placementHint(type),
                        flavorLine(type),
                        "対応器具: " + type.station().displayName(),
                        "価格: " + config.utensilPriceCoins(type) + " コイン"))
                .orElse(List.of());
    }

    @Override
    public ItemStack createUtensil(String utensilId) {
        return UtensilType.byId(utensilId)
                .map(type -> CookingItems.createUtensil(type, 1))
                .orElse(null);
    }

    @Override
    public boolean isCookingEquipment(ItemStack stack) {
        return CookingItems.isUtensil(stack);
    }

    private static String placementHint(UtensilType type) {
        return switch (type) {
            case IRON_SKILLET -> "焚き火の上に右クリックで設置";
            case CUTTING_BOARD, STONE_OVEN, CAFE_COUNTER, SMOKER_HEARTH ->
                    "固体ブロックの上面に右クリックで設置";
        };
    }

    private static String flavorLine(UtensilType type) {
        return switch (type) {
            case IRON_SKILLET -> "視点を上に振って豪快フランベ調理！";
            case CUTTING_BOARD -> "リズム切りで丁寧に下ごしらえ！";
            case STONE_OVEN -> "黄金の焼き色帯で取り出す石窯焼き！";
            case CAFE_COUNTER -> "シェイク→クリーム→仕上げの3段階盛り付け！";
            case SMOKER_HEARTH -> "120秒から回収可・360秒で★3確定の燻製器！";
        };
    }
}
