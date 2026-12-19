package dev.fugu.companion.client.fishing;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable fishing terminal snapshot pushed from Paper {@code FuguFishing} over
 * {@code fugu:fishing_s2c} ({@code FFI1} v1).
 */
public record FishingSnapshot(
        boolean open,
        long generation,
        String tab,
        String selectedFishId,
        String rarityFilter,
        String notice,
        String noticeTone,
        long balanceMinor,
        long dailySoldMinor,
        long dailyLimitMinor,
        int discoveredCount,
        int totalSpecies,
        int totalCaught,
        boolean minigameEnabled,
        boolean classicUi,
        String titleLabel,
        String activeBaitName,
        int activeBaitCount,
        boolean inNabura,
        int displayCount,
        int displayLimit,
        List<DexEntry> dexEntries,
        List<InventoryFishEntry> inventoryFish,
        List<ShopItemEntry> shopItems,
        List<MilestoneEntry> milestones,
        TourneyState tourney,
        List<DisplayEntry> displays,
        int equipmentContractVersion) {

    public static final String TAB_DEX = "DEX";
    public static final String TAB_MARKET = "MARKET";
    public static final String TAB_SHOP = "SHOP";
    public static final String TAB_RECORDS = "RECORDS";
    public static final String TAB_TOURNEY = "TOURNEY";
    public static final String TAB_TANKS = "TANKS";

    public static final Set<String> VALID_TABS =
            Set.of(TAB_DEX, TAB_MARKET, TAB_SHOP, TAB_RECORDS, TAB_TOURNEY, TAB_TANKS);

    public static final String FILTER_ALL = "ALL";
    public static final String FILTER_COMMON = "COMMON";
    public static final String FILTER_UNCOMMON = "UNCOMMON";
    public static final String FILTER_RARE = "RARE";
    public static final String FILTER_EPIC = "EPIC";
    public static final String FILTER_LEGENDARY = "LEGENDARY";

    public static final Set<String> VALID_FILTERS =
            Set.of(
                    FILTER_ALL,
                    FILTER_COMMON,
                    FILTER_UNCOMMON,
                    FILTER_RARE,
                    FILTER_EPIC,
                    FILTER_LEGENDARY);

    public static final Set<String> VALID_RARITIES =
            Set.of(FILTER_COMMON, FILTER_UNCOMMON, FILTER_RARE, FILTER_EPIC, FILTER_LEGENDARY);

    public static final String TONE_INFO = "info";
    public static final String TONE_OK = "ok";
    public static final String TONE_WARN = "warn";
    public static final String TONE_DANGER = "danger";

    public static final Set<String> VALID_TONES =
            Set.of(TONE_INFO, TONE_OK, TONE_WARN, TONE_DANGER);

    public static final FishingSnapshot EMPTY =
            new FishingSnapshot(
                    false,
                    0L,
                    TAB_DEX,
                    "",
                    FILTER_ALL,
                    "",
                    TONE_INFO,
                    0L,
                    0L,
                    25_000L,
                    0,
                    67,
                    0,
                    true,
                    false,
                    "",
                    "",
                    0,
                    false,
                    0,
                    6,
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    TourneyState.EMPTY,
                    List.of());

    public FishingSnapshot {
        generation = Math.max(0L, generation);
        tab = normalizeTab(tab);
        selectedFishId = safe(selectedFishId);
        rarityFilter = normalizeFilter(rarityFilter);
        notice = safe(notice);
        noticeTone = normalizeNoticeTone(noticeTone);
        balanceMinor = Math.max(0L, balanceMinor);
        dailySoldMinor = Math.max(0L, dailySoldMinor);
        dailyLimitMinor = Math.max(0L, dailyLimitMinor);
        discoveredCount = Math.max(0, discoveredCount);
        totalSpecies = Math.max(0, totalSpecies);
        totalCaught = Math.max(0, totalCaught);
        titleLabel = safe(titleLabel);
        activeBaitName = safe(activeBaitName);
        activeBaitCount = Math.max(0, activeBaitCount);
        displayCount = Math.max(0, displayCount);
        displayLimit = Math.max(0, displayLimit);
        dexEntries = copyNonNull(dexEntries);
        inventoryFish = copyNonNull(inventoryFish);
        shopItems = copyNonNull(shopItems);
        milestones = copyNonNull(milestones);
        tourney = tourney == null ? TourneyState.EMPTY : tourney;
        displays = copyNonNull(displays);
    }

    /** Legacy (pre-B-238) construction: no equipment contract version (defaults to {@code 0}). */
    public FishingSnapshot(
            boolean open,
            long generation,
            String tab,
            String selectedFishId,
            String rarityFilter,
            String notice,
            String noticeTone,
            long balanceMinor,
            long dailySoldMinor,
            long dailyLimitMinor,
            int discoveredCount,
            int totalSpecies,
            int totalCaught,
            boolean minigameEnabled,
            boolean classicUi,
            String titleLabel,
            String activeBaitName,
            int activeBaitCount,
            boolean inNabura,
            int displayCount,
            int displayLimit,
            List<DexEntry> dexEntries,
            List<InventoryFishEntry> inventoryFish,
            List<ShopItemEntry> shopItems,
            List<MilestoneEntry> milestones,
            TourneyState tourney,
            List<DisplayEntry> displays) {
        this(
                open,
                generation,
                tab,
                selectedFishId,
                rarityFilter,
                notice,
                noticeTone,
                balanceMinor,
                dailySoldMinor,
                dailyLimitMinor,
                discoveredCount,
                totalSpecies,
                totalCaught,
                minigameEnabled,
                classicUi,
                titleLabel,
                activeBaitName,
                activeBaitCount,
                inNabura,
                displayCount,
                displayLimit,
                dexEntries,
                inventoryFish,
                shopItems,
                milestones,
                tourney,
                displays,
                0);
    }

    /** Strict B-238 guard: only {@code equipmentContractVersion == 2} enables kit buys. */
    public boolean hasStrictEquipmentContract() {
        return EquipmentRejectReason.isStrictEquipmentContractVersion(equipmentContractVersion);
    }

    public static FishingSnapshot empty() {
        return EMPTY;
    }

    public DexEntry selectedFish() {
        if (dexEntries.isEmpty()) {
            return null;
        }
        if (!selectedFishId.isEmpty()) {
            DexEntry found = findDexEntry(selectedFishId);
            if (found != null) {
                return found;
            }
        }
        return dexEntries.get(0);
    }

    public DexEntry findDexEntry(String fishId) {
        if (fishId == null || fishId.isBlank()) {
            return null;
        }
        String target = fishId.trim();
        for (DexEntry entry : dexEntries) {
            if (target.equalsIgnoreCase(entry.fishId())) {
                return entry;
            }
        }
        return null;
    }

    public List<DexEntry> filteredDexEntries() {
        if (FILTER_ALL.equals(rarityFilter)) {
            return dexEntries;
        }
        return dexEntries.stream().filter(e -> rarityFilter.equals(e.rarity())).toList();
    }

    public static String normalizeTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return TAB_DEX;
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return VALID_TABS.contains(up) ? up : TAB_DEX;
    }

    public static String normalizeFilter(String raw) {
        if (raw == null || raw.isBlank()) {
            return FILTER_ALL;
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return VALID_FILTERS.contains(up) ? up : FILTER_ALL;
    }

    public static String normalizeRarity(String raw) {
        if (raw == null || raw.isBlank()) {
            return FILTER_COMMON;
        }
        String up = raw.trim().toUpperCase(Locale.ROOT);
        return VALID_RARITIES.contains(up) ? up : FILTER_COMMON;
    }

    public static String normalizeNoticeTone(String raw) {
        if (raw == null || raw.isBlank()) {
            return TONE_INFO;
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        return VALID_TONES.contains(low) ? low : TONE_INFO;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static double finiteNonNegative(double value) {
        return Double.isFinite(value) && value > 0.0 ? value : 0.0;
    }

    private static <T> List<T> copyNonNull(List<T> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().filter(Objects::nonNull).toList();
    }

    public record DexEntry(
            String fishId,
            String nameJa,
            String rarity,
            String material,
            String habitat,
            String timeHint,
            boolean discovered,
            int caughtCount,
            double bestSizeCm,
            long basePriceMinor,
            String recordHolder,
            double recordSizeCm) {

        public DexEntry {
            fishId = safe(fishId);
            nameJa = safe(nameJa);
            rarity = normalizeRarity(rarity);
            material = safe(material);
            habitat = safe(habitat);
            timeHint = safe(timeHint);
            caughtCount = Math.max(0, caughtCount);
            bestSizeCm = finiteNonNegative(bestSizeCm);
            basePriceMinor = Math.max(0L, basePriceMinor);
            recordHolder = safe(recordHolder);
            recordSizeCm = finiteNonNegative(recordSizeCm);
        }
    }

    public record InventoryFishEntry(
            int slot,
            String fishId,
            String nameJa,
            String rarity,
            String material,
            double sizeCm,
            double weightKg,
            long sellPriceMinor,
            String catcherName) {

        public InventoryFishEntry {
            slot = Math.max(0, slot);
            fishId = safe(fishId);
            nameJa = safe(nameJa);
            rarity = normalizeRarity(rarity);
            material = safe(material);
            sizeCm = finiteNonNegative(sizeCm);
            weightKg = finiteNonNegative(weightKg);
            sellPriceMinor = Math.max(0L, sellPriceMinor);
            catcherName = safe(catcherName);
        }
    }

    /**
     * Shop row mirroring the server {@code FishingWireCodec.ShopItemEntry} field-for-field,
     * including the B-238 equipment binding ({@code equipment}, {@code itemKey}, {@code
     * unlocked}, {@code quoteId}, {@code expectedPriceMinor}, {@code catalogGeneration}, {@code
     * providerRegEpoch}, {@code viewEpoch}, {@code traderLocationHint}, {@code lockedReason}).
     * Bait rows keep {@code equipment=false} and the legacy purchase path.
     */
    public record ShopItemEntry(
            String itemId,
            String nameJa,
            String category,
            String material,
            long priceMinor,
            int bundleCount,
            String description,
            boolean equipment,
            String itemKey,
            boolean unlocked,
            String quoteId,
            long expectedPriceMinor,
            long catalogGeneration,
            long providerRegEpoch,
            long viewEpoch,
            String traderLocationHint,
            String lockedReason) {

        public ShopItemEntry {
            itemId = safe(itemId);
            nameJa = safe(nameJa);
            category = safe(category);
            material = safe(material);
            priceMinor = Math.max(0L, priceMinor);
            bundleCount = Math.max(0, bundleCount);
            description = safe(description);
            itemKey = safe(itemKey);
            quoteId = safe(quoteId);
            traderLocationHint = safe(traderLocationHint);
            lockedReason = safe(lockedReason);
        }

        /** Legacy (pre-B-238) construction: a non-equipment entry with no quote binding. */
        public ShopItemEntry(
                String itemId,
                String nameJa,
                String category,
                String material,
                long priceMinor,
                int bundleCount,
                String description) {
            this(
                    itemId,
                    nameJa,
                    category,
                    material,
                    priceMinor,
                    bundleCount,
                    description,
                    false,
                    "",
                    true,
                    "",
                    priceMinor,
                    0L,
                    0L,
                    0L,
                    "",
                    "");
        }

        /** Marks this entry as a B-238 equipment SKU bound to a durable quote (empty until issued). */
        public ShopItemEntry asEquipment(
                String newItemKey,
                boolean newUnlocked,
                String newQuoteId,
                long newExpectedPriceMinor,
                long newCatalogGeneration,
                long newProviderRegEpoch,
                long newViewEpoch,
                String newTraderLocationHint,
                String newLockedReason) {
            return new ShopItemEntry(
                    itemId,
                    nameJa,
                    category,
                    material,
                    newExpectedPriceMinor > 0L ? newExpectedPriceMinor : priceMinor,
                    bundleCount,
                    description,
                    true,
                    newItemKey,
                    newUnlocked,
                    newQuoteId,
                    newExpectedPriceMinor,
                    newCatalogGeneration,
                    newProviderRegEpoch,
                    newViewEpoch,
                    newTraderLocationHint,
                    newLockedReason);
        }

        /** True only for an equipment entry carrying a usable durable quote. */
        public boolean hasUsableEquipmentQuote() {
            return equipment && EquipmentRejectReason.hasUsableQuoteId(quoteId);
        }

        /** True only when the strict root version and this row's quote id both allow buying. */
        public boolean hasUsableEquipmentQuote(int contractVersion) {
            return equipment
                    && EquipmentRejectReason.isUsableEquipmentQuote(contractVersion, quoteId);
        }

        /** Player-facing reject reason for this row, or {@code null} when purchasable. */
        public EquipmentRejectReason resolveEquipmentRejectReason(int contractVersion) {
            if (!equipment) {
                return null;
            }
            if (!EquipmentRejectReason.isStrictEquipmentContractVersion(contractVersion)) {
                return EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED;
            }
            EquipmentRejectReason parsed = EquipmentRejectReason.parseOrNull(lockedReason);
            if (parsed != null) {
                return parsed;
            }
            if (!unlocked) {
                return EquipmentRejectReason.TRADER_LOCKED;
            }
            if (!EquipmentRejectReason.hasUsableQuoteId(quoteId)) {
                return EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED;
            }
            return null;
        }
    }

    public record MilestoneEntry(
            int count,
            long rewardMinor,
            String titleReward,
            boolean claimed,
            boolean claimable) {

        public MilestoneEntry {
            count = Math.max(0, count);
            rewardMinor = Math.max(0L, rewardMinor);
            titleReward = safe(titleReward);
        }
    }

    public record TourneyTopEntry(int rank, String playerName, String scoreText) {
        public TourneyTopEntry {
            rank = Math.max(0, rank);
            playerName = safe(playerName);
            scoreText = safe(scoreText);
        }
    }

    public record TourneyState(
            boolean active,
            String mode,
            String modeLabel,
            String targetFishName,
            int remainingSec,
            double myScore,
            int myRank,
            int nextAutoSec,
            int voteCount,
            int voteNeeded,
            List<TourneyTopEntry> topEntries) {

        public static final TourneyState EMPTY =
                new TourneyState(false, "", "", "", 0, 0.0, 0, 0, 0, 0, List.of());

        public TourneyState {
            mode = safe(mode);
            modeLabel = safe(modeLabel);
            targetFishName = safe(targetFishName);
            remainingSec = Math.max(0, remainingSec);
            myScore = finiteNonNegative(myScore);
            myRank = Math.max(0, myRank);
            nextAutoSec = Math.max(0, nextAutoSec);
            voteCount = Math.max(0, voteCount);
            voteNeeded = Math.max(0, voteNeeded);
            topEntries = copyNonNull(topEntries);
        }
    }

    public record DisplayEntry(
            String id,
            String kind,
            String world,
            int x,
            int y,
            int z,
            int fishCount,
            int maxFish,
            String summaryFishName,
            double maxSizeCm) {

        public DisplayEntry {
            id = safe(id);
            kind = safe(kind);
            world = safe(world);
            fishCount = Math.max(0, fishCount);
            maxFish = Math.max(0, maxFish);
            summaryFishName = safe(summaryFishName);
            maxSizeCm = finiteNonNegative(maxSizeCm);
        }
    }
}
