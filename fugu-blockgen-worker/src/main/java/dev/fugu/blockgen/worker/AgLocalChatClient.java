package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockGenEffort;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.blocks.CustomModelAst;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
    }

    public AgLocalChatClient(WorkerConfig config) {
        this(config.aiBaseUrl(), config.aiModel(), defaultClient(), null, System::nanoTime,
                config.aiEffort());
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
        return callAi(buildGeneratePrompt(request), request.resolution(), request.effort());
    }

    String buildGeneratePrompt(BlockGenDtos.GenerateRequest request) {
        return """
                ONE CustomModelAst JSON only (no prose/markdown); arbitrary mesh, not a cube.
                Resolution edge: %d
                Keys: astVersion,footprint{widthCells,depthCells},resolution,materials,vertices,polygons. astVersion=1; resolution="%s" exactly.
                Footprint from prompt (4x2->widthCells=4,depthCells=2), each 1..16.
                Ints; 1cell=16units; origin=min corner; +X width,+Z depth,+Y up; x 0..widthCells*16,y 0..128,z 0..depthCells*16.
                Limits: vertices 3..1024,polygons 1..2048,materials 1..16,texture ops/material 0..32,metallic/roughness 0..255. vertices=[[x,y,z]...] int triples, reuse indices.
                polygons=[{"vertices":[i,j,k]or[i,j,k,l],"material":"<existing material id>"}]; 3/4 distinct in-range, non-degenerate.
                materials: id,colorRgb required; metallic(default 0),roughness(default 128),texture(default []) optional; id [a-z][a-z0-9_]{0,15} unique; colorRgb 0..16777215.
                Texture ops in order,listed keys only (unknown keys rejected),ints,coords 0..edge-1,colours 0..16777215:
                FILL:kind,colorRgb RECT:kind,x0,y0,x1,y1,colorRgb LINE:kind,x0,y0,x1,y1,colorRgb,thickness(optional,default 1) CHECKER:kind,x0,y0,x1,y1,cellSize,colorRgb,color2Rgb NOISE:kind,x0,y0,x1,y1,seed,colorRgb BORDER:kind,x0,y0,x1,y1,thickness,colorRgb GRADIENT:kind,x0,y0,x1,y1,colorRgb,color2Rgb PIXEL:kind,x0,y0,colorRgb
                Unknown keys forbidden everywhere; JSON only.
                Furniture: parts,not one block; symmetric/stable,base y=0. Desk top 1-2 units thick at 12-16 units high,legs 2-3 units square or side panels,opt drawers/crossbeam/trim. 3-5 materials(top/leg/panel/accent),40-160 polygons,reuse vertices,low-poly.
                Physical hints: renderLayer=%s lightLevel=%d redstoneConductive=%s toolKind=%s hardnessTier=%s blastTier=%s pistonPolicy=%s
                Player prompt: %s
                """.formatted(
                request.resolution().edge(),
                request.resolution().name(),
                request.physics().renderLayer(), request.physics().lightLevel(),
                request.physics().redstoneConductive(), request.physics().toolKind(),
                request.physics().hardnessTier(), request.physics().blastTier(), request.physics().pistonPolicy(),
                request.prompt());
    }

    @Override
    public CustomModelAst generateForEdit(BlockGenDtos.EditRequest request) {
        return callAi(buildEditPrompt(request), request.resolution(), request.effort());
    }

    String buildEditPrompt(BlockGenDtos.EditRequest request) {
        return """
                Revise model; return COMPLETE revised CustomModelAst JSON only (no prose/markdown), same schema.
                Resolution edge: %d
                Keys: astVersion,footprint{widthCells,depthCells},resolution,materials,vertices,polygons. astVersion=1; resolution="%s" exactly (fixed).
                Keep base footprint unless instruction changes size; each 1..16.
                Ints; 1cell=16units; origin=min corner; +X width,+Z depth,+Y up; x 0..widthCells*16,y 0..128,z 0..depthCells*16.
                Limits: vertices 3..1024,polygons 1..2048,materials 1..16,texture ops/material 0..32,metallic/roughness 0..255. vertices=[[x,y,z]...] int triples, reuse indices.
                polygons=[{"vertices":[i,j,k]or[i,j,k,l],"material":"<existing material id>"}]; 3/4 distinct in-range, non-degenerate.
                materials: id,colorRgb required; metallic(default 0),roughness(default 128),texture(default []) optional; id [a-z][a-z0-9_]{0,15} unique; colorRgb 0..16777215.
                Texture ops in order,listed keys only (unknown keys rejected),ints,coords 0..edge-1,colours 0..16777215:
                FILL:kind,colorRgb RECT:kind,x0,y0,x1,y1,colorRgb LINE:kind,x0,y0,x1,y1,colorRgb,thickness(optional,default 1) CHECKER:kind,x0,y0,x1,y1,cellSize,colorRgb,color2Rgb NOISE:kind,x0,y0,x1,y1,seed,colorRgb BORDER:kind,x0,y0,x1,y1,thickness,colorRgb GRADIENT:kind,x0,y0,x1,y1,colorRgb,color2Rgb PIXEL:kind,x0,y0,colorRgb
                Unknown keys forbidden everywhere; JSON only; return complete model.
                Furniture (concise): parts not one block,symmetric/stable,base y=0; desk top 1-2 units at 12-16 units,legs 2-3 units or panels,3-5 materials,40-160 polygons.
                Base model JSON: %s
                Revision instruction: %s
                """.formatted(
                request.resolution().edge(),
                request.resolution().name(),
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
     * (empty content, malformed/schema-invalid JSON, or resolution mismatch),
     * exactly one retry within the remaining part of the total budget for
     * {@code requestEffort} ({@link #budgetFor}). Every other failure (HTTP
     * errors, communication errors, timeouts, oversized responses,
     * interruption) is thrown immediately without a retry; a second failure
     * is thrown as-is. Both attempts use the same prompt and the same
     * {@link #modelFor} payload model.
     */
    CustomModelAst callAi(String userPrompt, BlockResolution expectedResolution,
                          BlockGenEffort requestEffort) {
        Duration budget = budgetFor(requestEffort);
        String attemptModel = modelFor(requestEffort);
        long startNanos = nanoClock.getAsLong();
        try {
            return callAiOnce(userPrompt, budget, expectedResolution, attemptModel);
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
            return callAiOnce(userPrompt, remaining, expectedResolution, attemptModel);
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
        return ast;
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
