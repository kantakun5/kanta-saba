package dev.fugu.fishing;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Zero-dependency server-side binary framing and JSON codec for {@code fugu:fishing_s2c}
 * ({@code FFI1} v1) and {@code fugu:fishing_c2s} ({@code FFA1} v1).
 *
 * <p>Wire-identical to {@code dev.fugu.companion.client.fishing.FishingProtocolCodec}.
 */
public final class FishingWireCodec {
    public static final String S2C_CHANNEL = "fugu:fishing_s2c";
    public static final String C2S_CHANNEL = "fugu:fishing_c2s";

    public static final int MAGIC_S2C = 0x46464931; // FFI1
    public static final int MAGIC_C2S = 0x46464131; // FFA1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;

    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;

    private FishingWireCodec() {}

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
            double recordSizeCm) {}

    public record InventoryFishEntry(
            int slot,
            String fishId,
            String nameJa,
            String rarity,
            String material,
            double sizeCm,
            double weightKg,
            long sellPriceMinor,
            String catcherName) {}

    /**
     * B-238 equipment wire contract version (design §6.1): emitted at the S2C root as {@code
     * equipmentContractVersion} and required verbatim ({@code == 2}) on equipment C2S actions.
     * Unknown future versions are never treated as v2.
     */
    public static final int EQUIPMENT_CONTRACT_VERSION = 2;

    public static final String EQUIPMENT_STABLE_KEY_PREFIX = "EQ:fugu-fishing:";

    /** Strict root-version guard: only exactly {@code 2} enables equipment purchase UI paths. */
    public static boolean isStrictEquipmentContractVersion(long version) {
        return version == EQUIPMENT_CONTRACT_VERSION;
    }

    /** An equipment element is purchasable only with a non-blank durable quote id. */
    public static boolean hasUsableQuoteId(String quoteId) {
        return quoteId != null && !quoteId.isBlank();
    }

    /** Both halves of the strict equipment guard (root version == 2 and element quote id). */
    public static boolean isUsableEquipmentQuote(int contractVersion, String quoteId) {
        return isStrictEquipmentContractVersion(contractVersion) && hasUsableQuoteId(quoteId);
    }

    /**
     * The single coins-to-minor conversion for every {@code priceMinor} wire field (baits and
     * equipment kits alike): catalog prices are whole coins, the wire carries minor units
     * ({@code coins * 100L}). Never emit a raw coin amount as {@code priceMinor}.
     */
    public static long priceMinorFromCoins(long priceCoins) {
        return Math.multiplyExact(priceCoins, 100L);
    }

    public static boolean isEquipmentStableKey(String stableKey) {
        if (stableKey == null || !stableKey.startsWith(EQUIPMENT_STABLE_KEY_PREFIX)) {
            return false;
        }
        String id = stableKey.substring(EQUIPMENT_STABLE_KEY_PREFIX.length());
        return "aquarium".equals(id) || "gyotaku".equals(id);
    }

    /** True when an item id or stable key denotes one of the two fishing equipment kits. */
    public static boolean isEquipmentItemId(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        String norm = itemId.trim().toLowerCase(Locale.ROOT);
        String lowerPrefix = EQUIPMENT_STABLE_KEY_PREFIX.toLowerCase(Locale.ROOT);
        if (norm.startsWith(lowerPrefix)) {
            norm = norm.substring(lowerPrefix.length());
        }
        return "aquarium".equals(norm) || "gyotaku".equals(norm);
    }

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
            itemKey = itemKey == null ? "" : itemKey;
            quoteId = quoteId == null ? "" : quoteId;
            traderLocationHint = traderLocationHint == null ? "" : traderLocationHint;
            lockedReason = lockedReason == null ? "" : lockedReason;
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
                String itemKey,
                boolean unlocked,
                String quoteId,
                long expectedPriceMinor,
                long catalogGeneration,
                long providerRegEpoch,
                long viewEpoch,
                String traderLocationHint,
                String lockedReason) {
            return new ShopItemEntry(
                    itemId,
                    nameJa,
                    category,
                    material,
                    expectedPriceMinor > 0L ? expectedPriceMinor : priceMinor,
                    bundleCount,
                    description,
                    true,
                    itemKey == null ? "" : itemKey,
                    unlocked,
                    quoteId == null ? "" : quoteId,
                    expectedPriceMinor,
                    catalogGeneration,
                    providerRegEpoch,
                    viewEpoch,
                    traderLocationHint == null ? "" : traderLocationHint,
                    lockedReason == null ? "" : lockedReason);
        }

        /** True only for an equipment entry carrying a usable durable quote. */
        public boolean hasUsableEquipmentQuote() {
            return equipment && hasUsableQuoteId(quoteId);
        }
    }

    public record MilestoneEntry(
            int count,
            long rewardMinor,
            String titleReward,
            boolean claimed,
            boolean claimable) {}

    public record TourneyTopEntry(int rank, String playerName, String scoreText) {}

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
            double maxSizeCm) {}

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
            List<DisplayEntry> displays) {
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

        public static final String TONE_INFO = "info";
        public static final String TONE_OK = "ok";
        public static final String TONE_WARN = "warn";
        public static final String TONE_DANGER = "danger";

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

        public static String normalizeTone(String raw) {
            if (raw == null || raw.isBlank()) {
                return TONE_INFO;
            }
            String low = raw.trim().toLowerCase(Locale.ROOT);
            return switch (low) {
                case TONE_OK, TONE_WARN, TONE_DANGER -> low;
                default -> TONE_INFO;
            };
        }
    }

    public record FishingAction(
            String type,
            String arg,
            long generation,
            int contractVersion,
            String itemKey,
            String quoteId,
            String orderOpId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch) {
        public static final int MAX_ARG_CHARS = 128;

        public static final String SELECT_TAB = "SELECT_TAB";
        public static final String SELECT_FISH = "SELECT_FISH";
        public static final String SET_FILTER = "SET_FILTER";
        public static final String SELL_SLOT = "SELL_SLOT";
        public static final String SELL_ALL = "SELL_ALL";
        public static final String BUY_ITEM = "BUY_ITEM";
        /** B-238 strict equipment purchase (common {@code TraderEquipmentService} commit). */
        public static final String BUY_EQUIPMENT = "BUY_EQUIPMENT";
        public static final String CLAIM_MILESTONE = "CLAIM_MILESTONE";
        public static final String VOTE_TOURNEY = "VOTE_TOURNEY";
        public static final String TOGGLE_MINIGAME = "TOGGLE_MINIGAME";
        public static final String OPEN_CLASSIC = "OPEN_CLASSIC";
        public static final String CLOSE = "CLOSE";
        public static final String REFRESH = "REFRESH";

        private static final Set<String> VALID_TYPES =
                Set.of(
                        SELECT_TAB,
                        SELECT_FISH,
                        SET_FILTER,
                        SELL_SLOT,
                        SELL_ALL,
                        BUY_ITEM,
                        BUY_EQUIPMENT,
                        CLAIM_MILESTONE,
                        VOTE_TOURNEY,
                        TOGGLE_MINIGAME,
                        OPEN_CLASSIC,
                        CLOSE,
                        REFRESH);

        public FishingAction {
            type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
            String normalizedArg = arg == null ? "" : arg.trim();
            if (SELECT_TAB.equals(type)
                    || SET_FILTER.equals(type)
                    || TOGGLE_MINIGAME.equals(type)) {
                normalizedArg = normalizedArg.toUpperCase(Locale.ROOT);
            }
            arg = normalizedArg;
            itemKey = itemKey == null ? "" : itemKey.trim();
            quoteId = quoteId == null ? "" : quoteId.trim();
            orderOpId = orderOpId == null ? "" : orderOpId.trim();
        }

        /** Legacy (pre-B-238) construction: no equipment contract binding. */
        public FishingAction(String type, String arg, long generation) {
            this(type, arg, generation, 0, "", "", "", 0L, 0L, 0L);
        }

        /** Strict v2 equipment request shape (design §6.1 C2S column). */
        public boolean isStrictEquipmentPurchase() {
            return (BUY_ITEM.equals(type) || BUY_EQUIPMENT.equals(type))
                    && isStrictEquipmentContractVersion(contractVersion)
                    && isEquipmentStableKey(itemKey)
                    && hasUsableQuoteId(quoteId)
                    && !orderOpId.isBlank()
                    && expectedPriceMinor > 0L;
        }

        /** True when the action attempts an equipment purchase in any contract framing. */
        public boolean isEquipmentPurchaseAttempt() {
            return (BUY_ITEM.equals(type) || BUY_EQUIPMENT.equals(type))
                    && (isEquipmentItemId(arg)
                            || isEquipmentStableKey(itemKey)
                            || contractVersion != 0
                            || !quoteId.isBlank());
        }

        public boolean isValid() {
            if (type == null || arg == null || !VALID_TYPES.contains(type)) {
                return false;
            }
            if (arg.length() > MAX_ARG_CHARS || generation < 0L) {
                return false;
            }
            if (itemKey.length() > MAX_ARG_CHARS
                    || quoteId.length() > 128
                    || orderOpId.length() > 128) {
                return false;
            }
            if (contractVersion < 0
                    || expectedPriceMinor < 0L
                    || catalogGeneration < 0L
                    || viewEpoch < 0L) {
                return false;
            }
            return switch (type) {
                case SELECT_TAB -> FishingSnapshot.VALID_TABS.contains(arg);
                case SET_FILTER -> FishingSnapshot.VALID_FILTERS.contains(arg);
                case SELECT_FISH, BUY_ITEM -> !arg.isEmpty();
                case SELL_SLOT, CLAIM_MILESTONE -> isNonNegativeInt(arg);
                case TOGGLE_MINIGAME -> arg.isEmpty() || "ON".equals(arg) || "OFF".equals(arg);
                default -> true;
            };
        }

        private static boolean isNonNegativeInt(String raw) {
            if (raw == null || raw.isEmpty()) {
                return false;
            }
            try {
                return Integer.parseInt(raw) >= 0;
            } catch (NumberFormatException ex) {
                return false;
            }
        }
    }

    public static byte[] encodeSnapshotS2C(FishingSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        return frame(MAGIC_S2C, toJson(snapshot), MAX_S2C_BYTES, "fishing_s2c");
    }

    public static byte[] encodeActionC2S(FishingAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid fishing_c2s action: " + action);
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append('{');
        appendField(sb, "type", action.type(), true);
        appendField(sb, "arg", action.arg(), false);
        appendField(sb, "generation", action.generation(), false);
        appendField(sb, "contractVersion", action.contractVersion(), false);
        appendField(sb, "itemKey", action.itemKey(), false);
        appendField(sb, "quoteId", action.quoteId(), false);
        appendField(sb, "orderOpId", action.orderOpId(), false);
        appendField(sb, "expectedPriceMinor", action.expectedPriceMinor(), false);
        appendField(sb, "catalogGeneration", action.catalogGeneration(), false);
        appendField(sb, "viewEpoch", action.viewEpoch(), false);
        sb.append('}');
        return frame(MAGIC_C2S, sb.toString(), MAX_C2S_BYTES, "fishing_c2s");
    }

    public static FishingAction decodeActionC2S(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "fishing_c2s");
        FishingAction action =
                new FishingAction(
                        asString(root.get("type")),
                        asString(root.get("arg")),
                        asLong(root.get("generation"), 0L),
                        asIntExact(root.get("contractVersion"), 0L),
                        asString(root.get("itemKey")),
                        asString(root.get("quoteId")),
                        asString(root.get("orderOpId")),
                        asLong(root.get("expectedPriceMinor"), 0L),
                        asLong(root.get("catalogGeneration"), 0L),
                        asLong(root.get("viewEpoch"), 0L));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid fishing_c2s action: " + action);
        }
        return action;
    }

    public static Map<String, Object> decodeSnapshotRawForTest(byte[] payload) {
        Map<?, ?> raw = unframeObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "fishing_s2c");
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    private static byte[] frame(int magic, String json, int maxBytes, String label) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload exceeds " + maxBytes + " bytes: " + (HEADER_BYTES + utf8.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(magic);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    private static Map<?, ?> unframeObject(byte[] payload, int expectedMagic, int maxBytes, String label) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException("unexpected " + label + " magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(label + " root JSON must be an object");
        }
        return rawMap;
    }

    private static String toJson(FishingSnapshot s) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "equipmentContractVersion", EQUIPMENT_CONTRACT_VERSION, false);
        appendField(sb, "generation", s.generation(), false);
        appendField(sb, "tab", FishingSnapshot.normalizeTab(s.tab()), false);
        appendField(sb, "selectedFishId", s.selectedFishId(), false);
        appendField(sb, "rarityFilter", FishingSnapshot.normalizeFilter(s.rarityFilter()), false);
        appendField(sb, "notice", s.notice(), false);
        appendField(sb, "noticeTone", FishingSnapshot.normalizeTone(s.noticeTone()), false);
        appendField(sb, "balanceMinor", Math.max(0L, s.balanceMinor()), false);
        appendField(sb, "dailySoldMinor", Math.max(0L, s.dailySoldMinor()), false);
        appendField(sb, "dailyLimitMinor", Math.max(0L, s.dailyLimitMinor()), false);
        appendField(sb, "discoveredCount", Math.max(0, s.discoveredCount()), false);
        appendField(sb, "totalSpecies", Math.max(0, s.totalSpecies()), false);
        appendField(sb, "totalCaught", Math.max(0, s.totalCaught()), false);
        appendField(sb, "minigameEnabled", s.minigameEnabled(), false);
        appendField(sb, "classicUi", s.classicUi(), false);
        appendField(sb, "titleLabel", s.titleLabel(), false);
        appendField(sb, "activeBaitName", s.activeBaitName(), false);
        appendField(sb, "activeBaitCount", Math.max(0, s.activeBaitCount()), false);
        appendField(sb, "inNabura", s.inNabura(), false);
        appendField(sb, "displayCount", Math.max(0, s.displayCount()), false);
        appendField(sb, "displayLimit", Math.max(0, s.displayLimit()), false);

        sb.append(",\"dexEntries\":[");
        List<DexEntry> dex = s.dexEntries() == null ? List.of() : s.dexEntries();
        for (int i = 0; i < dex.size(); i++) {
            if (i > 0) sb.append(',');
            DexEntry e = dex.get(i);
            sb.append('{');
            appendField(sb, "fishId", e.fishId(), true);
            appendField(sb, "nameJa", e.nameJa(), false);
            appendField(sb, "rarity", e.rarity(), false);
            appendField(sb, "material", e.material(), false);
            appendField(sb, "habitat", e.habitat(), false);
            appendField(sb, "timeHint", e.timeHint(), false);
            appendField(sb, "discovered", e.discovered(), false);
            appendField(sb, "caughtCount", e.caughtCount(), false);
            appendField(sb, "bestSizeCm", e.bestSizeCm(), false);
            appendField(sb, "basePriceMinor", e.basePriceMinor(), false);
            appendField(sb, "recordHolder", e.recordHolder(), false);
            appendField(sb, "recordSizeCm", e.recordSizeCm(), false);
            sb.append('}');
        }
        sb.append(']');

        sb.append(",\"inventoryFish\":[");
        List<InventoryFishEntry> inv = s.inventoryFish() == null ? List.of() : s.inventoryFish();
        for (int i = 0; i < inv.size(); i++) {
            if (i > 0) sb.append(',');
            InventoryFishEntry e = inv.get(i);
            sb.append('{');
            appendField(sb, "slot", e.slot(), true);
            appendField(sb, "fishId", e.fishId(), false);
            appendField(sb, "nameJa", e.nameJa(), false);
            appendField(sb, "rarity", e.rarity(), false);
            appendField(sb, "material", e.material(), false);
            appendField(sb, "sizeCm", e.sizeCm(), false);
            appendField(sb, "weightKg", e.weightKg(), false);
            appendField(sb, "sellPriceMinor", e.sellPriceMinor(), false);
            appendField(sb, "catcherName", e.catcherName(), false);
            sb.append('}');
        }
        sb.append(']');

        sb.append(",\"shopItems\":[");
        List<ShopItemEntry> shop = s.shopItems() == null ? List.of() : s.shopItems();
        for (int i = 0; i < shop.size(); i++) {
            if (i > 0) sb.append(',');
            ShopItemEntry e = shop.get(i);
            sb.append('{');
            appendField(sb, "itemId", e.itemId(), true);
            appendField(sb, "nameJa", e.nameJa(), false);
            appendField(sb, "category", e.category(), false);
            appendField(sb, "material", e.material(), false);
            appendField(sb, "priceMinor", e.priceMinor(), false);
            appendField(sb, "bundleCount", e.bundleCount(), false);
            appendField(sb, "description", e.description(), false);
            appendField(sb, "equipment", e.equipment(), false);
            appendField(sb, "itemKey", e.itemKey(), false);
            appendField(sb, "unlocked", e.unlocked(), false);
            appendField(sb, "quoteId", e.quoteId(), false);
            appendField(sb, "expectedPriceMinor", e.expectedPriceMinor(), false);
            appendField(sb, "catalogGeneration", e.catalogGeneration(), false);
            appendField(sb, "providerRegEpoch", e.providerRegEpoch(), false);
            appendField(sb, "viewEpoch", e.viewEpoch(), false);
            appendField(sb, "traderLocationHint", e.traderLocationHint(), false);
            appendField(sb, "lockedReason", e.lockedReason(), false);
            sb.append('}');
        }
        sb.append(']');

        sb.append(",\"milestones\":[");
        List<MilestoneEntry> miles = s.milestones() == null ? List.of() : s.milestones();
        for (int i = 0; i < miles.size(); i++) {
            if (i > 0) sb.append(',');
            MilestoneEntry e = miles.get(i);
            sb.append('{');
            appendField(sb, "count", e.count(), true);
            appendField(sb, "rewardMinor", e.rewardMinor(), false);
            appendField(sb, "titleReward", e.titleReward(), false);
            appendField(sb, "claimed", e.claimed(), false);
            appendField(sb, "claimable", e.claimable(), false);
            sb.append('}');
        }
        sb.append(']');

        TourneyState t = s.tourney() == null ? TourneyState.EMPTY : s.tourney();
        sb.append(",\"tourney\":{");
        appendField(sb, "active", t.active(), true);
        appendField(sb, "mode", t.mode(), false);
        appendField(sb, "modeLabel", t.modeLabel(), false);
        appendField(sb, "targetFishName", t.targetFishName(), false);
        appendField(sb, "remainingSec", t.remainingSec(), false);
        appendField(sb, "myScore", t.myScore(), false);
        appendField(sb, "myRank", t.myRank(), false);
        appendField(sb, "nextAutoSec", t.nextAutoSec(), false);
        appendField(sb, "voteCount", t.voteCount(), false);
        appendField(sb, "voteNeeded", t.voteNeeded(), false);
        sb.append(",\"topEntries\":[");
        List<TourneyTopEntry> tops = t.topEntries() == null ? List.of() : t.topEntries();
        for (int i = 0; i < tops.size(); i++) {
            if (i > 0) sb.append(',');
            TourneyTopEntry top = tops.get(i);
            sb.append('{');
            appendField(sb, "rank", top.rank(), true);
            appendField(sb, "playerName", top.playerName(), false);
            appendField(sb, "scoreText", top.scoreText(), false);
            sb.append('}');
        }
        sb.append("]}");

        sb.append(",\"displays\":[");
        List<DisplayEntry> disps = s.displays() == null ? List.of() : s.displays();
        for (int i = 0; i < disps.size(); i++) {
            if (i > 0) sb.append(',');
            DisplayEntry e = disps.get(i);
            sb.append('{');
            appendField(sb, "id", e.id(), true);
            appendField(sb, "kind", e.kind(), false);
            appendField(sb, "world", e.world(), false);
            appendField(sb, "x", e.x(), false);
            appendField(sb, "y", e.y(), false);
            appendField(sb, "z", e.z(), false);
            appendField(sb, "fishCount", e.fishCount(), false);
            appendField(sb, "maxFish", e.maxFish(), false);
            appendField(sb, "summaryFishName", e.summaryFishName(), false);
            appendField(sb, "maxSizeCm", e.maxSizeCm(), false);
            sb.append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendField(StringBuilder sb, String key, String value, boolean first) {
        appendKey(sb, key, first);
        appendJsonString(sb, value);
    }

    private static void appendField(StringBuilder sb, String key, int value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, long value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, double value, boolean first) {
        appendKey(sb, key, first);
        sb.append(Double.isFinite(value) ? value : 0.0);
    }

    private static void appendField(StringBuilder sb, String key, boolean value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendKey(StringBuilder sb, String key, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':');
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        String s = value == null ? "" : value;
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String decodeUtf8Strict(byte[] bytes, int offset, int length) {
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, offset, length));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 payload", ex);
        }
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : "";
    }

    private static long asLong(Object value, long fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            return l;
        }
        if (value instanceof Integer i) {
            return i.longValue();
        }
        throw new IllegalArgumentException("expected integer long, got: " + value);
    }

    /** Overflow-checked long-to-int cast: an out-of-range wire value is rejected, never truncated. */
    private static int asIntExact(Object value, long fallback) {
        long raw = asLong(value, fallback);
        try {
            return Math.toIntExact(raw);
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("integer out of range: " + raw, ex);
        }
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 32;
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skipWhitespace();
            Object val = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("unexpected trailing JSON content at " + pos);
            }
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("unexpected JSON char '" + c + "' at " + pos);
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new IllegalArgumentException("expected string key at " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected ',' or '}' at " + pos);
            }
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("expected ',' or ']' at " + pos);
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("unterminated escape sequence");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("incomplete \\u escape at " + pos);
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            for (int h = 0; h < 4; h++) {
                                char hc = hex.charAt(h);
                                boolean isHex =
                                        (hc >= '0' && hc <= '9')
                                                || (hc >= 'a' && hc <= 'f')
                                                || (hc >= 'A' && hc <= 'F');
                                if (!isHex) {
                                    throw new IllegalArgumentException("invalid \\u escape: " + hex);
                                }
                            }
                            out.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException("invalid JSON escape: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in JSON string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid fraction at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid exponent at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            String raw = src.substring(start, pos);
            try {
                if (isFloat) {
                    return Double.parseDouble(raw);
                }
                return Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                try {
                    return Double.parseDouble(raw);
                } catch (NumberFormatException ex2) {
                    throw new IllegalArgumentException("invalid number: " + raw, ex2);
                }
            }
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("unexpected token at " + pos);
            }
            pos += expected.length();
            return result;
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char ch) {
            return pos < src.length() && src.charAt(pos) == ch;
        }

        private void expect(char ch) {
            if (pos >= src.length() || src.charAt(pos) != ch) {
                throw new IllegalArgumentException("expected '" + ch + "' at " + pos);
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
