package dev.fugu.potions;

import dev.fugu.potions.alchemy.AlchemyRecipeCatalog;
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
    private final boolean bossPotionsEnabled;

    private PotionCatalog(
            PotionItems items, List<PotionOffers.Offer> offers, long furnaceShopPrice, boolean bossPotionsEnabled) {
        this.items = items;
        this.offers = offers;
        this.furnaceShopPrice = furnaceShopPrice;
        this.bossPotionsEnabled = bossPotionsEnabled;
    }

    public static PotionCatalog load(JavaPlugin plugin, PotionItems items) {
        return load(plugin == null ? null : plugin.getConfig(), items);
    }

    public static PotionCatalog load(FileConfiguration config, PotionItems items) {
        // B-251: 王殺し霊薬の解禁ゲート（既定 OFF）。OFF のとき 4 種は全経路で無効化する。
        boolean bossEnabled = config != null && config.getBoolean("boss-potions.enabled", false);
        AlchemyRecipeCatalog.setBossPotionsEnabled(bossEnabled);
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
            PotionKind defKind = PotionKind.byId(def.kindId());
            if (defKind != null && defKind.isBossPrep() && !bossEnabled) {
                enabled = false;
            }
            loaded.add(new PotionOffers.Offer(def.kindId(), enabled, price, ingredient));
        }
        long furnacePrice = DEFAULT_FURNACE_SHOP_PRICE;
        if (config != null && config.contains("alchemy.furnace-shop-price")) {
            long raw = config.getLong("alchemy.furnace-shop-price", DEFAULT_FURNACE_SHOP_PRICE);
            furnacePrice = raw > 0L ? raw : 0L;
        }
        return new PotionCatalog(items, List.copyOf(loaded), furnacePrice, bossEnabled);
    }

    public List<PotionOffers.Offer> offers() {
        return offers;
    }

    /** B-251 王殺し霊薬の解禁ゲート（{@code boss-potions.enabled}、既定 false）。 */
    public boolean bossPotionsEnabled() {
        return bossPotionsEnabled;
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
        if (kind.isBossPrep() && !bossPotionsEnabled) {
            return null;
        }
        return items.create(kind, amount);
    }

    @Override
    public List<String> kinds() {
        // 王殺し霊薬は汎用霊薬一覧（店・ランダム配布の母集団）に含めない（禁断の錬金炉専用）。
        List<String> ids = new ArrayList<>();
        for (PotionOffers.Offer offer : offers) {
            if (!offer.enabled()) {
                continue;
            }
            PotionKind kind = PotionKind.byId(offer.kindId());
            if (kind != null && kind.isBossPrep()) {
                continue;
            }
            ids.add(offer.kindId());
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
        PotionKind kind = PotionKind.byId(kindId);
        if (kind != null && kind.isBossPrep()) {
            return 0L;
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
