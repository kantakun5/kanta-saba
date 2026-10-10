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
import java.util.List;
import java.util.concurrent.Executors;

/**
 * External EconomyProposalWorker (S10-2). Aggregate JSON in → signed proposal out. Optional Kimi;
 * always schema-validated before sign. No DB credentials.
 */
public final class EconomyProposalWorkerMain {
    private static final String POLICY_COMMON =
            """
            Policy (operator intent — follow strictly):
            - Change ONLY Price Oracle item prices (targetType "price", targetId like minecraft:diamond).
            - Do NOT propose job pay, Jobs multipliers, tax rates, mint/SOURCE, or any non-item-price lever.
            - The aggregate JSON includes catalog[]: {id,p,v} live Oracle prices. Use p as `current`.
              Only propose targetIds that appear in catalog[]. Never invent items or reuse stale anchors.
            - sourceVolumeMinor is 24h mint from system:source (jobs/rewards/shop buyback).
              sinkVolumeMinor is 24h burn to system:sink (server shop purchases). Both are non-negative.
            - Priority: moderate item price INCREASES so shops/villagers track a growing economy.
            - Price DECREASES are rare: only when aggregate clearly shows runaway SOURCE vs SINK and a specific
              staple looks too cheap to farm/sell; keep cuts small, at most one item per cycle, never broad deflation.
            - Protect player experience: gradual steps, no sharp repeated cuts on staples; when unsure prefer a small
              increase or proposals=[] with noChangeReason rather than aggressive nerfs.
            """;

    private static final String SYSTEM_PROMPT_STEADY =
            """
            You are Fugu EconomyProposalWorker. Analyze ONLY the anonymous aggregate JSON.
            """
                    + POLICY_COMMON
                    + """
            Return ONE JSON object with keys:
            analysisPeriod (string),
            observations (array of {metric,value,confidence}),
            proposals (array of {targetType,targetId,current,proposed,risk}),
            warnings (string array),
            noChangeReason (string).
            Rules:
            - targetType must be "price"; targetId like minecraft:diamond
            - risk must be low|medium|high
            - each price change abs(proposed-current)/current must be <= 0.03
            - confidence in [0,1]; metric names snake_case letters/digits/_
            - no URLs, SQL, commands, scripts, player names, or UUIDs
            - if recommending no change, proposals=[] and set noChangeReason
            - prefer 1–4 item price INCREASES within +1% to +3% on catalog staples (basket + ores); decreases only per Policy above
            - include observations for gini, player_count, total_supply_minor, source_volume_minor, sink_volume_minor, basket_index from the input when present
            """;

    private static final String SYSTEM_PROMPT_BOOTSTRAP =
            """
            You are Fugu EconomyProposalWorker (EARLY-GAME BOOTSTRAP). Analyze ONLY the anonymous aggregate JSON.
            """
                    + POLICY_COMMON
                    + """
            Return ONE JSON object with keys:
            analysisPeriod (string),
            observations (array of {metric,value,confidence}),
            proposals (array of {targetType,targetId,current,proposed,risk}),
            warnings (string array),
            noChangeReason (string).
            Rules:
            - targetType must be "price"; targetId like minecraft:diamond
            - risk must be low|medium|high
            - NO ±3% price cap during bootstrap — large moves are allowed (proposed must stay > 0)
            - prefer meaningful UPWARD early-game swings (+10% to +30%) on 1–4 catalog staples; downward only per Policy
            - confidence in [0,1]; metric names snake_case letters/digits/_
            - no URLs, SQL, commands, scripts, player names, or UUIDs
            - if recommending no change, proposals=[] and set noChangeReason
            - include observations for gini, player_count, total_supply_minor, source_volume_minor, sink_volume_minor, basket_index from the input when present
            """;

    private static String systemPrompt() {
        return ProposalSchemaValidator.bootstrapActive()
                ? SYSTEM_PROMPT_BOOTSTRAP
                : SYSTEM_PROMPT_STEADY;
    }

    public static void main(String[] args) throws Exception {
        int port = 8788;
        String secret = "dev-only-change-me";
        String deploymentId = "deploy-s3-paper-26.2-87";
        Path secretFile = Path.of("proposal-secret.txt");
        Path kimiKeyFile = Path.of("kimi-api-key.txt");
        String kimiKey = "";
        String kimiBase = KimiClient.DEFAULT_BASE;
        String kimiModel = KimiClient.DEFAULT_MODEL;
        boolean kimiRequired = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--secret" -> secret = args[++i];
                case "--secret-file" -> secretFile = Path.of(args[++i]);
                case "--deployment-id" -> deploymentId = args[++i];
                case "--kimi-key" -> kimiKey = args[++i];
                case "--kimi-key-file" -> kimiKeyFile = Path.of(args[++i]);
                case "--kimi-base-url" -> kimiBase = args[++i];
                case "--kimi-model" -> kimiModel = args[++i];
                case "--kimi-required" -> kimiRequired = true;
                default -> throw new IllegalArgumentException("unknown arg: " + args[i]);
            }
        }
        if ((secret == null || secret.isBlank() || "dev-only-change-me".equals(secret))
                && Files.isRegularFile(secretFile)) {
            secret = Files.readString(secretFile).trim();
        }
        if (kimiKey == null || kimiKey.isBlank()) {
            String env = System.getenv("MOONSHOT_API_KEY");
            if (env == null || env.isBlank()) {
                env = System.getenv("KIMI_API_KEY");
            }
            if (env != null && !env.isBlank()) {
                kimiKey = env.trim();
            } else if (Files.isRegularFile(kimiKeyFile)) {
                kimiKey = Files.readString(kimiKeyFile).trim();
            }
        }
        final String hmacSecret = secret;
        final String dep = deploymentId;
        final KimiClient kimi =
                (kimiKey != null && !kimiKey.isBlank())
                        ? new KimiClient(kimiKey, kimiBase, kimiModel)
                        : null;
        final boolean requireKimi = kimiRequired;
        if (requireKimi && kimi == null) {
            throw new IllegalStateException("kimi-required but no API key (file/env/--kimi-key)");
        }
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        String health =
                "{\"ok\":true,\"service\":\"EconomyProposalWorker\",\"kimi\":"
                        + (kimi != null)
                        + ",\"model\":\""
                        + (kimi != null ? kimi.model() : "none")
                        + "\",\"mode\":\""
                        + (kimi != null ? "kimi" : "aggregate-heuristic")
                        + "\"}";
        server.createContext("/health", ex -> writeJson(ex, 200, health));
        server.createContext(
                "/v1/propose",
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    try {
                        ProposalDocument doc = buildProposal(hmacSecret, dep, body, kimi, requireKimi);
                        writeJson(ex, 200, "{\"ok\":true,\"proposal\":" + doc.toJson() + "}");
                    } catch (Exception err) {
                        System.err.println("propose error: " + err.getMessage());
                        writeJson(
                                ex,
                                500,
                                "{\"ok\":false,\"code\":\"PROPOSE_FAIL\",\"detail\":\""
                                        + esc(err.getMessage())
                                        + "\"}");
                    }
                });
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();
        System.out.println(
                "EconomyProposalWorker listening on http://127.0.0.1:"
                        + port
                        + " deployment="
                        + dep
                        + " mode="
                        + (kimi != null ? "kimi/" + kimi.model() : "aggregate-heuristic"));
    }

    static ProposalDocument buildProposal(
            String secret, String deploymentId, String aggregateJson, KimiClient kimi, boolean requireKimi)
            throws Exception {
        long now = Instant.now().getEpochSecond();
        if (aggregateJson == null || aggregateJson.isBlank() || "{}".equals(aggregateJson.trim())) {
            ProposalDocument fixture = ProposalDocument.fixtureSigned(secret, deploymentId, now);
            assertSchema(fixture);
            return fixture;
        }
        if (kimi != null) {
            try {
                ProposalDocument fromKimi = fromKimi(secret, deploymentId, now, aggregateJson, kimi);
                assertSchema(fromKimi);
                return fromKimi;
            } catch (Exception ex) {
                System.err.println("kimi failed, fallback heuristic: " + ex.getMessage());
                if (requireKimi) {
                    throw ex;
                }
            }
        }
        ProposalDocument heuristic = heuristic(secret, deploymentId, now, aggregateJson, kimi != null);
        assertSchema(heuristic);
        return heuristic;
    }

    private static ProposalDocument fromKimi(
            String secret, String deploymentId, long now, String aggregateJson, KimiClient kimi)
            throws Exception {
        String user =
                "Anonymous aggregate JSON follows. Use catalog[].p as current for any price proposal. "
                        + "Only propose targetIds present in catalog[]. Produce the proposal analysis JSON only.\n"
                        + aggregateJson;
        String raw = kimi.completeJson(systemPrompt(), user);
        String analysisJson = KimiClient.unwrapJson(raw);
        ProposalDocument draft = ProposalDocument.parseAnalysisJson(analysisJson);
        ProposalSchemaValidator.Result v =
                ProposalSchemaValidator.validate(
                        draft.analysisPeriod(),
                        draft.observations(),
                        draft.proposals(),
                        draft.warnings(),
                        draft.noChangeReason());
        if (!v.ok()) {
            throw new IllegalArgumentException("kimi schema " + v.code() + " " + v.detail());
        }
        List<String> warnings = new ArrayList<>(draft.warnings());
        if (!warnings.contains("kimi-" + kimi.model())) {
            warnings.add("kimi-" + kimi.model());
        }
        return ProposalDocument.fromAnalysisSigned(
                secret,
                deploymentId,
                now,
                draft.analysisPeriod(),
                draft.observations(),
                draft.proposals(),
                warnings,
                draft.noChangeReason());
    }

    private static ProposalDocument heuristic(
            String secret, String deploymentId, long now, String aggregateJson, boolean kimiConfigured) {
        double gini = num(aggregateJson, "gini", 0.41);
        int players = (int) num(aggregateJson, "playerCount", 0);
        long supply = (long) num(aggregateJson, "totalSupplyMinor", 0);
        long source = (long) num(aggregateJson, "sourceVolumeMinor", 0);
        long sink = (long) num(aggregateJson, "sinkVolumeMinor", 0);
        double basket = num(aggregateJson, "basketIndex", 1.0);
        List<ProposalDocument.CatalogPrice> catalog = ProposalDocument.parseCatalog(aggregateJson);
        List<String> warnings = new ArrayList<>();
        warnings.add("deterministic-heuristic-no-kimi");
        if (kimiConfigured) {
            warnings.add("kimi-fallback-heuristic");
        }
        if (players == 0) {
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
                gini,
                players,
                supply,
                source,
                sink,
                basket,
                catalog,
                period,
                warnings);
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

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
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
