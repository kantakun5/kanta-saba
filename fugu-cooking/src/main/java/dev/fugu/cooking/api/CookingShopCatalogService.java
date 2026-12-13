package dev.fugu.cooking.api;

import java.util.List;
import org.bukkit.inventory.ItemStack;

public interface CookingShopCatalogService {
    List<String> utensilIds();
    long priceCoins(String utensilId);
    String displayName(String utensilId);
    String iconMaterial(String utensilId);
    List<String> loreLines(String utensilId);
    ItemStack createUtensil(String utensilId);
    boolean isCookingEquipment(ItemStack stack);
}
