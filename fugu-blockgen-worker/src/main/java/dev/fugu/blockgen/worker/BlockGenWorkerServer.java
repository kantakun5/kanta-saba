package dev.fugu.blockgen.worker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.contracts.blocks.BlockFace6;
import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockResolution;
import dev.fugu.contracts.blocks.BlockTextureAst;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

/** Loopback HTTP boundary. No handler ever logs secrets, prompts, or bodies. */
final class BlockGenWorkerServer {
    static final String SECRET_HEADER = "X-Fugu-Blockgen-Secret";

    private static final Set<String> GENERATE_KEYS = Set.of(
            "requestId", "draftId", "playerKey", "draftRev", "prompt", "resolution", "physics", "deadlineEpochMs");
    private static final Set<String> PHYSICS_KEYS = Set.of(
            "renderLayer", "lightLevel", "redstoneConductive", "toolKind", "hardnessTier", "blastTier", "pistonPolicy");
    private static final Set<String> EDIT_KEYS = Set.of(
            "requestId", "draftId", "playerKey", "draftRev", "baseSha256", "basePngBase64",
            "face", "x0", "y0", "x1", "y1", "resolution", "prompt", "deadlineEpochMs");
    private static final Set<String> CANCEL_KEYS = Set.of("requestId", "reason");

    private final WorkerConfig config;
    private final BlockGenCoordinator coordinator;
    private final BlockAstGenerator generator;
    private final HttpServer server;

    BlockGenWorkerServer(WorkerConfig config, BlockGenCoordinator coordinator, BlockAstGenerator generator)
            throws IOException {
        this.config = config;
        this.coordinator = coordinator;
        this.generator = generator;
        java.net.InetAddress loopback = java.net.InetAddress.getByName(config.bindHost());
        this.server = HttpServer.create(new InetSocketAddress(loopback, config.port()), 0);
        this.server.createContext("/", this::dispatch);
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    }

    void start() { server.start(); }
    int port() { return server.getAddress().getPort(); }
    void stop() { server.stop(3); }

    private void dispatch(HttpExchange ex) {
        try {
            route(ex);
        } catch (Exception e) {
            // Fail closed with a generic body; never echo exception detail (may contain input).
            try {
                sendJson(ex, 500, errorJson(CustomBlockErrorCode.INTERNAL_ERROR));
            } catch (Exception ignored) {
                // connection already broken
            }
        } finally {
            ex.close();
        }
    }

    private static boolean isGeneratePath(String p) {
        return p != null && p.startsWith("/v1/blockgen/");
    }

    private void route(HttpExchange ex) throws IOException {
        // Defense in depth: the socket is bound to loopback, but also reject any
        // request whose peer address is not loopback.
        java.net.InetSocketAddress remote = ex.getRemoteAddress();
        if (remote == null || remote.getAddress() == null || !remote.getAddress().isLoopbackAddress()) {
            sendJson(ex, 403, errorJson(CustomBlockErrorCode.FORBIDDEN));
            return;
        }
        if (!hasAllowedHost(ex)) {
            sendJson(ex, 403, errorJson(CustomBlockErrorCode.FORBIDDEN));
            return;
        }
        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod();
        if ("/healthz".equals(path)) {
            if (!"GET".equals(method)) { sendJson(ex, 405, errorJson(CustomBlockErrorCode.INVALID_ARGUMENT)); return; }
            sendJson(ex, 200, "{\"ok\":true,\"service\":\"FuguBlockGenWorker\"}");
            return;
        }
        if ("/readyz".equals(path)) {
            if (!"GET".equals(method)) { sendJson(ex, 405, errorJson(CustomBlockErrorCode.INVALID_ARGUMENT)); return; }
            boolean ready = coordinator.isReady();
            String body = "{\"ready\":" + ready + ",\"queueDepth\":" + coordinator.queuedDepth()
                    + ",\"active\":" + coordinator.activeCount() + "}";
            sendJson(ex, ready ? 200 : 503, body);
            return;
        }
        if (!isGeneratePath(path)) {
            sendJson(ex, 404, errorJson(CustomBlockErrorCode.BLOCK_NOT_FOUND));
            return;
        }
        if (!"POST".equals(method)) {
            sendJson(ex, 405, errorJson(CustomBlockErrorCode.INVALID_ARGUMENT));
            return;
        }
        if (!authenticated(ex)) {
            sendJson(ex, 401, errorJson(CustomBlockErrorCode.UNAUTHORIZED));
            return;
        }
        byte[] bodyBytes;
        try {
            bodyBytes = readBodyCapped(ex, CustomBlockContract.WORKER_MAX_REQUEST_BODY_BYTES);
        } catch (BodyTooLarge e) {
            sendJson(ex, 413, errorJson(CustomBlockErrorCode.BODY_TOO_LARGE));
            return;
        }
        String json;
        try {
            json = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bodyBytes))
                    .toString();
        } catch (CharacterCodingException e) {
            sendJson(ex, 400, errorJson(CustomBlockErrorCode.INVALID_ARGUMENT));
            return;
        }
        switch (path) {
            case "/v1/blockgen/generate" -> handleGenerate(ex, json);
            case "/v1/blockgen/edit-region" -> handleEdit(ex, json);
            case "/v1/blockgen/cancel" -> handleCancel(ex, json);
            case "/v1/blockgen/validate-script" -> handleValidateScript(ex, json);
            default -> sendJson(ex, 404, errorJson(CustomBlockErrorCode.BLOCK_NOT_FOUND));
        }
    }

    private boolean hasAllowedHost(HttpExchange ex) {
        java.util.List<String> hosts = ex.getRequestHeaders().get("Host");
        if (hosts == null || hosts.size() != 1) {
            return false;
        }
        return isAllowedLoopbackHost(hosts.get(0));
    }

    /** Allows only single loopback Host forms: {@code 127.0.0.1[:port]}, {@code localhost[:port]}, {@code [::1][:port]}. */
    static boolean isAllowedLoopbackHost(String host) {
        if (host == null) return false;
        String h = host.trim();
        if (h.isEmpty()) return false;
        String hostname;
        String port = null;
        if (h.startsWith("[")) {
            int close = h.indexOf(']');
            if (close < 0) return false;
            hostname = h.substring(0, close + 1);
            String rest = h.substring(close + 1);
            if (!rest.isEmpty()) {
                if (!rest.startsWith(":")) return false;
                port = rest.substring(1);
            }
            if (!"[::1]".equalsIgnoreCase(hostname)) return false;
        } else {
            int colon = h.lastIndexOf(':');
            if (colon >= 0) {
                if (h.indexOf(':') != colon) return false;
                hostname = h.substring(0, colon);
                port = h.substring(colon + 1);
            } else {
                hostname = h;
            }
            if (!"127.0.0.1".equals(hostname) && !"localhost".equalsIgnoreCase(hostname)) {
                return false;
            }
        }
        if (port != null) {
            if (port.isEmpty()) return false;
            for (int i = 0; i < port.length(); i++) {
                char c = port.charAt(i);
                if (c < '0' || c > '9') return false;
            }
            try {
                int p = Integer.parseInt(port);
                if (p < 1 || p > 65535) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private boolean authenticated(HttpExchange ex) {
        java.util.List<String> headers = ex.getRequestHeaders().get(SECRET_HEADER);
        if (headers == null || headers.size() != 1) {
            return false;
        }
        return WorkerSecret.matches(headers.get(0), config.secret());
    }

    private static final class BodyTooLarge extends Exception {}

    private static byte[] readBodyCapped(HttpExchange ex, int cap) throws IOException, BodyTooLarge {
        String contentLength = ex.getRequestHeaders().getFirst("Content-Length");
        if (contentLength != null) {
            try {
                if (Long.parseLong(contentLength.trim()) > cap) {
                    throw new BodyTooLarge();
                }
            } catch (NumberFormatException ignored) {
                // fall through to the streaming cap below
            }
        }
        InputStream in = ex.getRequestBody();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > cap) throw new BodyTooLarge();
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private void handleGenerate(HttpExchange ex, String json) throws IOException {
        BlockGenDtos.GenerateRequest req;
        try {
            req = parseGenerate(json);
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson(CustomBlockErrorCode.INVALID_ARGUMENT));
            return;
        }
        BlockGenDtos.BlockGenResult result = coordinator.generate(req, generator);
        sendResult(ex, result);
    }

    private void handleEdit(HttpExchange ex, String json) throws IOException {
        BlockGenDtos.EditRegionRequest req;
        try {
            req = parseEdit(json);
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson(CustomBlockErrorCode.INVALID_ARGUMENT));
            return;
        }
        BlockGenDtos.BlockGenResult result = coordinator.editRegion(req, generator);
        sendResult(ex, result);
    }

    private void handleCancel(HttpExchange ex, String json) throws IOException {
        BlockGenDtos.CancelRequest req;
        try {
            Map<String, Object> m = StrictJson.parseObject(json);
            StrictJson.rejectUnknownKeys(m, CANCEL_KEYS);
            req = new BlockGenDtos.CancelRequest(
                    StrictJson.asString(StrictJson.required(m, "requestId"), "requestId"),
                    StrictJson.optString(m, "reason"));
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, errorJson(CustomBlockErrorCode.INVALID_ARGUMENT));
            return;
        }
        boolean cancelled = coordinator.cancel(req);
        if (cancelled) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("requestId", req.requestId());
            body.put("status", "CANCELLED");
            sendJson(ex, 200, StrictJson.stringify(body));
        } else {
            sendJson(ex, 404, errorJson(CustomBlockErrorCode.BLOCK_NOT_FOUND));
        }
    }

    private void handleValidateScript(HttpExchange ex, String json) throws IOException {
        BlockGenDtos.ScriptValidationResult result = BlockScriptValidator.validateJson(json);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requestId", result.requestId());
        body.put("valid", result.valid());
        body.put("errors", result.errors());
        body.put("estimatedSteps", result.estimatedSteps());
        body.put("maxChainDepth", result.maxChainDepth());
        sendJson(ex, result.valid() ? 200 : 422, StrictJson.stringify(body));
    }

    private void sendResult(HttpExchange ex, BlockGenDtos.BlockGenResult result) throws IOException {
        int status = httpStatusFor(result);
        sendJson(ex, status, resultJson(result));
    }

    private static int httpStatusFor(BlockGenDtos.BlockGenResult r) {
        return switch (r.status()) {
            case SUCCEEDED, CANCELLED -> 200;
            case TIMEOUT -> 504;
            case FAILED, REJECTED -> r.errorCode() != null ? r.errorCode().httpStatus() : 500;
            default -> 200;
        };
    }

    // ----- request parsing -----

    private BlockGenDtos.GenerateRequest parseGenerate(String json) {
        Map<String, Object> m = StrictJson.parseObject(json);
        StrictJson.rejectUnknownKeys(m, GENERATE_KEYS);
        String draftId = m.get("draftId") == null ? null : StrictJson.asString(m.get("draftId"), "draftId");
        BlockPhysicsSpec physics = parsePhysics(StrictJson.asObject(StrictJson.required(m, "physics"), "physics"));
        BlockResolution resolution = parseResolution(m.get("resolution"));
        long deadline = m.get("deadlineEpochMs") == null
                ? System.currentTimeMillis() + CustomBlockContract.WORKER_TOTAL_DEADLINE_MS
                : StrictJson.asLong(m.get("deadlineEpochMs"), "deadlineEpochMs");
        long draftRev = m.get("draftRev") == null ? 0L : StrictJson.asLong(m.get("draftRev"), "draftRev");
        return new BlockGenDtos.GenerateRequest(
                StrictJson.asString(StrictJson.required(m, "requestId"), "requestId"),
                draftId,
                StrictJson.asString(StrictJson.required(m, "playerKey"), "playerKey"),
                draftRev,
                StrictJson.asString(StrictJson.required(m, "prompt"), "prompt"),
                resolution, physics, deadline);
    }

    private BlockGenDtos.EditRegionRequest parseEdit(String json) {
        Map<String, Object> m = StrictJson.parseObject(json);
        StrictJson.rejectUnknownKeys(m, EDIT_KEYS);
        BlockFace6 face = BlockFace6.fromWireName(StrictJson.asString(StrictJson.required(m, "face"), "face"));
        BlockResolution resolution = parseResolution(m.get("resolution"));
        long deadline = m.get("deadlineEpochMs") == null
                ? System.currentTimeMillis() + CustomBlockContract.WORKER_TOTAL_DEADLINE_MS
                : StrictJson.asLong(m.get("deadlineEpochMs"), "deadlineEpochMs");
        long draftRev = m.get("draftRev") == null ? 0L : StrictJson.asLong(m.get("draftRev"), "draftRev");
        return new BlockGenDtos.EditRegionRequest(
                StrictJson.asString(StrictJson.required(m, "requestId"), "requestId"),
                StrictJson.asString(StrictJson.required(m, "draftId"), "draftId"),
                StrictJson.asString(StrictJson.required(m, "playerKey"), "playerKey"),
                draftRev,
                StrictJson.asString(StrictJson.required(m, "baseSha256"), "baseSha256"),
                StrictJson.asString(StrictJson.required(m, "basePngBase64"), "basePngBase64"),
                face,
                StrictJson.asInt(StrictJson.required(m, "x0"), "x0"),
                StrictJson.asInt(StrictJson.required(m, "y0"), "y0"),
                StrictJson.asInt(StrictJson.required(m, "x1"), "x1"),
                StrictJson.asInt(StrictJson.required(m, "y1"), "y1"),
                resolution,
                StrictJson.asString(StrictJson.required(m, "prompt"), "prompt"),
                deadline);
    }

    private static BlockPhysicsSpec parsePhysics(Map<String, Object> m) {
        StrictJson.rejectUnknownKeys(m, PHYSICS_KEYS);
        return new BlockPhysicsSpec(
                enumValue(dev.fugu.contracts.blocks.BlockRenderLayer.class, m.get("renderLayer")),
                StrictJson.asInt(StrictJson.required(m, "lightLevel"), "lightLevel"),
                StrictJson.asBool(StrictJson.required(m, "redstoneConductive"), "redstoneConductive"),
                enumValue(dev.fugu.contracts.blocks.BlockToolKind.class, m.get("toolKind")),
                enumValue(dev.fugu.contracts.blocks.BlockHardnessTier.class, m.get("hardnessTier")),
                enumValue(dev.fugu.contracts.blocks.BlockBlastTier.class, m.get("blastTier")),
                enumValue(dev.fugu.contracts.blocks.BlockPistonPolicy.class, m.get("pistonPolicy")));
    }

    private static BlockResolution parseResolution(Object v) {
        String s = StrictJson.asString(v, "resolution");
        try {
            return BlockResolution.valueOf(s);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("resolution invalid");
        }
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, Object v) {
        String s = StrictJson.asString(v, "enum");
        try {
            return Enum.valueOf(type, s);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("enum invalid");
        }
    }

    // ----- response writing -----

    private static String errorJson(CustomBlockErrorCode code) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", "FAILED");
        m.put("errorCode", code.name());
        m.put("errorMessage", WorkerException.messageFor(code));
        return StrictJson.stringify(m);
    }

    private static String resultJson(BlockGenDtos.BlockGenResult r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", r.requestId());
        m.put("status", r.status().name());
        m.put("textureSha256", r.textureSha256());
        m.put("resolution", r.resolution() == null ? null : r.resolution().name());
        m.put("textureAst", r.textureAst() == null ? null : astJson(r.textureAst()));
        m.put("pngBase64", r.pngBase64());
        m.put("errorCode", r.errorCode() == null ? null : r.errorCode().name());
        m.put("errorMessage", r.errorMessage());
        return StrictJson.stringify(m);
    }

    static Map<String, Object> astJson(BlockTextureAst ast) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("astVersion", (long) ast.astVersion());
        m.put("resolution", ast.resolution() == null ? null : ast.resolution().name());
        List<Object> faces = new java.util.ArrayList<>();
        for (var fo : ast.faces()) {
            Map<String, Object> fm = new LinkedHashMap<>();
            fm.put("face", fo.face().name());
            List<Object> ops = new java.util.ArrayList<>();
            for (var op : fo.ops()) {
                Map<String, Object> om = new LinkedHashMap<>();
                om.put("kind", op.kind().name());
                if (op.x0() != null) om.put("x0", op.x0().longValue());
                if (op.y0() != null) om.put("y0", op.y0().longValue());
                if (op.x1() != null) om.put("x1", op.x1().longValue());
                if (op.y1() != null) om.put("y1", op.y1().longValue());
                if (op.colorRgb() != null) om.put("colorRgb", op.colorRgb().longValue());
                if (op.color2Rgb() != null) om.put("color2Rgb", op.color2Rgb().longValue());
                if (op.seed() != null) om.put("seed", op.seed());
                if (op.cellSize() != null) om.put("cellSize", op.cellSize().longValue());
                if (op.thickness() != null) om.put("thickness", op.thickness().longValue());
                if (op.sourceFace() != null) om.put("sourceFace", op.sourceFace().name());
                if (op.kind() == BlockTextureAst.TextureOpKind.COPY_FACE) {
                    om.put("flipX", op.flipX());
                    om.put("flipY", op.flipY());
                    om.put("rotate90", op.rotate90());
                }
                ops.add(om);
            }
            fm.put("ops", ops);
            faces.add(fm);
        }
        m.put("faces", faces);
        return m;
    }

    private static void sendJson(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "private, no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
