package dev.fugu.companion.fabric.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class HubProtocolClientTest {

    @Test
    void encodesAllC2sMessagesWithinSizeLimits() {
        assertEquals(65536, HubProtocolClient.MAX_S2C_BYTES);
        byte[] hello = HubProtocolClient.encodeHello("0.1.7-S9");
        assertTrue(hello.length > 0 && hello.length <= HubProtocolClient.MAX_C2S_BYTES);
        JsonObject helloJson = JsonParser.parseString(new String(hello, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(1, helloJson.get("v").getAsInt());
        assertEquals("HELLO", helloJson.get("type").getAsString());
        assertEquals("0.1.7-S9", helloJson.get("clientVersion").getAsString());

        byte[] open = HubProtocolClient.encodeOpenRequest();
        assertTrue(open.length <= HubProtocolClient.MAX_C2S_BYTES);
        JsonObject openJson = JsonParser.parseString(new String(open, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("OPEN_REQUEST", openJson.get("type").getAsString());

        byte[] refresh = HubProtocolClient.encodeRefreshRequest();
        assertTrue(refresh.length <= HubProtocolClient.MAX_C2S_BYTES);
        JsonObject refreshJson = JsonParser.parseString(new String(refresh, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("REFRESH_REQUEST", refreshJson.get("type").getAsString());

        byte[] exec = HubProtocolClient.encodeExecute("fugu_claim");
        assertTrue(exec.length <= HubProtocolClient.MAX_C2S_BYTES);
        JsonObject execJson = JsonParser.parseString(new String(exec, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("EXECUTE", execJson.get("type").getAsString());
        assertEquals("fugu_claim", execJson.get("id").getAsString());

        byte[] inspect = HubProtocolClient.encodeInspect("bukka");
        assertTrue(inspect.length <= HubProtocolClient.MAX_C2S_BYTES);
        JsonObject inspectJson = JsonParser.parseString(new String(inspect, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("INSPECT", inspectJson.get("type").getAsString());
        assertEquals("bukka", inspectJson.get("id").getAsString());

        byte[] panelAction = HubProtocolClient.encodePanelAction("fugu_claim", "claim_all");
        assertTrue(panelAction.length <= HubProtocolClient.MAX_C2S_BYTES);
        JsonObject actionJson = JsonParser.parseString(new String(panelAction, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("PANEL_ACTION", actionJson.get("type").getAsString());
        assertEquals("fugu_claim", actionJson.get("id").getAsString());
        assertEquals("claim_all", actionJson.get("action").getAsString());
        assertFalse(actionJson.has("input"));

        byte[] panelActionWithInput = HubProtocolClient.encodePanelAction("fugu_pay", "send", "50\n0\r\u0007");
        JsonObject actionWithInputJson =
                JsonParser.parseString(new String(panelActionWithInput, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("500", actionWithInputJson.get("input").getAsString());

        byte[] panelActionLongInput = HubProtocolClient.encodePanelAction("fugu_pay", "send", "あ".repeat(70));
        JsonObject actionLongInputJson =
                JsonParser.parseString(new String(panelActionLongInput, StandardCharsets.UTF_8)).getAsJsonObject();
        String encodedLongInput = actionLongInputJson.get("input").getAsString();
        assertEquals(64, encodedLongInput.codePointCount(0, encodedLongInput.length()));
    }

    @Test
    void rejectsInvalidExecuteInspectAndActionIds() {
        assertFalse(HubProtocolClient.isValidEntryId(null));
        assertFalse(HubProtocolClient.isValidEntryId(""));
        assertFalse(HubProtocolClient.isValidEntryId("/shop"));
        assertFalse(HubProtocolClient.isValidEntryId("shop extra"));
        assertFalse(HubProtocolClient.isValidEntryId("fugu:shop"));
        assertFalse(HubProtocolClient.isValidEntryId("SHOP"));
        assertFalse(HubProtocolClient.isValidEntryId("a".repeat(33)));

        assertTrue(HubProtocolClient.isValidActionId("claim_all"));
        assertFalse(HubProtocolClient.isValidActionId(null));
        assertFalse(HubProtocolClient.isValidActionId(""));
        assertFalse(HubProtocolClient.isValidActionId("/claim"));
        assertFalse(HubProtocolClient.isValidActionId("claim all"));
        assertFalse(HubProtocolClient.isValidActionId("a:b"));
        assertFalse(HubProtocolClient.isValidActionId("CLAIM"));
        assertFalse(HubProtocolClient.isValidActionId("a".repeat(33)));

        assertThrows(IllegalArgumentException.class, () -> HubProtocolClient.encodeExecute("/op me"));
        assertThrows(IllegalArgumentException.class, () -> HubProtocolClient.encodeExecute("shop arg"));
        assertThrows(IllegalArgumentException.class, () -> HubProtocolClient.encodeExecute(""));
        assertThrows(IllegalArgumentException.class, () -> HubProtocolClient.encodeInspect("BAD"));
        assertThrows(IllegalArgumentException.class, () -> HubProtocolClient.encodePanelAction("BAD", "claim_all"));
        assertThrows(IllegalArgumentException.class, () -> HubProtocolClient.encodePanelAction("fugu_claim", "bad action"));
    }

    @Test
    void decodesHelloAckStateUpdateAndFull52EntryOpenMenu() {
        byte[] ackBytes = "{\"v\":1,\"type\":\"HELLO_ACK\",\"serverVersion\":\"1\"}".getBytes(StandardCharsets.UTF_8);
        HubMenuModel.HelloAck ack =
                assertInstanceOf(HubMenuModel.HelloAck.class, HubProtocolClient.decodeS2c(ackBytes).orElseThrow());
        assertEquals("1", ack.serverVersion());

        JsonObject dash = dashboardJson("1,250 円", true, 3, 14, 28, 7, "オーバーワールド");
        JsonObject stateObj = new JsonObject();
        stateObj.addProperty("v", 1);
        stateObj.addProperty("type", "STATE_UPDATE");
        stateObj.add("dashboard", dash);
        HubMenuModel.StateUpdate update =
                assertInstanceOf(
                        HubMenuModel.StateUpdate.class,
                        HubProtocolClient.decodeS2c(stateObj.toString().getBytes(StandardCharsets.UTF_8)).orElseThrow());
        assertEquals(3, update.dashboard().mailboxPending());
        assertEquals("1,250 円", update.dashboard().balanceText());

        JsonObject openObj = new JsonObject();
        openObj.addProperty("v", 1);
        openObj.addProperty("type", "OPEN_MENU");
        openObj.addProperty("initialTab", "home");
        openObj.add("dashboard", dash);

        JsonArray cats = new JsonArray();
        for (int c = 0; c < 9; c++) {
            JsonObject cat = new JsonObject();
            cat.addProperty("id", "cat_" + c);
            cat.addProperty("title", "カテゴリ" + c);
            cat.addProperty("shortTitle", "短" + c);
            cat.addProperty("icon", "minecraft:sunflower");
            cat.addProperty("background", c % 2 == 0 ? "adventure" : "husbandry");
            cat.addProperty("description", "説明" + c);
            cats.add(cat);
        }
        openObj.add("categories", cats);

        JsonArray entries = new JsonArray();
        for (int i = 0; i < 52; i++) {
            JsonObject e = new JsonObject();
            e.addProperty("id", i == 0 ? "fugu_claim" : "entry_" + i);
            e.addProperty("category", "cat_" + (i % 9));
            e.addProperty("icon", "minecraft:paper");
            e.addProperty("iconKind", i == 0 ? "MAILBOX_STATE" : "ITEM");
            e.addProperty("title", "項目" + i);
            e.addProperty("summary", "要約" + i);
            e.addProperty("detail", "詳細" + i);
            e.addProperty("keywords", "kw" + i);
            e.addProperty("commandHint", "/cmd" + i);
            e.addProperty("keepOpen", i % 3 == 0);
            e.addProperty("defaultPinned", i < 4);
            entries.add(e);
        }
        openObj.add("entries", entries);

        byte[] openBytes = openObj.toString().getBytes(StandardCharsets.UTF_8);
        assertTrue(openBytes.length <= HubProtocolClient.MAX_S2C_BYTES);
        HubMenuModel.OpenMenu open =
                assertInstanceOf(
                        HubMenuModel.OpenMenu.class, HubProtocolClient.decodeS2c(openBytes).orElseThrow());
        assertEquals(9, open.snapshot().categories().size());
        assertEquals(52, open.snapshot().entries().size());
        assertTrue(open.snapshot().entries().get(0).isMailboxState());
    }

    @Test
    void failsClosedOnMalformedUtf8OversizeUnknownTypeBadIdAndExtraKeys() {
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(null));
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(new byte[0]));
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(new byte[HubProtocolClient.MAX_S2C_BYTES + 1]));
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(new byte[] {(byte) 0xFF, (byte) 0xFE, 0x7B}));
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c("not-json".getBytes(StandardCharsets.UTF_8)));
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c("[]".getBytes(StandardCharsets.UTF_8)));

        // Wrong version or unknown type
        assertEquals(
                Optional.empty(),
                HubProtocolClient.decodeS2c(
                        "{\"v\":2,\"type\":\"HELLO_ACK\",\"serverVersion\":\"1\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(
                Optional.empty(),
                HubProtocolClient.decodeS2c(
                        "{\"v\":1.5,\"type\":\"HELLO_ACK\",\"serverVersion\":\"1\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(
                Optional.empty(),
                HubProtocolClient.decodeS2c(
                        "{\"v\":1,\"type\":\"RUN_RAW_CMD\"}".getBytes(StandardCharsets.UTF_8)));

        // Extra key on root
        assertEquals(
                Optional.empty(),
                HubProtocolClient.decodeS2c(
                        "{\"v\":1,\"type\":\"HELLO_ACK\",\"serverVersion\":\"1\",\"extra\":true}"
                                .getBytes(StandardCharsets.UTF_8)));

        // Extra key on dashboard
        JsonObject badDash = dashboardJson("100", true, 0, 1, 0, 1, "world");
        badDash.addProperty("evil", "x");
        JsonObject stateObj = new JsonObject();
        stateObj.addProperty("v", 1);
        stateObj.addProperty("type", "STATE_UPDATE");
        stateObj.add("dashboard", badDash);
        assertEquals(
                Optional.empty(),
                HubProtocolClient.decodeS2c(stateObj.toString().getBytes(StandardCharsets.UTF_8)));

        // Bad entry id inside OPEN_MENU
        JsonObject openObj = new JsonObject();
        openObj.addProperty("v", 1);
        openObj.addProperty("type", "OPEN_MENU");
        openObj.addProperty("initialTab", "home");
        openObj.add("dashboard", dashboardJson("100", true, 0, 1, 0, 1, "world"));
        openObj.add("categories", new JsonArray());
        JsonArray entries = new JsonArray();
        JsonObject badEntry = new JsonObject();
        badEntry.addProperty("id", "/op me");
        badEntry.addProperty("category", "rewards");
        badEntry.addProperty("icon", "minecraft:paper");
        badEntry.addProperty("iconKind", "ITEM");
        badEntry.addProperty("title", "bad");
        badEntry.addProperty("summary", "bad");
        badEntry.addProperty("detail", "bad");
        badEntry.addProperty("keywords", "");
        badEntry.addProperty("commandHint", "");
        badEntry.addProperty("keepOpen", false);
        badEntry.addProperty("defaultPinned", false);
        entries.add(badEntry);
        openObj.add("entries", entries);
        assertEquals(
                Optional.empty(),
                HubProtocolClient.decodeS2c(openObj.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void decodesPanelViewAndValidatesInlineViewAndStrictKeys() {
        // 1. OPEN_MENU inlineView omitted defaults to keepOpen; explicit inlineView respected; non-boolean rejected
        JsonObject openObj = new JsonObject();
        openObj.addProperty("v", 1);
        openObj.addProperty("type", "OPEN_MENU");
        openObj.addProperty("initialTab", "home");
        openObj.add("dashboard", dashboardJson("500", true, 1, 5, 10, 2, "オーバーワールド"));
        openObj.add("categories", new JsonArray());
        JsonArray entries = new JsonArray();
        JsonObject e1 = new JsonObject();
        e1.addProperty("id", "fugu_claim");
        e1.addProperty("category", "rewards");
        e1.addProperty("icon", "minecraft:paper");
        e1.addProperty("iconKind", "MAILBOX_STATE");
        e1.addProperty("title", "郵便");
        e1.addProperty("summary", "要約");
        e1.addProperty("detail", "詳細");
        e1.addProperty("keywords", "");
        e1.addProperty("commandHint", "/fugu claim");
        e1.addProperty("keepOpen", true);
        e1.addProperty("defaultPinned", true);
        e1.addProperty("inlineView", false);
        entries.add(e1);
        JsonObject e2 = new JsonObject();
        e2.addProperty("id", "fugu_mailbox");
        e2.addProperty("category", "rewards");
        e2.addProperty("icon", "minecraft:paper");
        e2.addProperty("iconKind", "MAILBOX_STATE");
        e2.addProperty("title", "郵便一覧");
        e2.addProperty("summary", "要約");
        e2.addProperty("detail", "詳細");
        e2.addProperty("keywords", "");
        e2.addProperty("commandHint", "/fugu mailbox");
        e2.addProperty("keepOpen", true);
        e2.addProperty("defaultPinned", false);
        entries.add(e2);
        openObj.add("entries", entries);
        HubMenuModel.OpenMenu decodedOpen =
                assertInstanceOf(
                        HubMenuModel.OpenMenu.class,
                        HubProtocolClient.decodeS2c(openObj.toString().getBytes(StandardCharsets.UTF_8)).orElseThrow());
        assertFalse(decodedOpen.snapshot().entries().get(0).inlineView());
        assertTrue(decodedOpen.snapshot().entries().get(1).inlineView());

        e1.addProperty("inlineView", "yes");
        assertEquals(
                Optional.empty(),
                HubProtocolClient.decodeS2c(openObj.toString().getBytes(StandardCharsets.UTF_8)));

        // 2. Valid PANEL_VIEW
        JsonObject pvRoot = validPanelViewJson("fugu_claim", "claim_all");
        HubMenuModel.PanelViewMessage pvMsg =
                assertInstanceOf(
                        HubMenuModel.PanelViewMessage.class,
                        HubProtocolClient.decodeS2c(pvRoot.toString().getBytes(StandardCharsets.UTF_8)).orElseThrow());
        assertEquals("fugu_claim", pvMsg.view().entryId());
        assertEquals(1, pvMsg.view().metrics().size());
        assertEquals(1, pvMsg.view().sections().size());
        assertEquals(1, pvMsg.view().actions().size());
        assertEquals("claim_all", pvMsg.view().actions().get(0).id());

        // 3. Reject extra keys & invalid entry/action IDs
        JsonObject extraRoot = validPanelViewJson("fugu_claim", "claim_all");
        extraRoot.addProperty("extra", 1);
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(extraRoot.toString().getBytes(StandardCharsets.UTF_8)));

        JsonObject badEntryId = validPanelViewJson("/op", "claim_all");
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(badEntryId.toString().getBytes(StandardCharsets.UTF_8)));

        JsonObject badActionId = validPanelViewJson("fugu_claim", "claim all");
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(badActionId.toString().getBytes(StandardCharsets.UTF_8)));

        JsonObject extraRowKey = validPanelViewJson("fugu_claim", "claim_all");
        extraRowKey.getAsJsonObject("view")
                .getAsJsonArray("sections")
                .get(0).getAsJsonObject()
                .getAsJsonArray("rows")
                .get(0).getAsJsonObject()
                .addProperty("cmd", "/op");
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(extraRowKey.toString().getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void decodesOpOnlyRowActionIdInputAndEightActionsWithFailClosedValidation() {
        JsonObject openObj = new JsonObject();
        openObj.addProperty("v", 1);
        openObj.addProperty("type", "OPEN_MENU");
        openObj.addProperty("initialTab", "home");
        openObj.add("dashboard", dashboardJson("500", true, 0, 5, 10, 2, "オーバーワールド"));

        JsonArray cats = new JsonArray();
        JsonObject normalCat = new JsonObject();
        normalCat.addProperty("id", "economy");
        normalCat.addProperty("title", "経済");
        normalCat.addProperty("shortTitle", "経済");
        normalCat.addProperty("icon", "minecraft:gold_ingot");
        normalCat.addProperty("background", "stone");
        normalCat.addProperty("description", "経済系");
        cats.add(normalCat);

        JsonObject opCat = new JsonObject();
        opCat.addProperty("id", "admin");
        opCat.addProperty("title", "管理");
        opCat.addProperty("shortTitle", "OP専用");
        opCat.addProperty("icon", "minecraft:command_block");
        opCat.addProperty("background", "nether");
        opCat.addProperty("description", "OP専用管理機能");
        opCat.addProperty("opOnly", true);
        cats.add(opCat);
        openObj.add("categories", cats);

        JsonArray entries = new JsonArray();
        JsonObject payEntry = new JsonObject();
        payEntry.addProperty("id", "fugu_pay");
        payEntry.addProperty("category", "economy");
        payEntry.addProperty("icon", "minecraft:gold_ingot");
        payEntry.addProperty("iconKind", "ITEM");
        payEntry.addProperty("title", "送金");
        payEntry.addProperty("summary", "送金する");
        payEntry.addProperty("detail", "プレイヤーへ送金");
        payEntry.addProperty("keywords", "pay");
        payEntry.addProperty("commandHint", "/pay");
        payEntry.addProperty("keepOpen", true);
        payEntry.addProperty("defaultPinned", false);
        entries.add(payEntry);

        JsonObject opEntry = new JsonObject();
        opEntry.addProperty("id", "op_core");
        opEntry.addProperty("category", "admin");
        opEntry.addProperty("icon", "minecraft:command_block");
        opEntry.addProperty("iconKind", "ITEM");
        opEntry.addProperty("title", "コア管理");
        opEntry.addProperty("summary", "OP管理");
        opEntry.addProperty("detail", "コア設定");
        opEntry.addProperty("keywords", "admin");
        opEntry.addProperty("commandHint", "/fugu");
        opEntry.addProperty("keepOpen", true);
        opEntry.addProperty("defaultPinned", false);
        opEntry.addProperty("opOnly", true);
        entries.add(opEntry);
        openObj.add("entries", entries);

        HubMenuModel.OpenMenu open =
                assertInstanceOf(
                        HubMenuModel.OpenMenu.class,
                        HubProtocolClient.decodeS2c(openObj.toString().getBytes(StandardCharsets.UTF_8)).orElseThrow());
        assertFalse(open.snapshot().categories().get(0).opOnly());
        assertTrue(open.snapshot().categories().get(1).opOnly());
        assertFalse(open.snapshot().entries().get(0).opOnly());
        assertTrue(open.snapshot().entries().get(1).opOnly());

        opEntry.addProperty("opOnly", "true");
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(openObj.toString().getBytes(StandardCharsets.UTF_8)));

        JsonObject pv = validPanelViewJson("fugu_pay", "send");
        JsonObject viewObj = pv.getAsJsonObject("view");
        JsonObject rowObj =
                viewObj.getAsJsonArray("sections").get(0).getAsJsonObject().getAsJsonArray("rows").get(0).getAsJsonObject();
        rowObj.addProperty("actionId", "select_alice");

        JsonObject inputObj = new JsonObject();
        inputObj.addProperty("placeholder", "金額");
        inputObj.addProperty("value", "100");
        inputObj.addProperty("mode", "NUMBER");
        inputObj.addProperty("maxLength", 99);
        viewObj.add("input", inputObj);

        JsonArray actions = viewObj.getAsJsonArray("actions");
        for (int i = 1; i < 8; i++) {
            JsonObject a = new JsonObject();
            a.addProperty("id", "act_" + i);
            a.addProperty("label", "ボタン" + i);
            a.addProperty("style", "secondary");
            a.addProperty("enabled", true);
            actions.add(a);
        }

        HubMenuModel.PanelViewMessage pvMsg =
                assertInstanceOf(
                        HubMenuModel.PanelViewMessage.class,
                        HubProtocolClient.decodeS2c(pv.toString().getBytes(StandardCharsets.UTF_8)).orElseThrow());
        HubMenuModel.PanelRow decodedRow = pvMsg.view().sections().get(0).rows().get(0);
        assertTrue(decodedRow.hasAction());
        assertEquals("select_alice", decodedRow.actionId());
        assertEquals(8, pvMsg.view().actions().size());
        assertEquals("number", pvMsg.view().input().mode());
        assertEquals(64, pvMsg.view().input().maxLength());
        assertEquals("100", pvMsg.view().input().value());

        rowObj.addProperty("actionId", "bad action");
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(pv.toString().getBytes(StandardCharsets.UTF_8)));
        rowObj.addProperty("actionId", "select_alice");

        inputObj.addProperty("extra", 1);
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(pv.toString().getBytes(StandardCharsets.UTF_8)));
        inputObj.remove("extra");
        inputObj.addProperty("maxLength", 1.5);
        assertEquals(Optional.empty(), HubProtocolClient.decodeS2c(pv.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static JsonObject validPanelViewJson(String entryId, String actionId) {
        JsonObject metric = new JsonObject();
        metric.addProperty("label", "未受取");
        metric.addProperty("value", "3件");
        metric.addProperty("tone", "warn");
        JsonArray metrics = new JsonArray();
        metrics.add(metric);

        JsonObject row = new JsonObject();
        row.addProperty("label", "報酬 #1");
        row.addProperty("value", "+500 F");
        row.addProperty("subtext", "運営配布");
        row.addProperty("tone", "ok");
        JsonArray rows = new JsonArray();
        rows.add(row);

        JsonObject section = new JsonObject();
        section.addProperty("heading", "郵便一覧");
        section.add("rows", rows);
        JsonArray sections = new JsonArray();
        sections.add(section);

        JsonObject action = new JsonObject();
        action.addProperty("id", actionId);
        action.addProperty("label", "すべて受け取る");
        action.addProperty("style", "primary");
        action.addProperty("enabled", true);
        JsonArray actions = new JsonArray();
        actions.add(action);

        JsonObject view = new JsonObject();
        view.addProperty("entryId", entryId);
        view.addProperty("title", "郵便一括受取");
        view.addProperty("subtitle", "未受取の郵便を確認");
        view.addProperty("statusBadge", "未受取 3件");
        view.addProperty("statusTone", "warn");
        view.add("metrics", metrics);
        view.add("sections", sections);
        view.add("actions", actions);
        view.addProperty("notice", "");
        view.addProperty("noticeTone", "info");

        JsonObject root = new JsonObject();
        root.addProperty("v", 1);
        root.addProperty("type", "PANEL_VIEW");
        root.add("view", view);
        return root;
    }

    private static JsonObject dashboardJson(
            String balanceText,
            boolean balanceKnown,
            int mailboxPending,
            int serverDay,
            int difficultyPercent,
            int onlineCount,
            String worldName) {
        JsonObject dash = new JsonObject();
        dash.addProperty("balanceText", balanceText);
        dash.addProperty("balanceKnown", balanceKnown);
        dash.addProperty("mailboxPending", mailboxPending);
        dash.addProperty("serverDay", serverDay);
        dash.addProperty("difficultyPercent", difficultyPercent);
        dash.addProperty("onlineCount", onlineCount);
        dash.addProperty("worldName", worldName);
        return dash;
    }
}
