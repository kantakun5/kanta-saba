package dev.fugu.villager;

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
 * Server-side binary framing and JSON codec for {@code fugu:shop_s2c} ({@code FSH1} v1) and {@code
 * fugu:shop_c2s} ({@code FSA1} v1), matching {@code dev.fugu.companion.client.shop.ShopProtocolCodec}.
 */
public final class ShopWireCodec {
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
     * Unknown future versions are never treated as v2.
     */
    public static final int EQUIPMENT_CONTRACT_VERSION = 2;

    /** Strict root-version guard: only exactly {@code 2} enables equipment purchase UI paths. */
    public static boolean isStrictEquipmentContractVersion(long version) {
        return version == EQUIPMENT_CONTRACT_VERSION;
    }

    /** An equipment element is purchasable server-side only with a non-blank durable quote id. */
    public static boolean hasUsableQuoteId(String quoteId) {
        return quoteId != null && !quoteId.isBlank();
    }

    /** Both halves of the strict equipment guard (root version == 2 and element quote id). */
    public static boolean isUsableEquipmentQuote(int contractVersion, String quoteId) {
        return isStrictEquipmentContractVersion(contractVersion) && hasUsableQuoteId(quoteId);
    }

    public static final Set<String> VALID_ACTION_TYPES =
            Set.of(
                    "OPEN_HUB",
                    "OPEN_TRADER",
                    "TAB",
                    "BUY",
                    "SELL",
                    "DELIVERY",
                    "TALK",
                    "SEARCH",
                    "PAGE",
                    "CLASSIC",
                    "CLOSE");

    private ShopWireCodec() {}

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
            boolean hasV2Model) {}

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
            lore = lore == null ? List.of() : List.copyOf(lore);
        itemKey = itemKey == null ? "" : itemKey;
        optionArg = optionArg == null ? "" : optionArg;
        quoteId = quoteId == null ? "" : quoteId;
        lockedReason = lockedReason == null ? "" : lockedReason;
        traderLocationHint = traderLocationHint == null ? "" : traderLocationHint;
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

    /**
     * Marks this entry as a non-equipment row bindable to a strict v2 normal BUY (B-238 Gate-3
     * P1): {@code itemKey} echoes the row's stable key ({@code key} when not already set) and
     * {@code viewEpoch} echoes the session epoch that built the snapshot, so the client can send
     * {@code contractVersion=2 + itemKey + viewEpoch} for ordinary items on every shelf.
     */
    public BuyEntry asNormalV2(long viewEpoch) {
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
                false,
                itemKey == null || itemKey.isBlank() ? key : itemKey,
                "",
                "",
                0L,
                0L,
                0L,
                viewEpoch,
                lockedReason,
                traderLocationHint);
    }

    /** Marks this entry as a B-238 equipment SKU bound to a durable quote (empty until issued). */
    public BuyEntry asEquipment(
            String itemKey,
            String optionArg,
            String quoteId,
            long expectedPriceMinor,
            long catalogGeneration,
            long providerRegEpoch,
            long viewEpoch,
            String lockedReason,
            String traderLocationHint) {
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
                itemKey,
                optionArg,
                quoteId,
                expectedPriceMinor,
                catalogGeneration,
                providerRegEpoch,
                viewEpoch,
                lockedReason,
                traderLocationHint);
    }
    }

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
        public SellEntry {
            enchantSummary = enchantSummary == null ? List.of() : List.copyOf(enchantSummary);
        }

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
    }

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
    }

    public record ChatLine(String speaker, String text, boolean fromPlayer) {}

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
            List<ChatLine> chatLog) {
        public ShopSnapshot {
            traders = traders == null ? List.of() : List.copyOf(traders);
            buyItems = buyItems == null ? List.of() : List.copyOf(buyItems);
            sellItems = sellItems == null ? List.of() : List.copyOf(sellItems);
            delivery = delivery == null ? DeliveryCard.EMPTY : delivery;
            chatLog = chatLog == null ? List.of() : List.copyOf(chatLog);
        }
    }

    public record ShopAction(
            String type,
            String traderId,
            String arg,
            int index,
            int quantity,
            int contractVersion,
            String itemKey,
            String optionArg,
            String quoteId,
            String orderOpId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch) {
        public ShopAction {
            type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
            traderId = traderId == null ? "" : traderId.trim();
            arg = arg == null ? "" : arg;
            itemKey = itemKey == null ? "" : itemKey.trim();
            optionArg = optionArg == null ? "" : optionArg;
            quoteId = quoteId == null ? "" : quoteId.trim();
            orderOpId = orderOpId == null ? "" : orderOpId.trim();
        }

        /** Legacy (pre-B-238) construction: no equipment contract binding. */
        public ShopAction(String type, String traderId, String arg, int index, int quantity) {
            this(type, traderId, arg, index, quantity, 0, "", "", "", "", 0L, 0L, 0L);
        }

        /** Strict v2 equipment request shape (design §6.1 C2S column). */
        public boolean isStrictEquipmentRequest() {
            return "BUY".equals(type)
                    && isUsableEquipmentQuote(contractVersion, quoteId)
                    && itemKey.startsWith("EQ:")
                    && !orderOpId.isBlank()
                    && expectedPriceMinor > 0L;
        }

        /**
         * Strict v2 non-equipment (normal) request shape (B-238 Gate-3 P1): {@code
         * contractVersion=2} with a non-{@code EQ:} {@code itemKey} and no durable quote. The
         * server additionally requires the snapshot row for {@code itemKey} to exist, carry the
         * same {@code viewEpoch}, and resolve to a non-equipment entry before delegating to the
         * ordinary purchase service. Legacy {@code contractVersion=0} position buys never match.
         */
        public boolean isStrictNormalV2Request() {
            return "BUY".equals(type)
                    && contractVersion == EQUIPMENT_CONTRACT_VERSION
                    && !itemKey.isBlank()
                    && !itemKey.startsWith("EQ:")
                    && quoteId.isBlank();
        }

        /** True when the action attempts an equipment purchase in any contract framing. */
        public boolean isEquipmentAttempt() {
            return "BUY".equals(type)
                    && (itemKey.startsWith("EQ:")
                            || !quoteId.isBlank()
                            || (contractVersion != 0 && !isStrictNormalV2Request()));
        }

        public boolean isValid() {
            if (!VALID_ACTION_TYPES.contains(type)) {
                return false;
            }
            if (traderId.length() > 64 || arg.length() > 256) {
                return false;
            }
            if (contractVersion < 0
                    || itemKey.length() > 128
                    || optionArg.length() > 128
                    || quoteId.length() > 128
                    || orderOpId.length() > 128
                    || expectedPriceMinor < 0L
                    || catalogGeneration < 0L
                    || viewEpoch < 0L) {
                return false;
            }
            if ("OPEN_TRADER".equals(type) && traderId.isEmpty()) {
                return false;
            }
            if (("BUY".equals(type) || "SELL".equals(type)) && (index < 0 || quantity < 1)) {
                return false;
            }
            if ("PAGE".equals(type) && index < 0) {
                return false;
            }
            if ("TALK".equals(type) && arg.isBlank()) {
                return false;
            }
            return true;
        }
    }

    public static byte[] encodeSnapshotS2C(ShopSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        String json = toJson(snapshot);
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > MAX_S2C_BYTES) {
            throw new IllegalArgumentException("shop_s2c payload exceeds " + MAX_S2C_BYTES + " bytes");
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(MAGIC_S2C);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    public static byte[] encodeActionC2S(ShopAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid shop_c2s action");
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append('{');
        appendField(sb, "type", action.type(), true);
        appendField(sb, "traderId", action.traderId(), false);
        appendField(sb, "arg", action.arg(), false);
        appendField(sb, "index", action.index(), false);
        appendField(sb, "quantity", action.quantity(), false);
        appendField(sb, "contractVersion", action.contractVersion(), false);
        appendField(sb, "itemKey", action.itemKey(), false);
        appendField(sb, "optionArg", action.optionArg(), false);
        appendField(sb, "quoteId", action.quoteId(), false);
        appendField(sb, "orderOpId", action.orderOpId(), false);
        appendField(sb, "expectedPriceMinor", action.expectedPriceMinor(), false);
        appendField(sb, "catalogGeneration", action.catalogGeneration(), false);
        appendField(sb, "viewEpoch", action.viewEpoch(), false);
        sb.append('}');
        byte[] utf8 = sb.toString().getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException("shop_c2s payload exceeds " + MAX_C2S_BYTES + " bytes");
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(MAGIC_C2S);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    public static ShopAction decodeActionC2S(byte[] payload) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException("shop_c2s length out of range");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != MAGIC_C2S) {
            throw new IllegalArgumentException("unexpected shop_c2s magic");
        }
        int ver = Byte.toUnsignedInt(buf.get());
        if (ver != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported shop_c2s version: " + ver);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("shop_c2s root must be object");
        }
        ShopAction action =
                new ShopAction(
                        asString(map.get("type")),
                        asString(map.get("traderId")),
                        asString(map.get("arg")),
                        asInt(map.get("index"), 0),
                        asInt(map.get("quantity"), 0),
                        asInt(map.get("contractVersion"), 0),
                        asString(map.get("itemKey")),
                        asString(map.get("optionArg")),
                        asString(map.get("quoteId")),
                        asString(map.get("orderOpId")),
                        asLong(map.get("expectedPriceMinor"), 0L),
                        asLong(map.get("catalogGeneration"), 0L),
                        asLong(map.get("viewEpoch"), 0L));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid shop_c2s action: " + action.type());
        }
        return action;
    }

    private static String toJson(ShopSnapshot s) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append('{');
        appendField(sb, "equipmentContractVersion", EQUIPMENT_CONTRACT_VERSION, true);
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
            TraderCard c = s.traders().get(i);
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
        sb.append("],\"buyItems\":[");
        for (int i = 0; i < s.buyItems().size(); i++) {
            if (i > 0) sb.append(',');
            BuyEntry b = s.buyItems().get(i);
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
        sb.append("],\"sellItems\":[");
        for (int i = 0; i < s.sellItems().size(); i++) {
            if (i > 0) sb.append(',');
            SellEntry e = s.sellItems().get(i);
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
        sb.append("],\"delivery\":{");
        DeliveryCard d = s.delivery();
        appendField(sb, "available", d.available(), true);
        appendField(sb, "completed", d.completed(), false);
        appendField(sb, "itemName", d.itemName(), false);
        appendField(sb, "material", d.material(), false);
        appendField(sb, "requiredAmount", d.requiredAmount(), false);
        appendField(sb, "heldAmount", d.heldAmount(), false);
        appendField(sb, "rewardCoinsMinor", d.rewardCoinsMinor(), false);
        appendField(sb, "rewardRep", d.rewardRep(), false);
        appendField(sb, "bonusItemName", d.bonusItemName(), false);
        sb.append("},\"chatLog\":[");
        for (int i = 0; i < s.chatLog().size(); i++) {
            if (i > 0) sb.append(',');
            ChatLine c = s.chatLog().get(i);
            sb.append('{');
            appendField(sb, "speaker", c.speaker(), true);
            appendField(sb, "text", c.text(), false);
            appendField(sb, "fromPlayer", c.fromPlayer(), false);
            sb.append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendStringArray(StringBuilder sb, String key, List<String> items) {
        sb.append(',');
        appendJsonString(sb, key);
        sb.append(":[");
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append(',');
                appendJsonString(sb, items.get(i));
            }
        }
        sb.append(']');
    }

    private static void appendField(StringBuilder sb, String key, String val, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':');
        appendJsonString(sb, val);
    }

    private static void appendField(StringBuilder sb, String key, int val, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':').append(val);
    }

    private static void appendField(StringBuilder sb, String key, long val, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':').append(val);
    }

    private static void appendField(StringBuilder sb, String key, boolean val, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':').append(val);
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
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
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
            throw new IllegalArgumentException("invalid UTF-8", ex);
        }
    }

    private static String asString(Object v) { return v instanceof String s ? s : ""; }
    private static long asLong(Object v, long fallback) {
        if (v instanceof Long l) return l;
        if (v instanceof Integer i) return i.longValue();
        if (v instanceof Double d && Double.isFinite(d) && d == Math.rint(d)) return d.longValue();
        if (v == null) return fallback;
        throw new IllegalArgumentException("expected integer, got: " + v);
    }
    private static int asInt(Object v, int fallback) {
        if (v == null) {
            return fallback;
        }
        if (v instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("integer out of range: " + l);
            }
            return l.intValue();
        }
        if (v instanceof Integer i) {
            return i;
        }
        if (v instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("expected integer, got: " + d);
            }
            return (int) d.doubleValue();
        }
        throw new IllegalArgumentException("expected integer, got: " + v);
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 16;
        private final String src;
        private int pos;

        JsonParser(String src) { this.src = src; }

        Object parseRoot() {
            skipWhitespace();
            Object val = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) throw new IllegalArgumentException("trailing json");
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) throw new IllegalArgumentException("json depth");
            skipWhitespace();
            if (pos >= src.length()) throw new IllegalArgumentException("eof");
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) yield parseNumber();
                    throw new IllegalArgumentException("bad json char");
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) { pos++; return map; }
            while (true) {
                skipWhitespace();
                if (!peek('"')) throw new IllegalArgumentException("expected key");
                String key = parseString();
                skipWhitespace();
                expect(':');
                map.put(key, parseValue(depth));
                skipWhitespace();
                if (peek(',')) { pos++; continue; }
                if (peek('}')) { pos++; return map; }
                throw new IllegalArgumentException("expected , or }");
            }
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) { pos++; return list; }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) { pos++; continue; }
                if (peek(']')) { pos++; return list; }
                throw new IllegalArgumentException("expected , or ]");
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') return out.toString();
                if (c == '\\') {
                    if (pos >= src.length()) throw new IllegalArgumentException("bad escape");
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) throw new IllegalArgumentException("bad u");
                            out.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("bad escape");
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("control char");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= src.length() || !isDigit(src.charAt(pos))) throw new IllegalArgumentException("num");
            if (src.charAt(pos) == '0') pos++;
            else while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            boolean f = false;
            if (peek('.')) {
                f = true; pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) throw new IllegalArgumentException("frac");
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            if (peek('e') || peek('E')) {
                f = true; pos++;
                if (peek('+') || peek('-')) pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) throw new IllegalArgumentException("exp");
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            String raw = src.substring(start, pos);
            return f ? Double.parseDouble(raw) : Long.parseLong(raw);
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) throw new IllegalArgumentException("lit");
            pos += expected.length();
            return result;
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++; else break;
            }
        }

        private boolean peek(char ch) { return pos < src.length() && src.charAt(pos) == ch; }
        private void expect(char ch) { if (pos >= src.length() || src.charAt(pos) != ch) throw new IllegalArgumentException("exp"); pos++; }
        private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
    }
}
