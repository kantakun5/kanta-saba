package dev.fugu.proposal.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalVerifier;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class JevClientTest {
    private static final String AGG =
            "{\"playerCount\":3,\"totalSupplyMinor\":400000,\"gini\":0.4,"
                    + "\"sourceVolumeMinor\":50000,\"sinkVolumeMinor\":10000,\"basketIndex\":1.0,"
                    + "\"catalog\":[{\"id\":\"minecraft:diamond\",\"p\":200.0,\"v\":3},"
                    + "{\"id\":\"minecraft:iron_ingot\",\"p\":20.0,\"v\":2}]}";

    @Test
    void v2QuestionBodyIsUnchanged() {
        JevClient client = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.13.0");
        String body = client.requestBody(AGG, sampleItems());
        assertEquals(V2_GOLDEN, body);
        assertFalse(body.contains("buy_qty_7d"));
        assertFalse(body.contains("itemFlows"));

        String versionOnly = AGG.replace("{\"playerCount\"", "{\"schemaVersion\":3,\"playerCount\"");
        String stillV2 = client.requestBody(versionOnly, sampleItems());
        assertTrue(stillV2.contains(JevClient.QUESTION_V2));
        assertFalse(stillV2.contains("buy_qty_7d"));
        assertFalse(JevClient.hasItemFlowArray(versionOnly));
    }

    @Test
    void v3InstructionsCarryItemFlowsAndOmitThemFromState() {
        JevClient client = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.13.0");
        String aggregate =
                "{\"schemaVersion\":3,\"playerCount\":3,\"note\":\"itemFlows\","
                        + "\"itemFlows\":["
                        + "{\"id\":\"minecraft:diamond\",\"buyQty\":17,\"sellQty\":83,"
                        + "\"buyMinor\":1700,\"sellMinor\":8300,\"trades\":9},"
                        + "{\"id\":\"minecraft:coal\",\"trades\":4}"
                        + "],\"catalog\":[{\"id\":\"minecraft:diamond\",\"p\":200.0,\"v\":1}]}";
        assertTrue(JevClient.hasItemFlowArray(aggregate));
        String body =
                client.requestBody(
                        aggregate,
                        List.of(
                                Map.entry("minecraft:diamond", 200.0),
                                Map.entry("minecraft:iron_ingot", 20.0),
                                Map.entry("minecraft:coal", 2.0)));
        JsonMini.JsonValue root = JsonMini.parse(body);
        assertEquals("jev-1.13.0", root.get("model").string());
        assertNull(root.get("state").get("itemFlows"));
        assertEquals("itemFlows", root.get("state").get("note").string());
        assertEquals(3.0, root.get("state").get("playerCount").number(), 0);
        assertEquals(1, root.get("state").get("catalog").array().size());

        JsonMini.JsonValue diamond = root.get("questions").object().get("minecraft:diamond");
        assertScoreShape(diamond);
        JsonMini.JsonValue diamondIns = diamond.get("instructions");
        assertEquals(17.0, diamondIns.get("buy_qty_7d").number(), 0);
        assertEquals(83.0, diamondIns.get("sell_qty_7d").number(), 0);
        assertEquals(1700.0, diamondIns.get("buy_minor_7d").number(), 0);
        assertEquals(8300.0, diamondIns.get("sell_minor_7d").number(), 0);
        assertEquals(9.0, diamondIns.get("trades_7d").number(), 0);
        assertEquals(7.0, diamondIns.get("window_days").number(), 0);
        assertEquals(JevClient.QUESTION_V3, diamondIns.get("question").string());
        assertTrue(diamondIns.get("question").string().contains("being farmed"));
        assertTrue(diamondIns.get("question").string().contains("prefer no change"));

        JsonMini.JsonValue iron = root.get("questions").object().get("minecraft:iron_ingot").get("instructions");
        assertEquals(0.0, iron.get("buy_qty_7d").number(), 0);
        assertEquals(0.0, iron.get("sell_qty_7d").number(), 0);
        assertEquals(0.0, iron.get("buy_minor_7d").number(), 0);
        assertEquals(0.0, iron.get("sell_minor_7d").number(), 0);
        assertEquals(0.0, iron.get("trades_7d").number(), 0);
        assertEquals(7.0, iron.get("window_days").number(), 0);
        assertEquals(JevClient.QUESTION_V3, iron.get("question").string());
        assertFalse(iron.get("question").string().contains("Use only the anonymous numbers in state."));

        JsonMini.JsonValue coal = root.get("questions").object().get("minecraft:coal").get("instructions");
        assertEquals(0.0, coal.get("buy_qty_7d").number(), 0);
        assertEquals(4.0, coal.get("trades_7d").number(), 0);
        assertScoreShape(root.get("questions").object().get("minecraft:coal"));

        assertFlowsSurvive(
                "{\"itemFlows\":[{\"id\":\"minecraft:diamond\",\"buyQty\":1}],\"playerCount\":2}");
        assertFlowsSurvive(
                "{\"playerCount\":2,\"itemFlows\":[{\"id\":\"minecraft:diamond\",\"buyQty\":1}]}");
        assertFlowsSurvive(
                "{\"playerCount\":2,\"catalog\":[],\"itemFlows\":[{\"id\":\"minecraft:diamond\",\"buyQty\":1}]}");
    }

    @Test
    void parsesScoreAndRecordsTokens() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger calls = new AtomicInteger();
        server.createContext(
                "/v1/systemone",
                ex -> {
                    calls.incrementAndGet();
                    String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    assertFalse(req.contains("Bearer"));
                    assertFalse(req.toLowerCase().contains("authorization"));
                    JsonMini.JsonValue root = JsonMini.parse(req);
                    assertEquals("jev-1.13.0", root.get("model").string());
                    assertEquals(2, root.get("questions").object().size());
                    JsonMini.JsonValue diamond = root.get("questions").object().get("minecraft:diamond");
                    assertEquals("score", diamond.get("type").string());
                    assertEquals(7, diamond.get("criteria").array().size());
                    assertEquals(-3.0, diamond.get("instructions").get("low_percent").number(), 1e-9);
                    String auth = ex.getRequestHeaders().getFirst("Authorization");
                    assertEquals("Bearer test-key", auth);
                    byte[] body =
                            scoreResponse(req, Map.of("minecraft:diamond", 5.0, "minecraft:iron_ingot", 3.0), 120, 8)
                                    .getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
        server.start();
        try {
            JevClient client =
                    new JevClient(
                            "test-key", "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.13.0");
            ProposalDocument doc =
                    EconomyProposalWorkerMain.buildProposal(
                            "secret", "deploy-s3-paper-26.2-87", AGG, client, false);
            assertEquals(1, calls.get());
            assertEquals(1, doc.proposals().size());
            ProposalDocument.PriceProposal diamond = doc.proposals().get(0);
            assertEquals("minecraft:diamond", diamond.targetId());
            assertEquals(200.0, diamond.current(), 1e-9);
            assertEquals(204.0, diamond.proposed(), 1e-9);
            assertEquals("low", diamond.risk());
            assertTrue(doc.warnings().contains("jev-1.13.0"));
            assertFalse(doc.warnings().stream().anyMatch(w -> w.contains("fallback")));
            assertTrue(new ProposalVerifier("secret", "deploy-s3-paper-26.2-87").verify(doc).ok());
            assertEquals(120, client.lastInputTokens());
            assertEquals(8, client.lastOutputTokens());
            assertTrue(EconomyProposalWorkerMain.healthJson(client).contains("\"mode\":\"jev\""));
            assertTrue(EconomyProposalWorkerMain.healthJson(client).contains("\"input_tokens\":120"));
            assertFalse(EconomyProposalWorkerMain.healthJson(client).contains("kimi"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void malformedOrDownFallsBackUnlessRequired() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/systemone",
                ex -> {
                    byte[] body = "{\"nope\":true}".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            JevClient client = new JevClient("test-key", base, "jev-1.13.0");
            ProposalDocument doc =
                    EconomyProposalWorkerMain.buildProposal(
                            "secret", "deploy-s3-paper-26.2-87", AGG, client, false);
            assertTrue(doc.warnings().contains("deterministic-heuristic"));
            assertTrue(doc.warnings().contains("jev-fallback-heuristic"));
            assertTrue(
                    doc.proposals().stream().anyMatch(p -> "minecraft:diamond".equals(p.targetId())));
            assertThrows(
                    Exception.class,
                    () ->
                            EconomyProposalWorkerMain.buildProposal(
                                    "secret", "deploy-s3-paper-26.2-87", AGG, client, true));
        } finally {
            server.stop(0);
        }

        HttpServer down = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = down.getAddress().getPort();
        down.start();
        down.stop(0);
        JevClient closed = new JevClient("test-key", "http://127.0.0.1:" + port, "jev-1.13.0");
        ProposalDocument fallback =
                EconomyProposalWorkerMain.buildProposal(
                        "secret", "deploy-s3-paper-26.2-87", AGG, closed, false);
        assertTrue(fallback.warnings().contains("jev-fallback-heuristic"));
    }

    @Test
    void errorBodyDoesNotKeepTheKey() throws Exception {
        String key = "test-key-secret-value";
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/systemone",
                ex -> {
                    String echoed = ex.getRequestHeaders().getFirst("Authorization");
                    byte[] body = ("denied " + echoed).getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(401, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
        server.start();
        try {
            JevClient client =
                    new JevClient(key, "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.13.0");
            Exception ex =
                    assertThrows(
                            Exception.class,
                            () -> client.evaluate(AGG, Map.of("minecraft:diamond", 100.0)));
            assertFalse(ex.getMessage().contains(key));
            assertFalse(ex.getMessage().toLowerCase().contains("bearer test-key"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void evaluateOnceDoesNotSplitARejectedBatch() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger calls = new AtomicInteger();
        server.createContext(
                "/v1/systemone",
                ex -> {
                    calls.incrementAndGet();
                    ex.getRequestBody().readAllBytes();
                    byte[] body = "{\"error\":\"too many questions\"}".getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(422, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
        server.start();
        try {
            JevClient client =
                    new JevClient(
                            "test-key", "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.13.0");
            assertThrows(
                    Exception.class,
                    () ->
                            client.evaluateOnce(
                                    AGG,
                                    Map.of("minecraft:a", 10.0, "minecraft:b", 10.0)));
            assertEquals(1, calls.get());
            assertEquals(1, client.httpCalls());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void splitsWhenTheEndpointRejectsALargeBatch() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger calls = new AtomicInteger();
        server.createContext(
                "/v1/systemone",
                ex -> {
                    calls.incrementAndGet();
                    String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    int questions = JsonMini.parse(req).get("questions").object().size();
                    byte[] body;
                    int status;
                    if (questions > 2) {
                        status = 422;
                        body = "{\"error\":\"too many questions\"}".getBytes(StandardCharsets.UTF_8);
                    } else {
                        status = 200;
                        body = scoreResponse(req, null, 10, 1).getBytes(StandardCharsets.UTF_8);
                    }
                    ex.sendResponseHeaders(status, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
        server.start();
        try {
            JevClient client =
                    new JevClient(
                            "test-key",
                            "http://127.0.0.1:" + server.getAddress().getPort(),
                            "jev-1.13.0",
                            48);
            Map<String, JevAssembly.ScoreAnswer> answers =
                    client.evaluate(
                            AGG,
                            Map.of(
                                    "minecraft:a", 10.0,
                                    "minecraft:b", 10.0,
                                    "minecraft:c", 10.0,
                                    "minecraft:d", 10.0));
            assertEquals(4, answers.size());
            assertTrue(calls.get() >= 3);
            assertEquals(20, client.lastInputTokens());
            assertEquals(2, client.lastOutputTokens());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void retriesOverloadedOnce() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger calls = new AtomicInteger();
        server.createContext(
                "/v1/systemone",
                ex -> {
                    String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    int n = calls.incrementAndGet();
                    byte[] body;
                    int status;
                    if (n == 1) {
                        status = 429;
                        body = "{\"error\":\"slow down\"}".getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders().add("retry-after", "0");
                    } else {
                        status = 200;
                        body = scoreResponse(req, null, 4, 2).getBytes(StandardCharsets.UTF_8);
                    }
                    ex.sendResponseHeaders(status, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
        server.start();
        try {
            JevClient client =
                    new JevClient(
                            "test-key", "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.13.0");
            Map<String, JevAssembly.ScoreAnswer> answers =
                    client.evaluate("{\"catalog\":[]}", Map.of("minecraft:diamond", 100.0));
            assertEquals(1, answers.size());
            assertEquals(2, calls.get());
            assertEquals(4, client.lastInputTokens());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void heuristicWithoutJevStillUsesLiveCatalog() throws Exception {
        ProposalDocument doc =
                EconomyProposalWorkerMain.buildProposal(
                        "secret", "deploy-s3-paper-26.2-87", AGG, null, false);
        assertTrue(doc.warnings().stream().anyMatch(w -> w.contains("heuristic")));
        assertFalse(doc.warnings().stream().anyMatch(w -> w.contains("fallback")));
        assertEquals("deploy-s3-paper-26.2-87", doc.deploymentId());
        assertTrue(
                doc.proposals().stream()
                        .anyMatch(
                                p ->
                                        "minecraft:diamond".equals(p.targetId())
                                                && Math.abs(p.current() - 200.0) < 1e-9));
        assertFalse(EconomyProposalWorkerMain.healthJson(null).contains("kimi"));
        assertTrue(EconomyProposalWorkerMain.healthJson(null).contains("aggregate-heuristic"));
    }

    @Test
    void emptyCatalogDoesNotCallJev() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger calls = new AtomicInteger();
        server.createContext(
                "/v1/systemone",
                ex -> {
                    calls.incrementAndGet();
                    ex.sendResponseHeaders(500, -1);
                    ex.close();
                });
        server.start();
        try {
            JevClient client =
                    new JevClient(
                            "test-key", "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.13.0");
            String agg = "{\"playerCount\":0,\"totalSupplyMinor\":0,\"gini\":0.4}";
            ProposalDocument doc =
                    EconomyProposalWorkerMain.buildProposal(
                            "secret", "deploy-s3-paper-26.2-87", agg, client, true);
            assertEquals(0, calls.get());
            assertTrue(doc.warnings().contains("empty-catalog"));
            assertFalse(doc.warnings().contains("jev-fallback-heuristic"));
        } finally {
            server.stop(0);
        }
    }

    /**
     * One real System One call. Skipped unless {@code FUGU_JEV_KEY_FILE} points at a key file. The
     * key is loaded inside this process and must not appear in the evidence file.
     */
    @Test
    void realJevOnce() throws Exception {
        String keyFile = System.getenv("FUGU_JEV_KEY_FILE");
        Assumptions.assumeTrue(keyFile != null && !keyFile.isBlank());
        Path keyPath = Path.of(keyFile);
        Assumptions.assumeTrue(Files.isRegularFile(keyPath));
        String key = EconomyProposalWorkerMain.readKeyFile(keyPath);
        Assumptions.assumeTrue(key.length() >= 8);

        HttpServer server =
                EconomyProposalWorkerMain.start(
                        new String[] {
                            "--port", "0",
                            "--secret", "dev-only-change-me",
                            "--deployment-id", "deploy-s3-paper-26.2-87",
                            "--jev-key-file", keyFile,
                            "--jev-required"
                        });
        try {
            int port = server.getAddress().getPort();
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
            HttpRequest healthReq =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/health"))
                            .timeout(Duration.ofSeconds(10))
                            .GET()
                            .build();
            HttpResponse<String> health =
                    http.send(healthReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains("\"mode\":\"jev\""));
            assertFalse(health.body().contains(key), "key appeared in worker output");

            String aggregate = seedAggregate();
            HttpRequest propose =
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                            .timeout(Duration.ofSeconds(90))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(aggregate, StandardCharsets.UTF_8))
                            .build();
            HttpResponse<String> res =
                    http.send(propose, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String safeBody = res.body().replace(key, "[redacted]");
            assertEquals(
                    200,
                    res.statusCode(),
                    safeBody.length() > 180 ? safeBody.substring(0, 180) : safeBody);
            assertFalse(res.body().contains(key), "key appeared in worker output");
            int propAt = res.body().indexOf("\"proposal\":");
            assertTrue(propAt > 0);
            String proposalJson = res.body().substring(propAt + "\"proposal\":".length());
            if (proposalJson.endsWith("}")) {
                proposalJson = proposalJson.substring(0, proposalJson.length() - 1);
            }
            ProposalDocument doc = ProposalDocument.parseJson(proposalJson);
            ProposalVerifier.Result verified =
                    new ProposalVerifier("dev-only-change-me", "deploy-s3-paper-26.2-87").verify(doc);
            assertTrue(verified.ok(), verified.code() + " " + verified.detail());
            assertTrue(doc.warnings().contains("jev-1.13.0"));
            assertFalse(doc.warnings().contains("jev-fallback-heuristic"));
            for (ProposalDocument.PriceProposal p : doc.proposals()) {
                double delta = Math.abs(p.proposed() - p.current()) / p.current();
                assertTrue(delta <= 0.03 + 1e-9, p.targetId());
                assertTrue(
                        "low".equals(p.risk()) || "medium".equals(p.risk()), p.targetId() + " " + p.risk());
            }

            HttpResponse<String> healthAfter =
                    http.send(healthReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertTrue(healthAfter.body().contains("\"input_tokens\":"));
            assertFalse(healthAfter.body().contains(key), "key appeared in worker output");
            long input = jsonLong(healthAfter.body(), "input_tokens");
            long output = jsonLong(healthAfter.body(), "output_tokens");
            assertTrue(input > 0);

            String evidencePath = System.getenv("FUGU_JEV_EVIDENCE");
            if (evidencePath != null && !evidencePath.isBlank()) {
                Path out = Path.of(evidencePath);
                Files.createDirectories(out.getParent());
                StringBuilder sb = new StringBuilder();
                sb.append("{\"model\":\"jev-1.13.0\",\"verifier\":\"OK\",\"input_tokens\":")
                        .append(input)
                        .append(",\"output_tokens\":")
                        .append(output)
                        .append(",\"warnings\":[");
                for (int i = 0; i < doc.warnings().size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append('"').append(doc.warnings().get(i).replace("\"", "")).append('"');
                }
                sb.append("],\"noChangeReason\":\"")
                        .append(doc.noChangeReason().replace("\"", ""))
                        .append("\",\"proposals\":[");
                for (int i = 0; i < doc.proposals().size(); i++) {
                    ProposalDocument.PriceProposal p = doc.proposals().get(i);
                    if (i > 0) {
                        sb.append(',');
                    }
                    double deltaPct = (p.proposed() - p.current()) / p.current() * 100.0;
                    sb.append("{\"item\":\"")
                            .append(p.targetId())
                            .append("\",\"current\":")
                            .append(p.current())
                            .append(",\"proposed\":")
                            .append(p.proposed())
                            .append(",\"risk\":\"")
                            .append(p.risk())
                            .append("\",\"deltaPercent\":")
                            .append(Math.round(deltaPct * 1000.0) / 1000.0)
                            .append('}');
                }
                sb.append("]}");
                String text = sb.toString();
                assertFalse(text.contains(key), "key appeared in worker output");
                Files.writeString(out, text, StandardCharsets.UTF_8);
            }
        } finally {
            server.stop(0);
        }
    }

    private static List<Map.Entry<String, Double>> sampleItems() {
        return List.of(Map.entry("minecraft:diamond", 200.0), Map.entry("minecraft:iron_ingot", 20.0));
    }

    private static void assertScoreShape(JsonMini.JsonValue question) {
        assertEquals("score", question.get("type").string());
        assertEquals(7, question.get("criteria").array().size());
        assertEquals(JevAssembly.CRITERIA[0], question.get("criteria").array().get(0).string());
        assertEquals(JevAssembly.CRITERIA[6], question.get("criteria").array().get(6).string());
        assertEquals(-3.0, question.get("instructions").get("low_percent").number(), 0);
        assertEquals(3.0, question.get("instructions").get("high_percent").number(), 0);
    }

    private static void assertFlowsSurvive(String aggregate) {
        JevClient client = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.13.0");
        String body = client.requestBody(aggregate, List.of(Map.entry("minecraft:diamond", 10.0)));
        JsonMini.JsonValue root = JsonMini.parse(body);
        assertNull(root.get("state").get("itemFlows"));
        assertEquals(2.0, root.get("state").get("playerCount").number(), 0);
        assertEquals(1.0, root.get("questions").object().get("minecraft:diamond").get("instructions").get("buy_qty_7d").number(), 0);
    }

    private static final String V2_GOLDEN =
            """
            {"model":"jev-1.13.0","state":{"playerCount":3,"totalSupplyMinor":400000,"gini":0.4,"sourceVolumeMinor":50000,"sinkVolumeMinor":10000,"basketIndex":1.0,"catalog":[{"id":"minecraft:diamond","p":200.0,"v":3},{"id":"minecraft:iron_ingot","p":20.0,"v":2}]},"questions":{"minecraft:diamond":{"type":"score","instructions":{"item":"minecraft:diamond","current_price":200,"low_percent":-3,"high_percent":3,"question":"By what percent should the shop sell price of `item` change? A negative percent is a price cut, a positive percent is a price rise, and zero is no change. Use only the anonymous numbers in state."},"criteria":["Cut the price by 3 percent","Cut the price by 2 percent","Cut the price by 1 percent","Leave the price unchanged at 0 percent","Raise the price by 1 percent","Raise the price by 2 percent","Raise the price by 3 percent"]},"minecraft:iron_ingot":{"type":"score","instructions":{"item":"minecraft:iron_ingot","current_price":20,"low_percent":-3,"high_percent":3,"question":"By what percent should the shop sell price of `item` change? A negative percent is a price cut, a positive percent is a price rise, and zero is no change. Use only the anonymous numbers in state."},"criteria":["Cut the price by 3 percent","Cut the price by 2 percent","Cut the price by 1 percent","Leave the price unchanged at 0 percent","Raise the price by 1 percent","Raise the price by 2 percent","Raise the price by 3 percent"]}}}\
            """;

    private static long jsonLong(String json, String key) {
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        assertTrue(i >= 0, key);
        int start = i + needle.length();
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) {
            end++;
        }
        return Long.parseLong(json.substring(start, end));
    }

    private static String seedAggregate() {
        String[][] items = {
            {"minecraft:diamond", "100"},
            {"minecraft:iron_ingot", "10"},
            {"minecraft:gold_ingot", "25"},
            {"minecraft:copper_ingot", "3"},
            {"minecraft:coal", "2"},
            {"minecraft:charcoal", "2"},
            {"minecraft:redstone", "3"},
            {"minecraft:lapis_lazuli", "4"},
            {"minecraft:emerald", "80"},
            {"minecraft:nether_quartz", "6"},
            {"minecraft:netherite_scrap", "400"},
            {"minecraft:oak_log", "4"},
            {"minecraft:spruce_log", "4"},
            {"minecraft:oak_planks", "1"},
            {"minecraft:cobblestone", "0.5"},
            {"minecraft:stone", "0.8"},
            {"minecraft:dirt", "0.2"},
            {"minecraft:sand", "0.4"},
            {"minecraft:gravel", "0.4"},
            {"minecraft:glass", "1.2"},
            {"minecraft:netherrack", "0.3"},
            {"minecraft:end_stone", "2"},
            {"minecraft:bread", "3"},
            {"minecraft:wheat", "1.5"},
            {"minecraft:carrot", "1.2"},
            {"minecraft:potato", "1.2"},
            {"minecraft:sugar_cane", "1.5"},
            {"minecraft:pumpkin", "5"},
            {"minecraft:melon_slice", "0.8"},
            {"minecraft:beef", "4"},
            {"minecraft:porkchop", "4"},
            {"minecraft:chicken", "3"},
            {"minecraft:string", "2.5"},
            {"minecraft:leather", "6"},
            {"minecraft:bone", "2"},
            {"minecraft:gunpowder", "8"},
            {"minecraft:rotten_flesh", "0.8"},
            {"minecraft:ender_pearl", "50"},
            {"minecraft:blaze_rod", "40"},
            {"minecraft:slime_ball", "12"},
            {"minecraft:feather", "1"},
            {"minecraft:spider_eye", "3"}
        };
        StringBuilder sb = new StringBuilder();
        sb.append("{\"schemaVersion\":2,\"playerCount\":4,\"totalSupplyMinor\":250000,\"gini\":0.42,");
        sb.append("\"sourceVolumeMinor\":80000,\"sinkVolumeMinor\":20000,\"basketIndex\":1.0,\"catalog\":[");
        for (int i = 0; i < items.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"id\":\"")
                    .append(items[i][0])
                    .append("\",\"p\":")
                    .append(items[i][1])
                    .append(",\"v\":0}");
        }
        sb.append("]}");
        return sb.toString();
    }

    /** Build a 7-level score response. {@code scores} null means every asked id scores 3 (no change). */
    private static String scoreResponse(String requestJson, Map<String, Double> scores, long in, long out) {
        JsonMini.JsonValue questions = JsonMini.parse(requestJson).get("questions");
        StringBuilder sb = new StringBuilder();
        sb.append("{\"model\":\"jev-1.13.0\",\"answers\":{");
        boolean first = true;
        for (String id : questions.object().keySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            double score = scores == null || !scores.containsKey(id) ? 3.0 : scores.get(id);
            int peak = Math.max(0, Math.min(6, (int) Math.round(score)));
            sb.append('"').append(id).append("\":{\"type\":\"score\",\"score\":").append(score);
            sb.append(",\"legend\":{");
            for (int level = 0; level < 7; level++) {
                if (level > 0) {
                    sb.append(',');
                }
                sb.append('"').append(level).append("\":\"level ").append(level).append('"');
            }
            sb.append("},\"probabilities\":{");
            for (int level = 0; level < 7; level++) {
                if (level > 0) {
                    sb.append(',');
                }
                sb.append('"').append(level).append("\":").append(level == peak ? "1.0" : "0.0");
            }
            sb.append("},\"confidence\":1.0}");
        }
        sb.append("},\"usage\":{\"input_tokens\":").append(in).append(",\"output_tokens\":").append(out).append("}}");
        return sb.toString();
    }
}
