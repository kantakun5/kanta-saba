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

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final int maxQuestions;
    private final HttpClient http;
    private final AtomicLong lastInputTokens = new AtomicLong();
    private final AtomicLong lastOutputTokens = new AtomicLong();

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

    String requestBody(String stateJson, List<Map.Entry<String, Double>> items) {
        StringBuilder sb = new StringBuilder(512 + stateJson.length());
        sb.append("{\"model\":\"").append(esc(model)).append('"');
        sb.append(",\"state\":").append(stateJson.trim());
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
            sb.append("\"question\":\"By what percent should the shop sell price of `item` change?")
                    .append(" A negative percent is a price cut, a positive percent is a price rise,")
                    .append(" and zero is no change. Use only the anonymous numbers in state.\"");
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
        return new Eval(answers, left.inputTokens + right.inputTokens, left.outputTokens + right.outputTokens);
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
