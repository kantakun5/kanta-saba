package dev.fugu.villager;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Softdepend on FuguCooking (B-240). Class refs are only reached when that plugin is enabled, so
 * an absent or disabled FuguCooking is a complete no-op (mirrors {@link PotionSoftDep}).
 *
 * <p>Service contract: {@code dev.fugu.cooking.api.CookingShopCatalogService} (Wave 1A) with
 * {@code utensilIds / priceCoins / displayName / iconMaterial / loreLines / createUtensil /
 * isCookingEquipment}.
 */
final class CookingSoftDep {
    /**
     * B-238: the five placeable utensils are equipment (fugu-cooking provider). They remain on
     * the Maron shelf (27 entries) but are bought through the coordinator/Core-mail path, never
     * direct-charge duplicates, and never fail-open when the provider is absent.
     */
    static final java.util.Set<String> EQUIPMENT_UTENSIL_IDS =
            java.util.Set.of(
                    "iron_skillet", "cutting_board", "stone_oven", "cafe_counter", "smoker_hearth");

    private CookingSoftDep() {}

    static boolean isEquipmentUtensil(String utensilId) {
        return utensilId != null && EQUIPMENT_UTENSIL_IDS.contains(utensilId);
    }

    /** Canonical equipment stable key for a utensil ({@code EQ:fugu-cooking:<id>}). */
    static String equipmentStableKey(String utensilId) {
        return "EQ:fugu-cooking:" + utensilId;
    }

    static boolean available() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguCooking");
        return plugin != null && plugin.isEnabled();
    }

    static List<String> utensilIds() {
        dev.fugu.cooking.api.CookingShopCatalogService svc = service();
        if (svc == null) {
            return List.of();
        }
        List<String> ids = svc.utensilIds();
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<String> priced = new ArrayList<>();
        for (String id : ids) {
            if (id != null && !id.isBlank() && svc.priceCoins(id) > 0L) {
                priced.add(id);
            }
        }
        return List.copyOf(priced);
    }

    static long priceCoins(String utensilId) {
        dev.fugu.cooking.api.CookingShopCatalogService svc = service();
        if (svc == null || utensilId == null) {
            return 0L;
        }
        return Math.max(0L, svc.priceCoins(utensilId));
    }

    static String displayName(String utensilId) {
        if (utensilId == null) {
            return "";
        }
        dev.fugu.cooking.api.CookingShopCatalogService svc = service();
        if (svc != null) {
            String name = svc.displayName(utensilId);
            if (name != null && !name.isBlank()) {
                return name;
            }
        }
        return utensilId;
    }

    static String iconMaterial(String utensilId) {
        dev.fugu.cooking.api.CookingShopCatalogService svc = service();
        if (svc != null && utensilId != null) {
            String material = svc.iconMaterial(utensilId);
            if (material != null && !material.isBlank()) {
                return material.trim();
            }
        }
        return "PAPER";
    }

    static List<String> loreLines(String utensilId) {
        dev.fugu.cooking.api.CookingShopCatalogService svc = service();
        if (svc == null || utensilId == null) {
            return List.of();
        }
        List<String> lines = svc.loreLines(utensilId);
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            if (line != null) {
                out.add(line);
            }
        }
        return List.copyOf(out);
    }

    static ItemStack createUtensil(String utensilId) {
        dev.fugu.cooking.api.CookingShopCatalogService svc = service();
        if (svc == null || utensilId == null) {
            return null;
        }
        return svc.createUtensil(utensilId);
    }

    static boolean isCookingEquipment(ItemStack stack) {
        dev.fugu.cooking.api.CookingShopCatalogService svc = service();
        return svc != null && stack != null && svc.isCookingEquipment(stack);
    }

    private static dev.fugu.cooking.api.CookingShopCatalogService service() {
        if (!available()) {
            return null;
        }
        try {
            return Bukkit.getServicesManager().load(dev.fugu.cooking.api.CookingShopCatalogService.class);
        } catch (RuntimeException | LinkageError ex) {
            // FuguCooking present but its shop service unavailable/mismatched: stay harmless.
            return null;
        }
    }
}
