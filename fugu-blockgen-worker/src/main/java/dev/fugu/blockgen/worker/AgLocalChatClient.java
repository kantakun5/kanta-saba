package dev.fugu.blockgen.worker;

import dev.fugu.contracts.blocks.BlockFace6;
import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockTextureAst;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Loopback-only AI bridge client ({@code <fixedBase>/chat/completions}).
 * Redirects are never followed (3xx fails closed), the destination URI is fixed at
 * construction, and neither the shared secret, player key, auth headers nor any
 * file path is ever sent downstream. Only the block-shaping prompt is forwarded.
 */
public final class AgLocalChatClient implements BlockAstGenerator {
    public static final int MAX_AI_RESPONSE_BYTES = 256 * 1024;

    private static final Set<String> AST_KEYS = Set.of("astVersion", "resolution", "faces");
    private static final Set<String> FACE_KEYS = Set.of("face", "ops");
    private static final Set<String> OP_KEYS = Set.of(
            "kind", "x0", "y0", "x1", "y1", "colorRgb", "color2Rgb", "seed", "cellSize",
            "thickness", "sourceFace", "flipX", "flipY", "rotate90");

    private final URI chatCompletionsUrl;
    private final String model;
    private final HttpClient client;
    private final Duration requestTimeout;

    public AgLocalChatClient(URI aiBaseUrl, String model) {
        this(aiBaseUrl, model, defaultClient(), Duration.ofSeconds(60));
    }

    public AgLocalChatClient(URI aiBaseUrl, String model, HttpClient client, Duration requestTimeout) {
        URI base = WorkerConfig.validateAiBaseUrl(aiBaseUrl);
        this.chatCompletionsUrl = URI.create(base.toString() + "/chat/completions");
        if (model == null || model.isBlank()) throw new IllegalArgumentException("ai model invalid");
        this.model = model;
        this.client = java.util.Objects.requireNonNull(client, "client");
        if (this.client.followRedirects() != HttpClient.Redirect.NEVER) {
            throw new IllegalArgumentException("ai http client must not follow redirects");
        }
        this.requestTimeout = requestTimeout == null ? Duration.ofSeconds(60) : requestTimeout;
    }

    public AgLocalChatClient(WorkerConfig config) {
        this(config.aiBaseUrl(), config.aiModel());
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
    public BlockTextureAst generate(BlockGenDtos.GenerateRequest request) {
        String user = """
                Create a Minecraft block texture as BlockTextureAst JSON only.
                Schema: {"astVersion":1,"resolution":"%s","faces":[{"face":"UP","ops":[{...}]},...]}
                Faces in order UP,DOWN,NORTH,SOUTH,EAST,WEST. Ops kinds: FILL,RECT,LINE,CHECKER,NOISE,BORDER,GRADIENT,PIXEL,COPY_FACE.
                Colours are integers 0x000000..0xFFFFFF (decimal). NOISE requires seed. COPY_FACE requires sourceFace and must not cycle.
                Resolution edge: %d. Physical hints: renderLayer=%s lightLevel=%d redstoneConductive=%s toolKind=%s hardnessTier=%s blastTier=%s pistonPolicy=%s.
                Player prompt: %s
                """.formatted(
                request.resolution().name(), request.resolution().edge(),
                request.physics().renderLayer(), request.physics().lightLevel(),
                request.physics().redstoneConductive(), request.physics().toolKind(),
                request.physics().hardnessTier(), request.physics().blastTier(), request.physics().pistonPolicy(),
                request.prompt());
        BlockTextureAst ast = callAi(user);
        if (ast.resolution() != request.resolution()) {
            throw new WorkerException(CustomBlockErrorCode.TEXTURE_AST_INVALID);
        }
        return ast;
    }

    @Override
    public BlockTextureAst generateForEdit(BlockGenDtos.EditRegionRequest request) {
        String user = """
                Create a full Minecraft block texture as BlockTextureAst JSON only; only one face region will be used to replace a rectangle.
                Schema: {"astVersion":1,"resolution":"%s","faces":[{"face":"UP","ops":[{...}]},...]}
                Faces in order UP,DOWN,NORTH,SOUTH,EAST,WEST. Ops kinds: FILL,RECT,LINE,CHECKER,NOISE,BORDER,GRADIENT,PIXEL,COPY_FACE.
                Target face: %s rectangle x0=%d y0=%d x1=%d y1=%d (inclusive), edge=%d.
                Player prompt: %s
                """.formatted(
                request.resolution().name(), request.face().name(),
                request.x0(), request.y0(), request.x1(), request.y1(), request.resolution().edge(),
                request.prompt());
        BlockTextureAst ast = callAi(user);
        if (ast.resolution() != request.resolution()) {
            throw new WorkerException(CustomBlockErrorCode.TEXTURE_AST_INVALID);
        }
        return ast;
    }

    BlockTextureAst callAi(String userPrompt) {
        Map<String, Object> systemMsg = new LinkedHashMap<>();
        systemMsg.put("role", "system");
        systemMsg.put("content", "You output only strict JSON matching the requested schema. "
                + "The JSON schema and allow-lists are the safety boundary; never output prose.");
        Map<String, Object> userMsg = new LinkedHashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", userPrompt);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("messages", List.of(systemMsg, userMsg));
        payload.put("temperature", 0L);
        String body = StrictJson.stringify(payload);

        HttpRequest httpRequest = HttpRequest.newBuilder(chatCompletionsUrl)
                .timeout(requestTimeout)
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
        return parseAiResponse(text);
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

    BlockTextureAst parseAiResponse(String text) {
        try {
            Map<String, Object> outer = StrictJson.parseObject(text);
            Object choicesObj = outer.get("choices");
            List<Object> choices = StrictJson.asArray(choicesObj, "choices");
            if (choices.isEmpty()) throw new IllegalArgumentException("no choices");
            Map<String, Object> first = StrictJson.asObject(choices.get(0), "choice");
            Map<String, Object> message = StrictJson.asObject(first.get("message"), "message");
            String content = StrictJson.asString(message.get("content"), "content");
            String json = stripCodeFence(content.trim());
            return parseAstJson(json);
        } catch (WorkerException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw new WorkerException(CustomBlockErrorCode.TEXTURE_AST_INVALID, e);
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

    /** Strict AST parsing: unknown/duplicate keys and type mismatches are rejected before validate(). */
    static BlockTextureAst parseAstJson(String json) {
        Map<String, Object> top = StrictJson.parseObject(json);
        StrictJson.rejectUnknownKeys(top, AST_KEYS);
        int version = StrictJson.asInt(StrictJson.required(top, "astVersion"), "astVersion");
        String resName = StrictJson.asString(StrictJson.required(top, "resolution"), "resolution");
        BlockResolution resolution;
        try {
            resolution = BlockResolution.valueOf(resName);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown resolution");
        }
        List<Object> faceObjs = StrictJson.asArray(StrictJson.required(top, "faces"), "faces");
        List<BlockTextureAst.FaceOps> faces = new ArrayList<>();
        for (Object fo : faceObjs) {
            Map<String, Object> fm = StrictJson.asObject(fo, "face");
            StrictJson.rejectUnknownKeys(fm, FACE_KEYS);
            BlockFace6 face = BlockFace6.fromWireName(StrictJson.asString(StrictJson.required(fm, "face"), "face"));
            List<Object> opObjs = StrictJson.asArray(StrictJson.required(fm, "ops"), "ops");
            List<BlockTextureAst.TextureOp> ops = new ArrayList<>();
            for (Object oo : opObjs) {
                ops.add(parseOp(StrictJson.asObject(oo, "op")));
            }
            faces.add(new BlockTextureAst.FaceOps(face, ops));
        }
        BlockTextureAst ast = new BlockTextureAst(version, resolution, faces);
        ast.validate();
        return ast;
    }

    private static BlockTextureAst.TextureOp parseOp(Map<String, Object> m) {
        StrictJson.rejectUnknownKeys(m, OP_KEYS);
        String kindName = StrictJson.asString(StrictJson.required(m, "kind"), "kind");
        BlockTextureAst.TextureOpKind kind;
        try {
            kind = BlockTextureAst.TextureOpKind.fromWireName(kindName);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown op kind");
        }
        Integer x0 = optInt(m, "x0"), y0 = optInt(m, "y0"), x1 = optInt(m, "x1"), y1 = optInt(m, "y1");
        Integer color = optInt(m, "colorRgb"), color2 = optInt(m, "color2Rgb");
        Long seed = m.get("seed") == null ? null : StrictJson.asLong(m.get("seed"), "seed");
        Integer cell = optInt(m, "cellSize"), thick = optInt(m, "thickness");
        BlockFace6 source = null;
        if (m.get("sourceFace") != null) {
            source = BlockFace6.fromWireName(StrictJson.asString(m.get("sourceFace"), "sourceFace"));
        }
        boolean flipX = m.get("flipX") == null ? false : StrictJson.asBool(m.get("flipX"), "flipX");
        boolean flipY = m.get("flipY") == null ? false : StrictJson.asBool(m.get("flipY"), "flipY");
        boolean rotate = m.get("rotate90") == null ? false : StrictJson.asBool(m.get("rotate90"), "rotate90");
        return new BlockTextureAst.TextureOp(
                kind, x0, y0, x1, y1, color, color2, seed, cell, thick, source, flipX, flipY, rotate);
    }

    private static Integer optInt(Map<String, Object> m, String f) {
        Object v = m.get(f);
        return v == null ? null : StrictJson.asInt(v, f);
    }
}
