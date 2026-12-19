package dev.fugu.potions;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import java.util.List;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * B-238 equipment catalog provider for {@code FuguPotions} (trader {@code potion}, design §2.1
 * row 15): the single 2x2「禁断の錬金炉」SKU. Canonical price is {@code alchemy.furnace-shop-price}
 * via {@link PotionCatalog#price} (coins) converted exactly once to minor ({@code ×100}); a
 * non-positive price removes the offer entirely (never free). The furnace item itself is built by
 * {@link PotionItems#createCauldronItem} and additionally stamped with {@code fugu:trader_equipment}
 * so Core's {@code MailboxItemPayloadVerifier} can seal it — the legacy {@code shopKinds()} direct
 * sale no longer lists or mints it (duplication 0).
 */
public final class PotionEquipmentProvider implements TraderEquipmentProvider {
    public static final String PROVIDER_ID = "fugu-potions";
    public static final String TRADER_ID = "potion";
    public static final String STABLE_KEY = "EQ:fugu-potions:alchemy_cauldron";
    public static final NamespacedKey TRADER_EQUIPMENT_KEY =
            new NamespacedKey("fugu", "trader_equipment");

    private final PotionCatalog catalog;
    private final PotionItems items;

    public PotionEquipmentProvider(PotionCatalog catalog, PotionItems items) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.items = Objects.requireNonNull(items, "items");
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public String traderId() {
        return TRADER_ID;
    }

    /** Canonical furnace price in minor units, or {@code -1} when the SKU is not sellable. */
    static long furnacePriceMinor(PotionCatalog catalog) {
        long priceCoins = catalog.price(PotionCatalog.ALCHEMY_FURNACE_ID);
        if (priceCoins < 1L) {
            return -1L;
        }
        long priceMinor;
        try {
            priceMinor = Math.multiplyExact(priceCoins, 100L);
        } catch (ArithmeticException ex) {
            return -1L;
        }
        return priceMinor >= 1L && priceMinor <= TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR
                ? priceMinor
                : -1L;
    }

    @Override
    public List<EquipmentOffer> catalogOffers() {
        long priceMinor = furnacePriceMinor(catalog);
        if (priceMinor < 1L) {
            return List.of();
        }
        return List.of(new EquipmentOffer(
                STABLE_KEY,
                TRADER_ID,
                PROVIDER_ID,
                priceMinor,
                1,
                1,
                Material.CAULDRON.getKey().toString(),
                "fugu_potions:alchemy_furnace_item",
                false));
    }

    @Override
    public EligibilityResult checkEligibility(EligibilityRequest request) {
        Objects.requireNonNull(request, "request");
        if (!STABLE_KEY.equals(request.stableKey())) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, "unknown potion equipment SKU");
        }
        if (!request.optionArg().isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.OPTION_ARG_MISMATCH, "alchemy furnace has no option argument");
        }
        if (furnacePriceMinor(catalog) < 1L) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "alchemy furnace price out of range");
        }
        return EligibilityResult.ok();
    }

    @Override
    public byte[] buildUnitItemBytes(BuildUnitItemRequest request) {
        Objects.requireNonNull(request, "request");
        if (!STABLE_KEY.equals(request.stableKey())) {
            throw new IllegalArgumentException("unknown potion equipment SKU: " + request.stableKey());
        }
        if (!request.optionArg().isEmpty()) {
            throw new IllegalArgumentException("optionArg must be empty for " + request.stableKey());
        }
        ItemStack item = items.createCauldronItem(1);
        item.setAmount(1);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.getPersistentDataContainer().set(
                    TRADER_EQUIPMENT_KEY, PersistentDataType.STRING, STABLE_KEY);
            item.setItemMeta(meta);
        }
        return item.serializeAsBytes();
    }
}
