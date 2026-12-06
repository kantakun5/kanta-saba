package dev.fugu.potions;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class PotionCatalog implements PotionItemService {
    private final PotionItems items;
    private final List<PotionOffers.Offer> offers;

    private PotionCatalog(PotionItems items, List<PotionOffers.Offer> offers) {
        this.items = items;
        this.offers = offers;
    }

    public static PotionCatalog load(JavaPlugin plugin, PotionItems items) {
        FileConfiguration config = plugin.getConfig();
        List<PotionOffers.Offer> loaded = new ArrayList<>();
        for (PotionOffers.Offer def : PotionOffers.defaults()) {
            String base = "kinds." + def.kindId();
            boolean enabled = def.enabled();
            if (config.contains(base + ".enabled")) {
                enabled = config.getBoolean(base + ".enabled");
            }
            long price = def.shopPrice();
            if (config.contains(base + ".shop-price")) {
                price = config.getLong(base + ".shop-price");
            }
            String ingredient = def.ingredient();
            if (config.contains(base + ".brew-ingredient")) {
                String key = PotionOffers.ingredientKey(config.getString(base + ".brew-ingredient"));
                ingredient = key == null ? "" : key;
            }
            loaded.add(new PotionOffers.Offer(def.kindId(), enabled, price, ingredient));
        }
        return new PotionCatalog(items, List.copyOf(loaded));
    }

    public List<PotionOffers.Offer> offers() {
        return offers;
    }

    @Override
    public ItemStack create(String kindId, int amount) {
        if (amount < 1 || amount > 99) {
            return null;
        }
        PotionOffers.Offer offer = find(kindId);
        if (offer == null || !offer.enabled()) {
            return null;
        }
        PotionKind kind = PotionKind.byId(offer.kindId());
        if (kind == null) {
            return null;
        }
        return items.create(kind, amount);
    }

    @Override
    public List<String> kinds() {
        List<String> ids = new ArrayList<>();
        for (PotionOffers.Offer offer : offers) {
            if (offer.enabled()) {
                ids.add(offer.kindId());
            }
        }
        return List.copyOf(ids);
    }

    @Override
    public boolean isFuguPotion(ItemStack stack) {
        return items.kindOf(stack) != null;
    }

    @Override
    public long price(String kindId) {
        PotionOffers.Offer offer = find(kindId);
        if (offer == null || !offer.enabled() || offer.shopPrice() < 1L) {
            return 0L;
        }
        return offer.shopPrice();
    }

    private PotionOffers.Offer find(String kindId) {
        PotionKind kind = PotionKind.byId(kindId);
        if (kind == null) {
            return null;
        }
        for (PotionOffers.Offer offer : offers) {
            if (offer.kindId().equals(kind.id())) {
                return offer;
            }
        }
        return null;
    }
}
