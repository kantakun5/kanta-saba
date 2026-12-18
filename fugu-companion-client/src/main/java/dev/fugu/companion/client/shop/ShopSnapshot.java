package dev.fugu.companion.client.shop;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Immutable S2C snapshot payload for {@code fugu:shop_s2c} ({@code FSH1} v1). */
public record ShopSnapshot(
        boolean open,
        String view,
        String traderId,
        String traderName,
        String traderGenre,
        String modelId,
        int tier,
        String tierName,
        int reputation,
        int nextTierPoints,
        int tierDiscountBps,
        int haggleDiscountBps,
        int mood,
        int haggleTurnsUsed,
        int haggleTurnsMax,
        boolean haggleLocked,
        boolean aiThinking,
        String emotion,
        String speechText,
        long balanceMinor,
        int currencyScale,
        String searchQuery,
        int page,
        int totalPages,
        String notice,
        List<TraderCard> traders,
        List<BuyEntry> buyItems,
        List<SellEntry> sellItems,
        DeliveryCard delivery,
        List<ChatLine> chatLog,
        int equipmentContractVersion) {

    public static final Set<String> VALID_VIEWS =
            Set.of("HUB", "BUY", "SELL", "DELIVERY", "SEARCH");
    public static final Set<String> VALID_EMOTIONS =
            Set.of("NEUTRAL", "HAPPY", "THINKING", "ANNOYED", "DEAL");
    public static final int MAX_CHAT_LOG = 6;

    public static final ShopSnapshot EMPTY =
            new ShopSnapshot(
                    false,
                    "HUB",
                    "",
                    "",
                    "",
                    "",
                    0,
                    "",
                    0,
                    0,
                    0,
                    0,
                    50,
                    0,
                    4,
                    false,
                    false,
                    "NEUTRAL",
                    "",
                    0L,
                    2,
                    "",
                    0,
                    1,
                    "",
                    List.of(),
                    List.of(),
                    List.of(),
                    DeliveryCard.EMPTY,
                    List.of());

    public ShopSnapshot {
        view = normalizeView(view);
        traderId = nonNull(traderId);
        traderName = nonNull(traderName);
        traderGenre = nonNull(traderGenre);
        modelId = nonNull(modelId);
        tier = Math.max(0, tier);
        tierName = nonNull(tierName);
        reputation = Math.max(0, reputation);
        mood = Math.max(0, Math.min(100, mood));
        haggleTurnsUsed = Math.max(0, haggleTurnsUsed);
        haggleTurnsMax = Math.max(0, haggleTurnsMax);
        emotion = normalizeEmotion(emotion);
        speechText = nonNull(speechText);
        currencyScale = Math.max(0, currencyScale);
        searchQuery = nonNull(searchQuery);
        page = Math.max(0, page);
        totalPages = Math.max(1, totalPages);
        notice = nonNull(notice);
        traders = traders == null ? List.of() : traders.stream().filter(Objects::nonNull).toList();
        buyItems = buyItems == null ? List.of() : buyItems.stream().filter(Objects::nonNull).toList();
        sellItems = sellItems == null ? List.of() : sellItems.stream().filter(Objects::nonNull).toList();
        delivery = delivery == null ? DeliveryCard.EMPTY : delivery;
        if (chatLog == null) {
            chatLog = List.of();
        } else {
            List<ChatLine> cleaned = chatLog.stream().filter(Objects::nonNull).toList();
            if (cleaned.size() > MAX_CHAT_LOG) {
                cleaned = List.copyOf(cleaned.subList(cleaned.size() - MAX_CHAT_LOG, cleaned.size()));
            }
            chatLog = cleaned;
        }
    }

    /** Legacy (pre-B-238) construction: no equipment contract version (defaults to {@code 0}). */
    public ShopSnapshot(
            boolean open,
            String view,
            String traderId,
            String traderName,
            String traderGenre,
            String modelId,
            int tier,
            String tierName,
            int reputation,
            int nextTierPoints,
            int tierDiscountBps,
            int haggleDiscountBps,
            int mood,
            int haggleTurnsUsed,
            int haggleTurnsMax,
            boolean haggleLocked,
            boolean aiThinking,
            String emotion,
            String speechText,
            long balanceMinor,
            int currencyScale,
            String searchQuery,
            int page,
            int totalPages,
            String notice,
            List<TraderCard> traders,
            List<BuyEntry> buyItems,
            List<SellEntry> sellItems,
            DeliveryCard delivery,
            List<ChatLine> chatLog) {
        this(
                open,
                view,
                traderId,
                traderName,
                traderGenre,
                modelId,
                tier,
                tierName,
                reputation,
                nextTierPoints,
                tierDiscountBps,
                haggleDiscountBps,
                mood,
                haggleTurnsUsed,
                haggleTurnsMax,
                haggleLocked,
                aiThinking,
                emotion,
                speechText,
                balanceMinor,
                currencyScale,
                searchQuery,
                page,
                totalPages,
                notice,
                traders,
                buyItems,
                sellItems,
                delivery,
                chatLog,
                0);
    }

    /** Strict B-238 guard: only {@code equipmentContractVersion == 2} enables equipment buys. */
    public boolean hasStrictEquipmentContract() {
        return EquipmentRejectReason.isStrictEquipmentContractVersion(equipmentContractVersion);
    }

    public static String normalizeView(String raw) {
        if (raw == null || raw.isBlank()) {
            return "HUB";
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return VALID_VIEWS.contains(up) ? up : "HUB";
    }

    public static String normalizeEmotion(String raw) {
        if (raw == null || raw.isBlank()) {
            return "NEUTRAL";
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return VALID_EMOTIONS.contains(up) ? up : "NEUTRAL";
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    /** Summary card for one trader in the 9-trader hub. */
    public record TraderCard(
            String id,
            String name,
            String genre,
            String iconMaterial,
            boolean unlocked,
            int tier,
            String tierName,
            int reputation,
            int nextTierPoints,
            int tierDiscountBps,
            int haggleDiscountBps,
            int itemCount,
            String deliveryStatus,
            boolean hasV2Model) {

        public TraderCard {
            id = nonNull(id);
            name = nonNull(name);
            genre = nonNull(genre);
            iconMaterial = nonNull(iconMaterial);
            tier = Math.max(0, tier);
            tierName = nonNull(tierName);
            reputation = Math.max(0, reputation);
            itemCount = Math.max(0, itemCount);
            deliveryStatus = nonNull(deliveryStatus);
        }
    }

    /**
     * Buyable entry shown in BUY or SEARCH view. B-238 equipment rows carry the durable quote
     * binding ({@code equipment}, {@code itemKey}, {@code optionArg}, {@code quoteId},
     * {@code expectedPriceMinor}, {@code catalogGeneration}, {@code providerRegEpoch}, {@code
     * viewEpoch}, {@code lockedReason}, {@code traderLocationHint}) mirroring the server {@code
     * ShopWireCodec.BuyEntry} field-for-field.
     */
    public record BuyEntry(
            int index,
            String key,
            String displayName,
            String material,
            int amount,
            long basePriceMinor,
            long finalPriceMinor,
            String priceBreakdown,
            int stockRemaining,
            int stockMax,
            int dailyBought,
            int dailyLimit,
            boolean basic,
            int minTier,
            boolean lockedByTier,
            boolean buyOnly,
            List<String> lore,
            String traderId,
            String traderName,
            boolean traderUnlocked,
            boolean equipment,
            String itemKey,
            String optionArg,
            String quoteId,
            long expectedPriceMinor,
            long catalogGeneration,
            long providerRegEpoch,
            long viewEpoch,
            String lockedReason,
            String traderLocationHint) {

        public BuyEntry {
            index = Math.max(0, index);
            key = nonNull(key);
            displayName = nonNull(displayName);
            material = nonNull(material);
            amount = Math.max(1, amount);
            basePriceMinor = Math.max(0L, basePriceMinor);
            finalPriceMinor = Math.max(0L, finalPriceMinor);
            priceBreakdown = nonNull(priceBreakdown);
            stockRemaining = Math.max(0, stockRemaining);
            stockMax = Math.max(0, stockMax);
            dailyBought = Math.max(0, dailyBought);
            dailyLimit = Math.max(0, dailyLimit);
            minTier = Math.max(0, minTier);
            lore = lore == null ? List.of() : lore.stream().filter(Objects::nonNull).toList();
            traderId = nonNull(traderId);
            traderName = nonNull(traderName);
            itemKey = nonNull(itemKey);
            optionArg = nonNull(optionArg);
            quoteId = nonNull(quoteId);
            lockedReason = nonNull(lockedReason);
            traderLocationHint = nonNull(traderLocationHint);
        }

        /** Legacy (pre-B-238) construction: a non-equipment entry with no quote binding. */
        public BuyEntry(
                int index,
                String key,
                String displayName,
                String material,
                int amount,
                long basePriceMinor,
                long finalPriceMinor,
                String priceBreakdown,
                int stockRemaining,
                int stockMax,
                int dailyBought,
                int dailyLimit,
                boolean basic,
                int minTier,
                boolean lockedByTier,
                boolean buyOnly,
                List<String> lore,
                String traderId,
                String traderName,
                boolean traderUnlocked) {
            this(
                    index,
                    key,
                    displayName,
                    material,
                    amount,
                    basePriceMinor,
                    finalPriceMinor,
                    priceBreakdown,
                    stockRemaining,
                    stockMax,
                    dailyBought,
                    dailyLimit,
                    basic,
                    minTier,
                    lockedByTier,
                    buyOnly,
                    lore,
                    traderId,
                    traderName,
                    traderUnlocked,
                    false,
                    "",
                    "",
                    "",
                    0L,
                    0L,
                    0L,
                    0L,
                    "",
                    "");
        }

        /** Marks this entry as a B-238 equipment SKU bound to a durable quote (empty until issued). */
        public BuyEntry asEquipment(
                String newItemKey,
                String newOptionArg,
                String newQuoteId,
                long newExpectedPriceMinor,
                long newCatalogGeneration,
                long newProviderRegEpoch,
                long newViewEpoch,
                String newLockedReason,
                String newTraderLocationHint) {
            return new BuyEntry(
                    index,
                    key,
                    displayName,
                    material,
                    amount,
                    basePriceMinor,
                    finalPriceMinor,
                    priceBreakdown,
                    stockRemaining,
                    stockMax,
                    dailyBought,
                    dailyLimit,
                    basic,
                    minTier,
                    lockedByTier,
                    buyOnly,
                    lore,
                    traderId,
                    traderName,
                    traderUnlocked,
                    true,
                    newItemKey,
                    newOptionArg,
                    newQuoteId,
                    newExpectedPriceMinor,
                    newCatalogGeneration,
                    newProviderRegEpoch,
                    newViewEpoch,
                    newLockedReason,
                    newTraderLocationHint);
        }

        /** True only when the strict root version and this row's quote id both allow buying. */
        public boolean hasUsableEquipmentQuote(int contractVersion) {
            return equipment
                    && EquipmentRejectReason.isUsableEquipmentQuote(contractVersion, quoteId);
        }

        /**
         * Player-facing equipment reject reason for this row, or {@code null} when the strict
         * quote guard passes. Non-equipment rows always return {@code null} (legacy path).
         */
        public EquipmentRejectReason resolveEquipmentRejectReason(int contractVersion) {
            if (!equipment) {
                return null;
            }
            if (!EquipmentRejectReason.isStrictEquipmentContractVersion(contractVersion)) {
                return EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
            }
            if (!EquipmentRejectReason.hasUsableQuoteId(quoteId)) {
                EquipmentRejectReason parsed = EquipmentRejectReason.parseOrNull(lockedReason);
                return parsed != null ? parsed : EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED;
            }
            return EquipmentRejectReason.parseOrNull(lockedReason);
        }
    }

    /** Inventory slot entry shown in SELL view. */
    public record SellEntry(
            int playerSlot,
            String displayName,
            String material,
            int count,
            long unitSellMinor,
            long baseMinor,
            long enchantBonusMinor,
            boolean gachaPrize,
            boolean sellable,
            String rejectReason,
            List<String> enchantSummary,
            boolean cursed) {

        public SellEntry(
                int playerSlot,
                String displayName,
                String material,
                int count,
                long unitSellMinor,
                long baseMinor,
                long enchantBonusMinor,
                boolean gachaPrize,
                boolean sellable,
                String rejectReason) {
            this(
                    playerSlot,
                    displayName,
                    material,
                    count,
                    unitSellMinor,
                    baseMinor,
                    enchantBonusMinor,
                    gachaPrize,
                    sellable,
                    rejectReason,
                    List.of(),
                    false);
        }

        public SellEntry {
            playerSlot = Math.max(0, playerSlot);
            displayName = nonNull(displayName);
            material = nonNull(material);
            count = Math.max(0, count);
            unitSellMinor = Math.max(0L, unitSellMinor);
            baseMinor = Math.max(0L, baseMinor);
            enchantBonusMinor = Math.max(0L, enchantBonusMinor);
            rejectReason = nonNull(rejectReason);
            enchantSummary =
                    enchantSummary == null
                            ? List.of()
                            : enchantSummary.stream().filter(Objects::nonNull).toList();
        }
    }

    /** Daily delivery quest status for the active trader. */
    public record DeliveryCard(
            boolean available,
            boolean completed,
            String itemName,
            String material,
            int requiredAmount,
            int heldAmount,
            long rewardCoinsMinor,
            int rewardRep,
            String bonusItemName) {

        public static final DeliveryCard EMPTY =
                new DeliveryCard(false, false, "", "", 0, 0, 0L, 0, "");

        public DeliveryCard {
            itemName = nonNull(itemName);
            material = nonNull(material);
            requiredAmount = Math.max(0, requiredAmount);
            heldAmount = Math.max(0, heldAmount);
            rewardCoinsMinor = Math.max(0L, rewardCoinsMinor);
            rewardRep = Math.max(0, rewardRep);
            bonusItemName = nonNull(bonusItemName);
        }
    }

    /** One line in the left-pane trader chat log. */
    public record ChatLine(String speaker, String text, boolean fromPlayer) {
        public ChatLine {
            speaker = nonNull(speaker);
            text = nonNull(text);
        }

        public ChatLine(boolean fromPlayer, String text) {
            this("", text, fromPlayer);
        }
    }
}
