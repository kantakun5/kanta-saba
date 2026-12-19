package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockGenEffort;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.CustomModelAst;
import dev.fugu.contracts.blocks.ModelItemHint;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Loopback-only AI bridge client ({@code <fixedBase>/chat/completions}).
 * Redirects are never followed (3xx fails closed), the destination URI is fixed at
 * construction, and neither the shared secret, player key, auth headers nor any
 * file path is ever sent downstream. Only the model-shaping prompt is forwarded.
 */
public final class AgLocalChatClient implements BlockAstGenerator {
    public static final int MAX_AI_RESPONSE_BYTES = 256 * 1024;

    private final URI chatCompletionsUrl;
    private final String model;
    private final HttpClient client;
    /** Explicit fixed timeout from the Duration test-hook constructors, or null when unset. */
    private final Duration fixedRequestTimeout;
    private final BlockGenEffort defaultEffort;
    private final boolean heliumAutoModel;
    private final LongSupplier nanoClock;
    private final List<ModelItemHint> defaultItemCatalog;

    public AgLocalChatClient(URI aiBaseUrl, String model) {
        this(aiBaseUrl, model, defaultClient(), null, System::nanoTime, null);
    }

    public AgLocalChatClient(URI aiBaseUrl, String model, HttpClient client, Duration requestTimeout) {
        this(aiBaseUrl, model, client, requestTimeout, System::nanoTime);
    }

    AgLocalChatClient(URI aiBaseUrl, String model, HttpClient client, Duration requestTimeout,
                      LongSupplier nanoClock) {
        // Backwards-compatible test hook: a null Duration keeps the legacy 60s fixed timeout.
        this(aiBaseUrl, model, client, requestTimeout == null ? Duration.ofSeconds(60) : requestTimeout,
                nanoClock, null);
    }

    AgLocalChatClient(URI aiBaseUrl, String model, HttpClient client, Duration fixedRequestTimeout,
                      LongSupplier nanoClock, BlockGenEffort defaultEffort) {
        this(aiBaseUrl, model, client, fixedRequestTimeout, nanoClock, defaultEffort, List.of());
    }

    AgLocalChatClient(URI aiBaseUrl, String model, HttpClient client, Duration fixedRequestTimeout,
                      LongSupplier nanoClock, BlockGenEffort defaultEffort,
                      List<ModelItemHint> defaultItemCatalog) {
        URI base = WorkerConfig.validateAiBaseUrl(aiBaseUrl);
        this.chatCompletionsUrl = URI.create(base.toString() + "/chat/completions");
        if (model == null || model.isBlank()) throw new IllegalArgumentException("ai model invalid");
        this.model = model;
        this.client = Objects.requireNonNull(client, "client");
        if (this.client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("ai http client must not follow redirects");
        }
        if (fixedRequestTimeout != null && (fixedRequestTimeout.isZero() || fixedRequestTimeout.isNegative())) {
            throw new IllegalArgumentException("ai request timeout must be positive");
        }
        this.fixedRequestTimeout = fixedRequestTimeout;
        this.defaultEffort = normalizeDefaultEffort(model, defaultEffort);
        this.heliumAutoModel = BlockGenEffort.inferFromModel(model) != null;
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        this.defaultItemCatalog = normalizeItemCatalog(defaultItemCatalog);
    }

    public AgLocalChatClient(WorkerConfig config) {
        this(config.aiBaseUrl(), config.aiModel(), defaultClient(), null, System::nanoTime,
                config.aiEffort(), config.itemCatalog());
    }

    private static List<ModelItemHint> normalizeItemCatalog(List<ModelItemHint> catalog) {
        if (catalog == null) {
            return List.of();
        }
        if (catalog.size() > CustomBlockContract.MAX_MODEL_CATALOG_ITEMS) {
            throw new IllegalArgumentException("item catalog is invalid");
        }
        Set<String> ids = new HashSet<>();
        for (ModelItemHint hint : catalog) {
            if (hint == null || !ids.add(hint.id())) {
                throw new IllegalArgumentException("item catalog is invalid");
            }
        }
        return List.copyOf(catalog);
    }

    List<ModelItemHint> defaultItemCatalog() {
        return defaultItemCatalog;
    }

    /**
     * Effective catalog: a non-empty request catalog wins; otherwise the CLI default applies.
     */
    List<ModelItemHint> effectiveItemCatalog(List<ModelItemHint> requestCatalog) {
        return requestCatalog != null && !requestCatalog.isEmpty() ? requestCatalog : defaultItemCatalog;
    }

    private static BlockGenEffort normalizeDefaultEffort(String model, BlockGenEffort explicit) {
        if (explicit != null) return explicit;
        BlockGenEffort inferred = BlockGenEffort.inferFromModel(model);
        return inferred != null ? inferred : BlockGenEffort.MEDIUM;
    }

    BlockGenEffort defaultEffort() {
        return defaultEffort;
    }

    BlockGenEffort effectiveEffort(BlockGenEffort requestEffort) {
        return requestEffort != null ? requestEffort : defaultEffort;
    }

    /**
     * Payload model for a request: a configured helium model ({@code gemini-helium-<effort>})
     * auto-switches to the effective effort's model; any other configured model stays fixed.
     */
    String modelFor(BlockGenEffort requestEffort) {
        return heliumAutoModel ? effectiveEffort(requestEffort).modelId() : model;
    }

    /**
     * Total AI budget (retry-inclusive) for a request: an explicit request effort always
     * wins; otherwise the fixed Duration override (test hooks) applies when present,
     * else the default effort's profile budget.
     */
    Duration budgetFor(BlockGenEffort requestEffort) {
        if (requestEffort != null) {
            return Duration.ofMillis(requestEffort.aiBudgetMs());
        }
        if (fixedRequestTimeout != null) {
            return fixedRequestTimeout;
        }
        return Duration.ofMillis(defaultEffort.aiBudgetMs());
    }

    static HttpClient defaultClient() {
        return HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public URI chatCompletionsUrl() { return chatCompletionsUrl; }
    public String model() { return model; }

    @Override
    public CustomModelAst generate(BlockGenDtos.GenerateRequest request) {
        return callAi(buildGeneratePrompt(request), request.resolution(), request.effort(),
                effectiveItemCatalog(request.itemCatalog()));
    }

    String buildGeneratePrompt(BlockGenDtos.GenerateRequest request) {
        return """
                ONE CustomModelAst JSON only (no prose/markdown),arbitrary mesh.
                Resolution edge: %d
                Keys: astVersion,footprint{widthCells,depthCells},resolution,materials,vertices,polygons,effects. astVersion=1; resolution="%s".
                Footprint (4x2->widthCells=4,depthCells=2),each 1..16.
                Ints;1cell=16units;origin=min corner;+X width,+Z depth,+Y up;x 0..widthCells*16,y 0..128,z 0..depthCells*16.
                Limits: vertices 3..1024,polygons 1..2048,materials 1..32,tex ops/mat 0..32,metallic/roughness 0..255,effects 0..64.vertices=[[x,y,z]...],reuse indices.
                polygons=[{"vertices":[i,j,k]or[i,j,k,l],"material":"<mat id>"}];3/4 distinct in-range,non-degenerate.
                materials: id,colorRgb required;metallic(default 0),roughness(default 128),texture(default []),emissive(default 0);emissive 0..255;itemId optional,catalog only;id [a-z][a-z0-9_]{0,15} unique;colorRgb 0..16777215.
                Texture ops listed only (unknown keys rejected),ints,0..edge-1,0..16777215:
                FILL:kind,colorRgb RECT:kind,x0,y0,x1,y1,colorRgb LINE:kind,x0,y0,x1,y1,colorRgb,thickness(optional,default 1) CHECKER:kind,x0,y0,x1,y1,cellSize,colorRgb,color2Rgb NOISE:kind,x0,y0,x1,y1,seed,colorRgb BORDER:kind,x0,y0,x1,y1,thickness,colorRgb GRADIENT:kind,x0,y0,x1,y1,colorRgb,color2Rgb PIXEL:kind,x0,y0,colorRgb
                Effects max64,listed keys only,ints,same coords:
                BLINK:kind,materials,periodTicks,dutyPercent,phaseTicks(optional,default 0) materials=[ids] 1..32 unique,periodTicks 2..200,dutyPercent 1..99,phaseTicks 0..periodTicks-1;LED blink(emissive>0).
                GLOW:kind,x,y,z,colorRgb,radius colorRgb 0..16777215,radius 1..64.
                PARTICLE:kind,x,y,z,particleId,count,spread,periodTicks particleId minecraft:flame,minecraft:crit,minecraft:happy_villager,minecraft:heart,minecraft:glow,minecraft:dust,minecraft:smoke,minecraft:note,minecraft:end_rod;count 1..32,spread 0..32,periodTicks 2..200.
                Unknown keys forbidden everywhere; JSON only.
                %s
                Furniture: parts,not one block;symmetric/stable,base y=0. Desk top 1-2 units thick at 12-16 units high,legs 2-3 units square or side panels,opt drawers/crossbeam/trim. 3-5 materials(top/leg/panel/accent),40-160 polygons,reuse vertices.
                Dimensions strict:e.g.2x2x6=footprint2x2,height<=96units(=6cells);never exceed(cap128units);fill x/z(e.g.0..32),centred(e.g.x=16,z=16).
                Quality: simple shapes 40-160 polygons;complex shapes target 150-400 polygons:layered tiers,branches,trunk,spiral LED strands,ornaments,star,gifts at base,varied materials/effects. Tree:4-5 overlapping tiers (conical frustums/pyramids,8-12 segments/tier,wider below);avoid thin spike. LED:small quads on thin spiral strand,few per colour,total ~60 max,no tiny-box mass. Gifts:4-6 at base,varied,ribbon.
                Texture/light: large areas FILL or gentle GRADIENT+few PIXEL/RECT;never NOISE/CHECKER on large areas/foliage. Star:emissive 255,one main GLOW radius 14-22 (optional inner radius 8-10);no extra GLOW mid/whole-tree. Avoid emissive>200 except star;LED emissive+BLINK. Ornaments dia 2-4units outer foliage,catalog colour,emissive 60-140,never buried. Particles modest near star.
                Physical hints: renderLayer=%s lightLevel=%d redstoneConductive=%s toolKind=%s hardnessTier=%s blastTier=%s pistonPolicy=%s
                Player prompt: %s
                """.formatted(
                request.resolution().edge(),
                request.resolution().name(),
                catalogSection(effectiveItemCatalog(request.itemCatalog())),
                request.physics().renderLayer(), request.physics().lightLevel(),
                request.physics().redstoneConductive(), request.physics().toolKind(),
                request.physics().hardnessTier(), request.physics().blastTier(), request.physics().pistonPolicy(),
                request.prompt());
    }

    private static String catalogSection(List<ModelItemHint> catalog) {
        if (catalog == null || catalog.isEmpty()) {
            return "Item catalog: none. Omit material itemId everywhere; never invent item ids.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Item catalog (server-limited items; only these ids may be used as material itemId):");
        for (ModelItemHint hint : catalog) {
            sb.append("\n- \"").append(hint.id()).append("\" | \"").append(escapeCatalogName(hint.name())).append("\" | #")
                    .append(String.format(Locale.ROOT, "%06X", hint.colorRgb()))
                    .append(" (colorRgb=").append(hint.colorRgb()).append(')');
        }
        sb.append("\nUse itemId only on materials representing listed ornaments: set material itemId to a catalog id and colorRgb close to its colour; omit itemId otherwise. itemId values outside this catalog are forbidden.");
        return sb.toString();
    }

    /**
     * Escapes only backslash and double-quote so a catalog name cannot close its
     * quoted field early; names without those characters render unchanged.
     * (Control characters, including newlines, are already rejected by ModelItemHint,
     * and ids are restricted to a safe charset by contract, so neither needs escaping.)
     */
    private static String escapeCatalogName(String name) {
        if (name == null) {
            return "";
        }
        return name.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    @Override
    public CustomModelAst generateForEdit(BlockGenDtos.EditRequest request) {
        return callAi(buildEditPrompt(request), request.resolution(), request.effort(),
                effectiveItemCatalog(request.itemCatalog()));
    }

    String buildEditPrompt(BlockGenDtos.EditRequest request) {
        return """
                Revise model; return COMPLETE revised CustomModelAst JSON only (no prose/markdown), same schema.
                Resolution edge: %d
                Keys: astVersion,footprint{widthCells,depthCells},resolution,materials,vertices,polygons,effects. astVersion=1; resolution="%s" exactly (fixed).
                Keep base footprint unless instruction changes size;each 1..16.
                Ints;1cell=16units;origin=min corner;+X width,+Z depth,+Y up;x 0..widthCells*16,y 0..128,z 0..depthCells*16.
                Limits: vertices 3..1024,polygons 1..2048,materials 1..32,tex ops/mat 0..32,metallic/roughness 0..255,effects 0..64.vertices=[[x,y,z]...],reuse indices.
                polygons=[{"vertices":[i,j,k]or[i,j,k,l],"material":"<mat id>"}];3/4 distinct in-range,non-degenerate.
                materials: id,colorRgb required;metallic(default 0),roughness(default 128),texture(default []),emissive(default 0;0..255),itemId(optional,catalog only) optional;id [a-z][a-z0-9_]{0,15} unique;colorRgb 0..16777215.
                Texture ops listed only (unknown keys rejected),ints,0..edge-1,0..16777215:
                FILL:kind,colorRgb RECT:kind,x0,y0,x1,y1,colorRgb LINE:kind,x0,y0,x1,y1,colorRgb,thickness(optional,default 1) CHECKER:kind,x0,y0,x1,y1,cellSize,colorRgb,color2Rgb NOISE:kind,x0,y0,x1,y1,seed,colorRgb BORDER:kind,x0,y0,x1,y1,thickness,colorRgb GRADIENT:kind,x0,y0,x1,y1,colorRgb,color2Rgb PIXEL:kind,x0,y0,colorRgb
                Effects max64: BLINK:kind,materials,periodTicks,dutyPercent,phaseTicks(optional,default 0) materials existing ids 1..32 unique,periodTicks 2..200,dutyPercent 1..99,phaseTicks 0..periodTicks-1;GLOW:kind,x,y,z,colorRgb,radius colorRgb 0..16777215,radius 1..64;PARTICLE:kind,x,y,z,particleId,count,spread,periodTicks particleId minecraft:flame,minecraft:crit,minecraft:happy_villager,minecraft:heart,minecraft:glow,minecraft:dust,minecraft:smoke,minecraft:note,minecraft:end_rod,count 1..32,spread 0..32,periodTicks 2..200.
                Unknown keys forbidden everywhere; JSON only; return complete model.
                %s
                Furniture (concise): parts not one block,symmetric/stable,base y=0; desk top 1-2 units at 12-16 units,legs 2-3 units or panels,3-5 materials,40-160 polygons; complex target 150-400 polygons,max 2048. Keep size: obey prompt dimensions (e.g. 2x2x6=max height 96units,full footprint,centred x=16,z=16),never exceed 128units. Tree:4-5 layered tiers frustums/pyramids 8-12 segments,wider below,avoid spike. LED small quads on spiral strand,few per colour,total ~60,no tiny-box mass;ornaments dia 2-4units outer foliage,emissive 60-140,not buried;gifts 4-6 base,varied,ribbon. Large areas/foliage: FILL/gentle GRADIENT+few PIXEL/RECT,no NOISE/CHECKER. Star emissive 255,GLOW radius 14-22 main(+inner 8-10 max),no extra large GLOW;avoid emissive>200 except star,LED emissive+BLINK,particles modest near star.
                Base model JSON: %s
                Revision instruction: %s
                """.formatted(
                request.resolution().edge(),
                request.resolution().name(),
                catalogSection(effectiveItemCatalog(request.itemCatalog())),
                request.baseModelJson(),
                request.prompt());
    }

    CustomModelAst callAi(String userPrompt) {
        return callAi(userPrompt, null, null);
    }

    CustomModelAst callAi(String userPrompt, BlockResolution expectedResolution) {
        return callAi(userPrompt, expectedResolution, null);
    }

    /**
     * Runs one attempt and, only when it fails with {@code MODEL_AST_INVALID}
     * (empty content, malformed/schema-invalid JSON, resolution mismatch, or a
     * material {@code itemId} outside the effective item catalog),
     * exactly one retry within the remaining part of the total budget for
     * {@code requestEffort} ({@link #budgetFor}). Every other failure (HTTP
     * errors, communication errors, timeouts, oversized responses,
     * interruption) is thrown immediately without a retry; a second failure
     * is thrown as-is. Both attempts use the same prompt and the same
     * {@link #modelFor} payload model.
     */
    CustomModelAst callAi(String userPrompt, BlockResolution expectedResolution,
                          BlockGenEffort requestEffort) {
        return callAi(userPrompt, expectedResolution, requestEffort, defaultItemCatalog);
    }

    CustomModelAst callAi(String userPrompt, BlockResolution expectedResolution,
                          BlockGenEffort requestEffort, List<ModelItemHint> effectiveCatalog) {
        Duration budget = budgetFor(requestEffort);
        String attemptModel = modelFor(requestEffort);
        long startNanos = nanoClock.getAsLong();
        try {
            return callAiOnce(userPrompt, budget, expectedResolution, attemptModel, effectiveCatalog);
        } catch (WorkerException first) {
            if (first.code() != CustomBlockErrorCode.MODEL_AST_INVALID) {
                throw first;
            }
            long elapsedNanos = nanoClock.getAsLong() - startNanos;
            if (elapsedNanos < 0) {
                elapsedNanos = 0;
            }
            Duration remaining = budget.minus(Duration.ofNanos(elapsedNanos));
            if (remaining.isZero() || remaining.isNegative()) {
                throw first;
            }
            return callAiOnce(userPrompt, remaining, expectedResolution, attemptModel, effectiveCatalog);
        }
    }

    CustomModelAst callAiOnce(String userPrompt, Duration attemptTimeout) {
        return callAiOnce(userPrompt, attemptTimeout, null, modelFor(null));
    }

    CustomModelAst callAiOnce(String userPrompt, Duration attemptTimeout,
                              BlockResolution expectedResolution) {
        return callAiOnce(userPrompt, attemptTimeout, expectedResolution, modelFor(null));
    }

    CustomModelAst callAiOnce(String userPrompt, Duration attemptTimeout,
                              BlockResolution expectedResolution, String attemptModel) {
        return callAiOnce(userPrompt, attemptTimeout, expectedResolution, attemptModel, defaultItemCatalog);
    }

    CustomModelAst callAiOnce(String userPrompt, Duration attemptTimeout,
                              BlockResolution expectedResolution, String attemptModel,
                              List<ModelItemHint> effectiveCatalog) {
        Duration timeout = attemptTimeout == null ? budgetFor(null) : attemptTimeout;
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("ai attempt timeout must be positive");
        }
        Map<String, Object> systemMsg = new LinkedHashMap<>();
        systemMsg.put("role", "system");
        systemMsg.put("content", "You output only strict JSON matching the requested schema. "
                + "The JSON schema and allow-lists are the safety boundary; never output prose.");
        Map<String, Object> userMsg = new LinkedHashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", userPrompt);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", attemptModel);
        payload.put("messages", List.of(systemMsg, userMsg));
        payload.put("temperature", 0L);
        String body = StrictJson.stringify(payload);

        HttpRequest httpRequest = HttpRequest.newBuilder(chatCompletionsUrl)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<InputStream> response;
        try {
            response = client.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new WorkerException(CustomBlockErrorCode.TIMEOUT, e);
        } catch (HttpTimeoutException e) {
            throw new WorkerException(CustomBlockErrorCode.TIMEOUT, e);
        } catch (IOException e) {
            throw new WorkerException(CustomBlockErrorCode.WORKER_UNAVAILABLE, e);
        }
        int status = response.statusCode();
        if (status >= 300 && status < 400) {
            closeQuietly(response);
            throw new WorkerException(CustomBlockErrorCode.WORKER_UNAVAILABLE);
        }
        if (status != 200) {
            closeQuietly(response);
            throw new WorkerException(CustomBlockErrorCode.WORKER_UNAVAILABLE);
        }
        String text;
        try (InputStream in = response.body()) {
            byte[] bytes = readCapped(in, MAX_AI_RESPONSE_BYTES);
            try {
                text = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes))
                        .toString();
            } catch (CharacterCodingException e) {
                throw new WorkerException(CustomBlockErrorCode.WORKER_UNAVAILABLE, e);
            }
        } catch (IOException e) {
            throw new WorkerException(CustomBlockErrorCode.WORKER_UNAVAILABLE, e);
        }
        CustomModelAst ast = parseAiResponse(text);
        if (expectedResolution != null && ast.resolution() != expectedResolution) {
            throw new WorkerException(CustomBlockErrorCode.MODEL_AST_INVALID);
        }
        validateModelItemIds(ast, effectiveCatalog);
        return ast;
    }

    /**
     * Every material {@code itemId} must belong to the effective catalog.
     * A catalog-external id (including any id when the catalog is empty) is
     * {@code MODEL_AST_INVALID} (hence retryable once); ids are never echoed.
     */
    private static void validateModelItemIds(CustomModelAst ast, List<ModelItemHint> effectiveCatalog) {
        if (ast == null || ast.materials() == null) {
            return;
        }
        Set<String> catalogIds = new HashSet<>();
        if (effectiveCatalog != null) {
            for (ModelItemHint hint : effectiveCatalog) {
                if (hint != null) {
                    catalogIds.add(hint.id());
                }
            }
        }
        for (CustomModelAst.Material material : ast.materials()) {
            if (material != null && material.itemId() != null && !catalogIds.contains(material.itemId())) {
                throw new WorkerException(CustomBlockErrorCode.MODEL_AST_INVALID);
            }
        }
    }

    private static void closeQuietly(HttpResponse<InputStream> r) {
        try {
            if (r.body() != null) r.body().close();
        } catch (Exception ignored) {
            // no logging of any downstream detail
        }
    }

    private static byte[] readCapped(InputStream in, int cap) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > cap) throw new WorkerException(CustomBlockErrorCode.WORKER_UNAVAILABLE);
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    CustomModelAst parseAiResponse(String text) {
        try {
            Map<String, Object> outer = StrictJson.parseObject(text);
            Object choicesObj = outer.get("choices");
            List<Object> choices = StrictJson.asArray(choicesObj, "choices");
            if (choices.isEmpty()) throw new IllegalArgumentException("no choices");
            Map<String, Object> first = StrictJson.asObject(choices.get(0), "choice");
            Map<String, Object> message = StrictJson.asObject(first.get("message"), "message");
            String content = StrictJson.asString(message.get("content"), "content");
            String json = stripCodeFence(content.trim());
            return ModelAstParser.parse(json);
        } catch (WorkerException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new WorkerException(CustomBlockErrorCode.MODEL_AST_INVALID, e);
        }
    }

    private static String stripCodeFence(String content) {
        if (content.startsWith("```")) {
            int nl = content.indexOf('\n');
            if (nl >= 0) {
                String rest = content.substring(nl + 1).strip();
                if (rest.endsWith("```")) rest = rest.substring(0, rest.length() - 3).strip();
                return rest;
            }
        }
        return content;
    }
}
