package dev.fugu.companion.client.shop;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.shop.ShopSnapshot.BuyEntry;
import dev.fugu.companion.client.shop.ShopSnapshot.ChatLine;
import dev.fugu.companion.client.shop.ShopSnapshot.DeliveryCard;
import dev.fugu.companion.client.shop.ShopSnapshot.SellEntry;
import dev.fugu.companion.client.shop.ShopSnapshot.TraderCard;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Binary framing and zero-dependency JSON codec for {@code fugu:shop_s2c} ({@code FSH1} v1) and
 * {@code fugu:shop_c2s} ({@code FSA1} v1).
 *
 * <p>Wire format: 4-byte ASCII magic + 1-byte version (1) + UTF-8 JSON body.
 */
public final class ShopProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:shop_s2c";
    public static final String C2S_CHANNEL = "fugu:shop_c2s";

    public static final int MAGIC_S2C = 0x46534831; // FSH1
    public static final int MAGIC_C2S = 0x46534131; // FSA1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;

    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;

    /**
     * B-238 equipment wire contract version (design §6.1): emitted at the S2C root as {@code
     * equipmentContractVersion} and required verbatim ({@code == 2}) on equipment C2S actions.
     * Unknown future versions are never treated as v2. Mirrors the server {@code ShopWireCodec}.
     */
    public static final int EQUIPMENT_CONTRACT_VERSION =
            EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION;

    /** Strict root-version guard: only exactly {@code 2} enables equipment purchase UI paths. */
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

    private ShopProtocolCodec() {}

    public static byte[] encodeSnapshotS2C(ShopSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        return encodeSnapshotJsonS2C(toJson(snapshot));
    }

    public static byte[] encodeSnapshotJsonS2C(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("json must not be blank");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException(
                    "shop_s2c payload exceeds " + MAX_S2C_BYTES + " bytes: " + (HEADER_BYTES + utf8.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(MAGIC_S2C);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    public static ShopSnapshot decodeSnapshotS2C(byte[] payload) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException(
                    "shop_s2c payload length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != MAGIC_S2C) {
            throw new IllegalArgumentException("unexpected shop_s2c magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported shop_s2c version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("shop_s2c root JSON must be an object");
        }
        return toSnapshot(rawMap);
    }

    public static byte[] encodeActionC2S(ShopAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid shop_c2s action: " + action);
        }
        String json = toJson(action);
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException(
                    "shop_c2s payload exceeds " + MAX_C2S_BYTES + " bytes: " + (HEADER_BYTES + utf8.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(MAGIC_C2S);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    public static ShopAction decodeActionC2S(byte[] payload) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException(
                    "shop_c2s payload length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != MAGIC_C2S) {
            throw new IllegalArgumentException("unexpected shop_c2s magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported shop_c2s version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("shop_c2s root JSON must be an object");
        }
        ShopAction action =
                new ShopAction(
                        asString(rawMap.get("type")),
                        asString(rawMap.get("traderId")),
                        asString(rawMap.get("arg")),
                        asInt(rawMap.get("index"), 0),
                        asInt(rawMap.get("quantity"), 0),
                        asInt(rawMap.get("contractVersion"), 0),
                        asString(rawMap.get("itemKey")),
                        asString(rawMap.get("optionArg")),
                        asString(rawMap.get("quoteId")),
                        asString(rawMap.get("orderOpId")),
                        asLong(rawMap.get("expectedPriceMinor"), 0L),
                        asLong(rawMap.get("catalogGeneration"), 0L),
                        asLong(rawMap.get("viewEpoch"), 0L));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid shop_c2s action: " + action);
        }
        return action;
    }

    private static String toJson(ShopAction a) {
        // Field order mirrors the server ShopWireCodec.encodeActionC2S exactly.
        StringBuilder sb = new StringBuilder(128);
        sb.append('{');
        appendField(sb, "type", a.type(), true);
        appendField(sb, "traderId", a.traderId(), false);
        appendField(sb, "arg", a.arg(), false);
        appendField(sb, "index", a.index(), false);
        appendField(sb, "quantity", a.quantity(), false);
        appendField(sb, "contractVersion", a.contractVersion(), false);
        appendField(sb, "itemKey", a.itemKey(), false);
        appendField(sb, "optionArg", a.optionArg(), false);
        appendField(sb, "quoteId", a.quoteId(), false);
        appendField(sb, "orderOpId", a.orderOpId(), false);
        appendField(sb, "expectedPriceMinor", a.expectedPriceMinor(), false);
        appendField(sb, "catalogGeneration", a.catalogGeneration(), false);
        appendField(sb, "viewEpoch", a.viewEpoch(), false);
        sb.append('}');
        return sb.toString();
    }

    private static String toJson(ShopSnapshot s) {
        // Field order mirrors the server ShopWireCodec S2C root exactly.
        StringBuilder sb = new StringBuilder(2048);
        sb.append('{');
        appendField(sb, "equipmentContractVersion", s.equipmentContractVersion(), true);
        appendField(sb, "open", s.open(), false);
        appendField(sb, "view", s.view(), false);
        appendField(sb, "traderId", s.traderId(), false);
        appendField(sb, "traderName", s.traderName(), false);
        appendField(sb, "traderGenre", s.traderGenre(), false);
        appendField(sb, "modelId", s.modelId(), false);
        appendField(sb, "tier", s.tier(), false);
        appendField(sb, "tierName", s.tierName(), false);
        appendField(sb, "reputation", s.reputation(), false);
        appendField(sb, "nextTierPoints", s.nextTierPoints(), false);
        appendField(sb, "tierDiscountBps", s.tierDiscountBps(), false);
        appendField(sb, "haggleDiscountBps", s.haggleDiscountBps(), false);
        appendField(sb, "mood", s.mood(), false);
        appendField(sb, "haggleTurnsUsed", s.haggleTurnsUsed(), false);
        appendField(sb, "haggleTurnsMax", s.haggleTurnsMax(), false);
        appendField(sb, "haggleLocked", s.haggleLocked(), false);
        appendField(sb, "aiThinking", s.aiThinking(), false);
        appendField(sb, "emotion", s.emotion(), false);
        appendField(sb, "speechText", s.speechText(), false);
        appendField(sb, "balanceMinor", s.balanceMinor(), false);
        appendField(sb, "currencyScale", s.currencyScale(), false);
        appendField(sb, "searchQuery", s.searchQuery(), false);
        appendField(sb, "page", s.page(), false);
        appendField(sb, "totalPages", s.totalPages(), false);
        appendField(sb, "notice", s.notice(), false);

        sb.append(",\"traders\":[");
        for (int i = 0; i < s.traders().size(); i++) {
            if (i > 0) sb.append(',');
            appendTraderCard(sb, s.traders().get(i));
        }
        sb.append("],\"buyItems\":[");
        for (int i = 0; i < s.buyItems().size(); i++) {
            if (i > 0) sb.append(',');
            appendBuyEntry(sb, s.buyItems().get(i));
        }
        sb.append("],\"sellItems\":[");
        for (int i = 0; i < s.sellItems().size(); i++) {
            if (i > 0) sb.append(',');
            appendSellEntry(sb, s.sellItems().get(i));
        }
        sb.append("],\"delivery\":");
        appendDelivery(sb, s.delivery());
        sb.append(",\"chatLog\":[");
        for (int i = 0; i < s.chatLog().size(); i++) {
            if (i > 0) sb.append(',');
            appendChatLine(sb, s.chatLog().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendTraderCard(StringBuilder sb, TraderCard c) {
        sb.append('{');
        appendField(sb, "id", c.id(), true);
        appendField(sb, "name", c.name(), false);
        appendField(sb, "genre", c.genre(), false);
        appendField(sb, "iconMaterial", c.iconMaterial(), false);
        appendField(sb, "unlocked", c.unlocked(), false);
        appendField(sb, "tier", c.tier(), false);
        appendField(sb, "tierName", c.tierName(), false);
        appendField(sb, "reputation", c.reputation(), false);
        appendField(sb, "nextTierPoints", c.nextTierPoints(), false);
        appendField(sb, "tierDiscountBps", c.tierDiscountBps(), false);
        appendField(sb, "haggleDiscountBps", c.haggleDiscountBps(), false);
        appendField(sb, "itemCount", c.itemCount(), false);
        appendField(sb, "deliveryStatus", c.deliveryStatus(), false);
        appendField(sb, "hasV2Model", c.hasV2Model(), false);
        sb.append('}');
    }

    private static void appendBuyEntry(StringBuilder sb, BuyEntry b) {
        sb.append('{');
        appendField(sb, "index", b.index(), true);
        appendField(sb, "key", b.key(), false);
        appendField(sb, "displayName", b.displayName(), false);
        appendField(sb, "material", b.material(), false);
        appendField(sb, "amount", b.amount(), false);
        appendField(sb, "basePriceMinor", b.basePriceMinor(), false);
        appendField(sb, "finalPriceMinor", b.finalPriceMinor(), false);
        appendField(sb, "priceBreakdown", b.priceBreakdown(), false);
        appendField(sb, "stockRemaining", b.stockRemaining(), false);
        appendField(sb, "stockMax", b.stockMax(), false);
        appendField(sb, "dailyBought", b.dailyBought(), false);
        appendField(sb, "dailyLimit", b.dailyLimit(), false);
        appendField(sb, "basic", b.basic(), false);
        appendField(sb, "minTier", b.minTier(), false);
        appendField(sb, "lockedByTier", b.lockedByTier(), false);
        appendField(sb, "buyOnly", b.buyOnly(), false);
        appendStringArray(sb, "lore", b.lore());
        appendField(sb, "traderId", b.traderId(), false);
        appendField(sb, "traderName", b.traderName(), false);
        appendField(sb, "traderUnlocked", b.traderUnlocked(), false);
        appendField(sb, "equipment", b.equipment(), false);
        appendField(sb, "itemKey", b.itemKey(), false);
        appendField(sb, "optionArg", b.optionArg(), false);
        appendField(sb, "quoteId", b.quoteId(), false);
        appendField(sb, "expectedPriceMinor", b.expectedPriceMinor(), false);
        appendField(sb, "catalogGeneration", b.catalogGeneration(), false);
        appendField(sb, "providerRegEpoch", b.providerRegEpoch(), false);
        appendField(sb, "viewEpoch", b.viewEpoch(), false);
        appendField(sb, "lockedReason", b.lockedReason(), false);
        appendField(sb, "traderLocationHint", b.traderLocationHint(), false);
        sb.append('}');
    }

    private static void appendSellEntry(StringBuilder sb, SellEntry e) {
        sb.append('{');
        appendField(sb, "playerSlot", e.playerSlot(), true);
        appendField(sb, "displayName", e.displayName(), false);
        appendField(sb, "material", e.material(), false);
        appendField(sb, "count", e.count(), false);
        appendField(sb, "unitSellMinor", e.unitSellMinor(), false);
        appendField(sb, "baseMinor", e.baseMinor(), false);
        appendField(sb, "enchantBonusMinor", e.enchantBonusMinor(), false);
        appendField(sb, "gachaPrize", e.gachaPrize(), false);
        appendField(sb, "sellable", e.sellable(), false);
        appendField(sb, "rejectReason", e.rejectReason(), false);
        appendStringArray(sb, "enchantSummary", e.enchantSummary());
        appendField(sb, "cursed", e.cursed(), false);
        sb.append('}');
    }

    private static void appendDelivery(StringBuilder sb, DeliveryCard d) {
        sb.append('{');
        appendField(sb, "available", d.available(), true);
        appendField(sb, "completed", d.completed(), false);
        appendField(sb, "itemName", d.itemName(), false);
        appendField(sb, "material", d.material(), false);
        appendField(sb, "requiredAmount", d.requiredAmount(), false);
        appendField(sb, "heldAmount", d.heldAmount(), false);
        appendField(sb, "rewardCoinsMinor", d.rewardCoinsMinor(), false);
        appendField(sb, "rewardRep", d.rewardRep(), false);
        appendField(sb, "bonusItemName", d.bonusItemName(), false);
        sb.append('}');
    }

    private static void appendChatLine(StringBuilder sb, ChatLine c) {
        sb.append('{');
        appendField(sb, "speaker", c.speaker(), true);
        appendField(sb, "text", c.text(), false);
        appendField(sb, "fromPlayer", c.fromPlayer(), false);
        sb.append('}');
    }

    private static ShopSnapshot toSnapshot(Map<?, ?> root) {
        List<TraderCard> traders = new ArrayList<>();
        if (root.get("traders") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    traders.add(toTraderCard(m));
                }
            }
        }
        List<BuyEntry> buyItems = new ArrayList<>();
        if (root.get("buyItems") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    buyItems.add(toBuyEntry(m));
                }
            }
        }
        List<SellEntry> sellItems = new ArrayList<>();
        if (root.get("sellItems") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    sellItems.add(toSellEntry(m));
                }
            }
        }
        DeliveryCard delivery =
                root.get("delivery") instanceof Map<?, ?> dm
                        ? toDelivery(dm)
                        : DeliveryCard.EMPTY;
        List<ChatLine> chatLog = new ArrayList<>();
        if (root.get("chatLog") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    chatLog.add(
                            new ChatLine(
                                    asString(m.get("speaker")),
                                    asString(m.get("text")),
                                    asBoolean(m.get("fromPlayer"), false)));
                }
            }
        }
        return new ShopSnapshot(
                asBoolean(root.get("open"), false),
                asString(root.get("view")),
                asString(root.get("traderId")),
                asString(root.get("traderName")),
                asString(root.get("traderGenre")),
                asString(root.get("modelId")),
                asInt(root.get("tier"), 0),
                asString(root.get("tierName")),
                asInt(root.get("reputation"), 0),
                asInt(root.get("nextTierPoints"), 0),
                asInt(root.get("tierDiscountBps"), 0),
                asInt(root.get("haggleDiscountBps"), 0),
                asInt(root.get("mood"), 50),
                asInt(root.get("haggleTurnsUsed"), 0),
                asInt(root.get("haggleTurnsMax"), 4),
                asBoolean(root.get("haggleLocked"), false),
                asBoolean(root.get("aiThinking"), false),
                asString(root.get("emotion")),
                asString(root.get("speechText")),
                asLong(root.get("balanceMinor"), 0L),
                asInt(root.get("currencyScale"), 2),
                asString(root.get("searchQuery")),
                asInt(root.get("page"), 0),
                asInt(root.get("totalPages"), 1),
                asString(root.get("notice")),
                traders,
                buyItems,
                sellItems,
                delivery,
                chatLog,
                asInt(root.get("equipmentContractVersion"), 0));
    }

    private static TraderCard toTraderCard(Map<?, ?> m) {
        return new TraderCard(
                asString(m.get("id")),
                asString(m.get("name")),
                asString(m.get("genre")),
                asString(m.get("iconMaterial")),
                asBoolean(m.get("unlocked"), false),
                asInt(m.get("tier"), 0),
                asString(m.get("tierName")),
                asInt(m.get("reputation"), 0),
                asInt(m.get("nextTierPoints"), 0),
                asInt(m.get("tierDiscountBps"), 0),
                asInt(m.get("haggleDiscountBps"), 0),
                asInt(m.get("itemCount"), 0),
                asString(m.get("deliveryStatus")),
                asBoolean(m.get("hasV2Model"), false));
    }

    private static BuyEntry toBuyEntry(Map<?, ?> m) {
        return new BuyEntry(
                asInt(m.get("index"), 0),
                asString(m.get("key")),
                asString(m.get("displayName")),
                asString(m.get("material")),
                asInt(m.get("amount"), 1),
                asLong(m.get("basePriceMinor"), 0L),
                asLong(m.get("finalPriceMinor"), 0L),
                asString(m.get("priceBreakdown")),
                asInt(m.get("stockRemaining"), 0),
                asInt(m.get("stockMax"), 0),
                asInt(m.get("dailyBought"), 0),
                asInt(m.get("dailyLimit"), 0),
                asBoolean(m.get("basic"), false),
                asInt(m.get("minTier"), 0),
                asBoolean(m.get("lockedByTier"), false),
                asBoolean(m.get("buyOnly"), false),
                parseStringList(m.get("lore")),
                asString(m.get("traderId")),
                asString(m.get("traderName")),
                asBoolean(m.get("traderUnlocked"), false),
                asBoolean(m.get("equipment"), false),
                asString(m.get("itemKey")),
                asString(m.get("optionArg")),
                asString(m.get("quoteId")),
                asLong(m.get("expectedPriceMinor"), 0L),
                asLong(m.get("catalogGeneration"), 0L),
                asLong(m.get("providerRegEpoch"), 0L),
                asLong(m.get("viewEpoch"), 0L),
                asString(m.get("lockedReason")),
                asString(m.get("traderLocationHint")));
    }

    private static SellEntry toSellEntry(Map<?, ?> m) {
        return new SellEntry(
                asInt(m.get("playerSlot"), 0),
                asString(m.get("displayName")),
                asString(m.get("material")),
                asInt(m.get("count"), 0),
                asLong(m.get("unitSellMinor"), 0L),
                asLong(m.get("baseMinor"), 0L),
                asLong(m.get("enchantBonusMinor"), 0L),
                asBoolean(m.get("gachaPrize"), false),
                asBoolean(m.get("sellable"), false),
                asString(m.get("rejectReason")),
                parseStringList(m.get("enchantSummary")),
                asBoolean(m.get("cursed"), false));
    }

    private static DeliveryCard toDelivery(Map<?, ?> m) {
        return new DeliveryCard(
                asBoolean(m.get("available"), false),
                asBoolean(m.get("completed"), false),
                asString(m.get("itemName")),
                asString(m.get("material")),
                asInt(m.get("requiredAmount"), 0),
                asInt(m.get("heldAmount"), 0),
                asLong(m.get("rewardCoinsMinor"), 0L),
                asInt(m.get("rewardRep"), 0),
                asString(m.get("bonusItemName")));
    }

    private static void appendStringArray(StringBuilder sb, String key, List<String> items) {
        sb.append(',');
        appendJsonString(sb, key);
        sb.append(":[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            appendJsonString(sb, items.get(i));
        }
        sb.append(']');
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
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static List<String> parseStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s) {
                    out.add(s);
                }
            }
        }
        return out;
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
        return value instanceof Number n ? n.longValue() : fallback;
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        return value instanceof Boolean b ? b : fallback;
    }

    /** Bounded recursive-descent JSON parser shared across shop protocol and model spec. */
    static final class JsonParser {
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
                            try {
                                out.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException ex) {
                                throw new IllegalArgumentException("invalid \\u escape: " + hex, ex);
                            }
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
                return isFloat ? Double.parseDouble(raw) : Long.parseLong(raw);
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
