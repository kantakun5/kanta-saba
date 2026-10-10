package dev.fugu.proposal.worker;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;

/** OpenAI-compatible Kimi (Moonshot) chat client. Key never logged. */
final class KimiClient {
    static final String DEFAULT_BASE = "https://api.moonshot.ai/v1";
    static final String DEFAULT_MODEL = "kimi-k2.7-code";

    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final HttpClient http;

    KimiClient(String apiKey, String baseUrl, String model) {
        this.apiKey = Objects.requireNonNull(apiKey);
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE : trimSlash(baseUrl);
        this.model = model == null || model.isBlank() ? DEFAULT_MODEL : model;
        this.http =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(15))
                        .build();
    }

    String model() {
        return model;
    }

    String completeJson(String systemPrompt, String userPrompt) throws IOException, InterruptedException {
        String body =
                "{"
                        + "\"model\":\""
                        + esc(model)
                        + "\","
                        + "\"messages\":["
                        + "{\"role\":\"system\",\"content\":\""
                        + esc(systemPrompt)
                        + "\"},"
                        + "{\"role\":\"user\",\"content\":\""
                        + esc(userPrompt)
                        + "\"}"
                        + "],"
                        + "\"response_format\":{\"type\":\"json_object\"}"
                        + "}";
        HttpRequest req =
                HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/chat/completions"))
                        .timeout(Duration.ofSeconds(90))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + apiKey)
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            throw new IOException("kimi http " + res.statusCode() + " " + truncate(res.body(), 240));
        }
        return extractMessageContent(res.body());
    }

    static String extractMessageContent(String responseJson) {
        int c = responseJson.indexOf("\"content\":\"");
        if (c < 0) {
            // some responses use content after reasoning_content with different spacing
            c = responseJson.lastIndexOf("\"content\":");
            if (c < 0) {
                throw new IllegalArgumentException("no content in kimi response");
            }
            int q = responseJson.indexOf('"', c + "\"content\":".length());
            if (q < 0) {
                throw new IllegalArgumentException("no content string");
            }
            return unescapeJson(readJsonString(responseJson, q));
        }
        int start = c + "\"content\":\"".length();
        return unescapeJson(readJsonString(responseJson, start - 1));
    }

    /** Strip ```json fences if model wrapped them anyway. */
    static String unwrapJson(String content) {
        String s = content.trim();
        if (s.startsWith("```")) {
            int nl = s.indexOf('\n');
            if (nl > 0) {
                s = s.substring(nl + 1);
            }
            int end = s.lastIndexOf("```");
            if (end >= 0) {
                s = s.substring(0, end);
            }
            s = s.trim();
        }
        int obj = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (obj >= 0 && end > obj) {
            return s.substring(obj, end + 1);
        }
        return s;
    }

    private static String readJsonString(String json, int quoteIndex) {
        // quoteIndex points at opening "
        StringBuilder sb = new StringBuilder();
        for (int i = quoteIndex + 1; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (ch == '\\' && i + 1 < json.length()) {
                sb.append('\\').append(json.charAt(i + 1));
                i++;
                continue;
            }
            if (ch == '"') {
                return sb.toString();
            }
            sb.append(ch);
        }
        throw new IllegalArgumentException("unterminated content string");
    }

    private static String unescapeJson(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'u' -> {
                        if (i + 4 < s.length()) {
                            out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                            i += 4;
                        }
                    }
                    default -> out.append(n);
                }
            } else {
                out.append(ch);
            }
        }
        return out.toString();
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private static String trimSlash(String u) {
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
