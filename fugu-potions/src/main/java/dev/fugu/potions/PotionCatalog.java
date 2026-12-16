package dev.fugu.potions;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class PotionCatalog implements PotionItemService {
    public static final String ALCHEMY_FURNACE_ID = "alchemy_cauldron";
    public static final long DEFAULT_FURNACE_SHOP_PRICE = 5000L;

    private final PotionItems items;
    private final List<PotionOffers.Offer> offers;
    private final long furnaceShopPrice;

    private PotionCatalog(PotionItems items, List<PotionOffers.Offer> offers, long furnaceShopPrice) {
        this.items = items;
        this.offers = offers;
        this.furnaceShopPrice = furnaceShopPrice;
    }

    public static PotionCatalog load(JavaPlugin plugin, PotionItems items) {
        return load(plugin == null ? null : plugin.getConfig(), items);
    }

    public static PotionCatalog load(FileConfiguration config, PotionItems items) {
        List<PotionOffers.Offer> loaded = new ArrayList<>();
        for (PotionOffers.Offer def : PotionOffers.defaults()) {
            String base = "kinds." + def.kindId();
            boolean enabled = def.enabled();
            long price = def.shopPrice();
            String ingredient = def.ingredient();
            if (config != null) {
                if (config.contains(base + ".enabled")) {
                    enabled = config.getBoolean(base + ".enabled");
                }
                if (config.contains(base + ".shop-price")) {
                    price = config.getLong(base + ".shop-price");
                }
                if (config.contains(base + ".brew-ingredient")) {
                    String key = PotionOffers.ingredientKey(config.getString(base + ".brew-ingredient"));
                    ingredient = key == null ? "" : key;
                }
            }
            loaded.add(new PotionOffers.Offer(def.kindId(), enabled, price, ingredient));
        }
        long furnacePrice = DEFAULT_FURNACE_SHOP_PRICE;
        if (config != null && config.contains("alchemy.furnace-shop-price")) {
            long raw = config.getLong("alchemy.furnace-shop-price", DEFAULT_FURNACE_SHOP_PRICE);
            furnacePrice = raw > 0L ? raw : 0L;
        }
        return new PotionCatalog(items, List.copyOf(loaded), furnacePrice);
    }

    public List<PotionOffers.Offer> offers() {
        return offers;
    }

    @Override
    public ItemStack create(String kindId, int amount) {
        if (amount < 1 || amount > 99) {
            return null;
        }
        if (ALCHEMY_FURNACE_ID.equals(kindId)) {
            // B-238: the alchemy furnace is equipment-only (PotionEquipmentProvider -> Core mail);
            // the legacy direct-sale route must never mint it (duplication 0).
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
    public List<String> shopKinds() {
        // B-238: shopKinds() is the potion-only shelf. The 2x2 alchemy furnace was separated
        // out — it is sold solely as trader equipment (see PotionEquipmentProvider), so the
        // legacy direct-sale listing and the equipment path can never duplicate each other.
        // price(ALCHEMY_FURNACE_ID) stays as the canonical price source for the provider.
        return kinds();
    }

    @Override
    public String displayName(String kindId) {
        if (ALCHEMY_FURNACE_ID.equals(kindId)) {
            return PotionTexts.cauldronName();
        }
        return PotionItemService.super.displayName(kindId);
    }

    @Override
    public boolean isFuguPotion(ItemStack stack) {
        return items.kindOf(stack) != null || items.isCauldronItem(stack);
    }

    @Override
    public long price(String kindId) {
        if (ALCHEMY_FURNACE_ID.equals(kindId)) {
            return furnaceShopPrice > 0L ? furnaceShopPrice : 0L;
        }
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
