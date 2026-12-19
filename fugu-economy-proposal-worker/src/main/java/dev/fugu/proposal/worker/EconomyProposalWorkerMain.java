package dev.fugu.proposal.worker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import dev.fugu.proposal.ProposalSecretPolicy;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * External EconomyProposalWorker. Aggregate JSON in → signed proposal out. Optional Jev; always
 * schema-validated before sign. No DB credentials. The API key is never logged.
 */
public final class EconomyProposalWorkerMain {
    static final String DEV_SECRET = ProposalSecretPolicy.DEV_SECRET;

    /** Running server plus the resources that must be closed on shutdown. Close is idempotent. */
    record Running(HttpServer server, ExecutorService pool, JevClient jev) implements AutoCloseable {
        @Override
        public void close() {
            if (server != null) {
                try {
                    server.stop(0);
                } catch (Throwable ignored) {
                    // Best-effort shutdown: remaining resources must still be closed.
                }
            }
            if (pool != null) {
                try {
                    pool.shutdownNow();
                } catch (Throwable ignored) {
                    // Best-effort shutdown.
                }
            }
            if (jev != null) {
                try {
                    jev.close();
                } catch (Throwable ignored) {
                    // Best-effort shutdown.
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        for (String arg : args) {
            if ("--jev-diagnose".equals(arg)) {
                runDiagnose(args);
                return;
            }
        }
        Running running = startRunning(args);
        Runtime.getRuntime()
                .addShutdownHook(
                        new Thread(
                                () -> {
                                    try {
                                        running.close();
                                    } catch (Throwable ignored) {
                                        // Shutdown hook must never fail noisily.
                                    }
                                },
                                "economy-worker-shutdown"));
        Thread.currentThread().join();
    }

    static HttpServer start(String[] args) throws Exception {
        return startRunning(args).server();
    }

    static Running startRunning(String[] args) throws Exception {
        JevAssembly.TradeGate tradeGate = parseTradeGate(args);
        int port = 8788;
        String secret = DEV_SECRET;
        String deploymentId = "deploy-s3-paper-26.2-87";
        Path secretFile = Path.of("proposal-secret.txt");
        Path jevKeyFile = Path.of("typesafe-api-key.txt");
        String jevBase = JevClient.DEFAULT_BASE;
        String jevModel = JevClient.DEFAULT_MODEL;
        boolean jevRequired = false;
        boolean production = isProductionEnv();
        for (int i = 0; i < args.length; i++) {
            if (isTradeGateFlag(args[i])) {
                requiredArg(args, i + 1, args[i]);
                i++;
                continue;
            }
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(requiredArg(args, ++i, "--port"));
                case "--secret" -> secret = requiredArg(args, ++i, "--secret");
                case "--secret-file" -> secretFile = Path.of(requiredArg(args, ++i, "--secret-file"));
                case "--deployment-id" -> deploymentId = requiredArg(args, ++i, "--deployment-id");
                case "--jev-key-file" -> jevKeyFile = Path.of(requiredArg(args, ++i, "--jev-key-file"));
                case "--jev-base-url" -> jevBase = requiredArg(args, ++i, "--jev-base-url");
                case "--jev-model" -> jevModel = requiredArg(args, ++i, "--jev-model");
                case "--jev-required" -> jevRequired = true;
                case "--production" -> production = true;
                default -> throw new IllegalArgumentException("unknown arg: " + args[i]);
            }
        }
        if ((secret == null || secret.isBlank() || DEV_SECRET.equals(secret))
                && Files.isRegularFile(secretFile)) {
            secret = readKeyFile(secretFile);
        }
        validateSecret(secret, production);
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
        final Semaphore proposeGate = new Semaphore(2);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.createContext(
                "/health",
                ex -> writeJson(ex, 200, healthJson(jev)));
        server.createContext(
                "/v1/propose",
                ex -> {
                    try {
                        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                            writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                            return;
                        }
                        String supplied = ex.getRequestHeaders().getFirst("X-Fugu-Proposal-Secret");
                        if (!secretMatches(supplied, hmacSecret)) {
                            writeJson(ex, 401, "{\"ok\":false,\"code\":\"NO_AUTH\"}");
                            return;
                        }
                        String length = ex.getRequestHeaders().getFirst("Content-Length");
                        if (length != null) {
                            try {
                                if (Long.parseLong(length) > 1_048_576L) {
                                    writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                                    return;
                                }
                            } catch (NumberFormatException ignored) {
                                // The limited reader below handles malformed lengths.
                            }
                        }
                        if (!proposeGate.tryAcquire()) {
                            writeJson(ex, 429, "{\"ok\":false,\"code\":\"BUSY\"}");
                            return;
                        }
                        try {
                            byte[] raw = ex.getRequestBody().readNBytes(1_048_577);
                            if (raw.length > 1_048_576) {
                                writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                                return;
                            }
                            String body = new String(raw, StandardCharsets.UTF_8);
                            ProposalDocument doc =
                                    buildProposal(hmacSecret, dep, body, jev, requireJev, tradeGate);
                            writeJson(ex, 200, "{\"ok\":true,\"proposal\":" + doc.toJson() + "}");
                        } catch (Throwable err) {
                            writeProposeFail(ex, err);
                        } finally {
                            proposeGate.release();
                        }
                    } catch (Throwable err) {
                        writeProposeFail(ex, err);
                    } finally {
                        try {
                            ex.close();
                        } catch (Throwable ignored) {
                            // Already closed or response already sent; nothing else to do.
                        }
                    }
                });
        int threads = Math.max(4, Math.min(16, Runtime.getRuntime().availableProcessors() * 2));
        AtomicInteger threadSeq = new AtomicInteger();
        ExecutorService pool =
                Executors.newFixedThreadPool(
                        threads,
                        r -> {
                            Thread t = new Thread(r, "economy-worker-" + threadSeq.incrementAndGet());
                            t.setDaemon(true);
                            return t;
                        });
        server.setExecutor(pool);
        server.start();
        System.out.println(
                "EconomyProposalWorker listening on http://127.0.0.1:"
                        + server.getAddress().getPort()
                        + " deployment="
                        + dep
                        + " mode="
                        + (jev != null ? "jev/" + jev.model() : "aggregate-heuristic"));
        return new Running(server, pool, jev);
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
        return buildProposal(
                secret, deploymentId, aggregateJson, jev, requireJev, JevAssembly.TradeGate.DEFAULT);
    }

    static ProposalDocument buildProposal(
            String secret,
            String deploymentId,
            String aggregateJson,
            JevClient jev,
            boolean requireJev,
            JevAssembly.TradeGate tradeGate)
            throws Exception {
        if (tradeGate == null) {
            throw new IllegalArgumentException("gate");
        }
        long now = Instant.now().getEpochSecond();
        if (aggregateJson == null || aggregateJson.isBlank() || "{}".equals(aggregateJson.trim())) {
            ProposalDocument fixture = ProposalDocument.fixtureSigned(secret, deploymentId, now);
            assertSchema(fixture);
            return fixture;
        }
        // The aggregate is JSON by contract: reject unparseable or over-deep input here
        // (IllegalArgumentException) instead of fabricating a proposal by string scraping.
        // The HTTP handler turns this into a 500 PROPOSE_FAIL response.
        JsonMini.parse(aggregateJson);
        List<ProposalDocument.CatalogPrice> catalog = ProposalDocument.parseCatalog(aggregateJson);
        if (jev != null && !catalog.isEmpty()) {
            try {
                ProposalDocument fromJev =
                        fromJev(secret, deploymentId, now, aggregateJson, catalog, jev, tradeGate);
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
                heuristic(
                        secret,
                        deploymentId,
                        now,
                        aggregateJson,
                        jev != null && !catalog.isEmpty(),
                        tradeGate);
        assertSchema(heuristic);
        return heuristic;
    }

    private static ProposalDocument fromJev(
            String secret,
            String deploymentId,
            long now,
            String aggregateJson,
            List<ProposalDocument.CatalogPrice> catalog,
            JevClient jev,
            JevAssembly.TradeGate tradeGate)
            throws Exception {
        String state = aggregateJson.trim();
        JsonMini.JsonValue parsed = JsonMini.parse(state);
        if (parsed.kind() != JsonMini.JsonValue.Kind.OBJECT) {
            throw new IOException("aggregate is not an object");
        }
        Map<String, Double> prices = catalogPrices(catalog);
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
                answers,
                JevClient.tradeSignals(state, tradeGate));
    }

    private static ProposalDocument heuristic(
            String secret,
            String deploymentId,
            long now,
            String aggregateJson,
            boolean jevConfigured,
            JevAssembly.TradeGate tradeGate) {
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
        JevAssembly.TradeSignals signals = JevClient.tradeSignals(aggregateJson, tradeGate);
        Map<String, long[]> activity = null;
        if (signals != null) {
            activity = new LinkedHashMap<>();
            for (Map.Entry<String, JevAssembly.ItemSignals> entry : signals.byId().entrySet()) {
                JevAssembly.ItemSignals row = entry.getValue();
                activity.put(
                        entry.getKey(),
                        new long[] {
                            row.trades(), SaturatingMath.saturatedAdd(row.buyQty(), row.sellQty())
                        });
            }
        }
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
                activity,
                tradeGate.minTrades(),
                tradeGate.minQty(),
                period,
                warnings);
    }

    /**
     * One real System One call, then a per-item hold file. Does not start the HTTP server and does
     * not apply anything. The API key is never written to the file or to stdout.
     */
    static void runDiagnose(String[] args) throws Exception {
        JevAssembly.TradeGate tradeGate = parseTradeGate(args);
        Path out = null;
        Path aggregateFile = null;
        Path jevKeyFile = Path.of("typesafe-api-key.txt");
        String jevBase = JevClient.DEFAULT_BASE;
        String jevModel = JevClient.DEFAULT_MODEL;
        String aggregateSource = "";
        for (int i = 0; i < args.length; i++) {
            if (isTradeGateFlag(args[i])) {
                requiredArg(args, i + 1, args[i]);
                i++;
                continue;
            }
            switch (args[i]) {
                case "--jev-diagnose" -> out = Path.of(requiredArg(args, ++i, "--jev-diagnose"));
                case "--aggregate-file" ->
                        aggregateFile = Path.of(requiredArg(args, ++i, "--aggregate-file"));
                case "--aggregate-source" ->
                        aggregateSource = requiredArg(args, ++i, "--aggregate-source");
                case "--jev-key-file" -> jevKeyFile = Path.of(requiredArg(args, ++i, "--jev-key-file"));
                case "--jev-base-url" -> jevBase = requiredArg(args, ++i, "--jev-base-url");
                case "--jev-model" -> jevModel = requiredArg(args, ++i, "--jev-model");
                default -> throw new IllegalArgumentException("unknown arg: " + args[i]);
            }
        }
        if (out == null) {
            throw new IllegalArgumentException("--jev-diagnose path");
        }
        if (aggregateFile == null || !Files.isRegularFile(aggregateFile)) {
            throw new IllegalArgumentException("--aggregate-file");
        }
        String jevKey = envKey("TYPESAFE_API_KEY");
        if (jevKey.isBlank()) {
            jevKey = readKeyFile(jevKeyFile);
        }
        if (jevKey.isBlank()) {
            throw new IllegalStateException("no API key (TYPESAFE_API_KEY or --jev-key-file)");
        }
        String aggregate = Files.readString(aggregateFile, StandardCharsets.UTF_8);
        if (aggregate.contains(jevKey)) {
            throw new IllegalStateException("refusing to send aggregate that contains the API key");
        }
        List<ProposalDocument.CatalogPrice> catalog = ProposalDocument.parseCatalog(aggregate);
        Map<String, Double> prices = catalogPrices(catalog);
        if (prices.isEmpty()) {
            throw new IllegalStateException("empty catalog");
        }
        JevClient jev = new JevClient(jevKey, jevBase, jevModel);
        try {
            Map<String, JevAssembly.ScoreAnswer> answers = jev.evaluateOnce(aggregate.trim(), prices);
            String text =
                    diagnosisReport(
                            jev.model(),
                            jev.lastInputTokens(),
                            jev.lastOutputTokens(),
                            aggregateSource,
                            jev.httpCalls(),
                            aggregate,
                            classifyAggregate(aggregate, answers, tradeGate));
            if (text.contains(jevKey)) {
                throw new IllegalStateException("refusing to write diagnosis that contains the API key");
            }
            if (out.getParent() != null) {
                Files.createDirectories(out.getParent());
            }
            Files.writeString(out, text, StandardCharsets.UTF_8);
            String written = Files.readString(out, StandardCharsets.UTF_8);
            if (written.contains(jevKey)) {
                Files.deleteIfExists(out);
                throw new IllegalStateException("refusing to keep diagnosis that contains the API key");
            }
            System.out.println(
                    "jev-diagnose items="
                            + prices.size()
                            + " httpCalls="
                            + jev.httpCalls()
                            + " input_tokens="
                            + jev.lastInputTokens()
                            + " output_tokens="
                            + jev.lastOutputTokens()
                            + " file="
                            + out.toAbsolutePath());
        } finally {
            jev.close();
        }
    }

    /**
     * Same hold labels {@code --jev-diagnose} writes. The gate uses {@code itemFlows} and, when
     * present, {@code itemHoldings} from {@code aggregate}.
     */
    static List<JevAssembly.Diagnosis> classifyAggregate(
            String aggregate, Map<String, JevAssembly.ScoreAnswer> answers, JevAssembly.TradeGate gate) {
        if (gate == null) {
            throw new IllegalArgumentException("gate");
        }
        return JevAssembly.classify(
                ProposalDocument.parseCatalog(aggregate), answers, JevClient.tradeSignals(aggregate, gate));
    }

    static JevAssembly.TradeGate parseTradeGate(String[] args) {
        JevAssembly.TradeGate defaults = JevAssembly.TradeGate.DEFAULT;
        int minTrades = defaults.minTrades();
        long minQty = defaults.minQty();
        long heavyHeld = defaults.heavyHeld();
        int heavyHolders = defaults.heavyHolders();
        double heavyCutMax = defaults.heavyCutMax();
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--min-trades" ->
                            minTrades = nonNegativeInt(requiredArg(args, ++i, "--min-trades"), "--min-trades");
                    case "--min-qty" ->
                            minQty = nonNegativeLong(requiredArg(args, ++i, "--min-qty"), "--min-qty");
                    case "--heavy-held" ->
                            heavyHeld = nonNegativeLong(requiredArg(args, ++i, "--heavy-held"), "--heavy-held");
                    case "--heavy-holders" ->
                            heavyHolders =
                                    nonNegativeInt(requiredArg(args, ++i, "--heavy-holders"), "--heavy-holders");
                    case "--heavy-cut-max" ->
                            heavyCutMax = parseHeavyCutMax(requiredArg(args, ++i, "--heavy-cut-max"));
                    default -> {
                    }
                }
            }
        }
        return new JevAssembly.TradeGate(minTrades, minQty, heavyHeld, heavyHolders, heavyCutMax);
    }

    private static boolean isTradeGateFlag(String arg) {
        return "--min-trades".equals(arg)
                || "--min-qty".equals(arg)
                || "--heavy-held".equals(arg)
                || "--heavy-holders".equals(arg)
                || "--heavy-cut-max".equals(arg);
    }

    private static String requiredArg(String[] args, int index, String flag) {
        if (index < 0 || index >= args.length) {
            throw new IllegalArgumentException("missing value for " + flag);
        }
        return args[index];
    }

    private static int nonNegativeInt(String raw, String flag) {
        long v = nonNegativeLong(raw, flag);
        if (v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(flag);
        }
        return (int) v;
    }

    private static long nonNegativeLong(String raw, String flag) {
        final long v;
        try {
            v = Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(flag);
        }
        if (v < 0) {
            throw new IllegalArgumentException(flag);
        }
        return v;
    }

    private static double parseHeavyCutMax(String raw) {
        final double v;
        try {
            v = Double.parseDouble(raw);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("heavy-cut-max");
        }
        return v;
    }

    static Map<String, Double> catalogPrices(List<ProposalDocument.CatalogPrice> catalog) {
        Map<String, Double> prices = new LinkedHashMap<>();
        if (catalog == null) {
            return prices;
        }
        for (ProposalDocument.CatalogPrice item : catalog) {
            if (item.targetId() != null && item.price() > 0 && Double.isFinite(item.price())) {
                prices.putIfAbsent(item.targetId(), item.price());
            }
        }
        return prices;
    }

    /**
     * Diagnose file for one aggregate. {@code questionShape} is {@code v4} when {@code itemHoldings}
     * is an array, and each item then carries that item's holding counts (missing ids are zero).
     */
    static String diagnosisReport(
            String model,
            long inputTokens,
            long outputTokens,
            String aggregateSource,
            int httpCalls,
            String aggregate,
            List<JevAssembly.Diagnosis> items) {
        return diagnosisJson(
                model,
                inputTokens,
                outputTokens,
                aggregateSource,
                JevClient.questionShape(aggregate),
                httpCalls,
                items,
                JevClient.readItemHoldings(aggregate));
    }

    static String diagnosisJson(
            String model,
            long inputTokens,
            long outputTokens,
            String aggregateSource,
            String questionShape,
            int httpCalls,
            List<JevAssembly.Diagnosis> items) {
        return diagnosisJson(
                model,
                inputTokens,
                outputTokens,
                aggregateSource,
                questionShape,
                httpCalls,
                items,
                null);
    }

    static String diagnosisJson(
            String model,
            long inputTokens,
            long outputTokens,
            String aggregateSource,
            String questionShape,
            int httpCalls,
            List<JevAssembly.Diagnosis> items,
            Map<String, JevClient.ItemHolding> holdings) {
        int small = 0;
        int low = 0;
        int kept = 0;
        int cut = 0;
        int rounded = 0;
        int few = 0;
        if (items != null) {
            for (JevAssembly.Diagnosis row : items) {
                switch (row.hold()) {
                    case "small_change" -> small++;
                    case "low_confidence" -> low++;
                    case "kept" -> kept++;
                    case "cut_by_top12" -> cut++;
                    case "rounded_noop" -> rounded++;
                    case "few_trades" -> few++;
                    default -> throw new IllegalArgumentException("hold");
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"model\": \"").append(esc(model)).append("\",\n");
        sb.append("  \"input_tokens\": ").append(inputTokens).append(",\n");
        sb.append("  \"output_tokens\": ").append(outputTokens).append(",\n");
        sb.append("  \"httpCalls\": ").append(httpCalls).append(",\n");
        sb.append("  \"questionShape\": \"").append(esc(questionShape)).append("\",\n");
        sb.append("  \"aggregateSource\": \"").append(esc(aggregateSource)).append("\",\n");
        sb.append("  \"itemCount\": ").append(items == null ? 0 : items.size()).append(",\n");
        sb.append("  \"totals\": {\n");
        sb.append("    \"small_change\": ").append(small).append(",\n");
        sb.append("    \"low_confidence\": ").append(low).append(",\n");
        sb.append("    \"kept\": ").append(kept).append(",\n");
        sb.append("    \"cut_by_top12\": ").append(cut).append(",\n");
        sb.append("    \"rounded_noop\": ").append(rounded).append(",\n");
        sb.append("    \"few_trades\": ").append(few).append("\n");
        sb.append("  },\n");
        sb.append(
                "  \"probabilityLevels\": [\"-3%\", \"-2%\", \"-1%\", \"0%\", \"+1%\", \"+2%\", \"+3%\"],\n");
        sb.append("  \"items\": [\n");
        if (items != null) {
            for (int n = 0; n < items.size(); n++) {
                JevAssembly.Diagnosis row = items.get(n);
                if (n > 0) {
                    sb.append(",\n");
                }
                sb.append("    {\"id\": \"").append(esc(row.id())).append('"');
                sb.append(", \"price\": ").append(num(row.price()));
                sb.append(", \"score\": ").append(num(row.score()));
                sb.append(", \"probabilities\": [");
                double[] probs = row.probabilities();
                for (int p = 0; p < probs.length; p++) {
                    if (p > 0) {
                        sb.append(", ");
                    }
                    sb.append(num(probs[p]));
                }
                sb.append("], \"confidence\": ").append(num(row.confidence()));
                sb.append(", \"percent\": ").append(num(row.percent()));
                sb.append(", \"hold\": \"").append(esc(row.hold())).append('"');
                if (holdings != null) {
                    JevClient.ItemHolding held =
                            holdings.getOrDefault(row.id(), JevClient.ItemHolding.ZERO);
                    sb.append(", \"held_by_players\": ").append(held.players());
                    sb.append(", \"held_in_bags\": ").append(held.bags());
                    sb.append(", \"held_in_containers\": ").append(held.containers());
                    sb.append(", \"holders\": ").append(held.holders());
                }
                sb.append('}');
            }
        }
        sb.append("\n  ]\n}\n");
        return sb.toString();
    }

    static JevAssembly.Metrics metrics(String json) {
        double gini = 0.41;
        int playerCount = 0;
        long totalSupplyMinor = 0;
        long sourceVolumeMinor = 0;
        long sinkVolumeMinor = 0;
        double basketIndex = 1.0;
        try {
            JsonMini.JsonValue root = JsonMini.parse(json);
            if (root.kind() == JsonMini.JsonValue.Kind.OBJECT) {
                Double v;
                v = finiteNumber(root, "gini");
                if (v != null) {
                    gini = v;
                }
                v = finiteNumber(root, "playerCount");
                if (v != null) {
                    playerCount = SaturatingMath.clampToNonNegativeInt(v);
                }
                v = finiteNumber(root, "totalSupplyMinor");
                if (v != null) {
                    totalSupplyMinor = SaturatingMath.clampToNonNegativeLong(v);
                }
                v = finiteNumber(root, "sourceVolumeMinor");
                if (v != null) {
                    sourceVolumeMinor = SaturatingMath.clampToNonNegativeLong(v);
                }
                v = finiteNumber(root, "sinkVolumeMinor");
                if (v != null) {
                    sinkVolumeMinor = SaturatingMath.clampToNonNegativeLong(v);
                }
                v = finiteNumber(root, "basketIndex");
                if (v != null) {
                    basketIndex = v;
                }
            }
        } catch (RuntimeException ignored) {
            // Unparseable input (including null/blank) keeps every default above.
        }
        return new JevAssembly.Metrics(
                gini, playerCount, totalSupplyMinor, sourceVolumeMinor, sinkVolumeMinor, basketIndex);
    }

    private static Double finiteNumber(JsonMini.JsonValue root, String key) {
        JsonMini.JsonValue value = root.get(key);
        if (value == null || value.kind() != JsonMini.JsonValue.Kind.NUMBER) {
            return null;
        }
        double number = value.number();
        return Double.isFinite(number) ? number : null;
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

    static boolean isProductionEnv() {
        return isTruthy(System.getenv("FUGU_PROPOSAL_PRODUCTION"))
                || isTruthy(System.getenv("FUGU_PRODUCTION"));
    }

    private static boolean isTruthy(String val) {
        if (val == null) {
            return false;
        }
        String t = val.trim();
        return "true".equalsIgnoreCase(t) || "1".equals(t) || "yes".equalsIgnoreCase(t);
    }

    static void validateSecret(String secret, boolean production) {
        if (production) {
            ProposalSecretPolicy.Decision decision =
                    ProposalSecretPolicy.accept(secret, false, true);
            if (!decision.ok()) {
                throw new IllegalStateException("refusing proposal secret: " + decision.code());
            }
            return;
        }
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("proposal secret is blank");
        }
        if (DEV_SECRET.equals(secret)) {
            System.err.println(
                    "WARNING: EconomyProposalWorker is using the development default secret ("
                            + DEV_SECRET
                            + "). Set --secret-file or --secret before production.");
        }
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

    private static boolean secretMatches(String supplied, String expected) {
        if (supplied == null || expected == null) {
            return false;
        }
        return MessageDigest.isEqual(
                supplied.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }

    private static String num(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            throw new IllegalArgumentException("number");
        }
        return Double.toString(v);
    }

    private static void writeProposeFail(HttpExchange ex, Throwable err) {
        String detail = safe(err == null ? null : err.getMessage());
        try {
            System.err.println("propose error: " + detail);
            writeJson(
                    ex,
                    500,
                    "{\"ok\":false,\"code\":\"PROPOSE_FAIL\",\"detail\":\"" + esc(detail) + "\"}");
        } catch (Throwable ignored) {
            // Response may already be sent or the client may be gone; the handler closes the exchange.
        }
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
