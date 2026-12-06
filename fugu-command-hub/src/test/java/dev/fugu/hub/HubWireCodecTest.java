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
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HubWireCodecTest {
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
    void panelActionInputValidatesLengthAndControlCharacters() {
        HubWireCodec.Inbound omitted =
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"send_now\"}"));
        assertNotNull(omitted);
        assertEquals("", omitted.input());

        HubWireCodec.Inbound valid =
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"set_amount\",\"input\":\"1250\"}"));
        assertNotNull(valid);
        assertEquals("1250", valid.input());

        String sixtyFour = "あ".repeat(64);
        HubWireCodec.Inbound boundary64 =
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"" + sixtyFour + "\"}"));
        assertNotNull(boundary64);
        assertEquals(sixtyFour, boundary64.input());

        String sixtyFive = "あ".repeat(65);
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"" + sixtyFive + "\"}")));

        // Surrogate pair emojis count as 1 code point each.
        String emojis64 = "\uD83D\uDE00".repeat(64);
        assertNotNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"" + emojis64 + "\"}")));
        String emojis65 = "\uD83D\uDE00".repeat(65);
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"" + emojis65 + "\"}")));

        // Control characters (C0, DEL, and C1 U+0080..U+009F), null, and non-string input must be rejected fail-closed.
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"a\\nb\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"a\\rb\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"a\\tb\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"a\\u0000b\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"a\\u007fb\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"a\\u0080b\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"a\\u0085b\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"a\\u009bb\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":\"a\\u009fb\"}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":null}")));
        assertNull(
                HubWireCodec.decodeC2S(
                        json("{\"v\":1,\"type\":\"PANEL_ACTION\",\"id\":\"fugu_balance\",\"action\":\"search\",\"input\":123}")));
    }

    @Test
    void panelViewRoundTripsInputRowActionIdEightActionsAndPreservesActionIdOnTruncation() {
        List<HubPanelView.Action> eightActions = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            eightActions.add(
                    new HubPanelView.Action(
                            "act_" + i, "操作" + i, HubPanelView.STYLE_SECONDARY, true));
        }
        HubPanelView view =
                new HubPanelView(
                        "fugu_balance",
                        "送金",
                        "相手と金額を指定",
                        "入力待ち",
                        HubPanelView.TONE_INFO,
                        List.of(new HubPanelView.Metric("残高", "1,000 コイン", HubPanelView.TONE_OK)),
                        List.of(
                                new HubPanelView.Section(
                                        "オンラインプレイヤー",
                                        List.of(
                                                new HubPanelView.Row(
                                                        "Steve",
                                                        "オンライン",
                                                        "クリックで送金先に選択",
                                                        HubPanelView.TONE_OK,
                                                        "select_player_steve_1234567890"),
                                                new HubPanelView.Row(
                                                        "無効トークン行",
                                                        "値",
                                                        "除外される",
                                                        HubPanelView.TONE_INFO,
                                                        "bad/action"),
                                                new HubPanelView.Row(
                                                        "通常行",
                                                        "値",
                                                        "actionIdなし",
                                                        HubPanelView.TONE_INFO)))),
                        eightActions,
                        "金額を入力してください",
                        HubPanelView.TONE_INFO,
                        false,
                        new HubPanelView.Input("金額を入力", "500", HubPanelView.Input.MODE_NUMBER, 16));

        byte[] encoded = HubWireCodec.panelView(view);
        assertNotNull(encoded);
        assertTrue(encoded.length <= HubWireCodec.MAX_PANEL_VIEW_BYTES);

        JsonObject decoded = parse(encoded).getAsJsonObject("view");
        assertEquals(8, decoded.getAsJsonArray("actions").size());

        JsonArray rows = decoded.getAsJsonArray("sections").get(0).getAsJsonObject().getAsJsonArray("rows");
        assertEquals("select_player_steve_1234567890", rows.get(0).getAsJsonObject().get("actionId").getAsString());
        assertFalse(rows.get(1).getAsJsonObject().has("actionId"));
        assertFalse(rows.get(2).getAsJsonObject().has("actionId"));

        assertTrue(decoded.has("input"));
        JsonObject inputObj = decoded.getAsJsonObject("input");
        assertEquals("金額を入力", inputObj.get("placeholder").getAsString());
        assertEquals("500", inputObj.get("value").getAsString());
        assertEquals("number", inputObj.get("mode").getAsString());
        assertEquals(16, inputObj.get("maxLength").getAsInt());

        // Verify truncateStrings never truncates row.actionId even when strings are huge.
        String mega = "漢字".repeat(20_000);
        HubPanelView huge =
                new HubPanelView(
                        "fugu_balance",
                        mega,
                        mega,
                        mega,
                        HubPanelView.TONE_INFO,
                        List.of(new HubPanelView.Metric(mega, mega, HubPanelView.TONE_INFO)),
                        List.of(
                                new HubPanelView.Section(
                                        mega,
                                        List.of(
                                                new HubPanelView.Row(
                                                        mega,
                                                        mega,
                                                        mega,
                                                        HubPanelView.TONE_OK,
                                                        "very_specific_row_action_id_01")))),
                        List.of(new HubPanelView.Action("act_1", mega, HubPanelView.STYLE_PRIMARY, true)),
                        mega,
                        HubPanelView.TONE_INFO,
                        false,
                        new HubPanelView.Input(mega, mega, HubPanelView.Input.MODE_TEXT, 32));
        byte[] hugeEncoded = HubWireCodec.panelView(huge);
        assertNotNull(hugeEncoded);
        assertTrue(hugeEncoded.length <= HubWireCodec.MAX_PANEL_VIEW_BYTES);
        JsonObject hugeView = parse(hugeEncoded).getAsJsonObject("view");
        JsonArray hugeSections = hugeView.getAsJsonArray("sections");
        if (!hugeSections.isEmpty()) {
            JsonArray hugeRows = hugeSections.get(0).getAsJsonObject().getAsJsonArray("rows");
            if (!hugeRows.isEmpty() && hugeRows.get(0).getAsJsonObject().has("actionId")) {
                assertEquals(
                        "very_specific_row_action_id_01",
                        hugeRows.get(0).getAsJsonObject().get("actionId").getAsString());
            }
        }
    }

    @Test
    void openMenuWithAllOpEntriesFitsWithinMaxS2cBytesAndNonOpExcludesAdmin() {
        byte[] fullPayload =
                HubWireCodec.openMenu(
                        "admin",
                        DASHBOARD,
                        HubCatalog.categories(),
                        HubCatalog.entries());
        assertNotNull(fullPayload);
        assertTrue(
                fullPayload.length <= HubWireCodec.MAX_S2C_BYTES,
                "OPEN_MENU exceeded MAX_S2C_BYTES: " + fullPayload.length);

        JsonObject full = parse(fullPayload);
        assertEquals("admin", full.get("initialTab").getAsString());
        assertEquals(10, full.getAsJsonArray("categories").size());
        assertEquals(80, full.getAsJsonArray("entries").size());
        assertTrue(full.getAsJsonArray("categories").get(9).getAsJsonObject().get("opOnly").getAsBoolean());

        List<HubCatalog.Entry> playerVisible =
                HubCatalog.entries().stream().filter(e -> !e.opOnly()).toList();
        List<HubCategory> playerCats =
                HubChannelHandler.filterCategoriesForVisible(playerVisible);
        String safeTab = HubChannelHandler.safeInitialTab("admin", playerVisible);
        assertEquals(9, playerCats.size());
        assertFalse(playerCats.stream().anyMatch(HubCategory::opOnly));
        assertEquals(HubCatalog.HOME, safeTab);

        byte[] playerPayload =
                HubWireCodec.openMenu(safeTab, DASHBOARD, playerCats, playerVisible);
        assertNotNull(playerPayload);
        assertTrue(playerPayload.length <= HubWireCodec.MAX_S2C_BYTES);
        JsonObject playerObj = parse(playerPayload);
        assertEquals(9, playerObj.getAsJsonArray("categories").size());
        assertEquals(60, playerObj.getAsJsonArray("entries").size());
    }

    private static JsonObject entryRow(JsonObject menu, String id) {
        for (var element : menu.getAsJsonArray("entries")) {
            JsonObject row = element.getAsJsonObject();
            if (id.equals(row.get("id").getAsString())) {
                return row;
            }
        }
        throw new AssertionError("entry missing: " + id);
    }

    @Test
    void openMenuInlineViewRequiresKeepOpenAndProvider() {
        JsonObject legacy =
                parse(
                        HubWireCodec.openMenu(
                                HubCatalog.HOME,
                                DASHBOARD,
                                HubCatalog.categories(),
                                HubCatalog.entries()));
        assertTrue(entryRow(legacy, "craftlevel").get("inlineView").getAsBoolean());
        assertTrue(entryRow(legacy, "craftlevel").get("keepOpen").getAsBoolean());
        assertFalse(entryRow(legacy, "kasegi").get("inlineView").getAsBoolean());

        Set<String> providers = Set.of("fugu_balance", "kasegi");
        byte[] payload =
                HubWireCodec.openMenu(
                        HubCatalog.HOME,
                        DASHBOARD,
                        HubCatalog.categories(),
                        HubCatalog.entries(),
                        providers::contains);
        assertTrue(payload.length <= HubWireCodec.MAX_S2C_BYTES);
        JsonObject gated = parse(payload);
        JsonObject balance = entryRow(gated, "fugu_balance");
        assertTrue(balance.get("inlineView").getAsBoolean());
        assertTrue(balance.get("keepOpen").getAsBoolean());
        JsonObject craft = entryRow(gated, "craftlevel");
        assertFalse(craft.get("inlineView").getAsBoolean());
        assertFalse(craft.get("keepOpen").getAsBoolean());
        JsonObject kasegi = entryRow(gated, "kasegi");
        assertFalse(kasegi.get("inlineView").getAsBoolean(), "keepOpen=false never inlines");
        assertFalse(kasegi.get("keepOpen").getAsBoolean());

        JsonObject none =
                parse(
                        HubWireCodec.openMenu(
                                HubCatalog.HOME,
                                DASHBOARD,
                                HubCatalog.categories(),
                                HubCatalog.entries(),
                                null));
        for (var element : none.getAsJsonArray("entries")) {
            assertFalse(element.getAsJsonObject().get("inlineView").getAsBoolean());
            assertFalse(element.getAsJsonObject().get("keepOpen").getAsBoolean());
        }
    }
}
