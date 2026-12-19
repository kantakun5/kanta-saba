package dev.fugu.proposal.worker;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * TypeSafe System One client. {@code POST /v1/systemone}. No Java SDK.
 *
 * <p>Docs: https://docs.typesafe.ai/api , https://docs.typesafe.ai/primitives/score ,
 * https://docs.typesafe.ai/confidence , https://docs.typesafe.ai/models . Model is pinned to
 * {@code jev-1.13.0} unless {@code --jev-model} overrides it. The API key is never written to a
 * log line.
 */
final class JevClient {
    static final String DEFAULT_BASE = "https://api.typesafe.ai";
    static final String DEFAULT_MODEL = "jev-1.13.0";
    /** Seed catalog is ~42 items. Above this, questions are split across requests. */
    static final int DEFAULT_MAX_QUESTIONS = 48;

    /** Byte-for-byte the pre-flow question. v2 aggregates keep this text. */
    static final String QUESTION_V2 =
            "By what percent should the shop sell price of `item` change?"
                    + " A negative percent is a price cut, a positive percent is a price rise,"
                    + " and zero is no change. Use only the anonymous numbers in state.";

    /**
     * Used only when the aggregate has an {@code itemFlows} array. Tells Jev to compare how much
     * players buy from the shop with how much they sell to it.
     */
    static final String QUESTION_V3 =
            "By what percent should the shop sell price of `item` change?"
                    + " A negative percent is a price cut, a positive percent is a price rise,"
                    + " and zero is no change."
                    + " The goal is to keep the server economy balanced."
                    + " If players sell this item to the shop much more than they buy it, it is being farmed and should get cheaper."
                    + " If players buy it a lot and rarely sell it, the price can rise."
                    + " If trades_7d is zero or very few, prefer no change."
                    + " Use this item's 7-day counts in these instructions and the anonymous totals in state.";

    /**
     * Used when the aggregate has an {@code itemHoldings} array. Extends {@link #QUESTION_V3}
     * with how much of the item is held. A rise still needs players to keep buying. Holdings
     * alone, with zero or very few trades, may justify at most a small price cut when a lot is
     * held, and otherwise stay at no change. The seven rubric levels are unchanged.
     */
    static final String QUESTION_V4 =
            "By what percent should the shop sell price of `item` change?"
                    + " A negative percent is a price cut, a positive percent is a price rise,"
                    + " and zero is no change."
                    + " The goal is to keep the server economy balanced."
                    + " If players sell this item to the shop much more than they buy it, it is being farmed and should get cheaper."
                    + " If players buy it a lot and rarely sell it, the price can rise."
                    + " If much more of this item is held than was traded in 7 days, supply is plentiful and the price can go down;"
                    + " if almost none is held and players keep buying it, the price can go up."
                    + " If trades_7d is zero or very few, prefer no change, and let large holdings alone justify at most a small price cut."
                    + " Use this item's 7-day counts and holding counts in these instructions and the anonymous totals in state.";

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final int maxQuestions;
    private final HttpClient http;
    private final AtomicLong lastInputTokens = new AtomicLong();
    private final AtomicLong lastOutputTokens = new AtomicLong();
    private final AtomicInteger httpCalls = new AtomicInteger();

    JevClient(String apiKey, String baseUrl, String model) {
        this(apiKey, baseUrl, model, DEFAULT_MAX_QUESTIONS);
    }

    JevClient(String apiKey, String baseUrl, String model, int maxQuestions) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("jev key");
        }
        this.apiKey = apiKey.trim();
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE : trimSlash(baseUrl);
        this.model = model == null || model.isBlank() ? DEFAULT_MODEL : model.trim();
        this.maxQuestions = Math.max(1, maxQuestions);
        this.http =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(15))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
    }

    String model() {
        return model;
    }

    long lastInputTokens() {
        return lastInputTokens.get();
    }

    long lastOutputTokens() {
        return lastOutputTokens.get();
    }

    /** HTTP sends since this client was constructed, including a single 429 retry. */
    int httpCalls() {
        return httpCalls.get();
    }

    void close() {
        http.close();
    }

    /**
     * One Score question per catalog id. {@code prices} supplies {@code current_price} in the
     * question. A 422 with more than one question is split in half and retried. 429 and 529 are
     * retried once.
     */
    Map<String, JevAssembly.ScoreAnswer> evaluate(String stateJson, Map<String, Double> prices)
            throws IOException, InterruptedException {
        if (prices == null || prices.isEmpty()) {
            throw new IOException("jev no questions");
        }
        if (stateJson == null || stateJson.isBlank()) {
            throw new IOException("jev empty state");
        }
        LinkedHashMap<String, Double> ordered = new LinkedHashMap<>();
        for (Map.Entry<String, Double> e : prices.entrySet()) {
            if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null) {
                ordered.put(e.getKey(), e.getValue());
            }
        }
        Eval merged = evaluateChunked(stateJson, new ArrayList<>(ordered.entrySet()));
        lastInputTokens.set(merged.inputTokens);
        lastOutputTokens.set(merged.outputTokens);
        return merged.answers;
    }

    /**
     * One HTTP round-trip for the whole catalog. A 429 is retried once, the same as {@link
     * #evaluate}. A 422 is not split into further calls.
     */
    Map<String, JevAssembly.ScoreAnswer> evaluateOnce(String stateJson, Map<String, Double> prices)
            throws IOException, InterruptedException {
        if (prices == null || prices.isEmpty()) {
            throw new IOException("jev no questions");
        }
        if (stateJson == null || stateJson.isBlank()) {
            throw new IOException("jev empty state");
        }
        List<Map.Entry<String, Double>> items = new ArrayList<>();
        for (Map.Entry<String, Double> e : prices.entrySet()) {
            if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null) {
                items.add(Map.entry(e.getKey(), e.getValue()));
            }
        }
        if (items.isEmpty()) {
            throw new IOException("jev no questions");
        }
        Eval once = post(stateJson, items, 0);
        lastInputTokens.set(once.inputTokens);
        lastOutputTokens.set(once.outputTokens);
        return once.answers;
    }

    private Eval evaluateChunked(String stateJson, List<Map.Entry<String, Double>> items)
            throws IOException, InterruptedException {
        if (items.size() > maxQuestions) {
            return merge(evaluateChunked(stateJson, items.subList(0, items.size() / 2)),
                    evaluateChunked(stateJson, items.subList(items.size() / 2, items.size())));
        }
        try {
            return post(stateJson, items, 0);
        } catch (Unprocessable ex) {
            if (items.size() <= 1) {
                throw ex;
            }
            int mid = items.size() / 2;
            return merge(
                    evaluateChunked(stateJson, items.subList(0, mid)),
                    evaluateChunked(stateJson, items.subList(mid, items.size())));
        }
    }

    private Eval post(String stateJson, List<Map.Entry<String, Double>> items, int attempt)
            throws IOException, InterruptedException {
        httpCalls.incrementAndGet();
        String body = requestBody(stateJson, items);
        HttpRequest req =
                HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/v1/systemone"))
                        .timeout(Duration.ofSeconds(60))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + apiKey)
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IOException(redact(ex.getMessage()), ex);
        }
        int status = res.statusCode();
        if ((status == 429 || status == 529) && attempt == 0) {
            Thread.sleep(retryDelayMs(res));
            return post(stateJson, items, 1);
        }
        if (status == 422) {
            throw new Unprocessable(redact("jev http 422 " + truncate(res.body(), 180)));
        }
        if (status < 200 || status >= 300) {
            throw new IOException(redact("jev http " + status + " " + truncate(res.body(), 180)));
        }
        try {
            return parseResponse(res.body(), items);
        } catch (IllegalArgumentException ex) {
            throw new IOException(redact("jev response " + ex.getMessage()), ex);
        }
    }

    /**
     * When {@code itemFlows} is a top-level array, each question carries that item's 7-day counts
     * and the array is left out of {@code state}. When {@code itemHoldings} is a top-level array,
     * each question also carries {@code held_by_players}, {@code held_in_bags}, {@code
     * held_in_containers}, and {@code holders}, and that array is left out of {@code state} the
     * same way. Sending either array in state would repeat one row per catalog id. An id missing
     * from an array is zero. Without {@code itemHoldings}, a v3 aggregate produces the same
     * request bytes as before holdings existed. Without {@code itemFlows}, the question stays
     * {@link #QUESTION_V2}.
     */
    String requestBody(String stateJson, List<Map.Entry<String, Double>> items) {
        String state = stateJson.trim();
        Map<String, ItemFlow> flows = readItemFlows(state);
        Map<String, ItemHolding> holdings = readItemHoldings(state);
        if (holdings != null) {
            state = omitTopLevelKey(state, "itemHoldings");
        }
        if (flows != null) {
            state = omitTopLevelKey(state, "itemFlows");
        }
        String question = holdings != null ? QUESTION_V4 : flows != null ? QUESTION_V3 : QUESTION_V2;
        StringBuilder sb = new StringBuilder(512 + state.length());
        sb.append("{\"model\":\"").append(esc(model)).append('"');
        sb.append(",\"state\":").append(state);
        sb.append(",\"questions\":{");
        for (int n = 0; n < items.size(); n++) {
            Map.Entry<String, Double> item = items.get(n);
            if (n > 0) {
                sb.append(',');
            }
            sb.append('"').append(esc(item.getKey())).append("\":{");
            sb.append("\"type\":\"score\",");
            sb.append("\"instructions\":{");
            sb.append("\"item\":\"").append(esc(item.getKey())).append("\",");
            sb.append("\"current_price\":").append(num(item.getValue())).append(',');
            sb.append("\"low_percent\":-3,");
            sb.append("\"high_percent\":3,");
            if (flows != null) {
                ItemFlow flow = flows.getOrDefault(item.getKey(), ItemFlow.ZERO);
                sb.append("\"buy_qty_7d\":").append(flow.buyQty()).append(',');
                sb.append("\"sell_qty_7d\":").append(flow.sellQty()).append(',');
                sb.append("\"buy_minor_7d\":").append(flow.buyMinor()).append(',');
                sb.append("\"sell_minor_7d\":").append(flow.sellMinor()).append(',');
                sb.append("\"trades_7d\":").append(flow.trades()).append(',');
                sb.append("\"window_days\":7,");
            }
            if (holdings != null) {
                ItemHolding held = holdings.getOrDefault(item.getKey(), ItemHolding.ZERO);
                sb.append("\"held_by_players\":").append(held.players()).append(',');
                sb.append("\"held_in_bags\":").append(held.bags()).append(',');
                sb.append("\"held_in_containers\":").append(held.containers()).append(',');
                sb.append("\"holders\":").append(held.holders()).append(',');
            }
            sb.append("\"question\":\"").append(esc(question)).append('"');
            sb.append("},\"criteria\":[");
            for (int c = 0; c < JevAssembly.CRITERIA.length; c++) {
                if (c > 0) {
                    sb.append(',');
                }
                sb.append('"').append(esc(JevAssembly.CRITERIA[c])).append('"');
            }
            sb.append("]}");
        }
        sb.append("}}");
        return sb.toString();
    }

    /** True when state has a top-level {@code itemFlows} array, including an empty one. */
    static boolean hasItemFlowArray(String stateJson) {
        return readItemFlows(stateJson) != null;
    }

    /** True when state has a top-level {@code itemHoldings} array, including an empty one. */
    static boolean hasItemHoldingsArray(String stateJson) {
        return readItemHoldings(stateJson) != null;
    }

    /**
     * {@code v4} when {@code itemHoldings} is an array, else {@code v3} when {@code itemFlows} is
     * an array, else {@code v2}. A schema version number by itself does not select the question.
     */
    static String questionShape(String stateJson) {
        if (hasItemHoldingsArray(stateJson)) {
            return "v4";
        }
        if (hasItemFlowArray(stateJson)) {
            return "v3";
        }
        return "v2";
    }

    /**
     * Null when {@code itemHoldings} is not a top-level array. An empty array yields an empty map.
     * Counts use the aggregate names {@code players}, {@code bags}, {@code containers}, and {@code
     * holders}. A missing count on a row is zero.
     */
    static Map<String, ItemHolding> readItemHoldings(String stateJson) {
        JsonMini.JsonValue rows = topLevelArray(stateJson, "itemHoldings");
        if (rows == null) {
            return null;
        }
        Map<String, ItemHolding> map = new LinkedHashMap<>();
        for (JsonMini.JsonValue row : rows.array()) {
            if (row.kind() != JsonMini.JsonValue.Kind.OBJECT) {
                continue;
            }
            JsonMini.JsonValue id = row.get("id");
            if (id == null || id.kind() != JsonMini.JsonValue.Kind.STRING || id.string().isBlank()) {
                continue;
            }
            map.putIfAbsent(
                    id.string(),
                    new ItemHolding(
                            longField(row, "players"),
                            longField(row, "bags"),
                            longField(row, "containers"),
                            longField(row, "holders")));
        }
        return map;
    }

    /**
     * Null when {@code itemFlows} is not a top-level array, including when only {@code
     * itemHoldings} is present. The few-trades gate stays off in that case. An id missing from
     * either array is zero. Holding counts stay null when {@code itemHoldings} is absent.
     */
    static JevAssembly.TradeSignals tradeSignals(String stateJson, JevAssembly.TradeGate gate) {
        if (gate == null) {
            throw new IllegalArgumentException("gate");
        }
        Map<String, ItemFlow> flows = readItemFlows(stateJson);
        if (flows == null) {
            return null;
        }
        Map<String, ItemHolding> holdings = readItemHoldings(stateJson);
        boolean known = holdings != null;
        Map<String, JevAssembly.ItemSignals> byId = new LinkedHashMap<>();
        for (Map.Entry<String, ItemFlow> entry : flows.entrySet()) {
            ItemHolding held = known ? holdings.get(entry.getKey()) : null;
            byId.put(entry.getKey(), toSignals(entry.getValue(), held, known));
        }
        if (known) {
            for (Map.Entry<String, ItemHolding> entry : holdings.entrySet()) {
                byId.putIfAbsent(entry.getKey(), toSignals(ItemFlow.ZERO, entry.getValue(), true));
            }
        }
        return new JevAssembly.TradeSignals(known, byId, gate);
    }

    private static JevAssembly.ItemSignals toSignals(ItemFlow flow, ItemHolding holding, boolean holdingsKnown) {
        Long held = null;
        Long holders = null;
        if (holdingsKnown) {
            ItemHolding row = holding == null ? ItemHolding.ZERO : holding;
            held =
                    SaturatingMath.saturatedAdd(
                            SaturatingMath.saturatedAdd(row.players(), row.bags()),
                            row.containers());
            holders = row.holders();
        }
        return new JevAssembly.ItemSignals(flow.trades(), flow.buyQty(), flow.sellQty(), held, holders);
    }

    private static Map<String, ItemFlow> readItemFlows(String stateJson) {
        JsonMini.JsonValue rows = topLevelArray(stateJson, "itemFlows");
        if (rows == null) {
            return null;
        }
        Map<String, ItemFlow> map = new LinkedHashMap<>();
        for (JsonMini.JsonValue row : rows.array()) {
            if (row.kind() != JsonMini.JsonValue.Kind.OBJECT) {
                continue;
            }
            JsonMini.JsonValue id = row.get("id");
            if (id == null || id.kind() != JsonMini.JsonValue.Kind.STRING || id.string().isBlank()) {
                continue;
            }
            map.putIfAbsent(
                    id.string(),
                    new ItemFlow(
                            longField(row, "buyQty"),
                            longField(row, "sellQty"),
                            longField(row, "buyMinor"),
                            longField(row, "sellMinor"),
                            longField(row, "trades")));
        }
        return map;
    }

    /** The top-level array named {@code key}, or null when it is absent or not an array. */
    private static JsonMini.JsonValue topLevelArray(String stateJson, String key) {
        if (stateJson == null || stateJson.isBlank()) {
            return null;
        }
        JsonMini.JsonValue root;
        try {
            root = JsonMini.parse(stateJson.trim());
        } catch (RuntimeException ex) {
            return null;
        }
        if (root.kind() != JsonMini.JsonValue.Kind.OBJECT) {
            return null;
        }
        JsonMini.JsonValue value = root.get(key);
        if (value == null || value.kind() != JsonMini.JsonValue.Kind.ARRAY) {
            return null;
        }
        return value;
    }

    /** Drop every top-level {@code key}, leaving the rest of the JSON bytes unchanged. */
    static String omitTopLevelKey(String json, String key) {
        String current = json;
        for (int n = 0; n < 8; n++) {
            String next = omitFirstTopLevelKey(current, key);
            if (next.equals(current)) {
                return current;
            }
            current = next;
        }
        throw new IllegalArgumentException("state key");
    }

    private static String omitFirstTopLevelKey(String json, String key) {
        int n = json.length();
        int i = skipWs(json, 0);
        if (i >= n || json.charAt(i) != '{') {
            throw new IllegalArgumentException("state");
        }
        i++;
        List<TopMember> members = new ArrayList<>();
        while (true) {
            i = skipWs(json, i);
            if (i >= n) {
                throw new IllegalArgumentException("state");
            }
            if (json.charAt(i) == '}') {
                break;
            }
            int commaAt = -1;
            if (!members.isEmpty()) {
                if (json.charAt(i) != ',') {
                    throw new IllegalArgumentException("state");
                }
                commaAt = i;
                i = skipWs(json, i + 1);
            }
            if (i >= n || json.charAt(i) != '"') {
                throw new IllegalArgumentException("state");
            }
            int keyAt = i;
            String name = jsonStringAt(json, i);
            i = skipJsonString(json, i);
            i = skipWs(json, i);
            if (i >= n || json.charAt(i) != ':') {
                throw new IllegalArgumentException("state");
            }
            i = skipJsonValue(json, i + 1);
            members.add(new TopMember(commaAt, keyAt, i, name));
        }
        for (int m = 0; m < members.size(); m++) {
            TopMember mem = members.get(m);
            if (!key.equals(mem.name)) {
                continue;
            }
            if (mem.commaAt >= 0) {
                return json.substring(0, mem.commaAt) + json.substring(mem.valueEnd);
            }
            if (m + 1 < members.size()) {
                return json.substring(0, mem.keyAt) + json.substring(members.get(m + 1).commaAt + 1);
            }
            return json.substring(0, mem.keyAt) + json.substring(mem.valueEnd);
        }
        return json;
    }

    private static int skipWs(String s, int i) {
        while (i < s.length()) {
            char ch = s.charAt(i);
            if (ch != ' ' && ch != '\n' && ch != '\r' && ch != '\t') {
                return i;
            }
            i++;
        }
        return i;
    }

    private static int skipJsonValue(String s, int i) {
        i = skipWs(s, i);
        if (i >= s.length()) {
            throw new IllegalArgumentException("value");
        }
        char ch = s.charAt(i);
        if (ch == '"') {
            return skipJsonString(s, i);
        }
        if (ch == '{') {
            return skipContainer(s, i, '{', '}');
        }
        if (ch == '[') {
            return skipContainer(s, i, '[', ']');
        }
        if (ch == 't') {
            return expectLiteral(s, i, "true");
        }
        if (ch == 'f') {
            return expectLiteral(s, i, "false");
        }
        if (ch == 'n') {
            return expectLiteral(s, i, "null");
        }
        if (ch == '-' || (ch >= '0' && ch <= '9')) {
            return skipNumber(s, i);
        }
        throw new IllegalArgumentException("value");
    }

    private static int skipContainer(String s, int i, char open, char close) {
        int depth = 0;
        boolean inString = false;
        boolean escape = false;
        for (; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (inString) {
                if (escape) {
                    escape = false;
                    continue;
                }
                if (ch == '\\') {
                    escape = true;
                    continue;
                }
                if (ch == '"') {
                    inString = false;
                }
                continue;
            }
            if (ch == '"') {
                inString = true;
                continue;
            }
            if (ch == open) {
                depth++;
            } else if (ch == close) {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
        }
        throw new IllegalArgumentException("container");
    }

    private static int expectLiteral(String s, int i, String literal) {
        if (!s.startsWith(literal, i)) {
            throw new IllegalArgumentException("literal");
        }
        return i + literal.length();
    }

    private static int skipNumber(String s, int i) {
        if (s.charAt(i) == '-') {
            i++;
        }
        if (i >= s.length() || s.charAt(i) < '0' || s.charAt(i) > '9') {
            throw new IllegalArgumentException("number");
        }
        while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            i++;
        }
        if (i < s.length() && s.charAt(i) == '.') {
            i++;
            if (i >= s.length() || s.charAt(i) < '0' || s.charAt(i) > '9') {
                throw new IllegalArgumentException("number");
            }
            while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                i++;
            }
        }
        if (i < s.length() && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
            i++;
            if (i < s.length() && (s.charAt(i) == '+' || s.charAt(i) == '-')) {
                i++;
            }
            if (i >= s.length() || s.charAt(i) < '0' || s.charAt(i) > '9') {
                throw new IllegalArgumentException("number");
            }
            while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                i++;
            }
        }
        return i;
    }

    private static int skipJsonString(String s, int i) {
        if (i >= s.length() || s.charAt(i) != '"') {
            throw new IllegalArgumentException("string");
        }
        i++;
        while (i < s.length()) {
            char ch = s.charAt(i++);
            if (ch == '\\') {
                if (i >= s.length()) {
                    throw new IllegalArgumentException("escape");
                }
                char n = s.charAt(i++);
                if (n == 'u') {
                    if (i + 4 > s.length()) {
                        throw new IllegalArgumentException("unicode");
                    }
                    i += 4;
                }
                continue;
            }
            if (ch == '"') {
                return i;
            }
        }
        throw new IllegalArgumentException("string");
    }

    private static String jsonStringAt(String s, int i) {
        if (i >= s.length() || s.charAt(i) != '"') {
            throw new IllegalArgumentException("string");
        }
        StringBuilder sb = new StringBuilder();
        for (int p = i + 1; p < s.length(); ) {
            char ch = s.charAt(p++);
            if (ch == '"') {
                return sb.toString();
            }
            if (ch == '\\') {
                if (p >= s.length()) {
                    throw new IllegalArgumentException("escape");
                }
                char n = s.charAt(p++);
                switch (n) {
                    case '"', '\\', '/' -> sb.append(n);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (p + 4 > s.length()) {
                            throw new IllegalArgumentException("unicode");
                        }
                        sb.append((char) Integer.parseInt(s.substring(p, p + 4), 16));
                        p += 4;
                    }
                    default -> throw new IllegalArgumentException("escape");
                }
            } else {
                sb.append(ch);
            }
        }
        throw new IllegalArgumentException("string");
    }

    private record ItemFlow(long buyQty, long sellQty, long buyMinor, long sellMinor, long trades) {
        static final ItemFlow ZERO = new ItemFlow(0, 0, 0, 0, 0);
    }

    /**
     * One {@code itemHoldings} row. {@code players}, {@code bags}, and {@code containers} are item
     * counts. {@code holders} is how many holders have at least one, of any kind.
     */
    record ItemHolding(long players, long bags, long containers, long holders) {
        static final ItemHolding ZERO = new ItemHolding(0, 0, 0, 0);
    }

    private record TopMember(int commaAt, int keyAt, int valueEnd, String name) {}

    private Eval parseResponse(String json, List<Map.Entry<String, Double>> items) {
        JsonMini.JsonValue root = JsonMini.parse(json);
        JsonMini.JsonValue answersNode = root.get("answers");
        if (answersNode == null || answersNode.kind() != JsonMini.JsonValue.Kind.OBJECT) {
            throw new IllegalArgumentException("answers");
        }
        JsonMini.JsonValue usage = root.get("usage");
        long in = 0;
        long out = 0;
        if (usage != null && usage.kind() == JsonMini.JsonValue.Kind.OBJECT) {
            in = longField(usage, "input_tokens");
            out = longField(usage, "output_tokens");
        }
        Map<String, JsonMini.JsonValue> answers = answersNode.object();
        Map<String, JevAssembly.ScoreAnswer> parsed = new LinkedHashMap<>();
        for (Map.Entry<String, Double> item : items) {
            JsonMini.JsonValue answer = answers.get(item.getKey());
            if (answer == null || answer.kind() != JsonMini.JsonValue.Kind.OBJECT) {
                throw new IllegalArgumentException("missing " + item.getKey());
            }
            JsonMini.JsonValue type = answer.get("type");
            if (type == null || !"score".equals(type.string())) {
                throw new IllegalArgumentException("type " + item.getKey());
            }
            JsonMini.JsonValue score = answer.get("score");
            if (score == null) {
                throw new IllegalArgumentException("score " + item.getKey());
            }
            JsonMini.JsonValue probs = answer.get("probabilities");
            if (probs == null || probs.kind() != JsonMini.JsonValue.Kind.OBJECT) {
                throw new IllegalArgumentException("probabilities " + item.getKey());
            }
            double[] levels = new double[JevAssembly.LEVELS];
            for (int level = 0; level < JevAssembly.LEVELS; level++) {
                JsonMini.JsonValue p = probs.object().get(Integer.toString(level));
                if (p == null) {
                    throw new IllegalArgumentException("level " + level + " " + item.getKey());
                }
                levels[level] = p.number();
            }
            parsed.put(item.getKey(), new JevAssembly.ScoreAnswer(score.number(), levels));
        }
        return new Eval(parsed, in, out);
    }

    private static long longField(JsonMini.JsonValue obj, String key) {
        JsonMini.JsonValue v = obj.get(key);
        if (v == null || v.kind() != JsonMini.JsonValue.Kind.NUMBER) {
            return 0;
        }
        return Math.round(v.number());
    }

    private long retryDelayMs(HttpResponse<String> res) {
        String header = res.headers().firstValue("retry-after").orElse("");
        try {
            long sec = Long.parseLong(header.trim());
            if (sec >= 0 && sec <= 2) {
                return sec * 1000L;
            }
        } catch (NumberFormatException ignored) {
            // default below
        }
        return 1000L;
    }

    private Eval merge(Eval left, Eval right) {
        Map<String, JevAssembly.ScoreAnswer> answers = new LinkedHashMap<>();
        answers.putAll(left.answers);
        for (Map.Entry<String, JevAssembly.ScoreAnswer> e : right.answers.entrySet()) {
            if (answers.containsKey(e.getKey())) {
                throw new IllegalArgumentException("duplicate answer");
            }
            answers.put(e.getKey(), e.getValue());
        }
        return new Eval(
                answers,
                SaturatingMath.saturatedAdd(left.inputTokens, right.inputTokens),
                SaturatingMath.saturatedAdd(left.outputTokens, right.outputTokens));
    }

    private String redact(String message) {
        String out = message == null ? "" : message;
        if (!apiKey.isBlank()) {
            out = out.replace(apiKey, "[redacted]");
        }
        return out.replaceAll("(?i)bearer\\s+\\S+", "Bearer [redacted]");
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static String num(double v) {
        if (Double.isFinite(v) && v == Math.rint(v) && Math.abs(v) < 1e15) {
            return Long.toString((long) v);
        }
        return Double.toString(v);
    }

    private static String trimSlash(String u) {
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        String flat = s.replace('\n', ' ').replace('\r', ' ');
        return flat.length() <= max ? flat : flat.substring(0, max);
    }

    private static final class Unprocessable extends IOException {
        Unprocessable(String message) {
            super(message);
        }
    }

    private record Eval(Map<String, JevAssembly.ScoreAnswer> answers, long inputTokens, long outputTokens) {}
}
