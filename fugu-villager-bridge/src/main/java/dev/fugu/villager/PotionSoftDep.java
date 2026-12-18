package dev.fugu.villager;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/** Softdepend on FuguPotions. Class refs are only reached when that plugin is enabled. */
final class PotionSoftDep {
    /** B-238: the 2x2 alchemy furnace is equipment (fugu-potions provider), never a direct sale. */
    static final String ALCHEMY_CAULDRON_KIND = "alchemy_cauldron";

    private PotionSoftDep() {}

    static boolean isAlchemyCauldronKind(String kindId) {
        return ALCHEMY_CAULDRON_KIND.equals(kindId);
    }

    static boolean available() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguPotions");
        return plugin != null && plugin.isEnabled();
    }

    static List<String> pricedKinds() {
        dev.fugu.potions.PotionItemService svc = service();
        if (svc == null) {
            return List.of();
        }
        List<String> ids = svc.shopKinds();
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<String> priced = new ArrayList<>();
        for (String id : ids) {
            // B-238: exclude the alchemy furnace from the direct potion shelf (duplication 0);
            // it is sold as equipment through the provider/coordinator path instead.
            if (id != null && !isAlchemyCauldronKind(id) && svc.price(id) > 0L) {
                priced.add(id);
            }
        }
        return List.copyOf(priced);
    }

    static long priceCoins(String kindId) {
        dev.fugu.potions.PotionItemService svc = service();
        if (svc == null || kindId == null) {
            return 0L;
        }
        return Math.max(0L, svc.price(kindId));
    }

    static ItemStack create(String kindId, int amount) {
        dev.fugu.potions.PotionItemService svc = service();
        if (svc == null) {
            return null;
        }
        return svc.create(kindId, amount);
    }

    static boolean isFuguPotion(ItemStack stack) {
        dev.fugu.potions.PotionItemService svc = service();
        return svc != null && svc.isFuguPotion(stack);
    }

    static String displayName(String kindId) {
        if (!available() || kindId == null) {
            return kindId == null ? "" : kindId;
        }
        dev.fugu.potions.PotionItemService svc = service();
        if (svc != null) {
            String name = svc.displayName(kindId);
            if (name != null && !name.isBlank()) {
                return name;
            }
        }
        dev.fugu.potions.PotionKind kind = dev.fugu.potions.PotionKind.byId(kindId);
        return kind == null ? kindId : dev.fugu.potions.PotionTexts.name(kind);
    }

    private static dev.fugu.potions.PotionItemService service() {
        if (!available()) {
            return null;
        }
        return Bukkit.getServicesManager().load(dev.fugu.potions.PotionItemService.class);
    }
}
