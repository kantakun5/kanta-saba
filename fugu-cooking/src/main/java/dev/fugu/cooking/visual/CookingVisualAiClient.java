package dev.fugu.cooking.visual;

import dev.fugu.cooking.companion.MiniJson;
import dev.fugu.cooking.core.CookingConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * B-240 visual AI client: local OpenAI-compatible {@code /chat/completions} pair generation
 * (24x24 icon + 3D voxel parts) and PNG-grid voxelisation. Strict response validation with
 * clamping; user-image grids are never sent to a non-loopback endpoint unless explicitly allowed.
 */
public final class CookingVisualAiClient implements AutoCloseable {
    public interface Transport {
        Result post(String url, String bearer, String body, Duration timeout) throws IOException, InterruptedException;
    }

    public record Result(int status, String body) {}

    public record VoxelPart(
            String shape, double x, double y, double z, double w, double h, double d, double r,
            double ry, String color, int alpha) {}

    public record GeneratedVisual(
            VesselPreset vessel,
            String vesselColor,
            String vesselRimColor,
            String fillColor,
            Map<String, String> palette,
            List<String> icon24,
            List<VoxelPart> parts,
            String voxelJson) {
        public GeneratedVisual {
            vessel = vessel == null ? VesselPreset.PLATE : vessel;
            vesselColor = vesselColor == null ? "" : vesselColor;
            vesselRimColor = vesselRimColor == null ? "" : vesselRimColor;
            fillColor = fillColor == null ? "" : fillColor;
            palette = palette == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(palette));
            icon24 = icon24 == null ? List.of() : List.copyOf(icon24);
            parts = parts == null ? List.of() : List.copyOf(parts);
            voxelJson = voxelJson == null ? "" : voxelJson;
        }
    }

    private record Endpoint(String baseUrl, String model, String apiKeyFile, String apiKeyEnv) {}

    private final CookingConfig config;
    private final Path dataFolder;
    private final Logger logger;
    private final Transport transport;
    private final HttpClient http;
    private final Function<String, String> envLookup;
    private final ExecutorService asyncExecutor;

    public CookingVisualAiClient(CookingConfig config, Path dataFolder, Logger logger) {
        this(config, dataFolder, logger, null, null, System::getenv);
    }

    public CookingVisualAiClient(
            CookingConfig config, Path dataFolder, Logger logger, Transport customTransport, HttpClient customHttp) {
        this(config, dataFolder, logger, customTransport, customHttp, System::getenv);
    }

    public CookingVisualAiClient(
            CookingConfig config, Path dataFolder, Logger logger, Transport customTransport,
            HttpClient customHttp, Function<String, String> envLookup) {
        this.config = config == null ? CookingConfig.defaults() : config;
        this.dataFolder = dataFolder;
        this.logger = logger;
        this.envLookup = envLookup == null ? System::getenv : envLookup;
        this.asyncExecutor = Executors.newFixedThreadPool(4, runnable -> {
            Thread t = new Thread(runnable, "fugu-cooking-visual-ai");
            t.setDaemon(true);
            return t;
        });
        if (customTransport != null) {
            this.transport = customTransport;
            this.http = customHttp;
        } else {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            this.http = client;
            this.transport = (url, bearer, body, timeout) -> {
                HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                        .timeout(timeout)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
                if (bearer != null && !bearer.isBlank()) {
                    builder.header("Authorization", "Bearer " + bearer.strip());
                }
                HttpResponse<InputStream> response =
                        client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                String responseBody;
                try (InputStream in = response.body()) {
                    responseBody = readCappedUtf8(in, 262_144);
                }
                return new Result(response.statusCode(), responseBody);
            };
        }
    }

    /** Pair generation for an AI dish ({@code ai:<hash>}); used by the studio generate action. */
    public CompletableFuture<Optional<GeneratedVisual>> generateAiVisualAsync(
            String dishName, String comboHash, String vesselHint) {
        return CompletableFuture.supplyAsync(() -> generateAiVisualSync(dishName, comboHash, vesselHint), asyncExecutor);
    }

    /**
     * Synchronous pair generation: blocking HTTP runs on the caller's thread
     * (the visual service's dedicated executor), never on ForkJoinPool.commonPool.
     */
    public Optional<GeneratedVisual> generateAiVisualSync(
            String dishName, String comboHash, String vesselHint) {
        String system = buildPairSystemPrompt();
        String user = "料理名: " + safeText(dishName, "AI料理") + "\n"
                + "combo_hash: " + safeText(comboHash, "") + "\n"
                + "器の希望: " + safeText(vesselHint, "plate");
        return callSync(system, user, false, true);
    }

    /**
     * Voxelises a user PNG via its palette/grid text. When {@code userImageGrid} is true and
     * external transmission is not allowed, non-loopback endpoints are skipped entirely.
     */
    public CompletableFuture<Optional<GeneratedVisual>> voxelizeGridAsync(
            CustomPngProcessor.PaletteCharGrid grid, String dishName, String vesselHint) {
        return CompletableFuture.supplyAsync(() -> voxelizeGridSync(grid, dishName, vesselHint), asyncExecutor);
    }

    /** Synchronous voxelisation on the caller's thread (see {@link #generateAiVisualSync}). */
    public Optional<GeneratedVisual> voxelizeGridSync(
            CustomPngProcessor.PaletteCharGrid grid, String dishName, String vesselHint) {
        if (grid == null) {
            return Optional.empty();
        }
        String system = buildVoxelSystemPrompt();
        String user = "料理名: " + safeText(dishName, "自作PNG") + "\n"
                + "器の希望: " + safeText(vesselHint, "plate") + "\n"
                + grid.toPromptText();
        return callSync(system, user, true, false);
    }

    private Optional<GeneratedVisual> callSync(
            String system, String user, boolean userImageGrid, boolean requireIcon) {
        if (!config.visualEnabled()) {
            return Optional.empty();
        }
        try {
            Optional<GeneratedVisual> primary = tryEndpoint(primaryEndpoint(), system, user, requireIcon, userImageGrid);
            if (primary.isPresent()) {
                return primary;
            }
            Endpoint fallback = fallbackEndpoint();
            if (fallback != null) {
                return tryEndpoint(fallback, system, user, requireIcon, userImageGrid);
            }
            return Optional.empty();
        } catch (RuntimeException ex) {
            logInfo("cooking visual ai failed: " + ex.getMessage());
            return Optional.empty();
        }
    }

    private Optional<GeneratedVisual> tryEndpoint(
            Endpoint endpoint, String system, String user, boolean requireIcon, boolean userImageGrid) {
        if (endpoint == null || endpoint.baseUrl() == null || endpoint.baseUrl().isBlank()) {
            return Optional.empty();
        }
        if (userImageGrid && !config.visualAllowExternalUserImageGrid()
                && !isLoopbackUrl(endpoint.baseUrl())) {
            logInfo("cooking visual ai: external user-image grid transmission refused");
            return Optional.empty();
        }
        String body = buildRequestJson(endpoint.model(), system, user);
        String url = completionsUrl(endpoint.baseUrl());
        String key = resolveApiKey(endpoint.apiKeyFile(), endpoint.apiKeyEnv()).orElse("");
        Result result;
        try {
            result = transport.post(url, key, body, Duration.ofSeconds(Math.max(2, config.visualTimeoutSeconds())));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception ex) {
            logInfo("cooking visual ai endpoint io failed");
            return Optional.empty();
        }
        if (result == null || result.status() < 200 || result.status() >= 300) {
            logInfo("cooking visual ai endpoint status=" + (result == null ? -1 : result.status()));
            return Optional.empty();
        }
        String content = extractMessageContent(result.body());
        return parseVisualJson(content, requireIcon);
    }

    private Endpoint primaryEndpoint() {
        return new Endpoint(
                config.visualBaseUrl(), config.visualModel(), config.visualApiKeyFile(), config.visualApiKeyEnv());
    }

    private Endpoint fallbackEndpoint() {
        String base = config.visualFallbackBaseUrl();
        if (base == null || base.isBlank()) {
            return null;
        }
        String model = config.visualFallbackModel() == null || config.visualFallbackModel().isBlank()
                ? config.visualModel() : config.visualFallbackModel();
        return new Endpoint(base, model, config.visualFallbackApiKeyFile(), config.visualFallbackApiKeyEnv());
    }

    Optional<String> resolveApiKey(String keyFile, String keyEnv) {
        Optional<String> fromFile = readKeyFile(keyFile);
        if (fromFile.isPresent()) {
            return fromFile;
        }
        if (keyFile == null || keyFile.isBlank()) {
            // fall through to env even when no file is configured
        }
        String envName = keyEnv == null ? "" : keyEnv.strip();
        if (envName.isEmpty()) {
            return Optional.empty();
        }
        String value = envLookup.apply(envName);
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(value.strip());
    }

    private Optional<String> readKeyFile(String keyFile) {
        if (keyFile == null || keyFile.isBlank()) {
            return Optional.empty();
        }
        Path p = Path.of(keyFile.strip());
        Path resolved = p.isAbsolute() || dataFolder == null ? p.normalize() : dataFolder.resolve(p).normalize();
        if (!Files.isRegularFile(resolved)) {
            return Optional.empty();
        }
        try {
            String text = Files.readString(resolved, StandardCharsets.UTF_8).strip();
            return text.isEmpty() ? Optional.empty() : Optional.of(text.split("\\R")[0].strip());
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    static String completionsUrl(String baseUrl) {
        String root = baseUrl == null || baseUrl.isBlank() ? "http://127.0.0.1:28895/v1" : baseUrl.strip();
        while (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        if (root.endsWith("/chat/completions")) {
            return root;
        }
        return root + "/chat/completions";
    }

    public static boolean isLoopbackUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(baseUrl.strip());
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
                return false;
            }
            String host = uri.getHost();
            if (host == null) {
                host = hostFromAuthority(uri.getAuthority());
            }
            if (host == null) {
                return false;
            }
            String h = host.strip().toLowerCase(Locale.ROOT);
            if (h.startsWith("[") && h.endsWith("]") && h.length() > 2) {
                h = h.substring(1, h.length() - 1);
            }
            return h.equals("localhost")
                    || h.equals("::1")
                    || h.equals("0:0:0:0:0:0:0:1")
                    || isLoopbackIpv4(h);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static String hostFromAuthority(String authority) {
        if (authority == null || authority.isBlank()) {
            return null;
        }
        String a = authority.strip();
        int at = a.lastIndexOf('@');
        if (at >= 0) {
            a = a.substring(at + 1);
        }
        if (a.startsWith("[")) {
            int close = a.indexOf(']');
            return close > 0 ? a.substring(1, close) : null;
        }
        int colon = a.indexOf(':');
        return colon >= 0 ? a.substring(0, colon) : a;
    }

    private static boolean isLoopbackIpv4(String host) {
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4 || !parts[0].equals("127")) {
            return false;
        }
        for (int i = 1; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) {
                return false;
            }
            int value = 0;
            for (int j = 0; j < p.length(); j++) {
                char c = p.charAt(j);
                if (c < '0' || c > '9') {
                    return false;
                }
                value = value * 10 + (c - '0');
            }
            if (value > 255) {
                return false;
            }
        }
        return true;
    }

    String buildRequestJson(String model, String system, String user) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"model\":").append(MiniJson.escape(model == null ? "" : model.strip())).append(',');
        int tokens = config.visualMaxCompletionTokens();
        if (tokens > 0) {
            sb.append("\"max_completion_tokens\":").append(Math.min(32768, tokens)).append(',');
        }
        String effort = config.visualReasoningEffort() == null ? "" : config.visualReasoningEffort().strip();
        if (!effort.isEmpty()) {
            sb.append("\"reasoning_effort\":").append(MiniJson.escape(effort)).append(',');
        }
        sb.append("\"messages\":[")
                .append("{\"role\":\"system\",\"content\":").append(MiniJson.escape(system)).append("},")
                .append("{\"role\":\"user\",\"content\":").append(MiniJson.escape(user)).append("}")
                .append("]}");
        return sb.toString();
    }

    static String buildPairSystemPrompt() {
        return "あなたはMinecraft料理の見た目デザイナーAIです。料理名に合う器と24x24ドット絵アイコン、"
                + "3Dボクセルパーツを同時に生成してください。\n"
                + "必ず次の厳格なJSONオブジェクト1個のみを出力してください（前置き・Markdown不要）:\n"
                + "{\"vessel\":\"board|plate|ramen|skillet|donabe|cauldron|parfait|none\","
                + "\"vessel_color\":\"#RRGGBB\",\"vessel_rim_color\":\"#RRGGBB\",\"fill_color\":\"#RRGGBB\","
                + "\"palette\":{\"1\":\"#RRGGBB\"},"
                + "\"icon_24\":[\"24 strings of length 24 using '.' or palette keys\"],"
                + "\"parts\":[{\"shape\":\"box|disc\",\"x\":0.0,\"y\":0.2,\"z\":0.0,"
                + "\"w\":0.4,\"h\":0.1,\"d\":0.4,\"r\":0.2,\"ry\":0.0,\"color\":\"#RRGGBB\",\"alpha\":255}]}";
    }

    static String buildVoxelSystemPrompt() {
        return "あなたはMinecraft料理の3Dボクセル化AIです。PALETTEとGRID（文字ピクセルグリッド）を読み取り、"
                + "ドット絵の色・輪郭を忠実に再現する3Dパーツを生成してください。\n"
                + "必ず次の厳格なJSONオブジェクト1個のみを出力してください（前置き・Markdown不要）:\n"
                + "{\"vessel\":\"board|plate|ramen|skillet|donabe|cauldron|parfait|none\","
                + "\"vessel_color\":\"#RRGGBB\",\"vessel_rim_color\":\"#RRGGBB\",\"fill_color\":\"#RRGGBB\","
                + "\"parts\":[{\"shape\":\"box|disc\",\"x\":0.0,\"y\":0.2,\"z\":0.0,"
                + "\"w\":0.4,\"h\":0.1,\"d\":0.4,\"r\":0.2,\"ry\":0.0,\"color\":\"#RRGGBB\",\"alpha\":255}]}";
    }

    /** Strict parse + validation; clamps every numeric field into the design ranges. */
    public static Optional<GeneratedVisual> parseVisualJson(String rawContent, boolean requireIcon) {
        if (rawContent == null || rawContent.isBlank()) {
            return Optional.empty();
        }
        String cleaned = stripFences(rawContent);
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return Optional.empty();
        }
        Map<String, Object> map;
        try {
            map = MiniJson.parseObject(cleaned.substring(start, end + 1));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        VesselPreset vessel = VesselPreset.normalize(
                map.get("vessel") instanceof String s ? s : "");
        String vesselColor = validColor(map.get("vessel_color"), vessel.defaultVesselColor());
        String rimColor = validColor(map.get("vessel_rim_color"), vessel.defaultRimColor());
        String fillColor = validColor(map.get("fill_color"), vessel.defaultFillColor());

        Map<String, String> palette = new LinkedHashMap<>();
        if (map.get("palette") instanceof Map<?, ?> pm) {
            for (Map.Entry<?, ?> e : pm.entrySet()) {
                if (e.getValue() instanceof String hex && CustomPngProcessor.parseHexColor(hex) != null) {
                    palette.put(String.valueOf(e.getKey()), hex.strip());
                }
            }
        }

        List<String> icon24 = new ArrayList<>();
        if (requireIcon) {
            List<Object> rows = MiniJson.getList(map, "icon_24");
            if (rows.size() != 24) {
                return Optional.empty();
            }
            for (Object rowObj : rows) {
                if (!(rowObj instanceof String row) || row.length() != 24) {
                    return Optional.empty();
                }
                for (int i = 0; i < row.length(); i++) {
                    char c = row.charAt(i);
                    if (c != '.' && !palette.containsKey(String.valueOf(c))) {
                        return Optional.empty();
                    }
                }
                icon24.add(row);
            }
            int visiblePixels = 0;
            for (String row : icon24) {
                for (int i = 0; i < row.length(); i++) {
                    char c = row.charAt(i);
                    if (c == '.') {
                        continue;
                    }
                    Integer argb = CustomPngProcessor.parseHexColor(palette.get(String.valueOf(c)));
                    if (argb != null && (argb >>> 24) >= CustomPngProcessor.ALPHA_VISIBLE) {
                        visiblePixels++;
                    }
                }
            }
            if (visiblePixels < 16) {
                return Optional.empty();
            }
        }

        List<VoxelPart> parts = new ArrayList<>();
        for (Object partObj : MiniJson.getList(map, "parts")) {
            if (parts.size() >= 32) {
                break;
            }
            if (!(partObj instanceof Map<?, ?> pm)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> part = (Map<String, Object>) pm;
            String shape = MiniJson.getString(part, "shape", "box").strip().toLowerCase(Locale.ROOT);
            if (!shape.equals("box") && !shape.equals("disc")) {
                shape = "box";
            }
            double x = clampFinite(MiniJson.getDouble(part, "x", 0.0), -0.55, 0.55, 0.0);
            double y = clampFinite(MiniJson.getDouble(part, "y", 0.2), 0.0, 0.95, 0.2);
            double z = clampFinite(MiniJson.getDouble(part, "z", 0.0), -0.55, 0.55, 0.0);
            double w = clampFinite(MiniJson.getDouble(part, "w", 0.4), 0.02, 0.85, 0.4);
            double h = clampFinite(MiniJson.getDouble(part, "h", 0.1), 0.02, 0.85, 0.1);
            double d = clampFinite(MiniJson.getDouble(part, "d", 0.4), 0.02, 0.85, 0.4);
            double r = clampFinite(MiniJson.getDouble(part, "r", 0.2), 0.02, 0.85, 0.2);
            double ry = clampFinite(MiniJson.getDouble(part, "ry", 0.0), -360.0, 360.0, 0.0);
            if (!Double.isFinite(ry)) {
                ry = 0.0;
            }
            String color = validColor(part.get("color"), "#FFFFFF");
            int alpha = (int) Math.round(clampFinite(MiniJson.getDouble(part, "alpha", 255.0), 32.0, 255.0, 255.0));
            parts.add(new VoxelPart(shape, x, y, z, w, h, d, r, ry, color, alpha));
        }
        if (parts.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new GeneratedVisual(
                vessel, vesselColor, rimColor, fillColor, palette, icon24, parts, partsToJson(parts)));
    }

    public static String partsToJson(List<VoxelPart> parts) {
        List<Object> list = new ArrayList<>();
        if (parts != null) {
            for (VoxelPart p : parts) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("shape", p.shape());
                m.put("x", p.x());
                m.put("y", p.y());
                m.put("z", p.z());
                m.put("w", p.w());
                m.put("h", p.h());
                m.put("d", p.d());
                m.put("r", p.r());
                m.put("ry", p.ry());
                m.put("color", p.color());
                m.put("alpha", p.alpha());
                list.add(m);
            }
        }
        return MiniJson.stringify(list);
    }

    private static String validColor(Object v, String fallback) {
        if (v instanceof String s && CustomPngProcessor.parseHexColor(s) != null) {
            return s.strip();
        }
        return fallback == null ? "" : fallback;
    }

    private static double clampFinite(double value, double min, double max, double fallback) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    static String extractMessageContent(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> root = MiniJson.parseObject(responseBody);
            List<Object> choices = MiniJson.getList(root, "choices");
            if (choices.isEmpty() || !(choices.get(0) instanceof Map)) {
                return null;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> first = (Map<String, Object>) choices.get(0);
            Map<String, Object> message = MiniJson.getObject(first, "message");
            return message.get("content") instanceof String s ? s : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String stripFences(String text) {
        String value = text == null ? "" : text.trim();
        if (!value.startsWith("```")) {
            return value;
        }
        int newline = value.indexOf('\n');
        if (newline >= 0) {
            value = value.substring(newline + 1);
        }
        int closing = value.lastIndexOf("```");
        if (closing >= 0) {
            value = value.substring(0, closing);
        }
        return value.trim();
    }

    private static String safeText(String raw, String fallback) {
        String s = raw == null ? "" : raw.strip().replaceAll("[\\r\\n]+", " ");
        return s.isEmpty() ? fallback : s;
    }

    private static String readCappedUtf8(InputStream in, int maxChars) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (total + n > maxChars * 4) {
                baos.write(buf, 0, Math.max(0, maxChars * 4 - total));
                break;
            }
            baos.write(buf, 0, n);
            total += n;
        }
        String text = baos.toString(StandardCharsets.UTF_8);
        return text.length() > maxChars ? text.substring(0, maxChars) : text;
    }

    private void logInfo(String message) {
        if (logger != null) {
            logger.info(message);
        }
    }

    @Override
    public void close() {
        asyncExecutor.shutdownNow();
        if (http != null) {
            http.close();
        }
    }
}
