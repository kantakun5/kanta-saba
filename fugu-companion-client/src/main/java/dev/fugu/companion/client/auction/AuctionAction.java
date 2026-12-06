package dev.fugu.companion.client.auction;

import java.util.Locale;
import java.util.Set;

/**
 * Immutable client-to-server action payload matching server {@code AuctionWireCodec.AuctionAction}
 * ({@code fugu:auction_c2s} / {@code FAA1} v1) verbatim.
 */
public record AuctionAction(
        String type,
        String listingId,
        String arg,
        long amountMinor,
        long buyoutMinor,
        int durationHours) {

    public static final int MAX_ID_CHARS = 64;
    public static final int MAX_ARG_CHARS = 128;
    public static final int MAX_DURATION_HOURS = 720;

    public static final Set<String> VALID_ACTION_TYPES =
            Set.of(
                    "OPEN",
                    "TAB",
                    "FILTER",
                    "SORT",
                    "SEARCH",
                    "PAGE",
                    "BID",
                    "BUY_NOW",
                    "CANCEL",
                    "CLAIM",
                    "POST",
                    "CLASSIC",
                    "CLOSE");

    public AuctionAction {
        type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        listingId = listingId == null ? "" : listingId.trim();
        arg = arg == null ? "" : arg.trim();
    }

    public boolean isValid() {
        if (!VALID_ACTION_TYPES.contains(type)) {
            return false;
        }
        if (listingId.length() > MAX_ID_CHARS || arg.length() > MAX_ARG_CHARS) {
            return false;
        }
        if (amountMinor < 0L
                || buyoutMinor < 0L
                || durationHours < 0
                || durationHours > MAX_DURATION_HOURS) {
            return false;
        }
        return switch (type) {
            case "BID" -> !listingId.isEmpty() && amountMinor > 0L;
            case "BUY_NOW", "CANCEL" -> !listingId.isEmpty();
            case "POST" -> amountMinor > 0L && (buyoutMinor == 0L || buyoutMinor > amountMinor);
            case "TAB", "FILTER", "SORT" -> !arg.isEmpty();
            default -> true;
        };
    }

    public static AuctionAction open() {
        return new AuctionAction("OPEN", "", "", 0L, 0L, 0);
    }

    public static AuctionAction tab(String tab) {
        return new AuctionAction("TAB", "", tab, 0L, 0L, 0);
    }

    public static AuctionAction filter(String category) {
        return new AuctionAction("FILTER", "", category, 0L, 0L, 0);
    }

    public static AuctionAction sort(String sort) {
        return new AuctionAction("SORT", "", sort, 0L, 0L, 0);
    }

    public static AuctionAction search(String query) {
        return new AuctionAction("SEARCH", "", query, 0L, 0L, 0);
    }

    public static AuctionAction page(int page) {
        return new AuctionAction("PAGE", "", Integer.toString(Math.max(0, page)), 0L, 0L, 0);
    }

    public static AuctionAction bid(String id, long amountMinor) {
        return new AuctionAction("BID", id, "", amountMinor, 0L, 0);
    }

    public static AuctionAction buyNow(String id) {
        return new AuctionAction("BUY_NOW", id, "", 0L, 0L, 0);
    }

    public static AuctionAction cancel(String id) {
        return new AuctionAction("CANCEL", id, "", 0L, 0L, 0);
    }

    public static AuctionAction claim() {
        return new AuctionAction("CLAIM", "", "", 0L, 0L, 0);
    }

    public static AuctionAction post(long startMinor, long buyoutMinor, int durationHours) {
        return new AuctionAction("POST", "", "", startMinor, buyoutMinor, durationHours);
    }

    public static AuctionAction classic() {
        return new AuctionAction("CLASSIC", "", "", 0L, 0L, 0);
    }

    public static AuctionAction close() {
        return new AuctionAction("CLOSE", "", "", 0L, 0L, 0);
    }
}
