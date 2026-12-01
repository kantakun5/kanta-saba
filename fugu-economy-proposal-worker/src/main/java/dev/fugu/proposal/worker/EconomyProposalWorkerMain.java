package dev.fugu.proposal.worker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * External EconomyProposalWorker. Aggregate JSON in → signed proposal out. Optional Jev; always
 * schema-validated before sign. No DB credentials. The API key is never logged.
 */
public final class EconomyProposalWorkerMain {
    public static void main(String[] args) throws Exception {
        for (String arg : args) {
            if ("--jev-diagnose".equals(arg)) {
                runDiagnose(args);
                return;
            }
        }
        HttpServer server = start(args);
        Thread.currentThread().join();
        server.stop(0);
    }

    static final String DEV_SECRET = "dev-only-change-me";
    private static final int MAX_BODY_BYTES = 1_048_576;
    private static final long BODY_READ_TIMEOUT_MS = 10_000L;
    private static final int WORKER_THREADS = 16;
    private static final ScheduledExecutorService BODY_WATCHDOG =
            Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "fugu-proposal-body-watchdog");
                        t.setDaemon(true);
                        return t;
                    });

    /** Fail-closed startup validation for the proposal HMAC secret (BUG-060). */
    static boolean isAcceptableSecret(String secret, boolean allowDevSecret) {
        if (secret == null || secret.isBlank()) {
            return false;
        }
        for (int i = 0; i < secret.length(); i++) {
            char c = secret.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                return false;
            }
        }
        if (DEV_SECRET.equals(secret)) {
            return allowDevSecret;
        }
        return true;
    }

    static HttpServer start(String[] args) throws Exception {
        JevAssembly.TradeGate tradeGate = parseTradeGate(args);
        int port = 8788;
        String secret = DEV_SECRET;
        boolean allowDevSecret = false;
        String deploymentId = "deploy-s3-paper-26.2-87";
        Path secretFile = Path.of("proposal-secret.txt");
        Path jevKeyFile = Path.of("typesafe-api-key.txt");
        String jevBase = JevClient.DEFAULT_BASE;
        String jevModel = JevClient.DEFAULT_MODEL;
        boolean jevRequired = false;
        for (int i = 0; i < args.length; i++) {
            if (isTradeGateFlag(args[i])) {
                i++;
                continue;
            }
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--secret" -> secret = args[++i];
                case "--secret-file" -> secretFile = Path.of(args[++i]);
                case "--allow-dev-secret" -> allowDevSecret = true;
                case "--deployment-id" -> deploymentId = args[++i];
                case "--jev-key-file" -> jevKeyFile = Path.of(args[++i]);
                case "--jev-base-url" -> jevBase = args[++i];
                case "--jev-model" -> jevModel = args[++i];
                case "--jev-required" -> jevRequired = true;
                default -> throw new IllegalArgumentException("unknown arg: " + args[i]);
            }
        }
        if ((secret == null || secret.isBlank() || DEV_SECRET.equals(secret))
                && Files.isRegularFile(secretFile)) {
            secret = Files.readString(secretFile, StandardCharsets.UTF_8).trim();
        }
        if (!isAcceptableSecret(secret, allowDevSecret)) {
            throw new IllegalArgumentException(
                    "REFUSAL: proposal secret must be non-empty printable ASCII and not '" + DEV_SECRET + "'");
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
        final Semaphore proposeGate = new Semaphore(2);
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
                    String supplied = ex.getRequestHeaders().getFirst("X-Fugu-Proposal-Secret");
                    if (!secretMatches(supplied, hmacSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"NO_AUTH\"}");
                        return;
                    }
                    String length = ex.getRequestHeaders().getFirst("Content-Length");
                    if (length != null) {
                        try {
                            if (Long.parseLong(length) > MAX_BODY_BYTES) {
                                writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                                return;
                            }
                        } catch (NumberFormatException ignored) {
                            // The limited reader below handles malformed lengths.
                        }
                    }
                    // BUG-098: Read bounded body with deadline BEFORE acquiring worker semaphore.
                    byte[] rawBytes;
                    try {
                        rawBytes = readBodyWithDeadline(ex.getRequestBody(), MAX_BODY_BYTES, BODY_READ_TIMEOUT_MS);
                    } catch (BodyTimeoutException timeout) {
                        writeJson(ex, 408, "{\"ok\":false,\"code\":\"BODY_TIMEOUT\"}");
                        return;
                    } catch (IOException readErr) {
                        writeJson(ex, 400, "{\"ok\":false,\"code\":\"BODY_READ_ERROR\"}");
                        return;
                    }
                    if (rawBytes == null) {
                        writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                        return;
                    }
                    String body = new String(rawBytes, StandardCharsets.UTF_8);
                    if (!proposeGate.tryAcquire()) {
                        writeJson(ex, 429, "{\"ok\":false,\"code\":\"BUSY\"}");
                        return;
                    }
                    try {
                        ProposalDocument doc =
                                buildProposal(hmacSecret, dep, body, jev, requireJev, tradeGate);
                        writeJson(ex, 200, "{\"ok\":true,\"proposal\":" + doc.toJson() + "}");
                    } catch (Exception err) {
                        System.err.println("propose error: " + safe(err.getMessage()));
                        writeJson(
                                ex,
                                500,
                                "{\"ok\":false,\"code\":\"PROPOSE_FAIL\",\"detail\":\""
                                        + esc(safe(err.getMessage()))
                                        + "\"}");
                    } finally {
                        proposeGate.release();
                    }
                });
        server.setExecutor(
                Executors.newFixedThreadPool(
                        WORKER_THREADS,
                        r -> {
                            Thread t = new Thread(r, "fugu-proposal-worker-http");
                            t.setDaemon(true);
                            return t;
                        }));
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
                activity.put(entry.getKey(), new long[] {row.trades(), row.buyQty() + row.sellQty()});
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
                i++;
                continue;
            }
            switch (args[i]) {
                case "--jev-diagnose" -> out = Path.of(args[++i]);
                case "--aggregate-file" -> aggregateFile = Path.of(args[++i]);
                case "--aggregate-source" -> aggregateSource = args[++i];
                case "--jev-key-file" -> jevKeyFile = Path.of(args[++i]);
                case "--jev-base-url" -> jevBase = args[++i];
                case "--jev-model" -> jevModel = args[++i];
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
            writeAtomicDiagnosis(out, text, jevKey);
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
                    case "--min-trades" -> minTrades = nonNegativeInt(argValue(args, ++i), "--min-trades");
                    case "--min-qty" -> minQty = nonNegativeLong(argValue(args, ++i), "--min-qty");
                    case "--heavy-held" -> heavyHeld = nonNegativeLong(argValue(args, ++i), "--heavy-held");
                    case "--heavy-holders" ->
                            heavyHolders = nonNegativeInt(argValue(args, ++i), "--heavy-holders");
                    case "--heavy-cut-max" -> heavyCutMax = parseHeavyCutMax(argValue(args, ++i));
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

    private static String argValue(String[] args, int index) {
        if (index >= args.length) {
            throw new IllegalArgumentException("missing value");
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

    static final class BodyTimeoutException extends IOException {
        BodyTimeoutException() {
            super("request body read timed out");
        }
    }

    /**
     * Reads up to {@code maxBytes} from {@code in} under a wall-clock deadline; returns {@code null}
     * if payload exceeds {@code maxBytes}, or throws {@link BodyTimeoutException} on timeout (BUG-098).
     */
    static byte[] readBodyWithDeadline(InputStream in, int maxBytes, long timeoutMs)
            throws IOException {
        AtomicBoolean timedOut = new AtomicBoolean(false);
        ScheduledFuture<?> killer =
                BODY_WATCHDOG.schedule(
                        () -> {
                            timedOut.set(true);
                            try {
                                in.close();
                            } catch (IOException ignored) {
                            }
                        },
                        Math.max(1L, timeoutMs),
                        TimeUnit.MILLISECONDS);
        try {
            byte[] bytes = in.readNBytes(maxBytes + 1);
            if (timedOut.get()) {
                throw new BodyTimeoutException();
            }
            if (bytes.length > maxBytes) {
                return null;
            }
            return bytes;
        } catch (IOException ex) {
            if (timedOut.get()) {
                throw new BodyTimeoutException();
            }
            throw ex;
        } finally {
            killer.cancel(false);
        }
    }

    /** Writes diagnosis JSON to a sibling temp file, fsyncs, verifies no secret leak, then atomically renames (BUG-099). */
    static void writeAtomicDiagnosis(Path out, String text, String secretToReject) throws IOException {
        Path abs = out.toAbsolutePath();
        Path parent = abs.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = Files.createTempFile(parent, abs.getFileName().toString() + ".", ".tmp");
        try {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            try (FileChannel ch =
                    FileChannel.open(
                            tmp,
                            StandardOpenOption.WRITE,
                            StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            if (secretToReject != null && !secretToReject.isEmpty()) {
                String written = Files.readString(tmp, StandardCharsets.UTF_8);
                if (written.contains(secretToReject)) {
                    throw new IllegalStateException("refusing to keep diagnosis that contains the API key");
                }
            }
            try {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean secretMatches(String supplied, String expected) {
        if (supplied == null || expected == null || expected.isBlank()) {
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

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
