package dev.fugu.market;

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
 * Server-side binary framing + JSON codec for {@code fugu:market_s2c} ({@code FMK1} v1),
 * {@code fugu:market_c2s} ({@code FMA1} v1), and {@code fugu:market_toast_s2c} ({@code FMN1} v1).
 * Wire-identical to {@code dev.fugu.companion.client.market.MarketProtocolCodec}.
 */
public final class MarketWireCodec {
    public static final String S2C_CHANNEL = "fugu:market_s2c";
    public static final String C2S_CHANNEL = "fugu:market_c2s";
    public static final String TOAST_S2C_CHANNEL = "fugu:market_toast_s2c";

    public static final int MAGIC_S2C = 0x464D4B31; // FMK1
    public static final int MAGIC_C2S = 0x464D4131; // FMA1
    public static final int MAGIC_TOAST_S2C = 0x464D4E31; // FMN1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;

    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;
    public static final int MAX_TOAST_S2C_BYTES = 8_192;

    public static final int MAX_ID_CHARS = 32;
    public static final int MAX_ARG_CHARS = 96;
    public static final long MAX_AMOUNT_COINS = 10_000_000L;

    private static final Set<String> VALID_ACTION_TYPES =
            Set.of(
                    "OPEN",
                    "SELECT",
                    "TAB",
                    "TIMEFRAME",
                    "BUY",
                    "SELL",
                    "LIMIT_BUY",
                    "LIMIT_SELL",
                    "STOP_SELL",
                    "CANCEL_FX",
                    "CANCEL_LIMIT",
                    "TOGGLE_NEWS_NOTIFY",
                    "CLASSIC",
                    "CLOSE",
                    "REFRESH");

    private MarketWireCodec() {}

    public record MarketAction(
            String type, String instrumentId, String arg, long amountCoins, long generation) {
        public MarketAction {
            type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
            instrumentId = instrumentId == null ? "" : instrumentId.trim().toUpperCase(Locale.ROOT);
            arg = arg == null ? "" : arg.trim();
        }

        public boolean isValid() {
            if (!VALID_ACTION_TYPES.contains(type)) {
                return false;
            }
            if (instrumentId.length() > MAX_ID_CHARS || arg.length() > MAX_ARG_CHARS) {
                return false;
            }
            if (amountCoins < 0L || amountCoins > MAX_AMOUNT_COINS || generation < 0L) {
                return false;
            }
            return switch (type) {
                case "SELECT" -> !instrumentId.isEmpty();
                case "TAB", "TIMEFRAME", "CANCEL_FX", "CANCEL_LIMIT" -> !arg.isEmpty();
                case "BUY", "SELL" -> !instrumentId.isEmpty() && amountCoins > 0L;
                case "LIMIT_BUY", "LIMIT_SELL", "STOP_SELL" ->
                        !instrumentId.isEmpty() && amountCoins > 0L && !arg.isEmpty();
                default -> true;
            };
        }
    }

    public record MarketToast(
            long id,
            String category,
            String categoryLabel,
            String instrumentId,
            String iconMaterial,
            String severity,
            String headline,
            String detail,
            int deltaBps,
            long createdAtMs) {}

    public record InstrumentRow(
            String id,
            String name,
            String iconMaterial,
            String kind,
            String sector,
            boolean fx,
            long unitMinor,
            long dayOpenUnitMinor,
            int changeBps,
            String changeText,
            String officialToken,
            String officialDate,
            String creditLine,
            boolean halted,
            String statusNote,
            long heldCostMinor,
            long heldValueMinor,
            long heldPnlMinor,
            long generation) {}

    public record CandleBar(
            long bucketStartMs,
            String label,
            long openUnitMinor,
            long highUnitMinor,
            long lowUnitMinor,
            long closeUnitMinor,
            long volumeMinor,
            String officialToken) {}

    public record HoldingRow(
            String instrumentId,
            String name,
            String iconMaterial,
            boolean fx,
            long costMinor,
            long valueMinor,
            long pnlMinor,
            int pnlBps,
            long estimatedDailyDividendMinor,
            boolean dividendEligible,
            int remainingHoldHours) {}

    public record PendingRow(
            String orderId,
            String shortId,
            String category,
            String instrumentId,
            String name,
            String sideLabel,
            long amountMinor,
            long targetUnitMinor,
            String conditionLabel,
            long deadlineMs,
            String deadlineText,
            boolean cancellable) {}

    public record TradeRow(
            long id,
            String instrumentId,
            String name,
            String sideLabel,
            long amountMinor,
            long feeMinor,
            long profitMinor,
            String timeText) {}

    public record NewsRow(
            long id,
            String category,
            String categoryLabel,
            String instrumentId,
            String severity,
            String headline,
            String detail,
            int deltaBps,
            String timeText,
            long createdAtMs) {}

    public record DividendSummary(
            boolean enabled,
            int yieldBps,
            int minHoldHours,
            long dailyCapMinor,
            long nextEstimatedMinor,
            int eligibleCount,
            int pendingHoldCount) {}

    public record MarketSnapshot(
            boolean open,
            String tab,
            String selectedId,
            String timeframe,
            String regime,
            String regimeLabel,
            long balanceMinor,
            int currencyScale,
            long profitCapMinor,
            long baseUnitMinor,
            int feeBps,
            boolean newsNotifyEnabled,
            String notice,
            long serverTimeMs,
            List<InstrumentRow> instruments,
            List<CandleBar> candles,
            List<HoldingRow> holdings,
            List<PendingRow> pendings,
            List<TradeRow> trades,
            List<NewsRow> news,
            DividendSummary dividend) {}

    public static byte[] encodeSnapshotS2C(MarketSnapshot s) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "tab", s.tab(), false);
        appendField(sb, "selectedId", s.selectedId(), false);
        appendField(sb, "timeframe", s.timeframe(), false);
        appendField(sb, "regime", s.regime(), false);
        appendField(sb, "regimeLabel", s.regimeLabel(), false);
        appendField(sb, "balanceMinor", s.balanceMinor(), false);
        appendField(sb, "currencyScale", s.currencyScale(), false);
        appendField(sb, "profitCapMinor", s.profitCapMinor(), false);
        appendField(sb, "baseUnitMinor", s.baseUnitMinor(), false);
        appendField(sb, "feeBps", s.feeBps(), false);
        appendField(sb, "newsNotifyEnabled", s.newsNotifyEnabled(), false);
        appendField(sb, "notice", s.notice(), false);
        appendField(sb, "serverTimeMs", s.serverTimeMs(), false);

        sb.append(",\"instruments\":[");
        List<InstrumentRow> insts = s.instruments() == null ? List.of() : s.instruments();
        for (int i = 0; i < insts.size(); i++) {
            if (i > 0) sb.append(',');
            InstrumentRow r = insts.get(i);
            sb.append('{');
            appendField(sb, "id", r.id(), true);
            appendField(sb, "name", r.name(), false);
            appendField(sb, "iconMaterial", r.iconMaterial(), false);
            appendField(sb, "kind", r.kind(), false);
            appendField(sb, "sector", r.sector(), false);
            appendField(sb, "fx", r.fx(), false);
            appendField(sb, "unitMinor", r.unitMinor(), false);
            appendField(sb, "dayOpenUnitMinor", r.dayOpenUnitMinor(), false);
            appendField(sb, "changeBps", r.changeBps(), false);
            appendField(sb, "changeText", r.changeText(), false);
            appendField(sb, "officialToken", r.officialToken(), false);
            appendField(sb, "officialDate", r.officialDate(), false);
            appendField(sb, "creditLine", r.creditLine(), false);
            appendField(sb, "halted", r.halted(), false);
            appendField(sb, "statusNote", r.statusNote(), false);
            appendField(sb, "heldCostMinor", r.heldCostMinor(), false);
            appendField(sb, "heldValueMinor", r.heldValueMinor(), false);
            appendField(sb, "heldPnlMinor", r.heldPnlMinor(), false);
            appendField(sb, "generation", r.generation(), false);
            sb.append('}');
        }
        sb.append("],\"candles\":[");
        List<CandleBar> candles = s.candles() == null ? List.of() : s.candles();
        for (int i = 0; i < candles.size(); i++) {
            if (i > 0) sb.append(',');
            CandleBar c = candles.get(i);
            sb.append('{');
            appendField(sb, "bucketStartMs", c.bucketStartMs(), true);
            appendField(sb, "label", c.label(), false);
            appendField(sb, "openUnitMinor", c.openUnitMinor(), false);
            appendField(sb, "highUnitMinor", c.highUnitMinor(), false);
            appendField(sb, "lowUnitMinor", c.lowUnitMinor(), false);
            appendField(sb, "closeUnitMinor", c.closeUnitMinor(), false);
            appendField(sb, "volumeMinor", c.volumeMinor(), false);
            appendField(sb, "officialToken", c.officialToken(), false);
            sb.append('}');
        }
        sb.append("],\"holdings\":[");
        List<HoldingRow> holdings = s.holdings() == null ? List.of() : s.holdings();
        for (int i = 0; i < holdings.size(); i++) {
            if (i > 0) sb.append(',');
            HoldingRow h = holdings.get(i);
            sb.append('{');
            appendField(sb, "instrumentId", h.instrumentId(), true);
            appendField(sb, "name", h.name(), false);
            appendField(sb, "iconMaterial", h.iconMaterial(), false);
            appendField(sb, "fx", h.fx(), false);
            appendField(sb, "costMinor", h.costMinor(), false);
            appendField(sb, "valueMinor", h.valueMinor(), false);
            appendField(sb, "pnlMinor", h.pnlMinor(), false);
            appendField(sb, "pnlBps", h.pnlBps(), false);
            appendField(sb, "estimatedDailyDividendMinor", h.estimatedDailyDividendMinor(), false);
            appendField(sb, "dividendEligible", h.dividendEligible(), false);
            appendField(sb, "remainingHoldHours", h.remainingHoldHours(), false);
            sb.append('}');
        }
        sb.append("],\"pendings\":[");
        List<PendingRow> pendings = s.pendings() == null ? List.of() : s.pendings();
        for (int i = 0; i < pendings.size(); i++) {
            if (i > 0) sb.append(',');
            PendingRow p = pendings.get(i);
            sb.append('{');
            appendField(sb, "orderId", p.orderId(), true);
            appendField(sb, "shortId", p.shortId(), false);
            appendField(sb, "category", p.category(), false);
            appendField(sb, "instrumentId", p.instrumentId(), false);
            appendField(sb, "name", p.name(), false);
            appendField(sb, "sideLabel", p.sideLabel(), false);
            appendField(sb, "amountMinor", p.amountMinor(), false);
            appendField(sb, "targetUnitMinor", p.targetUnitMinor(), false);
            appendField(sb, "conditionLabel", p.conditionLabel(), false);
            appendField(sb, "deadlineMs", p.deadlineMs(), false);
            appendField(sb, "deadlineText", p.deadlineText(), false);
            appendField(sb, "cancellable", p.cancellable(), false);
            sb.append('}');
        }
        sb.append("],\"trades\":[");
        List<TradeRow> trades = s.trades() == null ? List.of() : s.trades();
        for (int i = 0; i < trades.size(); i++) {
            if (i > 0) sb.append(',');
            TradeRow t = trades.get(i);
            sb.append('{');
            appendField(sb, "id", t.id(), true);
            appendField(sb, "instrumentId", t.instrumentId(), false);
            appendField(sb, "name", t.name(), false);
            appendField(sb, "sideLabel", t.sideLabel(), false);
            appendField(sb, "amountMinor", t.amountMinor(), false);
            appendField(sb, "feeMinor", t.feeMinor(), false);
            appendField(sb, "profitMinor", t.profitMinor(), false);
            appendField(sb, "timeText", t.timeText(), false);
            sb.append('}');
        }
        sb.append("],\"news\":[");
        List<NewsRow> news = s.news() == null ? List.of() : s.news();
        for (int i = 0; i < news.size(); i++) {
            if (i > 0) sb.append(',');
            NewsRow n = news.get(i);
            sb.append('{');
            appendField(sb, "id", n.id(), true);
            appendField(sb, "category", n.category(), false);
            appendField(sb, "categoryLabel", n.categoryLabel(), false);
            appendField(sb, "instrumentId", n.instrumentId(), false);
            appendField(sb, "severity", n.severity(), false);
            appendField(sb, "headline", n.headline(), false);
            appendField(sb, "detail", n.detail(), false);
            appendField(sb, "deltaBps", n.deltaBps(), false);
            appendField(sb, "timeText", n.timeText(), false);
            appendField(sb, "createdAtMs", n.createdAtMs(), false);
            sb.append('}');
        }
        DividendSummary d =
                s.dividend() == null
                        ? new DividendSummary(true, 10, 12, 50_000L, 0L, 0, 0)
                        : s.dividend();
        sb.append("],\"dividend\":{");
        appendField(sb, "enabled", d.enabled(), true);
        appendField(sb, "yieldBps", d.yieldBps(), false);
        appendField(sb, "minHoldHours", d.minHoldHours(), false);
        appendField(sb, "dailyCapMinor", d.dailyCapMinor(), false);
        appendField(sb, "nextEstimatedMinor", d.nextEstimatedMinor(), false);
        appendField(sb, "eligibleCount", d.eligibleCount(), false);
        appendField(sb, "pendingHoldCount", d.pendingHoldCount(), false);
        sb.append("}}");
        return frame(MAGIC_S2C, sb.toString(), MAX_S2C_BYTES, "market_s2c");
    }

    public static byte[] encodeToastS2C(MarketToast t) {
        StringBuilder sb = new StringBuilder(256);
        sb.append('{');
        appendField(sb, "id", t.id(), true);
        appendField(sb, "category", t.category(), false);
        appendField(sb, "categoryLabel", t.categoryLabel(), false);
        appendField(sb, "instrumentId", t.instrumentId(), false);
        appendField(sb, "iconMaterial", t.iconMaterial(), false);
        appendField(sb, "severity", t.severity(), false);
        appendField(sb, "headline", t.headline(), false);
        appendField(sb, "detail", t.detail(), false);
        appendField(sb, "deltaBps", t.deltaBps(), false);
        appendField(sb, "createdAtMs", t.createdAtMs(), false);
        sb.append('}');
        return frame(MAGIC_TOAST_S2C, sb.toString(), MAX_TOAST_S2C_BYTES, "market_toast_s2c");
    }

    public static byte[] encodeActionC2S(MarketAction a) {
        if (a == null || !a.isValid()) {
            throw new IllegalArgumentException("invalid market_c2s action: " + a);
        }
        StringBuilder sb = new StringBuilder(160);
        sb.append('{');
        appendField(sb, "type", a.type(), true);
        appendField(sb, "instrumentId", a.instrumentId(), false);
        appendField(sb, "arg", a.arg(), false);
        appendField(sb, "amountCoins", a.amountCoins(), false);
        appendField(sb, "generation", a.generation(), false);
        sb.append('}');
        return frame(MAGIC_C2S, sb.toString(), MAX_C2S_BYTES, "market_c2s");
    }

    public static MarketAction decodeActionC2S(byte[] payload) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException(
                    "market_c2s payload length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != MAGIC_C2S) {
            throw new IllegalArgumentException("unexpected market_c2s magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported market_c2s version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("market_c2s root JSON must be an object");
        }
        MarketAction action =
                new MarketAction(
                        asString(rawMap.get("type")),
                        asString(rawMap.get("instrumentId")),
                        asString(rawMap.get("arg")),
                        asLong(rawMap.get("amountCoins"), 0L),
                        asLong(rawMap.get("generation"), 0L));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid market_c2s action: " + action);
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
                                boolean isHex = (hc >= '0' && hc <= '9') || (hc >= 'a' && hc <= 'f') || (hc >= 'A' && hc <= 'F');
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
