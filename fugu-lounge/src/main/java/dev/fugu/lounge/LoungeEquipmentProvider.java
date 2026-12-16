package dev.fugu.lounge;

import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentProvider;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeType;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * B-238 equipment catalog provider for {@code FuguLounge} (trader {@code blocks}, design §2.1
 * rows 1–7). Prices come from the single canonical source {@code prices.*-coins} via {@link
 * LoungeConfig#priceMinor}; the life-game table is exposed only while {@code
 * lifegame.public-purchase-enabled} is true (new installs default {@code true} in both the
 * template and code, an existing {@code false} is respected and yields the 6-item catalog).
 * Purchases stay fail-closed while the legacy {@code lounge_claims} PURCHASE migration gate is
 * not clear. Shared 3D tables remain freely playable — this provider only gates buying the
 * furniture item, never playing on an installed table.
 */
public final class LoungeEquipmentProvider implements TraderEquipmentProvider {
    public static final String PROVIDER_ID = "fugu-lounge";
    public static final String TRADER_ID = "blocks";
    public static final String STABLE_KEY_PREFIX = "EQ:fugu-lounge:";
    public static final NamespacedKey TRADER_EQUIPMENT_KEY =
            new NamespacedKey("fugu", "trader_equipment");

    private final Supplier<LoungeConfig> configSupplier;
    private final BooleanSupplier legacyGateOpen;
    private volatile Predicate<UUID> purchaseBlockedCheck = id -> false;

    public LoungeEquipmentProvider(Supplier<LoungeConfig> configSupplier, BooleanSupplier legacyGateOpen) {
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.legacyGateOpen = Objects.requireNonNull(legacyGateOpen, "legacyGateOpen");
    }

    /** Settlement-in-progress guard (same predicate the installation manager uses for purchases). */
    public void setPurchaseBlockedCheck(Predicate<UUID> purchaseBlockedCheck) {
        this.purchaseBlockedCheck = purchaseBlockedCheck == null ? id -> false : purchaseBlockedCheck;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public String traderId() {
        return TRADER_ID;
    }

    public static String stableKeyFor(LoungeType type) {
        return STABLE_KEY_PREFIX + LoungeItems.itemToken(Objects.requireNonNull(type, "type"));
    }

    public static Optional<LoungeType> typeForStableKey(String stableKey) {
        if (stableKey == null || !stableKey.startsWith(STABLE_KEY_PREFIX)) {
            return Optional.empty();
        }
        String token = stableKey.substring(STABLE_KEY_PREFIX.length());
        for (LoungeType type : LoungeType.values()) {
            if (type.key().equals(token)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }

    /** One canonical offer (design §2.1); {@code priceMinor} must already be in range. */
    public static EquipmentOffer offerFor(LoungeType type, long priceMinor) {
        Objects.requireNonNull(type, "type");
        return new EquipmentOffer(
                stableKeyFor(type),
                TRADER_ID,
                PROVIDER_ID,
                priceMinor,
                1,
                1,
                LoungeItems.baseMaterial(type).getKey().toString(),
                "fugu_lounge:" + LoungeItems.itemModelId(type),
                false);
    }

    private static boolean priceInRange(long priceMinor) {
        return priceMinor >= 1L && priceMinor <= TraderEquipmentService.MAX_EQUIPMENT_PRICE_MINOR;
    }

    @Override
    public List<EquipmentOffer> catalogOffers() {
        // Design §2.1/§8.2 (Gate-3 P2): while the legacy PURCHASE migration gate is closed the
        // catalog is empty, so display and purchase eligibility (checkEligibility, which already
        // rejects with PURCHASES_DISABLED) can never diverge. Fail-closed on gate errors too.
        try {
            if (!legacyGateOpen.getAsBoolean()) {
                return List.of();
            }
        } catch (RuntimeException ex) {
            return List.of();
        }
        LoungeConfig config = configSupplier.get();
        if (config == null) {
            return List.of();
        }
        List<EquipmentOffer> offers = new ArrayList<>();
        for (LoungeType type : LoungeType.values()) {
            if (!LoungeInstallationManager.isPublicPurchaseAllowed(config, type)) {
                continue;
            }
            long priceMinor = config.priceMinor(type);
            if (!priceInRange(priceMinor)) {
                continue;
            }
            offers.add(offerFor(type, priceMinor));
        }
        return List.copyOf(offers);
    }

    @Override
    public EligibilityResult checkEligibility(EligibilityRequest request) {
        Objects.requireNonNull(request, "request");
        Optional<LoungeType> typeOpt = typeForStableKey(request.stableKey());
        if (typeOpt.isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.CONTRACT_VERSION_MISMATCH, "unknown lounge equipment SKU");
        }
        if (!request.optionArg().isEmpty()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.OPTION_ARG_MISMATCH, "lounge equipment has no option argument");
        }
        if (!legacyGateOpen.getAsBoolean()) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PURCHASES_DISABLED, "legacy PURCHASE migration gate closed");
        }
        LoungeConfig config = configSupplier.get();
        if (config == null) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PURCHASES_DISABLED, "lounge config unavailable");
        }
        LoungeType type = typeOpt.get();
        if (!LoungeInstallationManager.isPublicPurchaseAllowed(config, type)) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PURCHASES_DISABLED, "life game table is not publicly purchasable");
        }
        if (!priceInRange(config.priceMinor(type))) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH, "lounge price out of range");
        }
        boolean blocked;
        try {
            blocked = purchaseBlockedCheck.test(request.playerId());
        } catch (RuntimeException ex) {
            blocked = true;
        }
        if (blocked) {
            return EligibilityResult.rejected(
                    EquipmentRejectReason.INELIGIBLE_OWNERSHIP_LIMIT, "settlement in progress");
        }
        return EligibilityResult.ok();
    }

    @Override
    public byte[] buildUnitItemBytes(BuildUnitItemRequest request) {
        Objects.requireNonNull(request, "request");
        LoungeType type = typeForStableKey(request.stableKey())
                .orElseThrow(() -> new IllegalArgumentException(
                        "unknown lounge equipment SKU: " + request.stableKey()));
        if (!request.optionArg().isEmpty()) {
            throw new IllegalArgumentException("optionArg must be empty for " + request.stableKey());
        }
        ItemStack item = LoungeItems.createPlaceableItem(type);
        item.setAmount(1);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.getPersistentDataContainer().set(
                    TRADER_EQUIPMENT_KEY, PersistentDataType.STRING, stableKeyFor(type));
            item.setItemMeta(meta);
        }
        return item.serializeAsBytes();
    }
}
