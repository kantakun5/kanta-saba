package dev.fugu.companion.client.market;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import java.util.Locale;
import java.util.Set;

/**
 * Client-to-server market terminal action sent over {@code fugu:market_c2s} ({@code FMA1} v1).
 *
 * <p>B-238 (design §6.1): the fifth-tab board purchase ({@code BUY_BOARD}) carries the strict v2
 * binding ({@code contractVersion=2}, {@code arg=boardSizeKey}, {@code optionArg=
 * selectedInstrumentId}, {@code itemKey}, {@code quoteId}, {@code orderOpId}, {@code
 * expectedPriceMinor}, {@code catalogGeneration}, {@code viewEpoch}) mirroring the server {@code
 * MarketWireCodec.MarketAction} field-for-field. Stock/FX actions are unchanged.
 */
public record MarketAction(
        String type,
        String instrumentId,
        String arg,
        long amountCoins,
        long generation,
        int contractVersion,
        String optionArg,
        String itemKey,
        String quoteId,
        String orderOpId,
        long expectedPriceMinor,
        long catalogGeneration,
        long viewEpoch) {

    public static final int MAX_ID_CHARS = 32;
    public static final int MAX_ARG_CHARS = 96;
    public static final long MAX_AMOUNT_COINS = 10_000_000L;

    public static final String TYPE_OPEN = "OPEN";
    public static final String TYPE_SELECT = "SELECT";
    public static final String TYPE_TAB = "TAB";
    public static final String TYPE_TIMEFRAME = "TIMEFRAME";
    public static final String TYPE_BUY = "BUY";
    public static final String TYPE_BUY_BOARD = "BUY_BOARD";
    /**
     * B-238 Gate 3 (patrol P1-1): fifth-tab board instrument selection. Wire shape is {@code
     * {"action":"SELECT_BOARD_INSTRUMENT","instrument":"<symbol or empty>"}} (mirrored in {@code
     * MarketProtocolCodec}); the server re-issues board quotes for the selected instrument and
     * pushes a fresh snapshot before any purchase may be sent against the new selection.
     */
    public static final String TYPE_SELECT_BOARD_INSTRUMENT = "SELECT_BOARD_INSTRUMENT";
    public static final String TYPE_SELL = "SELL";
    public static final String TYPE_LIMIT_BUY = "LIMIT_BUY";
    public static final String TYPE_LIMIT_SELL = "LIMIT_SELL";
    public static final String TYPE_STOP_SELL = "STOP_SELL";
    public static final String TYPE_CANCEL_FX = "CANCEL_FX";
    public static final String TYPE_CANCEL_LIMIT = "CANCEL_LIMIT";
    public static final String TYPE_TOGGLE_NEWS_NOTIFY = "TOGGLE_NEWS_NOTIFY";
    public static final String TYPE_CLASSIC = "CLASSIC";
    public static final String TYPE_CLOSE = "CLOSE";
    public static final String TYPE_REFRESH = "REFRESH";

    private static final Set<String> VALID_TYPES =
            Set.of(
                    TYPE_OPEN,
                    TYPE_SELECT,
                    TYPE_TAB,
                    TYPE_TIMEFRAME,
                    TYPE_BUY,
                    TYPE_BUY_BOARD,
                    TYPE_SELECT_BOARD_INSTRUMENT,
                    TYPE_SELL,
                    TYPE_LIMIT_BUY,
                    TYPE_LIMIT_SELL,
                    TYPE_STOP_SELL,
                    TYPE_CANCEL_FX,
                    TYPE_CANCEL_LIMIT,
                    TYPE_TOGGLE_NEWS_NOTIFY,
                    TYPE_CLASSIC,
                    TYPE_CLOSE,
                    TYPE_REFRESH);

    public MarketAction {
        type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        instrumentId = instrumentId == null ? "" : instrumentId.trim().toUpperCase(Locale.ROOT);
        arg = arg == null ? "" : arg.trim();
        optionArg = optionArg == null ? "" : optionArg.trim();
        itemKey = itemKey == null ? "" : itemKey.trim();
        quoteId = quoteId == null ? "" : quoteId.trim();
        orderOpId = orderOpId == null ? "" : orderOpId.trim();
    }

    /** Legacy five-field construction (stock/FX actions); equipment fields default to unset. */
    public MarketAction(String type, String instrumentId, String arg, long amountCoins, long generation) {
        this(type, instrumentId, arg, amountCoins, generation, 0, "", "", "", "", 0L, 0L, 0L);
    }

    /** True for a strict v2 {@code BUY_BOARD} equipment purchase shape. */
    public boolean isStrictBoardPurchase() {
        return TYPE_BUY_BOARD.equals(type)
                && EquipmentRejectReason.isStrictEquipmentContractVersion(contractVersion)
                && !arg.isEmpty()
                && EquipmentRejectReason.hasUsableQuoteId(quoteId)
                && !orderOpId.isBlank()
                && expectedPriceMinor > 0L;
    }

    public boolean isValid() {
        if (!VALID_TYPES.contains(type)) {
            return false;
        }
        if (instrumentId.length() > MAX_ID_CHARS || arg.length() > MAX_ARG_CHARS) {
            return false;
        }
        if (amountCoins < 0L || amountCoins > MAX_AMOUNT_COINS || generation < 0L) {
            return false;
        }
        if (contractVersion < 0
                || expectedPriceMinor < 0L
                || catalogGeneration < 0L
                || viewEpoch < 0L) {
            return false;
        }
        if (optionArg.length() > MAX_ARG_CHARS
                || itemKey.length() > 64
                || quoteId.length() > 64
                || orderOpId.length() > 64) {
            return false;
        }
        return switch (type) {
            case TYPE_SELECT -> !instrumentId.isEmpty();
            case TYPE_TAB, TYPE_TIMEFRAME, TYPE_CANCEL_FX, TYPE_CANCEL_LIMIT -> !arg.isEmpty();
            case TYPE_BUY, TYPE_SELL -> !instrumentId.isEmpty() && amountCoins > 0L;
            case TYPE_BUY_BOARD -> !arg.isEmpty();
            // Empty symbol is allowed: "" selects the server auto-cycle instrument.
            case TYPE_SELECT_BOARD_INSTRUMENT -> true;
            case TYPE_LIMIT_BUY, TYPE_LIMIT_SELL, TYPE_STOP_SELL ->
                    !instrumentId.isEmpty() && amountCoins > 0L && !arg.isEmpty();
            default -> true;
        };
    }

    public static MarketAction select(String instrumentId) {
        return new MarketAction(TYPE_SELECT, instrumentId, "", 0L, 0L);
    }

    public static MarketAction tab(String tab) {
        return new MarketAction(TYPE_TAB, "", tab, 0L, 0L);
    }

    public static MarketAction timeframe(String timeframe) {
        return new MarketAction(TYPE_TIMEFRAME, "", timeframe, 0L, 0L);
    }

    public static MarketAction buy(String instrumentId, long amountCoins, long generation) {
        return new MarketAction(TYPE_BUY, instrumentId, "", amountCoins, Math.max(0L, generation));
    }

    public static MarketAction sell(String instrumentId, long amountCoins, long generation) {
        return new MarketAction(TYPE_SELL, instrumentId, "", amountCoins, Math.max(0L, generation));
    }

    /**
     * Strict v2 board purchase for the fifth「ボード」tab. {@code amountCoins} is unused on the
     * wire for this type (the server reads {@code arg} as the board size key and {@code
     * optionArg} as the normalized instrument, {@code ""} = auto-cycle).
     */
    public static MarketAction buyBoard(
            String boardSizeKey,
            String selectedInstrumentId,
            String itemKey,
            String quoteId,
            String orderOpId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch) {
        return new MarketAction(
                TYPE_BUY_BOARD,
                "",
                boardSizeKey,
                0L,
                0L,
                EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION,
                normalizeOptionArg(selectedInstrumentId),
                itemKey,
                quoteId,
                orderOpId,
                expectedPriceMinor,
                catalogGeneration,
                viewEpoch);
    }

    /**
     * B-238 Gate 3 board instrument selection ({@code SELECT_BOARD_INSTRUMENT}). The symbol is
     * canonicalized to upper case ({@code "auto"} / blank become {@code ""} = auto-cycle) and
     * carried in both {@code instrumentId} (legacy field) and {@code optionArg} so the wire
     * encoder can emit the contract keys {@code action}/{@code instrument}.
     */
    public static MarketAction selectBoardInstrument(String instrument) {
        String symbol = normalizeOptionArg(instrument).toUpperCase(Locale.ROOT);
        return new MarketAction(
                TYPE_SELECT_BOARD_INSTRUMENT, symbol, "", 0L, 0L, 0, symbol, "", "", "", 0L, 0L, 0L);
    }

    /** The selected board instrument for a {@code SELECT_BOARD_INSTRUMENT} action ("" = auto). */
    public String boardInstrumentSelection() {
        if (!TYPE_SELECT_BOARD_INSTRUMENT.equals(type)) {
            return "";
        }
        return !optionArg.isEmpty() ? optionArg : instrumentId;
    }

    /** Normalizes a board instrument selection: {@code "auto"} (any case) becomes {@code ""}. */
    public static String normalizeOptionArg(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        return "auto".equalsIgnoreCase(trimmed) ? "" : trimmed;
    }

    public static MarketAction limitBuy(String instrumentId, long amountCoins, String targetPrice) {
        return new MarketAction(TYPE_LIMIT_BUY, instrumentId, targetPrice, amountCoins, 0L);
    }

    public static MarketAction limitSell(String instrumentId, long amountCoins, String targetPrice) {
        return new MarketAction(TYPE_LIMIT_SELL, instrumentId, targetPrice, amountCoins, 0L);
    }

    public static MarketAction stopSell(String instrumentId, long amountCoins, String targetPrice) {
        return new MarketAction(TYPE_STOP_SELL, instrumentId, targetPrice, amountCoins, 0L);
    }

    public static MarketAction cancelFx(String orderId) {
        return new MarketAction(TYPE_CANCEL_FX, "", orderId, 0L, 0L);
    }

    public static MarketAction cancelLimit(String orderId) {
        return new MarketAction(TYPE_CANCEL_LIMIT, "", orderId, 0L, 0L);
    }

    public static MarketAction toggleNewsNotify() {
        return new MarketAction(TYPE_TOGGLE_NEWS_NOTIFY, "", "", 0L, 0L);
    }

    public static MarketAction classic() {
        return new MarketAction(TYPE_CLASSIC, "", "", 0L, 0L);
    }

    public static MarketAction close() {
        return new MarketAction(TYPE_CLOSE, "", "", 0L, 0L);
    }

    public static MarketAction refresh() {
        return new MarketAction(TYPE_REFRESH, "", "", 0L, 0L);
    }
}
