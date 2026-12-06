package dev.fugu.auction;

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
import java.util.Set;

/**
 * Server-side binary framing + JSON codec for {@code fugu:auction_s2c} ({@code FAH1} v1) and
 * {@code fugu:auction_c2s} ({@code FAA1} v1). Wire framing: 4B big-endian magic + 1B version + UTF-8 JSON.
 */
public final class AuctionWireCodec {
    public static final String S2C_CHANNEL = "fugu:auction_s2c";
    public static final String C2S_CHANNEL = "fugu:auction_c2s";

    public static final int MAGIC_S2C = 0x46414831; // FAH1
    public static final int MAGIC_C2S = 0x46414131; // FAA1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;

    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;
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

    private AuctionWireCodec() {}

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
            long remainingSec) {}

    public record HistoryView(
            String displayName,
            String material,
            int amount,
            String sellerName,
            String buyerName,
            long priceMinor,
            boolean buyout,
            long settledAtMs) {}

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
        public AuctionSnapshot {
            listings = listings == null ? List.of() : List.copyOf(listings);
            history = history == null ? List.of() : List.copyOf(history);
        }
    }

    public record AuctionAction(
            String type,
            String listingId,
            String arg,
            long amountMinor,
            long buyoutMinor,
            int durationHours) {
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
            if (amountMinor < 0L || buyoutMinor < 0L || durationHours < 0 || durationHours > MAX_DURATION_HOURS) {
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
    }

    public static byte[] encodeSnapshotS2C(AuctionSnapshot s) {
        if (s == null) {
            throw new IllegalArgumentException("snapshot is null");
        }
        StringBuilder sb = new StringBuilder(2048);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "tab", s.tab(), false);
        appendField(sb, "category", s.category(), false);
        appendField(sb, "sort", s.sort(), false);
        appendField(sb, "query", s.query(), false);
        appendField(sb, "page", s.page(), false);
        appendField(sb, "totalPages", s.totalPages(), false);
        appendField(sb, "balanceMinor", s.balanceMinor(), false);
        appendField(sb, "scale", s.scale(), false);
        appendField(sb, "pendingCount", s.pendingCount(), false);
        appendField(sb, "myActiveCount", s.myActiveCount(), false);
        appendField(sb, "maxPerPlayer", s.maxPerPlayer(), false);
        appendField(sb, "taxPercent", s.taxPercent(), false);
        appendField(sb, "liveAuctionActive", s.liveAuctionActive(), false);
        appendField(sb, "liveAuctionSummary", s.liveAuctionSummary(), false);
        appendField(sb, "notice", s.notice(), false);

        sb.append(",\"listings\":[");
        for (int i = 0; i < s.listings().size(); i++) {
            if (i > 0) sb.append(',');
            ListingView l = s.listings().get(i);
            sb.append('{');
            appendField(sb, "id", l.id(), true);
            appendField(sb, "shortId", l.shortId(), false);
            appendField(sb, "sellerName", l.sellerName(), false);
            appendField(sb, "ownListing", l.ownListing(), false);
            appendField(sb, "material", l.material(), false);
            appendField(sb, "displayName", l.displayName(), false);
            appendField(sb, "category", l.category(), false);
            appendField(sb, "amount", l.amount(), false);
            appendField(sb, "enchantSummary", l.enchantSummary(), false);
            appendField(sb, "affixSummary", l.affixSummary(), false);
            appendField(sb, "cursed", l.cursed(), false);
            appendField(sb, "startMinor", l.startMinor(), false);
            appendField(sb, "currentBidMinor", l.currentBidMinor(), false);
            appendField(sb, "minNextBidMinor", l.minNextBidMinor(), false);
            appendField(sb, "buyoutMinor", l.buyoutMinor(), false);
            appendField(sb, "highestBidderName", l.highestBidderName(), false);
            appendField(sb, "bidCount", l.bidCount(), false);
            appendField(sb, "remainingSec", l.remainingSec(), false);
            sb.append('}');
        }
        sb.append("],\"history\":[");
        for (int i = 0; i < s.history().size(); i++) {
            if (i > 0) sb.append(',');
            HistoryView h = s.history().get(i);
            sb.append('{');
            appendField(sb, "displayName", h.displayName(), true);
            appendField(sb, "material", h.material(), false);
            appendField(sb, "amount", h.amount(), false);
            appendField(sb, "sellerName", h.sellerName(), false);
            appendField(sb, "buyerName", h.buyerName(), false);
            appendField(sb, "priceMinor", h.priceMinor(), false);
            appendField(sb, "buyout", h.buyout(), false);
            appendField(sb, "settledAtMs", h.settledAtMs(), false);
            sb.append('}');
        }
        sb.append("]}");
        return frame(MAGIC_S2C, sb.toString(), MAX_S2C_BYTES, "auction_s2c");
    }

    public static AuctionSnapshot decodeSnapshotS2C(byte[] payload) {
        Map<String, Object> raw = unframeObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "auction_s2c");
        List<ListingView> listings = new ArrayList<>();
        Object rawListings = raw.get("listings");
        if (rawListings instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    listings.add(
                            new ListingView(
                                    asString(m.get("id")),
                                    asString(m.get("shortId")),
                                    asString(m.get("sellerName")),
                                    asBool(m.get("ownListing")),
                                    asString(m.get("material")),
                                    asString(m.get("displayName")),
                                    asString(m.get("category")),
                                    asInt(m.get("amount"), 1),
                                    asString(m.get("enchantSummary")),
                                    asString(m.get("affixSummary")),
                                    asBool(m.get("cursed")),
                                    asLong(m.get("startMinor"), 0L),
                                    asLong(m.get("currentBidMinor"), 0L),
                                    asLong(m.get("minNextBidMinor"), 0L),
                                    asLong(m.get("buyoutMinor"), 0L),
                                    asString(m.get("highestBidderName")),
                                    asInt(m.get("bidCount"), 0),
                                    asLong(m.get("remainingSec"), 0L)));
                }
            }
        }
        List<HistoryView> history = new ArrayList<>();
        Object rawHistory = raw.get("history");
        if (rawHistory instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    history.add(
                            new HistoryView(
                                    asString(m.get("displayName")),
                                    asString(m.get("material")),
                                    asInt(m.get("amount"), 1),
                                    asString(m.get("sellerName")),
                                    asString(m.get("buyerName")),
                                    asLong(m.get("priceMinor"), 0L),
                                    asBool(m.get("buyout")),
                                    asLong(m.get("settledAtMs"), 0L)));
                }
            }
        }
        return new AuctionSnapshot(
                asBool(raw.get("open")),
                asString(raw.get("tab")),
                asString(raw.get("category")),
                asString(raw.get("sort")),
                asString(raw.get("query")),
                asInt(raw.get("page"), 0),
                asInt(raw.get("totalPages"), 1),
                asLong(raw.get("balanceMinor"), 0L),
                asInt(raw.get("scale"), 2),
                asInt(raw.get("pendingCount"), 0),
                asInt(raw.get("myActiveCount"), 0),
                asInt(raw.get("maxPerPlayer"), 5),
                asInt(raw.get("taxPercent"), 5),
                asBool(raw.get("liveAuctionActive")),
                asString(raw.get("liveAuctionSummary")),
                asString(raw.get("notice")),
                listings,
                history);
    }

    public static byte[] encodeActionC2S(AuctionAction a) {
        if (a == null || !a.isValid()) {
            throw new IllegalArgumentException("invalid auction_c2s action: " + a);
        }
        StringBuilder sb = new StringBuilder(160);
        sb.append('{');
        appendField(sb, "type", a.type(), true);
        appendField(sb, "listingId", a.listingId(), false);
        appendField(sb, "arg", a.arg(), false);
        appendField(sb, "amountMinor", a.amountMinor(), false);
        appendField(sb, "buyoutMinor", a.buyoutMinor(), false);
        appendField(sb, "durationHours", a.durationHours(), false);
        sb.append('}');
        return frame(MAGIC_C2S, sb.toString(), MAX_C2S_BYTES, "auction_c2s");
    }

    public static AuctionAction decodeActionC2S(byte[] payload) {
        Map<String, Object> raw = unframeObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "auction_c2s");
        AuctionAction action =
                new AuctionAction(
                        asString(raw.get("type")),
                        asString(raw.get("listingId")),
                        asString(raw.get("arg")),
                        asLong(raw.get("amountMinor"), 0L),
                        asLong(raw.get("buyoutMinor"), 0L),
                        asInt(raw.get("durationHours"), 0));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid auction_c2s action: " + action);
        }
        return action;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> unframeObject(
            byte[] payload, int expectedMagic, int maxBytes, String label) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException(
                    "unexpected " + label + " magic: 0x" + Integer.toHexString(magic));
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
        return (Map<String, Object>) rawMap;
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

    private static boolean asBool(Object value) {
        return Boolean.TRUE.equals(value);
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

    private static int asInt(Object value, int fallback) {
        long l = asLong(value, fallback);
        if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("int out of range: " + l);
        }
        return (int) l;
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

    private static final class JsonParser {
        private static final int MAX_DEPTH = 16;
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
                throw new IllegalArgumentException("invalid number: " + raw, ex);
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
