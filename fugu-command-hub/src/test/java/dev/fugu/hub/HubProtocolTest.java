package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.fugu.api.hub.HubPanelView;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class HubProtocolTest {
    private static final HubDashboard DASHBOARD =
            new HubDashboard("1,234", true, 2, 3, 16, 1, "オーバーワールド");

    private static byte[] json(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static JsonObject parse(byte[] payload) {
        assertNotNull(payload, "payload was null");
        return JsonParser.parseString(new String(payload, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    @Test
    void openMenuWithAllEntriesStaysUnderBudget() {
        byte[] payload =
                HubWireCodec.openMenu(
                        HubCatalog.HOME,
                        DASHBOARD,
                        HubCatalog.categories(),
                        HubCatalog.entries());
        assertNotNull(payload);
        assertTrue(payload.length <= HubWireCodec.MAX_S2C_BYTES);

        JsonObject object = parse(payload);
        assertEquals(1, object.get("v").getAsInt());
        assertEquals("OPEN_MENU", object.get("type").getAsString());
        assertEquals("home", object.get("initialTab").getAsString());
        assertEquals(10, object.getAsJsonArray("categories").size());
        assertEquals(80, object.getAsJsonArray("entries").size());

        JsonObject dashboard = object.getAsJsonObject("dashboard");
        assertEquals("1,234", dashboard.get("balanceText").getAsString());
        assertTrue(dashboard.get("balanceKnown").getAsBoolean());
        assertEquals(2, dashboard.get("mailboxPending").getAsInt());
        assertEquals(3, dashboard.get("serverDay").getAsInt());
        assertEquals(16, dashboard.get("difficultyPercent").getAsInt());
        assertEquals(1, dashboard.get("onlineCount").getAsInt());
        assertEquals("オーバーワールド", dashboard.get("worldName").getAsString());

        JsonObject rewards = object.getAsJsonArray("categories").get(0).getAsJsonObject();
        assertEquals("rewards", rewards.get("id").getAsString());
        assertEquals("報酬・郵便", rewards.get("title").getAsString());
        assertEquals("報酬", rewards.get("shortTitle").getAsString());
        assertEquals("minecraft:sunflower", rewards.get("icon").getAsString());
        assertEquals("husbandry", rewards.get("background").getAsString());

        JsonObject claim = null;
        for (var element : object.getAsJsonArray("entries")) {
            JsonObject row = element.getAsJsonObject();
            if ("fugu_claim".equals(row.get("id").getAsString())) {
                claim = row;
                break;
            }
        }
        assertNotNull(claim);
        assertEquals("rewards", claim.get("category").getAsString());
        assertEquals("minecraft:paper", claim.get("icon").getAsString());
        assertEquals("MAILBOX_STATE", claim.get("iconKind").getAsString());
        assertEquals("/fugu claim", claim.get("commandHint").getAsString());
        assertTrue(claim.get("keepOpen").getAsBoolean());
        assertTrue(claim.get("inlineView").getAsBoolean());
        assertTrue(claim.get("defaultPinned").getAsBoolean());

        JsonObject shop = null;
        for (var element : object.getAsJsonArray("entries")) {
            JsonObject row = element.getAsJsonObject();
            if ("shop".equals(row.get("id").getAsString())) {
                shop = row;
                break;
            }
        }
        assertNotNull(shop);
        assertFalse(shop.get("keepOpen").getAsBoolean());
        assertFalse(shop.get("inlineView").getAsBoolean());
    }

    @Test
    void stateUpdateAndHelloAckUseTheLockedSchema() {
        JsonObject state = parse(HubWireCodec.stateUpdate(DASHBOARD));
        assertEquals(1, state.get("v").getAsInt());
        assertEquals("STATE_UPDATE", state.get("type").getAsString());
        assertEquals(
                "1,234", state.getAsJsonObject("dashboard").get("balanceText").getAsString());
        assertFalse(state.has("entries"));
        assertFalse(state.has("categories"));

        JsonObject ack = parse(HubWireCodec.helloAck());
        assertEquals(1, ack.get("v").getAsInt());
        assertEquals("HELLO_ACK", ack.get("type").getAsString());
        assertEquals("1", ack.get("serverVersion").getAsString());
    }

    @Test
    void acceptsOnlyTheFourKnownClientRequests() {
        HubWireCodec.Inbound hello =
                HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"HELLO\",\"clientVersion\":\"1\"}"));
        assertNotNull(hello);
        assertEquals(HubWireCodec.InboundType.HELLO, hello.type());

        HubWireCodec.Inbound open = HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"OPEN_REQUEST\"}"));
        assertNotNull(open);
        assertEquals(HubWireCodec.InboundType.OPEN_REQUEST, open.type());

        HubWireCodec.Inbound refresh =
                HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"REFRESH_REQUEST\"}"));
        assertNotNull(refresh);
        assertEquals(HubWireCodec.InboundType.REFRESH_REQUEST, refresh.type());

        HubWireCodec.Inbound execute =
                HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"fugu_claim\"}"));
        assertNotNull(execute);
        assertEquals(HubWireCodec.InboundType.EXECUTE, execute.type());
        assertEquals("fugu_claim", execute.id());
        assertNull(execute.action());

        HubWireCodec.Inbound inspect =
                HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"INSPECT\",\"id\":\"fugu_balance\"}"));
        assertNotNull(inspect);
        assertEquals(HubWireCodec.InboundType.INSPECT, inspect.type());
        assertEquals("fugu_balance", inspect.id());
        assertNull(inspect.action());

        HubWireCodec.Inbound panelAction =
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_claim\",\"action\":\"claim_all\"}"));
        assertNotNull(panelAction);
        assertEquals(HubWireCodec.InboundType.PANEL_ACTION, panelAction.type());
        assertEquals("fugu_claim", panelAction.id());
        assertEquals("claim_all", panelAction.action());
    }

    @Test
    void rejectsMalformedOversizedUnknownAndInjectionPayloads() {
        assertNull(HubWireCodec.decodeC2S(null));
        assertNull(HubWireCodec.decodeC2S(new byte[0]));
        assertNull(HubWireCodec.decodeC2S(new byte[HubWireCodec.MAX_C2S_BYTES + 1]));
        assertNull(HubWireCodec.decodeC2S(new byte[] {(byte) 0xff, (byte) 0xfe, 0x00}));
        assertNull(HubWireCodec.decodeC2S(json("not json")));
        assertNull(HubWireCodec.decodeC2S(json("[]")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":2,\"type\":\"OPEN_REQUEST\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":0,\"type\":\"OPEN_REQUEST\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1.5,\"type\":\"OPEN_REQUEST\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":\"1\",\"type\":\"OPEN_REQUEST\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"HELLO\",\"clientVersion\":1}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"RUN_COMMAND\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"OPEN_REQUEST\",\"command\":\"op\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"EXECUTE\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"fugu claim\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"/op fugubot1\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"cmd:fugu_claim\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"FUGU_CLAIM\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"does_not_exist\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"fugu_claim\",\"command\":\"op\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"HELLO\",\"command\":\"op\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"a_very_long_entry_id_exceeding_32ch\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"EXECUTE\",\"id\":\"fugu-claim\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"INSPECT\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"INSPECT\",\"id\":\"does_not_exist\"}")));
        assertNull(HubWireCodec.decodeC2S(json("{\"v\":1,\"type\":\"INSPECT\",\"id\":\"/op x\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"INSPECT\",\"id\":\"bukka\",\"extra\":1}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_claim\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_claim\",\"action\":\"\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_claim\",\"action\":\"/op\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_claim\",\"action\":\"claim all\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_claim\",\"action\":\"a:b\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_claim\",\"action\":\"a_very_long_action_exceeding_32ch\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_claim\",\"action\":\"claim_all\",\"cmd\":\"op\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"unknown\",\"action\":\"claim_all\"}")));

        byte[] boundary = new byte[HubWireCodec.MAX_C2S_BYTES];
        Arrays.fill(boundary, (byte) ' ');
        assertNull(HubWireCodec.decodeC2S(boundary));
    }

    @Test
    void nullAndOversizedOutboundPayloadsFailSafely() {
        JsonObject nullState = parse(HubWireCodec.stateUpdate(null));
        assertEquals("STATE_UPDATE", nullState.get("type").getAsString());
        JsonObject nullDash = nullState.getAsJsonObject("dashboard");
        assertEquals("確認中...", nullDash.get("balanceText").getAsString());
        assertFalse(nullDash.get("balanceKnown").getAsBoolean());
        assertEquals(0, nullDash.get("mailboxPending").getAsInt());

        JsonObject emptyMenu = parse(HubWireCodec.openMenu("   ", null, null, null));
        assertEquals("home", emptyMenu.get("initialTab").getAsString());
        assertEquals(0, emptyMenu.getAsJsonArray("categories").size());
        assertEquals(0, emptyMenu.getAsJsonArray("entries").size());

        List<HubCatalog.Entry> bloated = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            bloated.addAll(HubCatalog.entries());
        }
        assertNull(
                HubWireCodec.openMenu(
                        HubCatalog.HOME, DASHBOARD, HubCatalog.categories(), bloated));
    }

    @Test
    void raidWorldIsFailClosedForMenuAndExecute() {
        assertTrue(HubSecurity.isRaidWorldName("fugu_raid"));
        assertTrue(HubSecurity.isRaidWorldName(" FUGU_RAID "));
        assertFalse(HubSecurity.isRaidWorldName("world"));
        assertFalse(HubSecurity.isRaidWorldName("fugu_raid_copy"));
        assertFalse(HubSecurity.isRaidWorldName(""));
        assertFalse(HubSecurity.isRaidWorldName("   "));
        assertFalse(HubSecurity.isRaidWorldName(null));
        assertEquals("レイド中は /menu を開けません", HubSecurity.RAID_DENIED);
        assertTrue(HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.OPEN_REQUEST));
        assertTrue(HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.EXECUTE));
        assertTrue(HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.PANEL_ACTION));
        assertFalse(HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.HELLO));
        assertFalse(
                HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.REFRESH_REQUEST));
        assertFalse(HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.INSPECT));
    }

    @Test
    void panelViewRoundTripsWithoutRefreshDashboardAndTrimsDeterministically() {
        HubPanelView view =
                new HubPanelView(
                        "fugu_claim",
                        "郵便を一括受取",
                        "未受取の報酬",
                        "受取可能",
                        HubPanelView.TONE_OK,
                        List.of(new HubPanelView.Metric("未受取", "3件", HubPanelView.TONE_WARN)),
                        List.of(
                                new HubPanelView.Section(
                                        "受取待ち一覧",
                                        List.of(
                                                new HubPanelView.Row(
                                                        "ログイン報酬",
                                                        "100 コイン",
                                                        "期限なし",
                                                        HubPanelView.TONE_INFO)))),
                        List.of(
                                new HubPanelView.Action(
                                        "claim_all", "一括受取", HubPanelView.STYLE_PRIMARY, true)),
                        "確認して受け取れます",
                        HubPanelView.TONE_INFO,
                        true);

        byte[] encoded = HubWireCodec.panelView(view);
        assertNotNull(encoded);
        assertTrue(encoded.length <= HubWireCodec.MAX_S2C_BYTES);

        JsonObject root = parse(encoded);
        assertEquals(1, root.get("v").getAsInt());
        assertEquals("PANEL_VIEW", root.get("type").getAsString());
        JsonObject decoded = root.getAsJsonObject("view");
        assertFalse(decoded.has("refreshDashboard"));
        assertEquals("fugu_claim", decoded.get("entryId").getAsString());
        assertEquals("郵便を一括受取", decoded.get("title").getAsString());
        assertEquals("受取可能", decoded.get("statusBadge").getAsString());
        assertEquals("ok", decoded.get("statusTone").getAsString());
        assertEquals(1, decoded.getAsJsonArray("metrics").size());
        assertEquals(1, decoded.getAsJsonArray("sections").size());
        assertEquals(1, decoded.getAsJsonArray("actions").size());
        assertEquals("確認して受け取れます", decoded.get("notice").getAsString());

        // Oversized rows across sections (>32000B) must trim trailing rows and add …ほか省略.
        List<HubPanelView.Row> heavyRows = new ArrayList<>();
        String pad = "あ".repeat(400);
        for (int i = 0; i < 20; i++) {
            heavyRows.add(new HubPanelView.Row("項目" + i, pad, pad, HubPanelView.TONE_INFO));
        }
        HubPanelView oversizedRows =
                new HubPanelView(
                        "bukka",
                        "巨大ビュー",
                        "テスト",
                        "正常",
                        HubPanelView.TONE_OK,
                        List.of(),
                        List.of(
                                new HubPanelView.Section("セクション1", heavyRows),
                                new HubPanelView.Section("セクション2", heavyRows)),
                        List.of(),
                        "",
                        HubPanelView.TONE_INFO,
                        false);
        byte[] trimmedPayload = HubWireCodec.panelView(oversizedRows);
        assertNotNull(trimmedPayload);
        assertTrue(trimmedPayload.length <= HubWireCodec.MAX_S2C_BYTES);
        JsonObject trimmedRoot = parse(trimmedPayload);
        JsonArray trimmedSections = trimmedRoot.getAsJsonObject("view").getAsJsonArray("sections");
        boolean sawEllipsis = false;
        for (var secEl : trimmedSections) {
            JsonArray rows = secEl.getAsJsonObject().getAsJsonArray("rows");
            for (var rowEl : rows) {
                if ("…ほか省略".equals(rowEl.getAsJsonObject().get("label").getAsString())) {
                    sawEllipsis = true;
                }
            }
        }
        assertTrue(sawEllipsis, "expected ellipsis row after trimming");

        // Huge strings in title/notice/metrics/actions (>32000B) must truncate rather than return null.
        String mega = "漢字".repeat(20_000);
        HubPanelView megaStrings =
                new HubPanelView(
                        "bukka",
                        mega,
                        mega,
                        mega,
                        "invalid_tone",
                        List.of(new HubPanelView.Metric(mega, mega, HubPanelView.TONE_WARN)),
                        List.of(
                                new HubPanelView.Section(
                                        mega,
                                        List.of(new HubPanelView.Row(mega, mega, mega, HubPanelView.TONE_OK)))),
                        List.of(new HubPanelView.Action("act_1", mega, "unknown", true)),
                        mega,
                        HubPanelView.TONE_DANGER,
                        false);
        byte[] truncatedPayload = HubWireCodec.panelView(megaStrings);
        assertNotNull(truncatedPayload);
        assertTrue(truncatedPayload.length <= HubWireCodec.MAX_S2C_BYTES);
        JsonObject truncatedRoot = parse(truncatedPayload);
        assertEquals("PANEL_VIEW", truncatedRoot.get("type").getAsString());
        assertEquals("info", truncatedRoot.getAsJsonObject("view").get("statusTone").getAsString());

        byte[] nullSafe = HubWireCodec.panelView(null);
        assertNotNull(nullSafe);
        assertTrue(nullSafe.length <= HubWireCodec.MAX_S2C_BYTES);
        JsonObject nullRoot = parse(nullSafe);
        assertTrue(
                nullRoot.getAsJsonObject("view").get("entryId").getAsString().matches("[a-z0-9_]{1,32}"));
    }

    @Test
    void panelViewTruncationPreservesActionIdsAndFiltersInvalidTokens() {
        String mega = "漢字".repeat(20_000);
        HubPanelView hugeWithActions =
                new HubPanelView(
                        "chatsound",
                        mega,
                        mega,
                        mega,
                        HubPanelView.TONE_INFO,
                        List.of(new HubPanelView.Metric(mega, mega, HubPanelView.TONE_INFO)),
                        List.of(
                                new HubPanelView.Section(
                                        mega,
                                        List.of(new HubPanelView.Row(mega, mega, mega, HubPanelView.TONE_INFO)))),
                        List.of(
                                new HubPanelView.Action("claim_all", mega, HubPanelView.STYLE_PRIMARY, true),
                                new HubPanelView.Action("mode_minecraft", mega, HubPanelView.STYLE_SECONDARY, true),
                                new HubPanelView.Action("view_target", mega, HubPanelView.STYLE_SECONDARY, true),
                                new HubPanelView.Action("bad action", "不正", HubPanelView.STYLE_DANGER, true),
                                new HubPanelView.Action("bad/slash", "不正2", HubPanelView.STYLE_DANGER, true)),
                        mega,
                        HubPanelView.TONE_INFO,
                        false);

        byte[] encoded = HubWireCodec.panelView(hugeWithActions);
        assertNotNull(encoded);
        assertTrue(encoded.length <= HubWireCodec.MAX_S2C_BYTES);
        JsonObject viewObj = parse(encoded).getAsJsonObject("view");
        String entryId = viewObj.get("entryId").getAsString();
        assertTrue(entryId.matches("[a-z0-9_]{1,32}"), "invalid entryId: " + entryId);
        assertFalse(entryId.contains("…"));

        JsonArray actions = viewObj.getAsJsonArray("actions");
        for (var el : actions) {
            String actionId = el.getAsJsonObject().get("id").getAsString();
            assertTrue(actionId.matches("[a-z0-9_]{1,32}"), "corrupted action.id: " + actionId);
            assertFalse(actionId.contains("…"), "action.id must not contain ellipsis: " + actionId);
        }

        // Also verify normal-sized PANEL_VIEW filters invalid action IDs without dropping valid ones.
        HubPanelView normalMixedActions =
                new HubPanelView(
                        "chatsound",
                        "チャット音",
                        "通知設定",
                        "有効",
                        HubPanelView.TONE_OK,
                        List.of(),
                        List.of(),
                        List.of(
                                new HubPanelView.Action("mode_minecraft", "マイクラのみ", HubPanelView.STYLE_PRIMARY, true),
                                new HubPanelView.Action("claim_all", "一括", HubPanelView.STYLE_SECONDARY, true),
                                new HubPanelView.Action("view_target", "対象", HubPanelView.STYLE_SECONDARY, true),
                                new HubPanelView.Action("invalid:id", "除外対象", HubPanelView.STYLE_DANGER, true)),
                        "",
                        HubPanelView.TONE_INFO,
                        false);
        JsonObject mixedView = parse(HubWireCodec.panelView(normalMixedActions)).getAsJsonObject("view");
        JsonArray mixedActions = mixedView.getAsJsonArray("actions");
        assertEquals(3, mixedActions.size());
        assertEquals("mode_minecraft", mixedActions.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals("claim_all", mixedActions.get(1).getAsJsonObject().get("id").getAsString());
        assertEquals("view_target", mixedActions.get(2).getAsJsonObject().get("id").getAsString());

        // Invalid huge entryId must sanitize to a valid token without ellipsis.
        HubPanelView badEntryIdView =
                new HubPanelView(
                        "bad/entry/" + mega,
                        mega,
                        mega,
                        mega,
                        HubPanelView.TONE_WARN,
                        List.of(),
                        List.of(),
                        List.of(),
                        mega,
                        HubPanelView.TONE_WARN,
                        false);
        byte[] badEntryEncoded = HubWireCodec.panelView(badEntryIdView);
        assertTrue(badEntryEncoded.length <= HubWireCodec.MAX_S2C_BYTES);
        String sanitizedEntryId = parse(badEntryEncoded).getAsJsonObject("view").get("entryId").getAsString();
        assertTrue(sanitizedEntryId.matches("[a-z0-9_]{1,32}"), sanitizedEntryId);
        assertFalse(sanitizedEntryId.contains("…"));
    }
}
