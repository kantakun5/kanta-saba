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

    public static final int MAX_PARTS = 96;

    public record Result(int status, String body) {}

    public record VoxelPart(
            String shape, double x, double y, double z, double w, double h, double d,
            double r, double rTop, double rx, double ry, double rz, String color, int alpha) {
        public VoxelPart(
                String shape, double x, double y, double z, double w, double h, double d,
                double r, double ry, String color, int alpha) {
            this(shape, x, y, z, w, h, d, r, 0.0, 0.0, ry, 0.0, color, alpha);
        }
    }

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
        VesselPreset hintPreset = VesselPreset.normalize(vesselHint);
        String system = buildPairSystemPrompt();
        String user = "料理名: " + safeText(dishName, "AI料理") + "\n"
                + "combo_hash: " + safeText(comboHash, "") + "\n"
                + "器の希望: " + safeText(vesselHint, "plate") + "\n"
                + "器の仕様: " + hintPreset.promptGeometrySpec();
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
        VesselPreset hintPreset = VesselPreset.normalize(vesselHint);
        String system = buildVoxelSystemPrompt();
        String user = "料理名: " + safeText(dishName, "自作PNG") + "\n"
                + "器の希望: " + safeText(vesselHint, "plate") + "\n"
                + "器の仕様: " + hintPreset.promptGeometrySpec() + "\n"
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

    private static String buildVesselSpecTable() {
        StringBuilder sb = new StringBuilder();
        for (VesselPreset preset : VesselPreset.values()) {
            sb.append("  - ").append(preset.promptGeometrySpec()).append('\n');
        }
        return sb.toString();
    }

    private static String buildGeometryAndSculptPrompt(boolean isVoxelGrid) {
        String countGuide = isVoxelGrid
                ? "- 2Dドット絵の色・輪郭・ブロック感を保ちつつ、平面板にせず box の層構造を軸に要所の段積みボクセル（dome/cone/disc）と前後奥行き（20〜36パーツ、最大" + MAX_PARTS + "）で、1つひとつの具材に塊感のある立体料理として再構成する。\n"
                : "- 24〜42パーツ（最大" + MAX_PARTS + "）を目安に、過度な細分化を避け、1つひとつの具材にマイクラらしい塊感を持たせて重複なく立体的に作り込む。\n";
        return "【器の幾何仕様（全8種・必ず遵守）】\n"
                + buildVesselSpecTable()
                + "【座標系と接地ルール】\n"
                + "- x, z ∈ [-0.55, 0.55]（中央が 0.0, 0.0）、y はパーツ中心座標（底面 = y - halfExtentY、上面 = y + halfExtentY）。\n"
                + "- 全パーツの底面を必ず器の座面 foodFloorY 以上、上面を上限 maxTopY 以下に配置すること（器の底やスープ下に埋めない）。\n"
                + "- 水平配置は器の innerRadius 内側（board は x∈[-0.36,0.36], z∈[-0.21,0.21]）に収める。\n"
                + "【5プリミティブの使い分け（真・Minecraft ボクセル表現）】\n"
                + "- 全プリミティブが Minecraft の直方体ブロック／階段状ボクセル段積みで描画される（disc はドット円ブロック、dome/sphere/cone は 3段ボクセル段積み）。w と d に異なる値を指定すると楕円ブロック造形可能（例: 味玉・ハンバーグ・切身に r:0.08, w:0.16, d:0.08）。\n"
                + "- box: 直方体ブロック (w, h, d) — スポンジ/クリーム層・シャリ土台・板・角切り肉・海苔・パン・メンマ・ポテト・具材の塊等（基本軸）\n"
                + "- disc: ドット円ブロック (r, h) — ピザ生地・ハンバーグ・輪切り具材・グラス内層等\n"
                + "- cone: 3段ボクセル段積み円錐/切頭円錐 (r=底半径, r_top=上端の絶対半径[比率ではない！尖る円錐は 0.0、すぼめる場合は必ず r_top < r。例: r=0.08 に対し r_top=0.03], h) — 苺・山盛り飯・コーン・クリーム絞り等\n"
                + "- dome: 底面平らな3段ボクセル段積みドーム (r, h) — アイス・半熟卵黄・盛り飯・オムライス等\n"
                + "- sphere: 3段ボクセル段積み球/楕円球 (r, h) — トマト・団子・果物・肉団子・味玉等\n"
                + "【回転指定（度数法厳守）】\n"
                + "- rx, ry, rz は必ず度数法（degrees: -180〜180、ラジアン絶対禁止）。基本は 0（水平・垂直にピシッと積む）とし、海苔・ポッキー・飾り等の斜めアクセントのみ Minecraft/Blockbench 基準の ±22.5 や ±45 を中心に使う。\n"
                + "【造形ガイド（4レイヤー構成）】\n"
                + countGuide
                + "1. 土台/ベース: 麺・ご飯・生地・ソース・パフェ内層などを配置。\n"
                + "2. 主役具材: 明暗2〜3色の陰影をつけ、box の層・段差を軸に要所で段積みボクセル（dome/sphere/cone/disc）を組み合わせて立体的に盛る。\n"
                + "3. 副菜・艶ソース: alpha 150〜205 の半透明パーツでタレ・ゼリー・艶・ハイライト薄層を重ねる。\n"
                + "4. 薬味・立て掛けアクセント: 海苔・ウエハース・ネギ・ミント・ピック等を ±22.5 や ±45 の rx/rz で傾斜配置。\n"
                + "【視覚品質ルール（厳守）】\n"
                + "- 空中浮遊・湯気球の禁止: 空中に浮く白い湯気・煙の球（sphere 等）は置かないこと。料理本体・ソース・付け合わせ・薬味のみを造形する。\n"
                + "- 連続シルエット＆コブ突出の禁止: ピザの耳や丸い縁は小玉を離して数珠状に並べず、また斜め box を環状に手組みして角を重ねたりせず、軸平行のベース disc の上に一回り小さく少し高い内側 disc（ソース・チーズ等）を重ねて段差を作ること。薄いプレート同士を同一高さで密集重ねせず明確な Y 段差をつけ、寿司ネタや薄い切身の上面に球を突き出さず扁平な box と緩やかな傾きで自然に包むこと。\n"
                + "- 上端余白ガイド: 背の高い飾り（パフェのスティック等）も含め、全パーツの上端 y+h/2 は上限より 0.04 ほど低め（パフェなら 0.86 以下）に収めると見栄えが良い。\n"
                + "【細部仕上げ（Minecraft ブロック感 × 美味しそうさ）】\n"
                + "- Minecraft ボクセル造形方針: Blockbench 製の高品質マイクラ料理モデルとして、角と面が立つ直方体 box を基本軸（約半分以上）に据え、丸みや盛り上がりが必要な具材（ハンバーグ・ピザ生地・卵黄・苺・ホイップ・輪切り）だけ段積みボクセル（必要に応じ楕円 w!=d）の disc/dome/cone/sphere を組み合わせる。過度な細分化を避け、ひと塊ごとの「マイクラらしいブロック感」を大切にする。\n"
                + "- 薬味・小粒のドットサイズ（0.018〜0.032）: 黒胡椒・ごま・苺の種・刻みネギ・パセリ等は細かすぎる砂粒（0.01 未満）にせず、マイクラのドット粒サイズ（0.018〜0.032 の小 box）で必ず親具材の表面に接するよう配置する（宙に浮かせない）。\n"
                + "- スープ・汁物面のフラット化: ラーメン・鍋・大釜のスープ本体は器の fill_color に任せ、上に多重同心円スープ板を重ねないこと。\n"
                + "- 質感・陰影・艶重ね: 単色ベタ塗りを避け、焼き色・焦げ目・断面層・半透明（alpha: 150〜205）の艶ソースやハイライト薄層を重ねる。\n"
                + "- 器との堂々としたバランス: 料理全体が器の有効内径（innerRadius / board 範囲）の 75〜92% をバランス良く満たすサイズ感に盛る（器に対して小さすぎないようにする）。\n";
    }

    static String buildPairSystemPrompt() {
        return "あなたはMinecraft料理の見た目デザイナーAIです。料理名に合う器と24x24ドット絵アイコン、"
                + "立体感豊かな3Dボクセルパーツを同時に生成してください。\n"
                + buildGeometryAndSculptPrompt(false)
                + "必ず次の厳格なJSONオブジェクト1個のみを出力してください（前置き・Markdown不要）:\n"
                + "{\"vessel\":\"board|plate|ramen|skillet|donabe|cauldron|parfait|none\","
                + "\"vessel_color\":\"#RRGGBB\",\"vessel_rim_color\":\"#RRGGBB\",\"fill_color\":\"#RRGGBB\","
                + "\"palette\":{\"1\":\"#RRGGBB\"},"
                + "\"icon_24\":[\"24 strings of length 24 using '.' or palette keys\"],"
                + "\"parts\":[{\"shape\":\"box|disc|cone|dome|sphere\",\"x\":0.0,\"y\":0.2,\"z\":0.0,"
                + "\"w\":0.4,\"h\":0.1,\"d\":0.4,\"r\":0.2,\"r_top\":0.0,\"rx\":0.0,\"ry\":0.0,\"rz\":0.0,"
                + "\"color\":\"#RRGGBB\",\"alpha\":255}]}";
    }

    static String buildVoxelSystemPrompt() {
        return "あなたはMinecraft料理の3Dボクセル化AIです。PALETTEとGRID（文字ピクセルグリッド）を読み取り、"
                + "2Dドット絵の色・輪郭を忠実に保ちつつ立体料理として再構成した3Dパーツを生成してください。\n"
                + buildGeometryAndSculptPrompt(true)
                + "必ず次の厳格なJSONオブジェクト1個のみを出力してください（前置き・Markdown不要）:\n"
                + "{\"vessel\":\"board|plate|ramen|skillet|donabe|cauldron|parfait|none\","
                + "\"vessel_color\":\"#RRGGBB\",\"vessel_rim_color\":\"#RRGGBB\",\"fill_color\":\"#RRGGBB\","
                + "\"parts\":[{\"shape\":\"box|disc|cone|dome|sphere\",\"x\":0.0,\"y\":0.2,\"z\":0.0,"
                + "\"w\":0.4,\"h\":0.1,\"d\":0.4,\"r\":0.2,\"r_top\":0.0,\"rx\":0.0,\"ry\":0.0,\"rz\":0.0,"
                + "\"color\":\"#RRGGBB\",\"alpha\":255}]}";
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
                if (!(rowObj instanceof String row)) {
                    return Optional.empty();
                }
                String normalized = normalizeIcon24Row(row);
                if (normalized == null) {
                    return Optional.empty();
                }
                for (int i = 0; i < row.length(); i++) {
                    char c = row.charAt(i);
                    if (c != '.' && !palette.containsKey(String.valueOf(c))) {
                        return Optional.empty();
                    }
                }
                icon24.add(normalized);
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

        List<VoxelPart> parts = parseParts(MiniJson.getList(map, "parts"));
        if (parts.isEmpty()) {
            return Optional.empty();
        }
        parts = groundParts(vessel, parts);
        return Optional.of(new GeneratedVisual(
                vessel, vesselColor, rimColor, fillColor, palette, icon24, parts, partsToJson(parts)));
    }

    /**
     * Rescues minor LLM off-by-1..2 column counting in {@code icon_24} rows (lengths 22..26 -> 24)
     * while rejecting anything outside {@code 22..26}.
     */
    private static String normalizeIcon24Row(String row) {
        if (row == null) {
            return null;
        }
        int len = row.length();
        if (len < 22 || len > 26) {
            return null;
        }
        if (len == 24) {
            return row;
        }
        if (len < 24) {
            int pad = 24 - len;
            int left = pad / 2;
            int right = pad - left;
            return ".".repeat(left) + row + ".".repeat(right);
        }
        int startIdx = 0;
        int endIdx = len;
        while (endIdx - startIdx > 24) {
            boolean canLeft = row.charAt(startIdx) == '.';
            boolean canRight = row.charAt(endIdx - 1) == '.';
            if (canLeft && canRight) {
                if ((endIdx - startIdx) % 2 == 1) {
                    endIdx--;
                } else {
                    startIdx++;
                }
            } else if (canRight) {
                endIdx--;
            } else if (canLeft) {
                startIdx++;
            } else {
                break;
            }
        }
        String trimmed = row.substring(startIdx, endIdx);
        if (trimmed.length() > 24) {
            int centerStart = (trimmed.length() - 24) / 2;
            trimmed = trimmed.substring(centerStart, centerStart + 24);
        }
        return trimmed;
    }

    /** Normalizes shape names and aliases into the 5 supported voxel primitives. */
    public static String normalizeShape(String raw) {
        if (raw == null) {
            return "box";
        }
        return switch (raw.strip().toLowerCase(Locale.ROOT)) {
            case "box", "cube", "rect", "slab" -> "box";
            case "disc", "cylinder", "cyl", "disk", "ring" -> "disc";
            case "cone", "taper", "frustum", "pyramid", "spike" -> "cone";
            case "dome", "hemisphere", "mound", "half_sphere", "cap" -> "dome";
            case "sphere", "ball", "ellipsoid", "orb", "egg" -> "sphere";
            default -> "box";
        };
    }

    private static List<VoxelPart> parseParts(List<?> rawParts) {
        List<VoxelPart> parts = new ArrayList<>();
        if (rawParts == null) {
            return parts;
        }
        for (Object partObj : rawParts) {
            if (parts.size() >= MAX_PARTS) {
                break;
            }
            if (!(partObj instanceof Map<?, ?> pm)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> part = (Map<String, Object>) pm;
            String shape = normalizeShape(MiniJson.getString(part, "shape", "box"));
            double x = clampFinite(MiniJson.getDouble(part, "x", 0.0), -0.55, 0.55, 0.0);
            double y = clampFinite(MiniJson.getDouble(part, "y", 0.2), 0.0, 0.95, 0.2);
            double z = clampFinite(MiniJson.getDouble(part, "z", 0.0), -0.55, 0.55, 0.0);
            double w = clampFinite(MiniJson.getDouble(part, "w", 0.4), 0.008, 0.85, 0.4);
            double h = clampFinite(MiniJson.getDouble(part, "h", 0.1), 0.008, 0.85, 0.1);
            double d = clampFinite(MiniJson.getDouble(part, "d", 0.4), 0.008, 0.85, 0.4);
            double defaultR = clampFinite(Math.max(w, d) / 2.0, 0.008, 0.85, 0.2);
            double r = clampFinite(MiniJson.getDouble(part, "r", defaultR), 0.008, 0.85, defaultR);
            double rTop = clampFinite(firstDouble(part, 0.0, "r_top", "rTop"), 0.0, 0.85, 0.0);
            if ("cone".equals(shape) && rTop > r * 1.5) {
                rTop = clampFinite(r * rTop, 0.0, r, 0.0);
            }
            double rx = clampFinite(firstDouble(part, 0.0, "rx", "rxDeg", "rotX"), -360.0, 360.0, 0.0);
            double ry = clampFinite(firstDouble(part, 0.0, "ry", "ryDeg", "rotY"), -360.0, 360.0, 0.0);
            double rz = clampFinite(firstDouble(part, 0.0, "rz", "rzDeg", "rotZ"), -360.0, 360.0, 0.0);
            String color = validColor(part.get("color"), "#FFFFFF");
            int alpha = (int) Math.round(clampFinite(MiniJson.getDouble(part, "alpha", 255.0), 32.0, 255.0, 255.0));
            parts.add(new VoxelPart(shape, x, y, z, w, h, d, r, rTop, rx, ry, rz, color, alpha));
        }
        return parts;
    }

    /** Exact vertical half-extent of {@code p} after {@code R = Ry(ry) * Rz(rz) * Rx(rx)}. */
    public static double partHalfExtentY(VoxelPart p) {
        if (p == null) {
            return 0.0;
        }
        String shape = normalizeShape(p.shape());
        double hx;
        double hy = p.h() / 2.0;
        double hz;
        if ("box".equals(shape)) {
            hx = p.w() / 2.0;
            hz = p.d() / 2.0;
        } else if ("cone".equals(shape)) {
            double maxR = Math.max(p.r(), p.rTop());
            hx = maxR;
            hz = maxR;
        } else {
            hx = p.r();
            hz = p.r();
        }
        if (Math.abs(p.rx()) < 1e-9 && Math.abs(p.rz()) < 1e-9) {
            return hy;
        }
        double rxRad = Math.toRadians(p.rx());
        double rzRad = Math.toRadians(p.rz());
        return Math.abs(Math.sin(rzRad)) * hx
                + Math.abs(Math.cos(rxRad) * Math.cos(rzRad)) * hy
                + Math.abs(Math.sin(rxRad) * Math.cos(rzRad)) * hz;
    }

    /**
     * Shifts and, if needed, compresses a dish's parts so no part sinks below the vessel's
     * {@code foodFloorY} while preserving relative layered structure.
     */
    public static List<VoxelPart> groundParts(VesselPreset vessel, List<VoxelPart> rawParts) {
        if (rawParts == null || rawParts.isEmpty()) {
            return List.of();
        }
        VesselPreset v = vessel == null ? VesselPreset.PLATE : vessel;
        double floorY = v.foodFloorY();
        double ceilingY = v.maxTopY();
        int n = rawParts.size();
        double[] ys = new double[n];
        double[] hs = new double[n];
        double minBottom = Double.POSITIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            VoxelPart p = rawParts.get(i);
            double halfY = partHalfExtentY(p);
            minBottom = Math.min(minBottom, p.y() - halfY);
            ys[i] = p.y();
            hs[i] = p.h();
        }
        double shift;
        if (minBottom < floorY - 0.005) {
            shift = floorY - minBottom;
        } else if (v != VesselPreset.NONE && minBottom > floorY + 0.08) {
            shift = -(minBottom - floorY);
        } else {
            shift = 0.0;
        }
        double maxTop = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            ys[i] += shift;
            double halfY = partHalfExtentY(withYH(rawParts.get(i), ys[i], hs[i]));
            maxTop = Math.max(maxTop, ys[i] + halfY);
        }
        if (maxTop > ceilingY && maxTop > floorY + 0.04) {
            double scale = (ceilingY - floorY) / (maxTop - floorY);
            for (int i = 0; i < n; i++) {
                ys[i] = floorY + (ys[i] - floorY) * scale;
                hs[i] = clampFinite(hs[i] * scale, 0.008, 0.85, hs[i]);
            }
        }
        List<VoxelPart> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            VoxelPart p = rawParts.get(i);
            double halfY = partHalfExtentY(withYH(p, ys[i], hs[i]));
            if (ys[i] - halfY < floorY - 0.005 || ys[i] + halfY <= floorY + 0.005) {
                ys[i] = Math.min(0.95, floorY + halfY);
            }
            ys[i] = clampFinite(ys[i], 0.0, 0.95, floorY);
            out.add(withYH(p, ys[i], hs[i]));
        }
        return List.copyOf(out);
    }

    /** Re-grounds existing voxel JSON ({@code [...]} or {@code {"parts":[...]}}) onto a new vessel. */
    public static Optional<String> regroundVoxelJson(VesselPreset newVessel, String existingVoxelJson) {
        if (existingVoxelJson == null || existingVoxelJson.isBlank()) {
            return Optional.empty();
        }
        try {
            Object parsed = MiniJson.parse(stripFences(existingVoxelJson));
            List<?> rawList;
            if (parsed instanceof List<?> list) {
                rawList = list;
            } else if (parsed instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> obj = (Map<String, Object>) map;
                rawList = MiniJson.getList(obj, "parts");
            } else {
                return Optional.empty();
            }
            List<VoxelPart> parts = parseParts(rawList);
            if (parts.isEmpty()) {
                return Optional.empty();
            }
            List<VoxelPart> grounded = groundParts(newVessel == null ? VesselPreset.PLATE : newVessel, parts);
            return Optional.of(partsToJson(grounded));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    private static VoxelPart withYH(VoxelPart p, double y, double h) {
        return new VoxelPart(
                p.shape(), p.x(), y, p.z(), p.w(), h, p.d(),
                p.r(), p.rTop(), p.rx(), p.ry(), p.rz(), p.color(), p.alpha());
    }

    private static double firstDouble(Map<String, Object> map, double fallback, String... keys) {
        if (map != null) {
            for (String key : keys) {
                if (map.containsKey(key) && map.get(key) != null) {
                    double v = MiniJson.getDouble(map, key, Double.NaN);
                    if (Double.isFinite(v)) {
                        return v;
                    }
                }
            }
        }
        return fallback;
    }

    private static double round4(double v) {
        if (!Double.isFinite(v)) {
            return 0.0;
        }
        double rounded = Math.round(v * 10000.0) / 10000.0;
        return rounded == 0.0 ? 0.0 : rounded;
    }

    public static String partsToJson(List<VoxelPart> parts) {
        List<Object> list = new ArrayList<>();
        if (parts != null) {
            for (VoxelPart p : parts) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("shape", p.shape());
                m.put("x", round4(p.x()));
                m.put("y", round4(p.y()));
                m.put("z", round4(p.z()));
                m.put("w", round4(p.w()));
                m.put("h", round4(p.h()));
                m.put("d", round4(p.d()));
                m.put("r", round4(p.r()));
                if ("cone".equals(p.shape()) && p.rTop() > 0.0) {
                    m.put("r_top", round4(p.rTop()));
                }
                if (Math.abs(p.rx()) > 1e-6) {
                    m.put("rx", round4(p.rx()));
                }
                m.put("ry", round4(p.ry()));
                if (Math.abs(p.rz()) > 1e-6) {
                    m.put("rz", round4(p.rz()));
                }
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
