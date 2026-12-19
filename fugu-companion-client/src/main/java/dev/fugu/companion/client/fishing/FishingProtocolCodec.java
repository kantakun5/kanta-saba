package dev.fugu.companion.client.fishing;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.fishing.FishingSnapshot.DexEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.DisplayEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.InventoryFishEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.MilestoneEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.ShopItemEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.TourneyState;
import dev.fugu.companion.client.fishing.FishingSnapshot.TourneyTopEntry;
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

/**
 * Binary framing and zero-dependency JSON codec for {@code fugu:fishing_s2c} ({@code FFI1} v1)
 * and {@code fugu:fishing_c2s} ({@code FFA1} v1).
 */
public final class FishingProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:fishing_s2c";
    public static final String C2S_CHANNEL = "fugu:fishing_c2s";

    public static final int MAGIC_S2C = 0x46464931; // FFI1
    public static final int MAGIC_C2S = 0x46464131; // FFA1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;

    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;

    /** B-238 equipment wire contract version (design §6.1); mirrors the server {@code FishingWireCodec}. */
    public static final int EQUIPMENT_CONTRACT_VERSION =
            EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION;

    public static final String EQUIPMENT_STABLE_KEY_PREFIX = "EQ:fugu-fishing:";

    /** Strict root-version guard: only exactly {@code 2} enables equipment purchase paths. */
    public static boolean isStrictEquipmentContractVersion(long version) {
        return EquipmentRejectReason.isStrictEquipmentContractVersion(version);
    }

    /** An equipment element is purchasable only with a non-blank durable quote id. */
    public static boolean hasUsableQuoteId(String quoteId) {
        return EquipmentRejectReason.hasUsableQuoteId(quoteId);
    }

    /** Both halves of the strict equipment guard (root version == 2 and element quote id). */
    public static boolean isUsableEquipmentQuote(int contractVersion, String quoteId) {
        return EquipmentRejectReason.isUsableEquipmentQuote(contractVersion, quoteId);
    }

    private FishingProtocolCodec() {}

    public static byte[] encodeSnapshotS2C(FishingSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        return frame(MAGIC_S2C, toJson(snapshot), MAX_S2C_BYTES, "fishing_s2c");
    }

    public static FishingSnapshot decodeSnapshotS2C(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "fishing_s2c");
        return toSnapshot(root);
    }

    public static byte[] encodeActionC2S(FishingAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid fishing_c2s action: " + action);
        }
        return frame(MAGIC_C2S, toJson(action), MAX_C2S_BYTES, "fishing_c2s");
    }

    public static FishingAction decodeActionC2S(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "fishing_c2s");
        FishingAction action =
                new FishingAction(
                        asString(root.get("type")),
                        asString(root.get("arg")),
                        asLong(root.get("generation"), 0L),
                        asInt(root.get("contractVersion"), 0),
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

    private static String toJson(FishingAction a) {
        // Field order mirrors the server FishingWireCodec.encodeActionC2S exactly.
        StringBuilder sb = new StringBuilder(128);
        sb.append('{');
        appendField(sb, "type", a.type(), true);
        appendField(sb, "arg", a.arg(), false);
        appendField(sb, "generation", a.generation(), false);
        appendField(sb, "contractVersion", a.contractVersion(), false);
        appendField(sb, "itemKey", a.itemKey(), false);
        appendField(sb, "quoteId", a.quoteId(), false);
        appendField(sb, "orderOpId", a.orderOpId(), false);
        appendField(sb, "expectedPriceMinor", a.expectedPriceMinor(), false);
        appendField(sb, "catalogGeneration", a.catalogGeneration(), false);
        appendField(sb, "viewEpoch", a.viewEpoch(), false);
        sb.append('}');
        return sb.toString();
    }

    private static String toJson(FishingSnapshot s) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "equipmentContractVersion", s.equipmentContractVersion(), false);
        appendField(sb, "generation", s.generation(), false);
        appendField(sb, "tab", s.tab(), false);
        appendField(sb, "selectedFishId", s.selectedFishId(), false);
        appendField(sb, "rarityFilter", s.rarityFilter(), false);
        appendField(sb, "notice", s.notice(), false);
        appendField(sb, "noticeTone", s.noticeTone(), false);
        appendField(sb, "balanceMinor", s.balanceMinor(), false);
        appendField(sb, "dailySoldMinor", s.dailySoldMinor(), false);
        appendField(sb, "dailyLimitMinor", s.dailyLimitMinor(), false);
        appendField(sb, "discoveredCount", s.discoveredCount(), false);
        appendField(sb, "totalSpecies", s.totalSpecies(), false);
        appendField(sb, "totalCaught", s.totalCaught(), false);
        appendField(sb, "minigameEnabled", s.minigameEnabled(), false);
        appendField(sb, "classicUi", s.classicUi(), false);
        appendField(sb, "titleLabel", s.titleLabel(), false);
        appendField(sb, "activeBaitName", s.activeBaitName(), false);
        appendField(sb, "activeBaitCount", s.activeBaitCount(), false);
        appendField(sb, "inNabura", s.inNabura(), false);
        appendField(sb, "displayCount", s.displayCount(), false);
        appendField(sb, "displayLimit", s.displayLimit(), false);

        sb.append(",\"dexEntries\":[");
        for (int i = 0; i < s.dexEntries().size(); i++) {
            if (i > 0) sb.append(',');
            appendDexEntry(sb, s.dexEntries().get(i));
        }
        sb.append(']');

        sb.append(",\"inventoryFish\":[");
        for (int i = 0; i < s.inventoryFish().size(); i++) {
            if (i > 0) sb.append(',');
            appendInventoryFish(sb, s.inventoryFish().get(i));
        }
        sb.append(']');

        sb.append(",\"shopItems\":[");
        for (int i = 0; i < s.shopItems().size(); i++) {
            if (i > 0) sb.append(',');
            appendShopItem(sb, s.shopItems().get(i));
        }
        sb.append(']');

        sb.append(",\"milestones\":[");
        for (int i = 0; i < s.milestones().size(); i++) {
            if (i > 0) sb.append(',');
            appendMilestone(sb, s.milestones().get(i));
        }
        sb.append(']');

        sb.append(",\"tourney\":");
        appendTourney(sb, s.tourney());

        sb.append(",\"displays\":[");
        for (int i = 0; i < s.displays().size(); i++) {
            if (i > 0) sb.append(',');
            appendDisplay(sb, s.displays().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendDexEntry(StringBuilder sb, DexEntry e) {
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

    private static void appendInventoryFish(StringBuilder sb, InventoryFishEntry e) {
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

    private static void appendShopItem(StringBuilder sb, ShopItemEntry e) {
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

    private static void appendMilestone(StringBuilder sb, MilestoneEntry e) {
        sb.append('{');
        appendField(sb, "count", e.count(), true);
        appendField(sb, "rewardMinor", e.rewardMinor(), false);
        appendField(sb, "titleReward", e.titleReward(), false);
        appendField(sb, "claimed", e.claimed(), false);
        appendField(sb, "claimable", e.claimable(), false);
        sb.append('}');
    }

    private static void appendTourney(StringBuilder sb, TourneyState t) {
        sb.append('{');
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
        for (int i = 0; i < t.topEntries().size(); i++) {
            if (i > 0) sb.append(',');
            TourneyTopEntry top = t.topEntries().get(i);
            sb.append('{');
            appendField(sb, "rank", top.rank(), true);
            appendField(sb, "playerName", top.playerName(), false);
            appendField(sb, "scoreText", top.scoreText(), false);
            sb.append('}');
        }
        sb.append("]}");
    }

    private static void appendDisplay(StringBuilder sb, DisplayEntry e) {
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

    private static FishingSnapshot toSnapshot(Map<?, ?> root) {
        List<DexEntry> dexEntries = decodeList(root.get("dexEntries"), FishingProtocolCodec::toDexEntry);
        List<InventoryFishEntry> inventoryFish =
                decodeList(root.get("inventoryFish"), FishingProtocolCodec::toInventoryFish);
        List<ShopItemEntry> shopItems =
                decodeList(root.get("shopItems"), FishingProtocolCodec::toShopItem);
        List<MilestoneEntry> milestones =
                decodeList(root.get("milestones"), FishingProtocolCodec::toMilestone);
        TourneyState tourney =
                root.get("tourney") instanceof Map<?, ?> tm ? toTourney(tm) : TourneyState.EMPTY;
        List<DisplayEntry> displays = decodeList(root.get("displays"), FishingProtocolCodec::toDisplay);

        return new FishingSnapshot(
                asBoolean(root.get("open"), false),
                asLong(root.get("generation"), 0L),
                asString(root.get("tab")),
                asString(root.get("selectedFishId")),
                asString(root.get("rarityFilter")),
                asString(root.get("notice")),
                asString(root.get("noticeTone")),
                asLong(root.get("balanceMinor"), 0L),
                asLong(root.get("dailySoldMinor"), 0L),
                asLong(root.get("dailyLimitMinor"), 25_000L),
                asInt(root.get("discoveredCount"), 0),
                asInt(root.get("totalSpecies"), 67),
                asInt(root.get("totalCaught"), 0),
                asBoolean(root.get("minigameEnabled"), true),
                asBoolean(root.get("classicUi"), false),
                asString(root.get("titleLabel")),
                asString(root.get("activeBaitName")),
                asInt(root.get("activeBaitCount"), 0),
                asBoolean(root.get("inNabura"), false),
                asInt(root.get("displayCount"), 0),
                asInt(root.get("displayLimit"), 6),
                dexEntries,
                inventoryFish,
                shopItems,
                milestones,
                tourney,
                displays,
                asInt(root.get("equipmentContractVersion"), 0));
    }

    @FunctionalInterface
    private interface MapMapper<T> {
        T map(Map<?, ?> map);
    }

    private static <T> List<T> decodeList(Object rawList, MapMapper<T> mapper) {
        if (!(rawList instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<T> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                out.add(mapper.map(m));
            }
        }
        return out;
    }

    private static DexEntry toDexEntry(Map<?, ?> m) {
        return new DexEntry(
                asString(m.get("fishId")),
                asString(m.get("nameJa")),
                asString(m.get("rarity")),
                asString(m.get("material")),
                asString(m.get("habitat")),
                asString(m.get("timeHint")),
                asBoolean(m.get("discovered"), false),
                asInt(m.get("caughtCount"), 0),
                asDouble(m.get("bestSizeCm"), 0.0),
                asLong(m.get("basePriceMinor"), 0L),
                asString(m.get("recordHolder")),
                asDouble(m.get("recordSizeCm"), 0.0));
    }

    private static InventoryFishEntry toInventoryFish(Map<?, ?> m) {
        return new InventoryFishEntry(
                asInt(m.get("slot"), 0),
                asString(m.get("fishId")),
                asString(m.get("nameJa")),
                asString(m.get("rarity")),
                asString(m.get("material")),
                asDouble(m.get("sizeCm"), 0.0),
                asDouble(m.get("weightKg"), 0.0),
                asLong(m.get("sellPriceMinor"), 0L),
                asString(m.get("catcherName")));
    }

    private static ShopItemEntry toShopItem(Map<?, ?> m) {
        return new ShopItemEntry(
                asString(m.get("itemId")),
                asString(m.get("nameJa")),
                asString(m.get("category")),
                asString(m.get("material")),
                asLong(m.get("priceMinor"), 0L),
                asInt(m.get("bundleCount"), 0),
                asString(m.get("description")),
                asBoolean(m.get("equipment"), false),
                asString(m.get("itemKey")),
                asBoolean(m.get("unlocked"), true),
                asString(m.get("quoteId")),
                asLong(m.get("expectedPriceMinor"), 0L),
                asLong(m.get("catalogGeneration"), 0L),
                asLong(m.get("providerRegEpoch"), 0L),
                asLong(m.get("viewEpoch"), 0L),
                asString(m.get("traderLocationHint")),
                asString(m.get("lockedReason")));
    }

    private static MilestoneEntry toMilestone(Map<?, ?> m) {
        return new MilestoneEntry(
                asInt(m.get("count"), 0),
                asLong(m.get("rewardMinor"), 0L),
                asString(m.get("titleReward")),
                asBoolean(m.get("claimed"), false),
                asBoolean(m.get("claimable"), false));
    }

    private static TourneyState toTourney(Map<?, ?> m) {
        List<TourneyTopEntry> topEntries =
                decodeList(m.get("topEntries"), FishingProtocolCodec::toTourneyTop);
        return new TourneyState(
                asBoolean(m.get("active"), false),
                asString(m.get("mode")),
                asString(m.get("modeLabel")),
                asString(m.get("targetFishName")),
                asInt(m.get("remainingSec"), 0),
                asDouble(m.get("myScore"), 0.0),
                asInt(m.get("myRank"), 0),
                asInt(m.get("nextAutoSec"), 0),
                asInt(m.get("voteCount"), 0),
                asInt(m.get("voteNeeded"), 0),
                topEntries);
    }

    private static TourneyTopEntry toTourneyTop(Map<?, ?> m) {
        return new TourneyTopEntry(
                asInt(m.get("rank"), 0),
                asString(m.get("playerName")),
                asString(m.get("scoreText")));
    }

    private static DisplayEntry toDisplay(Map<?, ?> m) {
        return new DisplayEntry(
                asString(m.get("id")),
                asString(m.get("kind")),
                asString(m.get("world")),
                asInt(m.get("x"), 0),
                asInt(m.get("y"), 0),
                asInt(m.get("z"), 0),
                asInt(m.get("fishCount"), 0),
                asInt(m.get("maxFish"), 0),
                asString(m.get("summaryFishName")),
                asDouble(m.get("maxSizeCm"), 0.0));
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
        double finite = Double.isFinite(value) ? value : 0.0;
        sb.append(finite);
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

    private static int asInt(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("integer out of range: " + l);
            }
            return l.intValue();
        }
        if (value instanceof Integer i) {
            return i;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("expected integer, got: " + d);
            }
            return (int) d.doubleValue();
        }
        throw new IllegalArgumentException("expected integer, got: " + value);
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

    private static double asDouble(Object value, double fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("non-finite double: " + d);
            }
            return d;
        }
        if (value instanceof Long l) {
            return l.doubleValue();
        }
        if (value instanceof Integer i) {
            return i.doubleValue();
        }
        throw new IllegalArgumentException("expected number, got: " + value);
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        return value instanceof Boolean b ? b : fallback;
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
