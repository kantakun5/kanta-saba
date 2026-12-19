package dev.fugu.blocks.harness;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lane V isolated mock AI stub for B-233b Wave 2 (design 6.2, layer 1/2/3).
 *
 * <p>Loopback-only ({@code 127.0.0.1}) deterministic stand-in for the real AI
 * endpoint. The shared real AI port {@code 28895} and the shared gateway port
 * {@code 8787} are refused at construction. Responses are fixed fixtures: the
 * same request class always yields the same {@code CustomModelAst} JSON inside
 * an OpenAI-style {@code choices[0].message.content} envelope, which is exactly
 * the shape {@code AgLocalChatClient.parseAiResponse} consumes.
 *
 * <p>Fault injection is limited to delay / cancel-observability / HTTP error /
 * malformed body. It never proxies, redirects, or contacts any external host.
 * Request bodies, prompts and credential headers are never logged; only
 * counters, status codes and timings are emitted.
 */
public final class MockBlockGenAiServer {

    /** Shared real-AI port (design 6.2: never touch). */
    public static final int REAL_AI_PORT = 28895;
    /** Shared media-gateway port (design 6.2: never touch). */
    public static final int SHARED_GATEWAY_PORT = 8787;

    private static final Pattern EDGE_PATTERN = Pattern.compile("Resolution edge:\\s*(16|32|64)");
    private static final int MAX_REQUEST_BYTES = 1024 * 1024;

    /** Fixed fixture colour (default behaviour, unchanged): {@code 11250678} = {@code 0xABA1F6}. */
    static final int FIXED_COLOR_RGB = 11250678;

    public enum Fault { NONE, ERROR_500, ERROR_429, MALFORMED, DELAY }

    private final HttpServer server;
    private final int requestedPort;
    private final boolean distinctSequence;
    private volatile Fault fault = Fault.NONE;
    private volatile long delayMillis;
    private final AtomicLong requestCount = new AtomicLong();
    private final AtomicLong clientCancelCount = new AtomicLong();
    /** Atomic 1-based sequence used only for {@code --distinct-sequence} colour assignment. */
    private final AtomicLong distinctSequenceCounter = new AtomicLong();

    public MockBlockGenAiServer(int port) throws IOException {
        this(port, Fault.NONE, 0L);
    }

    public MockBlockGenAiServer(int port, Fault fault, long delayMillis) throws IOException {
        this(port, fault, delayMillis, false);
    }

    public MockBlockGenAiServer(int port, Fault fault, long delayMillis, boolean distinctSequence)
            throws IOException {
        if (port == REAL_AI_PORT || port == SHARED_GATEWAY_PORT) {
            throw new IllegalArgumentException(
                    "refusing shared port " + port + " (real AI 28895 / shared gateway 8787 are forbidden)");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
        this.requestedPort = port;
        this.distinctSequence = distinctSequence;
        this.fault = fault == null ? Fault.NONE : fault;
        this.delayMillis = Math.max(0L, delayMillis);
        this.server = HttpServer.create(
                new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        this.server.createContext("/v1/chat/completions", this::handleChat);
        this.server.createContext("/chat/completions", this::handleChat);
        this.server.createContext("/healthz", this::handleHealth);
        this.server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "mock-blockgen-ai");
            t.setDaemon(true);
            return t;
        }));
    }

    public void start() {
        server.start();
    }

    public void stop() {
        server.stop(0);
    }

    /** Actual bound port (differs from requested when {@code 0} = ephemeral). */
    public int boundPort() {
        return server.getAddress().getPort();
    }

    public int requestedPort() {
        return requestedPort;
    }

    /** Whether {@code --distinct-sequence} colour assignment is enabled. */
    public boolean distinctSequence() {
        return distinctSequence;
    }

    public void setFault(Fault fault, long delayMillis) {
        this.fault = fault == null ? Fault.NONE : fault;
        this.delayMillis = Math.max(0L, delayMillis);
    }

    public long requestCount() {
        return requestCount.get();
    }

    /** Times the client went away before/during the response (cancel observation). */
    public long clientCancelCount() {
        return clientCancelCount.get();
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "{\"error\":\"method_not_allowed\"}");
            return;
        }
        respond(ex, 200, "{\"status\":\"ok\",\"mock\":\"fugu-blockgen-mock-ai\"}");
    }

    private void handleChat(HttpExchange ex) throws IOException {
        requestCount.incrementAndGet();
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            respond(ex, 405, "{\"error\":\"method_not_allowed\"}");
            return;
        }
        // Bounded streaming read (patrol P-3): never materialize more than
        // MAX_REQUEST_BYTES + 1 bytes; an over-limit body is refused with 413
        // as soon as the cap is crossed instead of after a full readAllBytes().
        String body;
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = readBounded(in, MAX_REQUEST_BYTES);
            if (bytes == null) {
                respond(ex, 413, "{\"error\":\"request_too_large\"}");
                return;
            }
            body = new String(bytes, StandardCharsets.UTF_8);
        }
        // Per-request fault override for P2 injection without restart. The
        // header value is a fault selector only; it is never logged.
        Fault effective = fault;
        long effectiveDelay = delayMillis;
        String override = ex.getRequestHeaders().getFirst("X-Mock-Fault");
        if (override != null) {
            String v = override.trim().toLowerCase(Locale.ROOT);
            if (v.startsWith("delay:")) {
                effective = Fault.DELAY;
                try {
                    effectiveDelay = Long.parseLong(v.substring("delay:".length()).trim());
                } catch (NumberFormatException ignored) {
                    effectiveDelay = 0L;
                }
            } else if (v.equals("error500")) {
                effective = Fault.ERROR_500;
            } else if (v.equals("error429")) {
                effective = Fault.ERROR_429;
            } else if (v.equals("malformed")) {
                effective = Fault.MALFORMED;
            } else if (v.equals("none")) {
                effective = Fault.NONE;
                effectiveDelay = 0L;
            }
        }
        if (effective == Fault.DELAY && effectiveDelay > 0) {
            try {
                Thread.sleep(Math.min(effectiveDelay, 60_000L));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                clientCancelCount.incrementAndGet();
                return;
            }
        }
        try {
            switch (effective) {
                case ERROR_500 -> respond(ex, 500, "{\"error\":\"mock_ai_error_500\"}");
                case ERROR_429 -> respond(ex, 429, "{\"error\":\"mock_ai_error_429\"}");
                case MALFORMED -> respond(ex, 200, "this-is-not-json");
                default -> respond(ex, 200, chatCompletionJsonForRequest(body));
            }
        } catch (IOException clientGone) {
            // Client cancelled (timeout / worker cancel): count it, never retry.
            clientCancelCount.incrementAndGet();
        }
    }

    /** Extra bytes discarded (never buffered) after the cap trips, so the 413 can be delivered on a clean EOF boundary. */
    private static final long MAX_DRAIN_AFTER_LIMIT_BYTES = 64L * 1024 * 1024;

    /**
     * Reads at most {@code maxBytes + 1} bytes into memory: returns the body
     * when it fits, or {@code null} as soon as byte {@code maxBytes + 1}
     * arrives (the caller then answers 413). After the cap trips the rest of
     * the stream is drained-and-discarded (bounded, never buffered) up to
     * {@link #MAX_DRAIN_AFTER_LIMIT_BYTES}; answering mid-body with unread
     * bytes pending would reset the connection and the 413 would be lost.
     */
    static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes + 1, 8192));
        byte[] buf = new byte[8192];
        int limit = maxBytes + 1;
        int total = 0;
        while (total < limit) {
            int n = in.read(buf, 0, Math.min(buf.length, limit - total));
            if (n < 0) {
                break;
            }
            if (n == 0) {
                continue;
            }
            total += n;
            if (total > maxBytes) {
                drainAfterLimit(in, buf);
                return null;
            }
            out.write(buf, 0, n);
        }
        return total > maxBytes ? null : out.toByteArray();
    }

    private static void drainAfterLimit(InputStream in, byte[] buf) throws IOException {
        long drained = 0;
        while (drained < MAX_DRAIN_AFTER_LIMIT_BYTES) {
            int wanted = (int) Math.min(buf.length, MAX_DRAIN_AFTER_LIMIT_BYTES - drained);
            int n = in.read(buf, 0, wanted);
            if (n < 0) {
                return;
            }
            drained += n;
        }
    }

    private static void respond(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    /**
     * Deterministic completion: resolution edge is read from the worker prompt
     * ({@code Resolution edge: N}); everything else is a fixed fixture. The
     * prompt text itself is never stored or logged.
     */
    static String chatCompletionJson(String requestBody) {
        return chatCompletionJson(requestBody, FIXED_COLOR_RGB);
    }

    static String chatCompletionJson(String requestBody, int colorRgb) {
        int edge = 16;
        if (requestBody != null) {
            Matcher m = EDGE_PATTERN.matcher(requestBody);
            if (m.find()) {
                edge = Integer.parseInt(m.group(1));
            }
        }
        String ast = deterministicAstJson(edge, colorRgb);
        return "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":"
                + jsonString(ast) + "}}]}";
    }

    /**
     * Per-request completion. Default (flag off) keeps the fixed {@code 11250678}
     * colour for every request exactly as before. With {@code --distinct-sequence},
     * the atomic counter assigns request sequence {@code N} (1-based) the colour
     * {@code (11250678 + (N - 1)) &amp; 0xFFFFFF} (N=1: {@code 11250678}, N=2:
     * {@code 11250679}, ...), so concurrent requests never share a sequence slot.
     */
    String chatCompletionJsonForRequest(String requestBody) {
        if (!distinctSequence) {
            return chatCompletionJson(requestBody);
        }
        long n = distinctSequenceCounter.incrementAndGet();
        int colorRgb = (int) ((FIXED_COLOR_RGB + (n - 1L)) & 0xFFFFFFL);
        return chatCompletionJson(requestBody, colorRgb);
    }

    /** Fixed 1x1x1 cube {@code CustomModelAst} fixture with a single material {@code "m"}. */
    static String deterministicAstJson(int edge) {
        return deterministicAstJson(edge, FIXED_COLOR_RGB);
    }

    static String deterministicAstJson(int edge, int colorRgb) {
        String res = switch (edge) {
            case 32 -> "R32";
            case 64 -> "R64";
            default -> "R16";
        };
        // FILL requires only colorRgb (CustomModelAst texture-op validation).
        return "{\"astVersion\":1,\"footprint\":{\"widthCells\":1,\"depthCells\":1},"
                + "\"resolution\":\"" + res + "\","
                + "\"materials\":[{\"id\":\"m\",\"colorRgb\":" + colorRgb
                + ",\"metallic\":0,\"roughness\":128,"
                + "\"texture\":[{\"kind\":\"FILL\",\"colorRgb\":" + colorRgb + "}]}],"
                + "\"vertices\":["
                + "[0,0,0],[16,0,0],[16,0,16],[0,0,16],"
                + "[0,16,0],[16,16,0],[16,16,16],[0,16,16]],"
                + "\"polygons\":["
                + "{\"vertices\":[0,3,2,1],\"material\":\"m\"},"
                + "{\"vertices\":[4,5,6,7],\"material\":\"m\"},"
                + "{\"vertices\":[0,1,5,4],\"material\":\"m\"},"
                + "{\"vertices\":[2,3,7,6],\"material\":\"m\"},"
                + "{\"vertices\":[0,4,7,3],\"material\":\"m\"},"
                + "{\"vertices\":[1,2,6,5],\"material\":\"m\"}]}";
    }

    private static String jsonString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        int port = 0;
        long delay = 0L;
        Fault fault = Fault.NONE;
        boolean distinctSequence = false;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("--port") && i + 1 < args.length) {
                port = Integer.parseInt(args[++i]);
            } else if (a.equals("--delay-ms") && i + 1 < args.length) {
                delay = Long.parseLong(args[++i]);
                fault = Fault.DELAY;
            } else if (a.equals("--fault") && i + 1 < args.length) {
                fault = Fault.valueOf(args[++i].trim().toUpperCase(Locale.ROOT));
            } else if (a.equals("--distinct-sequence")) {
                distinctSequence = true;
            } else if (a.equals("--help") || a.equals("-h")) {
                System.out.println("usage: MockBlockGenAiServer [--port N] [--fault NONE|ERROR_500|ERROR_429|MALFORMED|DELAY] [--delay-ms N] [--distinct-sequence]");
                System.out.println("binds 127.0.0.1 only; ports 28895 and 8787 are refused");
                System.out.println("--distinct-sequence: request N (1-based) returns colour (11250678 + N - 1) & 0xFFFFFF instead of the fixed 11250678");
                return;
            } else {
                System.err.println("MOCK_AI_FAIL unknown arg: " + a);
                System.exit(2);
            }
        }
        MockBlockGenAiServer server = new MockBlockGenAiServer(port, fault, delay, distinctSequence);
        server.start();
        if (distinctSequence) {
            System.out.printf(Locale.ROOT, "MOCK_AI_LISTENING host=127.0.0.1 port=%d fault=%s distinctSequence=true%n",
                    server.boundPort(), fault.name());
        } else {
            System.out.printf(Locale.ROOT, "MOCK_AI_LISTENING host=127.0.0.1 port=%d fault=%s%n",
                    server.boundPort(), fault.name());
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            System.out.printf(Locale.ROOT,
                    "MOCK_AI_STOPPED requests=%d clientCancels=%d%n",
                    server.requestCount(), server.clientCancelCount());
        }));
        Object lock = new Object();
        synchronized (lock) {
            lock.wait();
        }
    }
}
