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
    void defaultModelIsJev116AndNullOrBlankModelFallsBackToDefault() {
        assertEquals("jev-1.16.0", JevClient.DEFAULT_MODEL);
        assertEquals(
                "jev-1.16.0", new JevClient("test-key", "http://127.0.0.1:9", null).model());
        assertEquals("jev-1.16.0", new JevClient("test-key", "http://127.0.0.1:9", "").model());
        assertEquals(
                "jev-1.16.0", new JevClient("test-key", "http://127.0.0.1:9", "   ").model());
    }

    @Test
    void v2QuestionBodyIsUnchanged() {
        JevClient client = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.16.0");
        String body = client.requestBody(AGG, sampleItems());
        assertEquals(V2_GOLDEN, body);
        assertFalse(body.contains("buy_qty_7d"));
        assertFalse(body.contains("itemFlows"));
        assertFalse(body.contains("itemHoldings"));
        assertFalse(body.contains("held_by_players"));
        assertEquals("v2", JevClient.questionShape(AGG));

        String versionOnly = AGG.replace("{\"playerCount\"", "{\"schemaVersion\":3,\"playerCount\"");
        String stillV2 = client.requestBody(versionOnly, sampleItems());
        assertTrue(stillV2.contains(JevClient.QUESTION_V2));
        assertFalse(stillV2.contains("buy_qty_7d"));
        assertFalse(stillV2.contains("held_by_players"));
        assertFalse(stillV2.contains("itemHoldings"));
        assertFalse(JevClient.hasItemFlowArray(versionOnly));
        assertEquals("v2", JevClient.questionShape(versionOnly));
    }

    @Test
    void v3InstructionsCarryItemFlowsAndOmitThemFromState() {
        JevClient client = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.16.0");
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
        assertFalse(V3_GOLDEN.contains("held_by_players"));
        assertFalse(V3_GOLDEN.contains("itemHoldings"));
        assertEquals(V3_GOLDEN, body);
        assertEquals("v3", JevClient.questionShape(aggregate));
        JsonMini.JsonValue root = JsonMini.parse(body);
        assertEquals("jev-1.16.0", root.get("model").string());
        assertNull(root.get("state").get("itemFlows"));
        assertNull(root.get("state").get("itemHoldings"));
        assertNull(root.get("questions").object().get("minecraft:diamond").get("instructions").get("held_by_players"));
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

        String bumped = aggregate.replace("\"schemaVersion\":3", "\"schemaVersion\":4");
        assertEquals("v3", JevClient.questionShape(bumped));
        assertFalse(JevClient.hasItemHoldingsArray(bumped));
        assertEquals(
                body.replace("\"schemaVersion\":3", "\"schemaVersion\":4"),
                client.requestBody(
                        bumped,
                        List.of(
                                Map.entry("minecraft:diamond", 200.0),
                                Map.entry("minecraft:iron_ingot", 20.0),
                                Map.entry("minecraft:coal", 2.0))));
    }

    @Test
    void v4InstructionsCarryHoldingsAndOmitThemFromState() {
        JevClient client = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.16.0");
        String aggregate =
                "{\"schemaVersion\":4,\"playerCount\":3,\"note\":\"keep\","
                        + "\"itemFlows\":["
                        + "{\"id\":\"minecraft:bone\",\"buyQty\":4,\"sellQty\":64,"
                        + "\"buyMinor\":8,\"sellMinor\":128,\"trades\":2},"
                        + "{\"id\":\"minecraft:cobblestone\",\"buyQty\":0,\"sellQty\":0,"
                        + "\"buyMinor\":0,\"sellMinor\":0,\"trades\":0},"
                        + "{\"id\":\"minecraft:bone\",\"buyQty\":99}"
                        + "],"
                        + "\"itemHoldings\":["
                        + "{\"id\":\"minecraft:bone\",\"players\":70,\"bags\":5,\"containers\":12,\"holders\":8},"
                        + "{\"id\":\"minecraft:cobblestone\",\"players\":0,\"bags\":0,\"containers\":64,\"holders\":1},"
                        + "{\"id\":\"minecraft:dirt\",\"bags\":2},"
                        + "{\"id\":\"minecraft:bone\",\"players\":1,\"bags\":1,\"containers\":1,\"holders\":1},"
                        + "1"
                        + "],"
                        + "\"catalog\":[{\"id\":\"minecraft:bone\",\"p\":2.0,\"v\":1}]}";
        assertEquals("v4", JevClient.questionShape(aggregate));
        assertTrue(JevClient.hasItemHoldingsArray(aggregate));
        String body =
                client.requestBody(
                        aggregate,
                        List.of(
                                Map.entry("minecraft:bone", 2.0),
                                Map.entry("minecraft:coal", 2.0),
                                Map.entry("minecraft:cobblestone", 0.5),
                                Map.entry("minecraft:dirt", 0.2)));
        assertFalse(body.contains("itemHoldings"));
        assertFalse(body.contains("itemFlows"));
        JsonMini.JsonValue root = JsonMini.parse(body);
        assertEquals(
                List.of("schemaVersion", "playerCount", "note", "catalog"),
                List.copyOf(root.get("state").object().keySet()));
        assertEquals("keep", root.get("state").get("note").string());
        assertEquals(4.0, root.get("state").get("schemaVersion").number(), 0);

        String shared =
                JevClient.QUESTION_V3.substring(0, JevClient.QUESTION_V3.indexOf(" If trades_7d"));
        assertTrue(JevClient.QUESTION_V4.startsWith(shared));
        assertTrue(JevClient.QUESTION_V4.contains("supply is plentiful and the price can go down"));
        assertTrue(JevClient.QUESTION_V4.contains("almost none is held and players keep buying it"));
        assertTrue(JevClient.QUESTION_V4.contains("If trades_7d is zero or very few, prefer no change"));
        assertTrue(JevClient.QUESTION_V4.contains("at most a small price cut"));
        assertTrue(JevClient.QUESTION_V4.contains("holding counts"));

        JsonMini.JsonValue bone = root.get("questions").object().get("minecraft:bone");
        assertScoreShape(bone);
        JsonMini.JsonValue boneIns = bone.get("instructions");
        assertEquals(4.0, boneIns.get("buy_qty_7d").number(), 0);
        assertEquals(64.0, boneIns.get("sell_qty_7d").number(), 0);
        assertEquals(8.0, boneIns.get("buy_minor_7d").number(), 0);
        assertEquals(128.0, boneIns.get("sell_minor_7d").number(), 0);
        assertEquals(2.0, boneIns.get("trades_7d").number(), 0);
        assertEquals(7.0, boneIns.get("window_days").number(), 0);
        assertHoldingCounts(boneIns, 70, 5, 12, 8);
        assertTrue(
                body.contains(
                        "\"window_days\":7,\"held_by_players\":70,\"held_in_bags\":5,"
                                + "\"held_in_containers\":12,\"holders\":8,\"question\""));

        JsonMini.JsonValue coal = root.get("questions").object().get("minecraft:coal").get("instructions");
        assertEquals(0.0, coal.get("buy_qty_7d").number(), 0);
        assertEquals(0.0, coal.get("trades_7d").number(), 0);
        assertHoldingCounts(coal, 0, 0, 0, 0);

        JsonMini.JsonValue cobble =
                root.get("questions").object().get("minecraft:cobblestone").get("instructions");
        assertEquals(0.0, cobble.get("trades_7d").number(), 0);
        assertHoldingCounts(cobble, 0, 0, 64, 1);

        JsonMini.JsonValue dirt = root.get("questions").object().get("minecraft:dirt").get("instructions");
        assertEquals(0.0, dirt.get("buy_qty_7d").number(), 0);
        assertHoldingCounts(dirt, 0, 2, 0, 0);
        assertScoreShape(root.get("questions").object().get("minecraft:dirt"));

        assertHoldingsSurvive(
                "{\"itemHoldings\":[{\"id\":\"minecraft:diamond\",\"players\":9,\"bags\":1,\"containers\":2,\"holders\":3}],\"playerCount\":2}");
        assertHoldingsSurvive(
                "{\"playerCount\":2,\"itemHoldings\":[{\"id\":\"minecraft:diamond\",\"players\":9,\"bags\":1,\"containers\":2,\"holders\":3}]}");
        assertHoldingsSurvive(
                "{\"playerCount\":2,\"catalog\":[],\"itemHoldings\":[{\"id\":\"minecraft:diamond\",\"players\":9,\"bags\":1,\"containers\":2,\"holders\":3}]}");
        assertHoldingsSurvive(
                "{\n  \"itemHoldings\": [{\"id\": \"minecraft:diamond\", \"players\": 9, \"bags\": 1, \"containers\": 2, \"holders\": 3}],\n  \"playerCount\": 2\n}");

        String empty =
                "{\"playerCount\":1,\"itemFlows\":[],\"itemHoldings\":[]}";
        assertEquals("v4", JevClient.questionShape(empty));
        JsonMini.JsonValue emptyBone =
                JsonMini.parse(
                                client.requestBody(empty, List.of(Map.entry("minecraft:bone", 2.0))))
                        .get("questions")
                        .object()
                        .get("minecraft:bone")
                        .get("instructions");
        assertEquals(0.0, emptyBone.get("buy_qty_7d").number(), 0);
        assertHoldingCounts(emptyBone, 0, 0, 0, 0);
        assertNull(
                JsonMini.parse(client.requestBody(empty, List.of(Map.entry("minecraft:bone", 2.0))))
                        .get("state")
                        .get("itemHoldings"));

        String notArray = "{\"playerCount\":2,\"itemHoldings\":{\"players\":9}}";
        assertEquals("v2", JevClient.questionShape(notArray));
        String notArrayBody = client.requestBody(notArray, List.of(Map.entry("minecraft:diamond", 10.0)));
        assertTrue(notArrayBody.contains("\"itemHoldings\""));
        assertFalse(notArrayBody.contains("held_by_players"));
        assertTrue(notArrayBody.contains(JevClient.QUESTION_V2));
    }

    @Test
    void diagnoseReportIncludesHoldingsPerItem() {
        double[] flat = {0, 0, 0, 1, 0, 0, 0};
        List<JevAssembly.Diagnosis> rows =
                List.of(
                        new JevAssembly.Diagnosis("minecraft:bone", 2, 2.5, flat, 0.8, -0.5, "kept"),
                        new JevAssembly.Diagnosis(
                                "minecraft:coal", 2, 3, flat, 1, 0, "small_change"));
        String aggregate =
                "{\"schemaVersion\":4,\"playerCount\":3,"
                        + "\"itemHoldings\":["
                        + "{\"id\":\"minecraft:bone\",\"players\":70,\"bags\":5,\"containers\":12,\"holders\":8}"
                        + "],\"itemFlows\":[{\"id\":\"minecraft:bone\",\"trades\":2}]}";
        String json =
                EconomyProposalWorkerMain.diagnosisReport(
                        "jev-1.16.0", 11, 3, "src", 1, aggregate, rows);
        JsonMini.JsonValue root = JsonMini.parse(json);
        assertEquals("v4", root.get("questionShape").string());
        assertFalse(json.contains("itemHoldings"));
        JsonMini.JsonValue bone = root.get("items").array().get(0);
        assertEquals("minecraft:bone", bone.get("id").string());
        assertEquals(70.0, bone.get("held_by_players").number(), 0);
        assertEquals(5.0, bone.get("held_in_bags").number(), 0);
        assertEquals(12.0, bone.get("held_in_containers").number(), 0);
        assertEquals(8.0, bone.get("holders").number(), 0);
        JsonMini.JsonValue coal = root.get("items").array().get(1);
        assertEquals(0.0, coal.get("held_by_players").number(), 0);
        assertEquals(0.0, coal.get("held_in_bags").number(), 0);
        assertEquals(0.0, coal.get("held_in_containers").number(), 0);
        assertEquals(0.0, coal.get("holders").number(), 0);

        String emptyHoldings = "{\"playerCount\":1,\"itemHoldings\":[]}";
        String zeros =
                EconomyProposalWorkerMain.diagnosisReport(
                        "jev-1.16.0", 1, 1, "src", 1, emptyHoldings, List.of(rows.get(1)));
        JsonMini.JsonValue zeroItem = JsonMini.parse(zeros).get("items").array().get(0);
        assertEquals("v4", JsonMini.parse(zeros).get("questionShape").string());
        assertEquals(0.0, zeroItem.get("held_by_players").number(), 0);
        assertEquals(0.0, zeroItem.get("holders").number(), 0);

        String flowsOnly = "{\"schemaVersion\":3,\"itemFlows\":[{\"id\":\"minecraft:bone\",\"buyQty\":1}]}";
        String v3 =
                EconomyProposalWorkerMain.diagnosisReport(
                        "jev-1.16.0", 11, 3, "src", 1, flowsOnly, rows);
        assertEquals(
                EconomyProposalWorkerMain.diagnosisJson(
                        "jev-1.16.0", 11, 3, "src", "v3", 1, rows),
                v3);
        assertFalse(v3.contains("held_by_players"));

        String totalsOnly = "{\"playerCount\":3}";
        String v2 =
                EconomyProposalWorkerMain.diagnosisReport(
                        "jev-1.16.0", 11, 3, "src", 1, totalsOnly, rows);
        assertEquals(
                EconomyProposalWorkerMain.diagnosisJson(
                        "jev-1.16.0", 11, 3, "src", "v2", 1, rows),
                v2);
        assertFalse(v2.contains("held_by_players"));
    }

    @Test
    void maxHoldingsAndFlowsSaturateInsteadOfWrappingNegative() {
        String max = Long.toString(Long.MAX_VALUE);
        String aggregate =
                "{\"playerCount\":3,"
                        + "\"itemFlows\":[{\"id\":\"minecraft:bone\",\"buyQty\":"
                        + max
                        + ",\"sellQty\":"
                        + max
                        + ",\"buyMinor\":"
                        + max
                        + ",\"sellMinor\":"
                        + max
                        + ",\"trades\":"
                        + max
                        + "}],"
                        + "\"itemHoldings\":["
                        + "{\"id\":\"minecraft:bone\",\"players\":"
                        + max
                        + ",\"bags\":"
                        + max
                        + ",\"containers\":"
                        + max
                        + ",\"holders\":"
                        + max
                        + "},"
                        + "{\"id\":\"minecraft:diamond\",\"players\":"
                        + max
                        + ",\"bags\":1,\"containers\":1,\"holders\":2}"
                        + "]}";
        JevAssembly.TradeSignals signals =
                JevClient.tradeSignals(aggregate, JevAssembly.TradeGate.DEFAULT);
        assertTrue(signals.holdingsKnown());
        JevAssembly.ItemSignals bone = signals.byId().get("minecraft:bone");
        assertEquals(Long.MAX_VALUE, bone.held());
        assertTrue(bone.held() >= 0);
        assertEquals(Long.MAX_VALUE, bone.holders());
        assertEquals(Long.MAX_VALUE, bone.buyQty());
        assertEquals(Long.MAX_VALUE, bone.sellQty());
        assertEquals(Long.MAX_VALUE, bone.trades());
        // A holdings-only row goes through the same saturated held sum.
        JevAssembly.ItemSignals diamond = signals.byId().get("minecraft:diamond");
        assertEquals(Long.MAX_VALUE, diamond.held());
        assertEquals(2L, diamond.holders());

        JevClient client = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.16.0");
        String body =
                client.requestBody(
                        aggregate,
                        List.of(
                                Map.entry("minecraft:bone", 2.0),
                                Map.entry("minecraft:diamond", 200.0)));
        assertTrue(body.contains("\"held_by_players\":" + max));
        assertTrue(body.contains("\"held_in_bags\":" + max));
        assertTrue(body.contains("\"buy_qty_7d\":" + max));
        assertTrue(body.contains("\"sell_qty_7d\":" + max));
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
                    assertEquals("jev-1.16.0", root.get("model").string());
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
                            "test-key", "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.16.0");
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
            assertTrue(doc.warnings().contains("jev-1.16.0"));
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
            JevClient client = new JevClient("test-key", base, "jev-1.16.0");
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
        JevClient closed = new JevClient("test-key", "http://127.0.0.1:" + port, "jev-1.16.0");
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
                    new JevClient(key, "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.16.0");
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
                            "test-key", "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.16.0");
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
                            "jev-1.16.0",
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
    void mergedTokenCountsSaturateInsteadOfWrapping() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/v1/systemone",
                ex -> {
                    String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    byte[] body =
                            scoreResponse(req, null, Long.MAX_VALUE, Long.MAX_VALUE)
                                    .getBytes(StandardCharsets.UTF_8);
                    ex.sendResponseHeaders(200, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
        server.start();
        try {
            // maxQuestions=1 forces two chunks whose token counts are merged.
            JevClient client =
                    new JevClient(
                            "test-key",
                            "http://127.0.0.1:" + server.getAddress().getPort(),
                            "jev-1.16.0",
                            1);
            Map<String, JevAssembly.ScoreAnswer> answers =
                    client.evaluate(
                            AGG,
                            Map.of("minecraft:a", 10.0, "minecraft:b", 10.0));
            assertEquals(2, answers.size());
            // Raw MAX + MAX would wrap to -2; the merge must saturate instead.
            assertEquals(Long.MAX_VALUE, client.lastInputTokens());
            assertEquals(Long.MAX_VALUE, client.lastOutputTokens());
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
                            "test-key", "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.16.0");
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
                            "test-key", "http://127.0.0.1:" + server.getAddress().getPort(), "jev-1.16.0");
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

    @Test
    void workerAppliesTheGateFromFlowsAndCli() throws Exception {
        Map<String, Double> scores = Map.of("minecraft:coal", 3.48, "minecraft:bone", 2.0);
        HttpServer jev = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        jev.createContext(
                "/v1/systemone",
                ex -> {
                    String req = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    byte[] body = scoreResponse(req, scores, 12, 3).getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().add("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, body.length);
                    ex.getResponseBody().write(body);
                    ex.close();
                });
        jev.start();
        String base = "http://127.0.0.1:" + jev.getAddress().getPort();
        Path key = Files.createTempFile("fugu-jev-test-key", ".txt");
        Files.writeString(key, "test-key\n");
        JevClient client = new JevClient("test-key", base, "jev-1.16.0");
        HttpServer worker = null;
        try {
            ProposalDocument gated =
                    EconomyProposalWorkerMain.buildProposal(
                            "secret", "deploy-s3-paper-26.2-87", GATE_AGG, client, true);
            assertEquals(List.of("minecraft:bone"), targetIds(gated));
            assertEquals(1.98, gated.proposals().get(0).proposed(), 1e-9);

            ProposalDocument v2 =
                    EconomyProposalWorkerMain.buildProposal(
                            "secret", "deploy-s3-paper-26.2-87", V2_AGG, client, true);
            assertEquals(List.of("minecraft:bone", "minecraft:coal"), targetIds(v2));
            assertEquals(1.98, v2.proposals().get(0).proposed(), 1e-9);
            assertEquals(2.01, v2.proposals().get(1).proposed(), 1e-9);

            worker =
                    EconomyProposalWorkerMain.start(
                            new String[] {
                                "--port", "0",
                                "--secret", "secret",
                                "--deployment-id", "deploy-s3-paper-26.2-87",
                                "--jev-key-file", key.toString(),
                                "--jev-base-url", base,
                                "--jev-required",
                                "--min-trades", "3",
                                "--min-qty", "3",
                                "--heavy-held", "256",
                                "--heavy-holders", "2",
                                "--heavy-cut-max", "1.0"
                            });
            int port = worker.getAddress().getPort();
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            try {
                HttpRequest req =
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                                .timeout(Duration.ofSeconds(15))
                                .header("Content-Type", "application/json")
                                .header("X-Fugu-Proposal-Secret", "secret")
                                .POST(HttpRequest.BodyPublishers.ofString(GATE_AGG, StandardCharsets.UTF_8))
                                .build();
                HttpResponse<String> res =
                        http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                String shown = res.body().replaceAll("(?i)bearer\\s+\\S+", "Bearer [redacted]");
                assertEquals(200, res.statusCode(), shown.length() > 180 ? shown.substring(0, 180) : shown);
                assertFalse(res.body().contains("test-key"));
                String env = System.getenv("TYPESAFE_API_KEY");
                if (env != null && !env.isBlank()) {
                    assertFalse(res.body().contains(env));
                }
                ProposalDocument overridden = proposalFromWorker(res.body());
                assertEquals(List.of("minecraft:bone", "minecraft:coal"), targetIds(overridden));
                assertEquals(2.01, overridden.proposals().get(1).proposed(), 1e-9);

                HttpRequest unauth =
                        HttpRequest.newBuilder(
                                        URI.create("http://127.0.0.1:" + port + "/v1/propose"))
                                .timeout(Duration.ofSeconds(10))
                                .header("Content-Type", "application/json")
                                .POST(
                                        HttpRequest.BodyPublishers.ofString(
                                                GATE_AGG, StandardCharsets.UTF_8))
                                .build();
                assertEquals(
                        401,
                        http.send(unauth, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                                .statusCode());
            } finally {
                http.close();
            }
        } finally {
            if (worker != null) {
                worker.stop(0);
            }
            client.close();
            jev.stop(0);
            Files.deleteIfExists(key);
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
                            .header("X-Fugu-Proposal-Secret", "dev-only-change-me")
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
            assertTrue(doc.warnings().contains("jev-1.16.0"));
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
                sb.append("{\"model\":\"jev-1.16.0\",\"verifier\":\"OK\",\"input_tokens\":")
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

    private static final String METRICS =
            "\"playerCount\":3,\"totalSupplyMinor\":400000,\"gini\":0.4,"
                    + "\"sourceVolumeMinor\":50000,\"sinkVolumeMinor\":10000,\"basketIndex\":1.0,";

    private static final String GATE_CATALOG =
            "\"catalog\":[{\"id\":\"minecraft:coal\",\"p\":2.0,\"v\":1},{\"id\":\"minecraft:bone\",\"p\":2.0,\"v\":1}]";

    private static final String GATE_AGG =
            "{"
                    + METRICS
                    + GATE_CATALOG
                    + ",\"itemFlows\":["
                    + "{\"id\":\"minecraft:coal\",\"buyQty\":3,\"sellQty\":0,\"buyMinor\":0,\"sellMinor\":0,\"trades\":3},"
                    + "{\"id\":\"minecraft:bone\",\"buyQty\":0,\"sellQty\":192,\"buyMinor\":0,\"sellMinor\":0,\"trades\":3}"
                    + "],\"itemHoldings\":["
                    + "{\"id\":\"minecraft:coal\",\"players\":0,\"bags\":0,\"containers\":0,\"holders\":0},"
                    + "{\"id\":\"minecraft:bone\",\"players\":64,\"bags\":0,\"containers\":0,\"holders\":1}"
                    + "]}";

    private static final String V2_AGG = "{" + METRICS + GATE_CATALOG + "}";

    private static List<String> targetIds(ProposalDocument doc) {
        return doc.proposals().stream().map(ProposalDocument.PriceProposal::targetId).toList();
    }

    private static ProposalDocument proposalFromWorker(String body) {
        int at = body.indexOf("\"proposal\":");
        if (at < 0) {
            throw new AssertionError("proposal");
        }
        String proposalJson = body.substring(at + "\"proposal\":".length());
        if (proposalJson.endsWith("}")) {
            proposalJson = proposalJson.substring(0, proposalJson.length() - 1);
        }
        return ProposalDocument.parseJson(proposalJson);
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
        JevClient client = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.16.0");
        String body = client.requestBody(aggregate, List.of(Map.entry("minecraft:diamond", 10.0)));
        JsonMini.JsonValue root = JsonMini.parse(body);
        assertNull(root.get("state").get("itemFlows"));
        assertEquals(2.0, root.get("state").get("playerCount").number(), 0);
        assertEquals(1.0, root.get("questions").object().get("minecraft:diamond").get("instructions").get("buy_qty_7d").number(), 0);
    }

    private static void assertHoldingCounts(
            JsonMini.JsonValue instructions, long players, long bags, long containers, long holders) {
        assertEquals(players, instructions.get("held_by_players").number(), 0);
        assertEquals(bags, instructions.get("held_in_bags").number(), 0);
        assertEquals(containers, instructions.get("held_in_containers").number(), 0);
        assertEquals(holders, instructions.get("holders").number(), 0);
        assertEquals(JevClient.QUESTION_V4, instructions.get("question").string());
    }

    private static void assertHoldingsSurvive(String aggregate) {
        JevClient client = new JevClient("test-key", "http://127.0.0.1:9", "jev-1.16.0");
        String body = client.requestBody(aggregate, List.of(Map.entry("minecraft:diamond", 10.0)));
        assertFalse(body.contains("itemHoldings"));
        JsonMini.JsonValue root = JsonMini.parse(body);
        assertNull(root.get("state").get("itemHoldings"));
        assertNull(root.get("state").get("itemFlows"));
        assertEquals(2.0, root.get("state").get("playerCount").number(), 0);
        JsonMini.JsonValue instructions =
                root.get("questions").object().get("minecraft:diamond").get("instructions");
        assertHoldingCounts(instructions, 9, 1, 2, 3);
        assertNull(instructions.get("buy_qty_7d"));
    }

    private static final String V2_GOLDEN =
            """
            {"model":"jev-1.16.0","state":{"playerCount":3,"totalSupplyMinor":400000,"gini":0.4,"sourceVolumeMinor":50000,"sinkVolumeMinor":10000,"basketIndex":1.0,"catalog":[{"id":"minecraft:diamond","p":200.0,"v":3},{"id":"minecraft:iron_ingot","p":20.0,"v":2}]},"questions":{"minecraft:diamond":{"type":"score","instructions":{"item":"minecraft:diamond","current_price":200,"low_percent":-3,"high_percent":3,"question":"By what percent should the shop sell price of `item` change? A negative percent is a price cut, a positive percent is a price rise, and zero is no change. Use only the anonymous numbers in state."},"criteria":["Cut the price by 3 percent","Cut the price by 2 percent","Cut the price by 1 percent","Leave the price unchanged at 0 percent","Raise the price by 1 percent","Raise the price by 2 percent","Raise the price by 3 percent"]},"minecraft:iron_ingot":{"type":"score","instructions":{"item":"minecraft:iron_ingot","current_price":20,"low_percent":-3,"high_percent":3,"question":"By what percent should the shop sell price of `item` change? A negative percent is a price cut, a positive percent is a price rise, and zero is no change. Use only the anonymous numbers in state."},"criteria":["Cut the price by 3 percent","Cut the price by 2 percent","Cut the price by 1 percent","Leave the price unchanged at 0 percent","Raise the price by 1 percent","Raise the price by 2 percent","Raise the price by 3 percent"]}}}\
            """;

    /** Captured from requestBody before holdings were added. */
    private static final String V3_GOLDEN =
            """
            {"model":"jev-1.16.0","state":{"schemaVersion":3,"playerCount":3,"note":"itemFlows","catalog":[{"id":"minecraft:diamond","p":200.0,"v":1}]},"questions":{"minecraft:diamond":{"type":"score","instructions":{"item":"minecraft:diamond","current_price":200,"low_percent":-3,"high_percent":3,"buy_qty_7d":17,"sell_qty_7d":83,"buy_minor_7d":1700,"sell_minor_7d":8300,"trades_7d":9,"window_days":7,"question":"By what percent should the shop sell price of `item` change? A negative percent is a price cut, a positive percent is a price rise, and zero is no change. The goal is to keep the server economy balanced. If players sell this item to the shop much more than they buy it, it is being farmed and should get cheaper. If players buy it a lot and rarely sell it, the price can rise. If trades_7d is zero or very few, prefer no change. Use this item's 7-day counts in these instructions and the anonymous totals in state."},"criteria":["Cut the price by 3 percent","Cut the price by 2 percent","Cut the price by 1 percent","Leave the price unchanged at 0 percent","Raise the price by 1 percent","Raise the price by 2 percent","Raise the price by 3 percent"]},"minecraft:iron_ingot":{"type":"score","instructions":{"item":"minecraft:iron_ingot","current_price":20,"low_percent":-3,"high_percent":3,"buy_qty_7d":0,"sell_qty_7d":0,"buy_minor_7d":0,"sell_minor_7d":0,"trades_7d":0,"window_days":7,"question":"By what percent should the shop sell price of `item` change? A negative percent is a price cut, a positive percent is a price rise, and zero is no change. The goal is to keep the server economy balanced. If players sell this item to the shop much more than they buy it, it is being farmed and should get cheaper. If players buy it a lot and rarely sell it, the price can rise. If trades_7d is zero or very few, prefer no change. Use this item's 7-day counts in these instructions and the anonymous totals in state."},"criteria":["Cut the price by 3 percent","Cut the price by 2 percent","Cut the price by 1 percent","Leave the price unchanged at 0 percent","Raise the price by 1 percent","Raise the price by 2 percent","Raise the price by 3 percent"]},"minecraft:coal":{"type":"score","instructions":{"item":"minecraft:coal","current_price":2,"low_percent":-3,"high_percent":3,"buy_qty_7d":0,"sell_qty_7d":0,"buy_minor_7d":0,"sell_minor_7d":0,"trades_7d":4,"window_days":7,"question":"By what percent should the shop sell price of `item` change? A negative percent is a price cut, a positive percent is a price rise, and zero is no change. The goal is to keep the server economy balanced. If players sell this item to the shop much more than they buy it, it is being farmed and should get cheaper. If players buy it a lot and rarely sell it, the price can rise. If trades_7d is zero or very few, prefer no change. Use this item's 7-day counts in these instructions and the anonymous totals in state."},"criteria":["Cut the price by 3 percent","Cut the price by 2 percent","Cut the price by 1 percent","Leave the price unchanged at 0 percent","Raise the price by 1 percent","Raise the price by 2 percent","Raise the price by 3 percent"]}}}\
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
            {"minecraft:diamond", "375"},
            {"minecraft:iron_ingot", "10"},
            {"minecraft:gold_ingot", "25"},
            {"minecraft:copper_ingot", "3"},
            {"minecraft:coal", "2"},
            {"minecraft:charcoal", "2"},
            {"minecraft:redstone", "3"},
            {"minecraft:lapis_lazuli", "4"},
            {"minecraft:emerald", "80"},
            {"minecraft:nether_quartz", "6"},
            {"minecraft:netherite_scrap", "2500"},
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
            {"minecraft:ender_pearl", "125"},
            {"minecraft:blaze_rod", "250"},
            {"minecraft:slime_ball", "40"},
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
        sb.append("{\"model\":\"jev-1.16.0\",\"answers\":{");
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
