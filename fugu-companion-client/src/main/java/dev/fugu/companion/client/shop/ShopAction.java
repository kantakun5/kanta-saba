package dev.fugu.companion.client.shop;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import java.util.Locale;
import java.util.Set;

/**
 * C2S action payload for {@code fugu:shop_c2s} ({@code FSA1} v1).
 *
 * <p>B-238 (design §6.1): equipment purchases carry the strict v2 binding ({@code
 * contractVersion=2}, {@code itemKey}, {@code optionArg}, {@code quoteId}, {@code orderOpId},
 * {@code expectedPriceMinor}, {@code catalogGeneration}, {@code viewEpoch}) mirroring the server
 * {@code ShopWireCodec.ShopAction} field-for-field. The legacy five-field construction remains as
 * a secondary constructor for non-equipment actions and pre-B-238 callers.
 */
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
    public static final Set<String> VALID_TYPES =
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

    public static final int MAX_TRADER_ID_CHARS = 64;
    public static final int MAX_ARG_CHARS = 256;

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
                && EquipmentRejectReason.isUsableEquipmentQuote(contractVersion, quoteId)
                && itemKey.startsWith("EQ:")
                && !orderOpId.isBlank()
                && expectedPriceMinor > 0L;
    }

    /**
     * B-238 §6.1/§6.2 v2 shape for a non-equipment (normal shelf) purchase: {@code
     * contractVersion=2} plus the row's stable {@code itemKey} and {@code viewEpoch}, mirroring
     * the server {@code ShopWireCodec.ShopAction} fields. Equipment rows must use {@link
     * #buyEquipment} instead (durable quote / order binding).
     */
    public boolean isStrictNormalRequest() {
        return "BUY".equals(type)
                && contractVersion == EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION
                && !itemKey.startsWith("EQ:")
                && quoteId.isBlank();
    }

    /** True when the action attempts an equipment purchase in any contract framing. */
    public boolean isEquipmentAttempt() {
        return "BUY".equals(type)
                && (itemKey.startsWith("EQ:") || contractVersion != 0 || !quoteId.isBlank());
    }

    public boolean isValid() {
        if (!VALID_TYPES.contains(type)) {
            return false;
        }
        if (traderId.length() > MAX_TRADER_ID_CHARS || arg.length() > MAX_ARG_CHARS) {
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
        if ("BUY".equals(type) || "SELL".equals(type)) {
            return index >= 0 && quantity >= 1;
        }
        if ("PAGE".equals(type)) {
            return index >= 0;
        }
        if ("TALK".equals(type)) {
            return !arg.isBlank();
        }
        return true;
    }

    public static ShopAction openHub() {
        return new ShopAction("OPEN_HUB", "", "", 0, 0);
    }

    public static ShopAction openTrader(String traderId) {
        return new ShopAction("OPEN_TRADER", traderId, "BUY", 0, 0);
    }

    public static ShopAction tab(String traderId, String tab) {
        return new ShopAction("TAB", traderId, tab, 0, 0);
    }

    public static ShopAction buy(String traderId, int index, int quantity) {
        return new ShopAction("BUY", traderId, "", index, quantity);
    }

    /**
     * B-238 strict v2 purchase for a non-equipment (normal shelf) BUY row (design §6.1/§6.2):
     * {@code contractVersion=2} with the row's {@code itemKey} and {@code viewEpoch}. The legacy
     * position-only framing ({@link #buy}, {@code contractVersion=0}) is kept only for pre-B-238
     * servers whose snapshot root is not strict v2.
     */
    public static ShopAction buyV2(
            String traderId, int index, int quantity, String itemKey, long viewEpoch) {
        return new ShopAction(
                "BUY",
                traderId,
                "",
                index,
                quantity,
                EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION,
                itemKey,
                "",
                "",
                "",
                0L,
                0L,
                viewEpoch);
    }

    /** Strict v2 equipment purchase (common {@code TraderEquipmentService} commit). */
    public static ShopAction buyEquipment(
            String traderId,
            int index,
            String itemKey,
            String optionArg,
            String quoteId,
            String orderOpId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch) {
        return new ShopAction(
                "BUY",
                traderId,
                "",
                index,
                1,
                EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION,
                itemKey,
                optionArg,
                quoteId,
                orderOpId,
                expectedPriceMinor,
                catalogGeneration,
                viewEpoch);
    }

    public static ShopAction sell(String traderId, int playerSlot, int quantity) {
        return new ShopAction("SELL", traderId, "", playerSlot, quantity);
    }

    public static ShopAction delivery(String traderId) {
        return new ShopAction("DELIVERY", traderId, "", 0, 0);
    }

    public static ShopAction talk(String traderId, String text) {
        return new ShopAction("TALK", traderId, text, 0, 0);
    }

    public static ShopAction search(String query) {
        return new ShopAction("SEARCH", "", query, 0, 0);
    }

    public static ShopAction page(String traderId, int page) {
        return new ShopAction("PAGE", traderId, "", page, 0);
    }

    public static ShopAction classic() {
        return new ShopAction("CLASSIC", "", "", 0, 0);
    }

    public static ShopAction close() {
        return new ShopAction("CLOSE", "", "", 0, 0);
    }
}
