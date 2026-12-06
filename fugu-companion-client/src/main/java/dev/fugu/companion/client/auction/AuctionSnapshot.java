package dev.fugu.companion.client.auction;

import java.math.BigInteger;
import java.util.List;
import java.util.Locale;

/**
 * Immutable client-side snapshot of the permanent Auction House matching server {@code AuctionWireCodec}
 * ({@code fugu:auction_s2c} / {@code FAH1} v1) verbatim, plus pure-Java formatting and parsing helpers.
 */
public record AuctionSnapshot(
        boolean open,
        String tab,
        String category,
        String sort,
        String query,
        int page,
        int totalPages,
        long balanceMinor,
        int scale,
        int pendingCount,
        int myActiveCount,
        int maxPerPlayer,
        int taxPercent,
        boolean liveAuctionActive,
        String liveAuctionSummary,
        String notice,
        List<ListingView> listings,
        List<HistoryView> history) {

    public static final String TAB_BROWSE = "BROWSE";
    public static final String TAB_MINE = "MINE";
    public static final String TAB_HISTORY = "HISTORY";

    public static final String CATEGORY_ALL = "ALL";
    public static final String CATEGORY_WEAPON = "WEAPON";
    public static final String CATEGORY_ARMOR = "ARMOR";
    public static final String CATEGORY_TOOL = "TOOL";
    public static final String CATEGORY_BOOK = "BOOK";
    public static final String CATEGORY_MATERIAL = "MATERIAL";
    public static final String CATEGORY_OTHER = "OTHER";

    public static final List<String> CATEGORIES =
            List.of(
                    CATEGORY_ALL,
                    CATEGORY_WEAPON,
                    CATEGORY_ARMOR,
                    CATEGORY_TOOL,
                    CATEGORY_BOOK,
                    CATEGORY_MATERIAL,
                    CATEGORY_OTHER);

    public static final String SORT_NEWEST = "NEWEST";
    public static final String SORT_PRICE_ASC = "PRICE_ASC";
    public static final String SORT_PRICE_DESC = "PRICE_DESC";
    public static final String SORT_ENDING_SOON = "ENDING_SOON";

    public static final List<String> SORTS =
            List.of(SORT_NEWEST, SORT_PRICE_ASC, SORT_PRICE_DESC, SORT_ENDING_SOON);

    public static final AuctionSnapshot EMPTY =
            new AuctionSnapshot(
                    false,
                    TAB_BROWSE,
                    CATEGORY_ALL,
                    SORT_NEWEST,
                    "",
                    0,
                    1,
                    0L,
                    2,
                    0,
                    0,
                    5,
                    5,
                    false,
                    "",
                    "",
                    List.of(),
                    List.of());

    public record ListingView(
            String id,
            String shortId,
            String sellerName,
            boolean ownListing,
            String material,
            String displayName,
            String category,
            int amount,
            String enchantSummary,
            String affixSummary,
            boolean cursed,
            long startMinor,
            long currentBidMinor,
            long minNextBidMinor,
            long buyoutMinor,
            String highestBidderName,
            int bidCount,
            long remainingSec) {
        public ListingView {
            id = nonNull(id);
            shortId = nonNull(shortId);
            sellerName = nonNull(sellerName);
            material = nonNull(material);
            displayName = nonNull(displayName);
            category = nonNull(category);
            enchantSummary = nonNull(enchantSummary);
            affixSummary = nonNull(affixSummary);
            highestBidderName = nonNull(highestBidderName);
        }

        public long effectivePriceMinor() {
            return bidCount > 0 && currentBidMinor > 0L ? currentBidMinor : startMinor;
        }

        public boolean hasBuyout() {
            return buyoutMinor > 0L;
        }

        public boolean hasEnchant() {
            return !enchantSummary.isBlank();
        }

        public boolean hasAffix() {
            return !affixSummary.isBlank();
        }
    }

    public record HistoryView(
            String displayName,
            String material,
            int amount,
            String sellerName,
            String buyerName,
            long priceMinor,
            boolean buyout,
            long settledAtMs) {
        public HistoryView {
            displayName = nonNull(displayName);
            material = nonNull(material);
            sellerName = nonNull(sellerName);
            buyerName = nonNull(buyerName);
        }
    }

    public AuctionSnapshot {
        tab = (tab == null || tab.isBlank()) ? TAB_BROWSE : tab.trim().toUpperCase(Locale.ROOT);
        category =
                (category == null || category.isBlank())
                        ? CATEGORY_ALL
                        : category.trim().toUpperCase(Locale.ROOT);
        sort = (sort == null || sort.isBlank()) ? SORT_NEWEST : sort.trim().toUpperCase(Locale.ROOT);
        query = nonNull(query);
        page = Math.max(0, page);
        totalPages = Math.max(1, totalPages);
        scale = clampScale(scale);
        liveAuctionSummary = nonNull(liveAuctionSummary);
        notice = nonNull(notice);
        listings = listings == null ? List.of() : List.copyOf(listings);
        history = history == null ? List.of() : List.copyOf(history);
    }

    public ListingView findListing(String listingId) {
        if (listingId == null || listingId.isBlank()) {
            return null;
        }
        for (ListingView lv : listings) {
            if (listingId.equals(lv.id())) {
                return lv;
            }
        }
        return null;
    }

    /**
     * Formats a minor-unit amount into a plain coin string without grouping commas (e.g. {@code "120"}
     * or {@code "120.50"} for {@code scale=2}).
     */
    public static String formatCoins(long minor, int scale) {
        if (minor == 0L) {
            return "0";
        }
        int safeScale = clampScale(scale);
        BigInteger unit = BigInteger.TEN.pow(safeScale);
        BigInteger abs = BigInteger.valueOf(minor).abs();
        BigInteger[] divRem = abs.divideAndRemainder(unit);
        String prefix = minor < 0L ? "-" : "";
        if (safeScale == 0 || divRem[1].signum() == 0) {
            return prefix + divRem[0].toString();
        }
        String frac = divRem[1].toString();
        StringBuilder sb = new StringBuilder(prefix.length() + divRem[0].toString().length() + 1 + safeScale);
        sb.append(prefix).append(divRem[0]).append('.');
        for (int i = frac.length(); i < safeScale; i++) {
            sb.append('0');
        }
        sb.append(frac);
        return sb.toString();
    }

    /**
     * Formats a minor-unit amount with {@code ¥} prefix and thousands grouping commas (e.g.
     * {@code "¥12,345"} or {@code "¥12,345.50"}).
     */
    public static String formatYen(long minor, int scale) {
        String plain = formatCoins(minor, scale);
        boolean neg = plain.startsWith("-");
        String body = neg ? plain.substring(1) : plain;
        int dot = body.indexOf('.');
        String whole = dot >= 0 ? body.substring(0, dot) : body;
        String frac = dot >= 0 ? body.substring(dot) : "";
        return (neg ? "-¥" : "¥") + addCommas(whole) + frac;
    }

    /**
     * Formats a minor-unit price into a compact slot tag (e.g. {@code "¥120"}, {@code "¥12.5k"},
     * {@code "¥1.2M"}, or {@code "¥0"} when non-positive).
     */
    public static String formatCompactPrice(long minor, int scale) {
        if (minor <= 0L) {
            return "¥0";
        }
        int safeScale = clampScale(scale);
        long unit = pow10(safeScale);
        double major = minor / (double) unit;
        if (major < 1000.0) {
            if (minor % unit == 0L) {
                return "¥" + (minor / unit);
            }
            if (major < 1.0) {
                return "¥" + formatCoins(minor, safeScale);
            }
            long whole = Math.round(major);
            if (whole < 1000L) {
                return "¥" + whole;
            }
        }
        if (major < 100_000.0) {
            long tenthsK = Math.round((major / 1000.0) * 10.0);
            if (tenthsK < 1000L) {
                return tenthsK % 10L == 0L
                        ? "¥" + (tenthsK / 10L) + "k"
                        : "¥" + (tenthsK / 10L) + "." + (tenthsK % 10L) + "k";
            }
        }
        if (major < 1_000_000.0) {
            long wholeK = Math.round(major / 1000.0);
            if (wholeK < 1000L) {
                return "¥" + wholeK + "k";
            }
        }
        long tenthsM = Math.round((major / 1_000_000.0) * 10.0);
        return tenthsM % 10L == 0L
                ? "¥" + (tenthsM / 10L) + "M"
                : "¥" + (tenthsM / 10L) + "." + (tenthsM % 10L) + "M";
    }

    /**
     * Formats remaining listing time in seconds into a compact display string (e.g. {@code "23h59m"},
     * {@code "12m30s"}, {@code "45s"}, or {@code "終了"} when {@code <= 0}).
     */
    public static String formatRemaining(long sec) {
        if (sec <= 0L) {
            return "終了";
        }
        if (sec < 60L) {
            return sec + "s";
        }
        if (sec < 3600L) {
            long m = sec / 60L;
            long s = sec % 60L;
            return String.format(Locale.ROOT, "%dm%02ds", m, s);
        }
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        return String.format(Locale.ROOT, "%dh%02dm", h, m);
    }

    /**
     * Parses a user-entered positive coin string (e.g. {@code "120"}, {@code "120.5"}, {@code "¥1,200"})
     * into minor units for the given {@code scale}. Returns {@code -1L} on invalid input or overflow.
     */
    public static long parseCoinsToMinor(String raw, int scale) {
        if (raw == null) {
            return -1L;
        }
        String s = raw.trim();
        if (s.startsWith("¥")) {
            s = s.substring(1).trim();
        }
        s = s.replace(",", "");
        if (s.isEmpty() || s.startsWith("-") || s.startsWith("+")) {
            return -1L;
        }
        int safeScale = clampScale(scale);
        int dot = s.indexOf('.');
        String wholePart;
        String fracPart;
        if (dot < 0) {
            wholePart = s;
            fracPart = "";
        } else {
            if (s.indexOf('.', dot + 1) >= 0) {
                return -1L;
            }
            wholePart = s.substring(0, dot);
            fracPart = s.substring(dot + 1);
            if (fracPart.isEmpty() || fracPart.length() > safeScale) {
                return -1L;
            }
        }
        if (wholePart.isEmpty() || !isAllDigits(wholePart) || !isAllDigits(fracPart)) {
            return -1L;
        }
        try {
            BigInteger unit = BigInteger.TEN.pow(safeScale);
            BigInteger minor = new BigInteger(wholePart).multiply(unit);
            if (!fracPart.isEmpty()) {
                StringBuilder padded = new StringBuilder(fracPart);
                while (padded.length() < safeScale) {
                    padded.append('0');
                }
                minor = minor.add(new BigInteger(padded.toString()));
            }
            if (minor.signum() <= 0 || minor.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
                return -1L;
            }
            return minor.longValueExact();
        } catch (RuntimeException ex) {
            return -1L;
        }
    }

    public static String categoryLabel(String category) {
        if (category == null || category.isBlank()) {
            return "すべて";
        }
        return switch (category.trim().toUpperCase(Locale.ROOT)) {
            case CATEGORY_WEAPON -> "武器";
            case CATEGORY_ARMOR -> "防具";
            case CATEGORY_TOOL -> "道具";
            case CATEGORY_BOOK -> "エンチャ本";
            case CATEGORY_MATERIAL -> "素材";
            case CATEGORY_OTHER -> "その他";
            default -> "すべて";
        };
    }

    public static String nextCategory(String current) {
        String norm = current == null ? CATEGORY_ALL : current.trim().toUpperCase(Locale.ROOT);
        int idx = CATEGORIES.indexOf(norm);
        if (idx < 0) {
            return CATEGORIES.get(0);
        }
        return CATEGORIES.get((idx + 1) % CATEGORIES.size());
    }

    public static String sortLabel(String sort) {
        if (sort == null || sort.isBlank()) {
            return "新着";
        }
        return switch (sort.trim().toUpperCase(Locale.ROOT)) {
            case SORT_PRICE_ASC -> "安い順";
            case SORT_PRICE_DESC -> "高い順";
            case SORT_ENDING_SOON -> "終了間近";
            default -> "新着";
        };
    }

    public static String nextSort(String current) {
        String norm = current == null ? SORT_NEWEST : current.trim().toUpperCase(Locale.ROOT);
        int idx = SORTS.indexOf(norm);
        if (idx < 0) {
            return SORTS.get(0);
        }
        return SORTS.get((idx + 1) % SORTS.size());
    }

    private static String addCommas(String digits) {
        int len = digits.length();
        if (len <= 3) {
            return digits;
        }
        StringBuilder sb = new StringBuilder(len + (len - 1) / 3);
        int first = len % 3;
        if (first == 0) {
            first = 3;
        }
        sb.append(digits, 0, first);
        for (int i = first; i < len; i += 3) {
            sb.append(',').append(digits, i, i + 3);
        }
        return sb.toString();
    }

    private static boolean isAllDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    private static int clampScale(int scale) {
        return Math.max(0, Math.min(6, scale));
    }

    private static long pow10(int exp) {
        long result = 1L;
        for (int i = 0; i < exp; i++) {
            result *= 10L;
        }
        return result;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
