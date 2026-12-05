package dev.fugu.companion.client.market;

import java.util.Locale;
import java.util.Set;

/** Client-to-server market terminal action sent over {@code fugu:market_c2s} ({@code FMA1} v1). */
public record MarketAction(
        String type,
        String instrumentId,
        String arg,
        long amountCoins,
        long generation) {

    public static final int MAX_ID_CHARS = 32;
    public static final int MAX_ARG_CHARS = 96;
    public static final long MAX_AMOUNT_COINS = 10_000_000L;

    public static final String TYPE_OPEN = "OPEN";
    public static final String TYPE_SELECT = "SELECT";
    public static final String TYPE_TAB = "TAB";
    public static final String TYPE_TIMEFRAME = "TIMEFRAME";
    public static final String TYPE_BUY = "BUY";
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
        return switch (type) {
            case TYPE_SELECT -> !instrumentId.isEmpty();
            case TYPE_TAB, TYPE_TIMEFRAME, TYPE_CANCEL_FX, TYPE_CANCEL_LIMIT -> !arg.isEmpty();
            case TYPE_BUY, TYPE_SELL -> !instrumentId.isEmpty() && amountCoins > 0L;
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
