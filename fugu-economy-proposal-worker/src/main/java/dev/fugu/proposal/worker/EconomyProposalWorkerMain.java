package dev.fugu.proposal.worker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * External EconomyProposalWorker. Aggregate JSON in → signed proposal out. Optional Jev; always
 * schema-validated before sign. No DB credentials. The API key is never logged.
 */
public final class EconomyProposalWorkerMain {
    public static void main(String[] args) throws Exception {
        HttpServer server = start(args);
        Thread.currentThread().join();
        server.stop(0);
    }

    static HttpServer start(String[] args) throws Exception {
        int port = 8788;
        String secret = "dev-only-change-me";
        String deploymentId = "deploy-s3-paper-26.2-87";
        Path secretFile = Path.of("proposal-secret.txt");
        Path jevKeyFile = Path.of("typesafe-api-key.txt");
        String jevBase = JevClient.DEFAULT_BASE;
        String jevModel = JevClient.DEFAULT_MODEL;
        boolean jevRequired = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--secret" -> secret = args[++i];
                case "--secret-file" -> secretFile = Path.of(args[++i]);
                case "--deployment-id" -> deploymentId = args[++i];
                case "--jev-key-file" -> jevKeyFile = Path.of(args[++i]);
                case "--jev-base-url" -> jevBase = args[++i];
                case "--jev-model" -> jevModel = args[++i];
                case "--jev-required" -> jevRequired = true;
                default -> throw new IllegalArgumentException("unknown arg: " + args[i]);
            }
        }
        if ((secret == null || secret.isBlank() || "dev-only-change-me".equals(secret))
                && Files.isRegularFile(secretFile)) {
            secret = Files.readString(secretFile).trim();
        }
        String jevKey = envKey("TYPESAFE_API_KEY");
        if (jevKey.isBlank()) {
            jevKey = readKeyFile(jevKeyFile);
        }
        final String hmacSecret = secret;
        final String dep = deploymentId;
        final boolean requireJev = jevRequired;
        final JevClient jev = jevKey.isBlank() ? null : new JevClient(jevKey, jevBase, jevModel);
        if (requireJev && jev == null) {
            throw new IllegalStateException(
                    "jev-required but no API key (TYPESAFE_API_KEY or --jev-key-file)");
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext(
                "/health",
                ex -> writeJson(ex, 200, healthJson(jev)));
        server.createContext(
                "/v1/propose",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    try {
                        ProposalDocument doc =
                                buildProposal(hmacSecret, dep, body, jev, requireJev);
                        writeJson(ex, 200, "{\"ok\":true,\"proposal\":" + doc.toJson() + "}");
                    } catch (Exception err) {
                        System.err.println("propose error: " + safe(err.getMessage()));
                        writeJson(
                                ex,
                                500,
                                "{\"ok\":false,\"code\":\"PROPOSE_FAIL\",\"detail\":\""
                                        + esc(safe(err.getMessage()))
                                        + "\"}");
                    }
                });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        System.out.println(
                "EconomyProposalWorker listening on http://127.0.0.1:"
                        + server.getAddress().getPort()
                        + " deployment="
                        + dep
                        + " mode="
                        + (jev != null ? "jev/" + jev.model() : "aggregate-heuristic"));
        return server;
    }

    static String healthJson(JevClient jev) {
        boolean on = jev != null;
        return "{\"ok\":true,\"service\":\"EconomyProposalWorker\",\"mode\":\""
                + (on ? "jev" : "aggregate-heuristic")
                + "\",\"model\":\""
                + esc(on ? jev.model() : "none")
                + "\",\"input_tokens\":"
                + (on ? jev.lastInputTokens() : 0)
                + ",\"output_tokens\":"
                + (on ? jev.lastOutputTokens() : 0)
                + "}";
    }

    static ProposalDocument buildProposal(
            String secret, String deploymentId, String aggregateJson, JevClient jev, boolean requireJev)
            throws Exception {
        long now = Instant.now().getEpochSecond();
        if (aggregateJson == null || aggregateJson.isBlank() || "{}".equals(aggregateJson.trim())) {
            ProposalDocument fixture = ProposalDocument.fixtureSigned(secret, deploymentId, now);
            assertSchema(fixture);
            return fixture;
        }
        List<ProposalDocument.CatalogPrice> catalog = ProposalDocument.parseCatalog(aggregateJson);
        if (jev != null && !catalog.isEmpty()) {
            try {
                ProposalDocument fromJev =
                        fromJev(secret, deploymentId, now, aggregateJson, catalog, jev);
                assertSchema(fromJev);
                return fromJev;
            } catch (Exception ex) {
                System.err.println("jev failed, fallback heuristic: " + safe(ex.getMessage()));
                if (requireJev) {
                    throw ex;
                }
            }
        }
        ProposalDocument heuristic =
                heuristic(secret, deploymentId, now, aggregateJson, jev != null && !catalog.isEmpty());
        assertSchema(heuristic);
        return heuristic;
    }

    private static ProposalDocument fromJev(
            String secret,
            String deploymentId,
            long now,
            String aggregateJson,
            List<ProposalDocument.CatalogPrice> catalog,
            JevClient jev)
            throws Exception {
        String state = aggregateJson.trim();
        JsonMini.JsonValue parsed = JsonMini.parse(state);
        if (parsed.kind() != JsonMini.JsonValue.Kind.OBJECT) {
            throw new IOException("aggregate is not an object");
        }
        Map<String, Double> prices = new LinkedHashMap<>();
        for (ProposalDocument.CatalogPrice item : catalog) {
            if (item.targetId() != null && item.price() > 0 && Double.isFinite(item.price())) {
                prices.putIfAbsent(item.targetId(), item.price());
            }
        }
        if (prices.isEmpty()) {
            throw new IOException("empty catalog");
        }
        Map<String, JevAssembly.ScoreAnswer> answers = jev.evaluate(state, prices);
        String period = "live-" + Instant.ofEpochSecond(now).toString().substring(0, 10);
        return JevAssembly.assemble(
                secret,
                deploymentId,
                now,
                period,
                metrics(aggregateJson),
                catalog,
                jev.model(),
                answers);
    }

    private static ProposalDocument heuristic(
            String secret, String deploymentId, long now, String aggregateJson, boolean jevConfigured) {
        JevAssembly.Metrics m = metrics(aggregateJson);
        List<ProposalDocument.CatalogPrice> catalog = ProposalDocument.parseCatalog(aggregateJson);
        List<String> warnings = new ArrayList<>();
        warnings.add("deterministic-heuristic");
        if (jevConfigured) {
            warnings.add("jev-fallback-heuristic");
        }
        if (m.playerCount() == 0) {
            warnings.add("empty-player-set");
        }
        if (catalog.isEmpty()) {
            warnings.add("empty-catalog");
        }
        String period = "live-" + Instant.ofEpochSecond(now).toString().substring(0, 10);
        return ProposalDocument.fromAggregateSigned(
                secret,
                deploymentId,
                now,
                m.gini(),
                m.playerCount(),
                m.totalSupplyMinor(),
                m.sourceVolumeMinor(),
                m.sinkVolumeMinor(),
                m.basketIndex(),
                catalog,
                period,
                warnings);
    }

    static JevAssembly.Metrics metrics(String json) {
        return new JevAssembly.Metrics(
                num(json, "gini", 0.41),
                (int) num(json, "playerCount", 0),
                (long) num(json, "totalSupplyMinor", 0),
                (long) num(json, "sourceVolumeMinor", 0),
                (long) num(json, "sinkVolumeMinor", 0),
                num(json, "basketIndex", 1.0));
    }

    static String readKeyFile(Path path) throws IOException {
        if (path == null || !Files.isRegularFile(path)) {
            return "";
        }
        String text = Files.readString(path, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        int nl = text.indexOf('\n');
        if (nl >= 0) {
            text = text.substring(0, nl);
        }
        return text.trim();
    }

    private static String envKey(String name) {
        String env = System.getenv(name);
        return env == null ? "" : env.trim();
    }

    private static void assertSchema(ProposalDocument doc) {
        ProposalSchemaValidator.Result v = ProposalSchemaValidator.validateDocument(doc);
        if (!v.ok()) {
            throw new IllegalStateException("local schema " + v.code() + " " + v.detail());
        }
    }

    private static double num(String json, String key, double def) {
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        if (i < 0) {
            return def;
        }
        int start = i + needle.length();
        int end = start;
        while (end < json.length() && isJsonNumberChar(json.charAt(end))) {
            end++;
        }
        try {
            return Double.parseDouble(json.substring(start, end));
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private static boolean isJsonNumberChar(char ch) {
        return Character.isDigit(ch)
                || ch == '.'
                || ch == '-'
                || ch == '+'
                || ch == 'e'
                || ch == 'E';
    }

    private static String safe(String s) {
        if (s == null) {
            return "";
        }
        return s.replaceAll("(?i)bearer\\s+\\S+", "Bearer [redacted]");
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ");
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
