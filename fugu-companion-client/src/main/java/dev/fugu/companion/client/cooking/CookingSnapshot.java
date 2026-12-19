package dev.fugu.companion.client.cooking;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable cooking terminal snapshot pushed from Paper {@code FuguCooking} over
 * {@code fugu:cooking_s2c} ({@code FGCS} v1). Field names mirror design §2.2 exactly.
 */
public record CookingSnapshot(
        boolean open,
        long generation,
        String tab,
        String notice,
        String noticeTone,
        PlayerState player,
        DailySpecial dailySpecial,
        ClassicDex classicDex,
        ChefJournal chefJournal,
        AiDex aiDex,
        ChefConsult chefConsult,
        Studio studio,
        Shop shop,
        Settings settings,
        int equipmentContractVersion,
        Guide guide) {

    public static final String TAB_CLASSIC = "classic";
    public static final String TAB_AI = "ai";
    public static final String TAB_CONSULT = "consult";
    public static final String TAB_STUDIO = "studio";
    public static final String TAB_SHOP = "shop";
    public static final String TAB_SETTINGS = "settings";

    public static final Set<String> VALID_TABS =
            Set.of(TAB_CLASSIC, TAB_AI, TAB_CONSULT, TAB_STUDIO, TAB_SHOP, TAB_SETTINGS);

    public static final String TONE_INFO = "info";
    public static final String TONE_OK = "ok";
    public static final String TONE_WARN = "warn";
    public static final String TONE_DANGER = "danger";

    public static final Set<String> VALID_TONES = Set.of(TONE_INFO, TONE_OK, TONE_WARN, TONE_DANGER);

    public static final CookingSnapshot EMPTY =
            new CookingSnapshot(
                    false,
                    0L,
                    TAB_CLASSIC,
                    "",
                    TONE_INFO,
                    PlayerState.EMPTY,
                    DailySpecial.EMPTY,
                    ClassicDex.EMPTY,
                    ChefJournal.EMPTY,
                    AiDex.EMPTY,
                    ChefConsult.EMPTY,
                    Studio.EMPTY,
                    Shop.EMPTY,
                    Settings.EMPTY,
                    0,
                    Guide.EMPTY);

    public CookingSnapshot {
        generation = Math.max(0L, generation);
        tab = normalizeTab(tab);
        notice = safe(notice);
        noticeTone = normalizeNoticeTone(noticeTone);
        player = player == null ? PlayerState.EMPTY : player;
        dailySpecial = dailySpecial == null ? DailySpecial.EMPTY : dailySpecial;
        classicDex = classicDex == null ? ClassicDex.EMPTY : classicDex;
        chefJournal = chefJournal == null ? ChefJournal.EMPTY : chefJournal;
        aiDex = aiDex == null ? AiDex.EMPTY : aiDex;
        chefConsult = chefConsult == null ? ChefConsult.EMPTY : chefConsult;
        studio = studio == null ? Studio.EMPTY : studio;
        shop = shop == null ? Shop.EMPTY : shop;
        settings = settings == null ? Settings.EMPTY : settings;
        guide = guide == null ? Guide.EMPTY : guide;
    }

    /** Legacy (pre-B-238) construction: no equipment contract version (defaults to {@code 0}). */
    public CookingSnapshot(
            boolean open,
            long generation,
            String tab,
            String notice,
            String noticeTone,
            PlayerState player,
            DailySpecial dailySpecial,
            ClassicDex classicDex,
            ChefJournal chefJournal,
            AiDex aiDex,
            ChefConsult chefConsult,
            Studio studio,
            Shop shop,
            Settings settings) {
        this(
                open,
                generation,
                tab,
                notice,
                noticeTone,
                player,
                dailySpecial,
                classicDex,
                chefJournal,
                aiDex,
                chefConsult,
                studio,
                shop,
                settings,
                0,
                Guide.EMPTY);
    }

    /** Legacy (pre-B-262) construction: no ingredient guide (defaults to {@link Guide#EMPTY}). */
    public CookingSnapshot(
            boolean open,
            long generation,
            String tab,
            String notice,
            String noticeTone,
            PlayerState player,
            DailySpecial dailySpecial,
            ClassicDex classicDex,
            ChefJournal chefJournal,
            AiDex aiDex,
            ChefConsult chefConsult,
            Studio studio,
            Shop shop,
            Settings settings,
            int equipmentContractVersion) {
        this(
                open,
                generation,
                tab,
                notice,
                noticeTone,
                player,
                dailySpecial,
                classicDex,
                chefJournal,
                aiDex,
                chefConsult,
                studio,
                shop,
                settings,
                equipmentContractVersion,
                Guide.EMPTY);
    }

    /** Strict B-238 guard: only {@code equipmentContractVersion == 2} enables utensil buys. */
    public boolean hasStrictEquipmentContract() {
        return EquipmentRejectReason.isStrictEquipmentContractVersion(equipmentContractVersion);
    }

    public static CookingSnapshot empty() {
        return EMPTY;
    }

    /** Alias matching the §2.2 top-level list name {@code stationsAndSettings}. */
    public Settings stationsAndSettings() {
        return settings;
    }

    public ClassicItem findClassicItem(String dishId) {
        if (dishId == null || dishId.isBlank()) {
            return null;
        }
        String target = dishId.trim();
        for (ClassicItem item : classicDex.items()) {
            if (target.equalsIgnoreCase(item.dishId())) {
                return item;
            }
        }
        return null;
    }

    public AiDexItem findAiItem(String comboHash) {
        if (comboHash == null || comboHash.isBlank()) {
            return null;
        }
        String target = comboHash.trim();
        for (AiDexItem item : aiDex.items()) {
            if (target.equalsIgnoreCase(item.comboHash())) {
                return item;
            }
        }
        return null;
    }

    public AiDexItem selectedAiItem() {
        AiDexItem found = findAiItem(aiDex.selectedComboHash());
        if (found != null) {
            return found;
        }
        return aiDex.items().isEmpty() ? null : aiDex.items().get(0);
    }

    public static String normalizeTab(String raw) {
        if (raw == null || raw.isBlank()) {
            return TAB_CLASSIC;
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        return VALID_TABS.contains(low) ? low : TAB_CLASSIC;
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

    /** Copy preserving positions (null becomes ""), so paired lists stay index-aligned. */
    private static List<String> copyPreservingPositions(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().map(s -> s == null ? "" : s).toList();
    }

    private static List<String> copyStrings(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().filter(Objects::nonNull).map(s -> s).toList();
    }

    private static <T> List<T> copyNonNull(List<T> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream().filter(Objects::nonNull).toList();
    }

    private static String normalizeVessel(String raw) {
        if (raw == null || raw.isBlank()) {
            return "plate";
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        return switch (low) {
            case "board", "plate", "ramen", "skillet", "donabe", "cauldron", "parfait", "none" -> low;
            default -> "plate";
        };
    }

    public record PlayerState(
            int rankLevel,
            String rankTitle,
            long xp,
            long nextRankXp,
            long balanceMinor,
            int currencyScale,
            boolean minigameEnabled,
            boolean isOp,
            boolean foodTraderUnlocked,
            boolean foodTraderGateEnabled,
            String activeTitle) {

        public static final PlayerState EMPTY =
                new PlayerState(1, "", 0L, 0L, 0L, 2, true, false, false, false, "");

        public PlayerState {
            rankLevel = Math.max(0, rankLevel);
            rankTitle = safe(rankTitle);
            xp = Math.max(0L, xp);
            nextRankXp = Math.max(0L, nextRankXp);
            balanceMinor = Math.max(0L, balanceMinor);
            currencyScale = Math.max(0, currencyScale);
            activeTitle = safe(activeTitle);
        }
    }

    public record DailySpecial(
            String dishId, String dishName, String station, int starsHint, boolean completedToday) {

        public static final DailySpecial EMPTY = new DailySpecial("", "", "", 0, false);

        public DailySpecial {
            dishId = safe(dishId);
            dishName = safe(dishName);
            station = safe(station);
            starsHint = Math.max(0, starsHint);
        }
    }

    public record ClassicItem(
            String dishId,
            String name,
            String category,
            String station,
            String stationName,
            String materialId,
            String modelId,
            boolean discovered,
            int bestStars,
            int cookCount,
            List<String> ingredients,
            String buffsSummary,
            String preferredFishHint,
            List<String> ingredientSources) {

        public ClassicItem {
            dishId = safe(dishId);
            name = safe(name);
            category = safe(category);
            station = safe(station);
            stationName = safe(stationName);
            materialId = safe(materialId);
            modelId = safe(modelId);
            bestStars = Math.max(0, bestStars);
            cookCount = Math.max(0, cookCount);
            ingredients = copyStrings(ingredients);
            buffsSummary = safe(buffsSummary);
            preferredFishHint = safe(preferredFishHint);
            ingredientSources = copyPreservingPositions(ingredientSources);
        }

        /** Legacy (pre-B-262) construction: no per-ingredient source texts. */
        public ClassicItem(
                String dishId,
                String name,
                String category,
                String station,
                String stationName,
                String materialId,
                String modelId,
                boolean discovered,
                int bestStars,
                int cookCount,
                List<String> ingredients,
                String buffsSummary,
                String preferredFishHint) {
            this(
                    dishId,
                    name,
                    category,
                    station,
                    stationName,
                    materialId,
                    modelId,
                    discovered,
                    bestStars,
                    cookCount,
                    ingredients,
                    buffsSummary,
                    preferredFishHint,
                    List.of());
        }

        /** Source text paired with {@code ingredients[index]}, or "" when absent/blank. */
        public String ingredientSourceAt(int index) {
            if (index < 0 || index >= ingredientSources.size()) {
                return "";
            }
            return ingredientSources.get(index);
        }
    }

    public record ClassicDex(
            int totalCount,
            int discoveredCount,
            int threeStarCount,
            String categoryFilter,
            int page,
            int totalPages,
            List<ClassicItem> items) {

        public static final ClassicDex EMPTY = new ClassicDex(40, 0, 0, "", 0, 1, List.of());

        public ClassicDex {
            totalCount = Math.max(0, totalCount);
            discoveredCount = Math.max(0, discoveredCount);
            threeStarCount = Math.max(0, threeStarCount);
            categoryFilter = safe(categoryFilter);
            page = Math.max(0, page);
            totalPages = Math.max(0, totalPages);
            items = copyNonNull(items);
        }
    }

    public record JournalMilestone(
            String id,
            String axis,
            String title,
            String description,
            int progress,
            int target,
            boolean completed,
            boolean claimed,
            String rewardLabel,
            String titleReward,
            boolean equipped) {

        public JournalMilestone {
            id = safe(id);
            axis = safe(axis);
            title = safe(title);
            description = safe(description);
            progress = Math.max(0, progress);
            target = Math.max(0, target);
            rewardLabel = safe(rewardLabel);
            titleReward = safe(titleReward);
        }
    }

    public record ChefJournal(List<JournalMilestone> milestones) {

        public static final ChefJournal EMPTY = new ChefJournal(List.of());

        public ChefJournal {
            milestones = copyNonNull(milestones);
        }

        public int completedCount() {
            int n = 0;
            for (JournalMilestone m : milestones) {
                if (m.completed()) {
                    n++;
                }
            }
            return n;
        }
    }

    public record AiDexItem(
            String comboHash,
            String dishName,
            String station,
            String stationName,
            String vessel,
            int synergy,
            boolean bizarre,
            String comment,
            String buffsSummary,
            List<String> ingredients,
            String discovererUuid,
            String discovererName,
            int timesCooked,
            String visualKey,
            boolean canEditVisual,
            boolean rerollUsed,
            boolean canFreeReroll) {

        public AiDexItem {
            comboHash = safe(comboHash);
            dishName = safe(dishName);
            station = safe(station);
            stationName = safe(stationName);
            vessel = normalizeVessel(vessel);
            synergy = Math.max(0, synergy);
            comment = safe(comment);
            buffsSummary = safe(buffsSummary);
            ingredients = copyStrings(ingredients);
            discovererUuid = safe(discovererUuid);
            discovererName = safe(discovererName);
            timesCooked = Math.max(0, timesCooked);
            visualKey = safe(visualKey);
        }
    }

    public record AiDex(
            int page,
            int totalPages,
            int totalCount,
            String selectedComboHash,
            List<AiDexItem> items) {

        public static final AiDex EMPTY = new AiDex(0, 0, 0, "", List.of());

        public AiDex {
            page = Math.max(0, page);
            totalPages = Math.max(0, totalPages);
            totalCount = Math.max(0, totalCount);
            selectedComboHash = safe(selectedComboHash);
            items = copyNonNull(items);
        }
    }

    public record ConsultIngredient(String token, String name, int count, boolean isFish) {

        public ConsultIngredient {
            token = safe(token);
            name = safe(name);
            count = Math.max(0, count);
        }
    }

    public record ChefConsult(
            List<ConsultIngredient> inventoryIngredients,
            String adviceText,
            String suggestedDishName,
            List<String> suggestedIngredients,
            int aiRemainingToday,
            int aiCooldownSec,
            boolean loading) {

        public static final ChefConsult EMPTY = new ChefConsult(List.of(), "", "", List.of(), 0, 0, false);

        public ChefConsult {
            inventoryIngredients = copyNonNull(inventoryIngredients);
            adviceText = safe(adviceText);
            suggestedDishName = safe(suggestedDishName);
            suggestedIngredients = copyStrings(suggestedIngredients);
            aiRemainingToday = Math.max(0, aiRemainingToday);
            aiCooldownSec = Math.max(0, aiCooldownSec);
        }
    }

    public record CustomArt(
            String visualKey,
            String name,
            int width,
            int height,
            String vessel,
            boolean hasVoxel,
            int revision,
            long createdAtMs) {

        public CustomArt {
            visualKey = safe(visualKey);
            name = safe(name);
            width = Math.max(0, width);
            height = Math.max(0, height);
            vessel = normalizeVessel(vessel);
            revision = Math.max(0, revision);
            createdAtMs = Math.max(0L, createdAtMs);
        }
    }

    public record Studio(
            String targetVisualKey,
            String targetComboHash,
            String targetDishName,
            String targetKind,
            boolean canEditTarget,
            String vessel,
            String vesselColor,
            String vesselRimColor,
            String fillColor,
            boolean aiVisualEnabled,
            int visualRemainingToday,
            int visualDailyLimit,
            int visualCooldownSec,
            boolean freeRerollAvailable,
            boolean generationInFlight,
            List<CustomArt> myCustomArts,
            int maxCustomArts) {

        public static final Studio EMPTY =
                new Studio("", "", "", "none", false, "plate", "", "", "", true, 0, 10, 0, false, false, List.of(), 30);

        public Studio {
            targetVisualKey = safe(targetVisualKey);
            targetComboHash = safe(targetComboHash);
            targetDishName = safe(targetDishName);
            targetKind = safe(targetKind);
            if (targetKind.isBlank()) {
                targetKind = "none";
            }
            vessel = normalizeVessel(vessel);
            vesselColor = safe(vesselColor);
            vesselRimColor = safe(vesselRimColor);
            fillColor = safe(fillColor);
            visualRemainingToday = Math.max(0, visualRemainingToday);
            visualDailyLimit = Math.max(0, visualDailyLimit);
            visualCooldownSec = Math.max(0, visualCooldownSec);
            myCustomArts = copyNonNull(myCustomArts);
            maxCustomArts = Math.max(0, maxCustomArts);
        }
    }

    /**
     * Shop row mirroring the server utensil/seasoning JSON, including the B-238 equipment
     * binding for the five utensils ({@code equipment}, {@code itemKey}, {@code unlocked}, {@code
     * quoteId}, {@code expectedPriceMinor}, {@code catalogGeneration}, {@code providerRegEpoch},
     * {@code viewEpoch}, {@code traderLocationHint}, {@code lockedReason}). Seasonings keep
     * {@code equipment=false} and the legacy purchase path.
     */
    public record ShopItem(
            String sku,
            String kind,
            String name,
            String description,
            long priceCoins,
            long priceMinor,
            String materialId,
            String modelId,
            boolean lockedByTrader,
            int ownedPlacedCount,
            int maxPlacedCount,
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

        public ShopItem {
            sku = safe(sku);
            kind = safe(kind);
            name = safe(name);
            description = safe(description);
            priceCoins = Math.max(0L, priceCoins);
            priceMinor = Math.max(0L, priceMinor);
            materialId = safe(materialId);
            modelId = safe(modelId);
            ownedPlacedCount = Math.max(0, ownedPlacedCount);
            maxPlacedCount = Math.max(0, maxPlacedCount);
            itemKey = safe(itemKey);
            quoteId = safe(quoteId);
            traderLocationHint = safe(traderLocationHint);
            lockedReason = safe(lockedReason);
        }

        /** Legacy (pre-B-238) construction: a non-equipment row with no quote binding. */
        public ShopItem(
                String sku,
                String kind,
                String name,
                String description,
                long priceCoins,
                long priceMinor,
                String materialId,
                String modelId,
                boolean lockedByTrader,
                int ownedPlacedCount,
                int maxPlacedCount) {
            this(
                    sku,
                    kind,
                    name,
                    description,
                    priceCoins,
                    priceMinor,
                    materialId,
                    modelId,
                    lockedByTrader,
                    ownedPlacedCount,
                    maxPlacedCount,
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

        /** Marks this row as a B-238 equipment utensil bound to a durable quote. */
        public ShopItem asEquipment(
                String newItemKey,
                boolean newUnlocked,
                String newQuoteId,
                long newExpectedPriceMinor,
                long newCatalogGeneration,
                long newProviderRegEpoch,
                long newViewEpoch,
                String newTraderLocationHint,
                String newLockedReason) {
            return new ShopItem(
                    sku,
                    kind,
                    name,
                    description,
                    priceCoins,
                    priceMinor,
                    materialId,
                    modelId,
                    lockedByTrader,
                    ownedPlacedCount,
                    maxPlacedCount,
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
            if (!unlocked || lockedByTrader) {
                return EquipmentRejectReason.TRADER_LOCKED;
            }
            if (!EquipmentRejectReason.hasUsableQuoteId(quoteId)) {
                return EquipmentRejectReason.QUOTE_REQUIRED_OR_EXPIRED;
            }
            return null;
        }
    }

    /** B-262 daily ingredient request from Maron (3 held -> 250C + 1 random seed by default). */
    public record DailyRequest(
            String dayKey,
            String ingredientId,
            String ingredientName,
            int requiredCount,
            int heldCount,
            boolean completed,
            long rewardCoins,
            int rewardSeedCount,
            String sourceText,
            String modelId,
            String statusText) {

        public static final DailyRequest EMPTY = new DailyRequest("", "", "", 0, 0, false, 0L, 0, "", "", "");

        public DailyRequest {
            dayKey = safe(dayKey);
            ingredientId = safe(ingredientId);
            ingredientName = safe(ingredientName);
            requiredCount = Math.max(0, requiredCount);
            heldCount = Math.max(0, heldCount);
            rewardCoins = Math.max(0L, rewardCoins);
            rewardSeedCount = Math.max(0, rewardSeedCount);
            sourceText = safe(sourceText);
            modelId = safe(modelId);
            statusText = safe(statusText);
        }

        /** True when the server sent a concrete request (not the missing-field default). */
        public boolean isPresent() {
            return !dayKey.isBlank() || !ingredientId.isBlank() || !ingredientName.isBlank();
        }

        /** True only when an uncompleted request can be delivered right now. */
        public boolean canDeliver() {
            return isPresent() && !completed && requiredCount > 0 && heldCount >= requiredCount;
        }
    }

    public record Shop(
            boolean foodTraderUnlocked,
            String foodTraderHint,
            List<ShopItem> items,
            DailyRequest dailyRequest) {

        public static final Shop EMPTY = new Shop(false, "", List.of(), DailyRequest.EMPTY);

        public Shop {
            foodTraderHint = safe(foodTraderHint);
            items = copyNonNull(items);
            dailyRequest = dailyRequest == null ? DailyRequest.EMPTY : dailyRequest;
        }

        /** Legacy (pre-B-262) construction: no daily request. */
        public Shop(boolean foodTraderUnlocked, String foodTraderHint, List<ShopItem> items) {
            this(foodTraderUnlocked, foodTraderHint, items, DailyRequest.EMPTY);
        }

        /** Seed rows ({@code kind="seed"}) in wire order; empty for old snapshots. */
        public List<ShopItem> seedItems() {
            List<ShopItem> out = new java.util.ArrayList<>();
            for (ShopItem item : items) {
                if ("seed".equalsIgnoreCase(item.kind())) {
                    out.add(item);
                }
            }
            return List.copyOf(out);
        }
    }

    /** One row of the 48-entry ingredient guide (12 crop seeds + 36 non-crop ingredients). */
    public record GuideEntry(
            String kind, String id, String name, String sourceText, String modelId, String materialId) {

        public static final GuideEntry EMPTY = new GuideEntry("", "", "", "", "", "");

        public GuideEntry {
            kind = safe(kind);
            id = safe(id);
            name = safe(name);
            sourceText = safe(sourceText);
            modelId = safe(modelId);
            materialId = safe(materialId);
        }
    }

    /** Top-level {@code guide} section; empty-list default for old snapshots. */
    public record Guide(List<GuideEntry> entries, int count) {

        public static final Guide EMPTY = new Guide(List.of(), 0);

        public Guide {
            entries = copyNonNull(entries);
            count = Math.max(0, count);
        }

        /** Entries-only construction; count derives from the list size. */
        public Guide(List<GuideEntry> entries) {
            this(entries, entries == null ? 0 : entries.size());
        }
    }

    public record FeastEntry(
            String id,
            String dishName,
            int stars,
            int servingsLeft,
            int maxServings,
            String world,
            int x,
            int y,
            int z,
            String visualKey) {

        public FeastEntry {
            id = safe(id);
            dishName = safe(dishName);
            stars = Math.max(0, stars);
            servingsLeft = Math.max(0, servingsLeft);
            maxServings = Math.max(0, maxServings);
            world = safe(world);
            visualKey = safe(visualKey);
        }
    }

    public record StationEntry(
            String id,
            String type,
            String typeName,
            String world,
            int x,
            int y,
            int z,
            boolean busy,
            String statusText) {

        public StationEntry {
            id = safe(id);
            type = safe(type);
            typeName = safe(typeName);
            world = safe(world);
            statusText = safe(statusText);
        }
    }

    public record Settings(
            boolean minigameEnabled,
            int maxFeasts,
            List<FeastEntry> feasts,
            int maxStationsPerType,
            List<StationEntry> stations) {

        public static final Settings EMPTY = new Settings(true, 0, List.of(), 0, List.of());

        public Settings {
            maxFeasts = Math.max(0, maxFeasts);
            feasts = copyNonNull(feasts);
            maxStationsPerType = Math.max(0, maxStationsPerType);
            stations = copyNonNull(stations);
        }
    }
}
