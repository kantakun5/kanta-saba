package dev.fugu.companion.fabric.hub;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java wire codec for {@code fugu:hub_c2s} and {@code fugu:hub_s2c}.
 * Enforces strict UTF-8, size bounds, version 1, closed key sets, and entry-id validation.
 */
public final class HubProtocolClient {
    public static final String C2S_CHANNEL_ID = "fugu:hub_c2s";
    public static final String S2C_CHANNEL_ID = "fugu:hub_s2c";
    public static final int PROTOCOL_VERSION = 1;
    public static final int MAX_C2S_BYTES = 4096;
    public static final int MAX_S2C_BYTES = 65536;
    public static final int MAX_PANEL_INPUT_CODE_POINTS = 64;
    public static final Pattern ENTRY_ID_PATTERN = Pattern.compile("[a-z0-9_]{1,32}");

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private static final Set<String> HELLO_ACK_KEYS = Set.of("v", "type", "serverVersion");
    private static final Set<String> STATE_UPDATE_KEYS = Set.of("v", "type", "dashboard");
    private static final Set<String> OPEN_MENU_KEYS =
            Set.of("v", "type", "initialTab", "dashboard", "categories", "entries");
    private static final Set<String> DASHBOARD_KEYS =
            Set.of(
                    "balanceText",
                    "balanceKnown",
                    "mailboxPending",
                    "serverDay",
                    "difficultyPercent",
                    "onlineCount",
                    "worldName");
    private static final Set<String> CATEGORY_KEYS =
            Set.of("id", "title", "shortTitle", "icon", "background", "description", "opOnly");
    private static final Set<String> ENTRY_KEYS =
            Set.of(
                    "id",
                    "category",
                    "icon",
                    "iconKind",
                    "title",
                    "summary",
                    "detail",
                    "keywords",
                    "commandHint",
                    "keepOpen",
                    "defaultPinned",
                    "inlineView",
                    "opOnly");
    private static final Set<String> PANEL_VIEW_ROOT_KEYS = Set.of("v", "type", "view");
    private static final Set<String> PANEL_VIEW_KEYS =
            Set.of(
                    "entryId",
                    "title",
                    "subtitle",
                    "statusBadge",
                    "statusTone",
                    "metrics",
                    "sections",
                    "actions",
                    "notice",
                    "noticeTone",
                    "input");
    private static final Set<String> PANEL_METRIC_KEYS = Set.of("label", "value", "tone");
    private static final Set<String> PANEL_SECTION_KEYS = Set.of("heading", "rows");
    private static final Set<String> PANEL_ROW_KEYS = Set.of("label", "value", "subtext", "tone", "actionId");
    private static final Set<String> PANEL_ACTION_KEYS = Set.of("id", "label", "style", "enabled");
    private static final Set<String> PANEL_INPUT_KEYS = Set.of("placeholder", "value", "mode", "maxLength");

    private HubProtocolClient() {}

    public static boolean isValidEntryId(String id) {
        return isValidIdentifierToken(id);
    }

    public static boolean isValidActionId(String id) {
        return isValidIdentifierToken(id);
    }

    private static boolean isValidIdentifierToken(String id) {
        if (id == null || !ENTRY_ID_PATTERN.matcher(id).matches()) {
            return false;
        }
        return id.indexOf('/') < 0 && id.indexOf(' ') < 0 && id.indexOf(':') < 0;
    }

    public static byte[] encodeHello() {
        return encodeHello("1");
    }

    public static byte[] encodeHello(String clientVersion) {
        JsonObject object = new JsonObject();
        object.addProperty("v", PROTOCOL_VERSION);
        object.addProperty("type", "HELLO");
        if (clientVersion != null && !clientVersion.isBlank()) {
            object.addProperty("clientVersion", clientVersion);
        }
        return encodeC2s(object);
    }

    public static byte[] encodeOpenRequest() {
        JsonObject object = new JsonObject();
        object.addProperty("v", PROTOCOL_VERSION);
        object.addProperty("type", "OPEN_REQUEST");
        return encodeC2s(object);
    }

    public static byte[] encodeRefreshRequest() {
        JsonObject object = new JsonObject();
        object.addProperty("v", PROTOCOL_VERSION);
        object.addProperty("type", "REFRESH_REQUEST");
        return encodeC2s(object);
    }

    public static byte[] encodeExecute(String id) {
        if (!isValidEntryId(id)) {
            throw new IllegalArgumentException("invalid hub entry id: " + id);
        }
        JsonObject object = new JsonObject();
        object.addProperty("v", PROTOCOL_VERSION);
        object.addProperty("type", "EXECUTE");
        object.addProperty("id", id);
        return encodeC2s(object);
    }

    public static byte[] encodeInspect(String id) {
        if (!isValidEntryId(id)) {
            throw new IllegalArgumentException("invalid hub entry id: " + id);
        }
        JsonObject object = new JsonObject();
        object.addProperty("v", PROTOCOL_VERSION);
        object.addProperty("type", "INSPECT");
        object.addProperty("id", id);
        return encodeC2s(object);
    }

    public static String sanitizePanelInput(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_PANEL_INPUT_CODE_POINTS));
        int cpCount = 0;
        int offset = 0;
        while (offset < raw.length() && cpCount < MAX_PANEL_INPUT_CODE_POINTS) {
            int cp = raw.codePointAt(offset);
            offset += Character.charCount(cp);
            if (Character.isISOControl(cp)) {
                continue;
            }
            sb.appendCodePoint(cp);
            cpCount++;
        }
        return sb.toString();
    }

    public static byte[] encodePanelAction(String id, String action) {
        return encodePanelAction(id, action, "");
    }

    public static byte[] encodePanelAction(String id, String action, String input) {
        if (!isValidEntryId(id)) {
            throw new IllegalArgumentException("invalid hub entry id: " + id);
        }
        if (!isValidActionId(action)) {
            throw new IllegalArgumentException("invalid hub action id: " + action);
        }
        JsonObject object = new JsonObject();
        object.addProperty("v", PROTOCOL_VERSION);
        object.addProperty("type", "PANEL_ACTION");
        object.addProperty("id", id);
        object.addProperty("action", action);
        String sanitizedInput = sanitizePanelInput(input);
        if (!sanitizedInput.isEmpty()) {
            object.addProperty("input", sanitizedInput);
        }
        return encodeC2s(object);
    }

    public static Optional<HubMenuModel.S2cMessage> decodeS2c(byte[] data) {
        if (data == null || data.length == 0 || data.length > MAX_S2C_BYTES) {
            return Optional.empty();
        }
        String text = strictUtf8(data);
        if (text == null) {
            return Optional.empty();
        }
        JsonObject object;
        try {
            JsonElement parsed = JsonParser.parseString(text);
            if (parsed == null || !parsed.isJsonObject()) {
                return Optional.empty();
            }
            object = parsed.getAsJsonObject();
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        if (!isVersion1(object)) {
            return Optional.empty();
        }
        String type = stringField(object, "type");
        if (type == null) {
            return Optional.empty();
        }
        return switch (type) {
            case "HELLO_ACK" -> decodeHelloAck(object);
            case "STATE_UPDATE" -> decodeStateUpdate(object);
            case "OPEN_MENU" -> decodeOpenMenu(object);
            case "PANEL_VIEW" -> decodePanelView(object);
            default -> Optional.empty();
        };
    }

    private static Optional<HubMenuModel.S2cMessage> decodeHelloAck(JsonObject object) {
        if (!onlyKeys(object, HELLO_ACK_KEYS)) {
            return Optional.empty();
        }
        String serverVersion = stringField(object, "serverVersion");
        if (serverVersion == null || serverVersion.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new HubMenuModel.HelloAck(serverVersion));
    }

    private static Optional<HubMenuModel.S2cMessage> decodeStateUpdate(JsonObject object) {
        if (!onlyKeys(object, STATE_UPDATE_KEYS)) {
            return Optional.empty();
        }
        JsonObject dashObj = objectField(object, "dashboard");
        if (dashObj == null) {
            return Optional.empty();
        }
        HubMenuModel.Dashboard dashboard = parseDashboard(dashObj);
        if (dashboard == null) {
            return Optional.empty();
        }
        return Optional.of(new HubMenuModel.StateUpdate(dashboard));
    }

    private static Optional<HubMenuModel.S2cMessage> decodeOpenMenu(JsonObject object) {
        if (!onlyKeys(object, OPEN_MENU_KEYS)) {
            return Optional.empty();
        }
        String initialTab = stringField(object, "initialTab");
        JsonObject dashObj = objectField(object, "dashboard");
        JsonArray catArr = arrayField(object, "categories");
        JsonArray entryArr = arrayField(object, "entries");
        if (initialTab == null || dashObj == null || catArr == null || entryArr == null) {
            return Optional.empty();
        }
        HubMenuModel.Dashboard dashboard = parseDashboard(dashObj);
        if (dashboard == null) {
            return Optional.empty();
        }
        List<HubMenuModel.Category> categories = new ArrayList<>(catArr.size());
        for (JsonElement el : catArr) {
            if (el == null || !el.isJsonObject()) {
                return Optional.empty();
            }
            HubMenuModel.Category cat = parseCategory(el.getAsJsonObject());
            if (cat == null) {
                return Optional.empty();
            }
            categories.add(cat);
        }
        List<HubMenuModel.Entry> entries = new ArrayList<>(entryArr.size());
        for (JsonElement el : entryArr) {
            if (el == null || !el.isJsonObject()) {
                return Optional.empty();
            }
            HubMenuModel.Entry entry = parseEntry(el.getAsJsonObject());
            if (entry == null) {
                return Optional.empty();
            }
            entries.add(entry);
        }
        return Optional.of(
                new HubMenuModel.OpenMenu(
                        new HubMenuModel.MenuSnapshot(initialTab, dashboard, categories, entries)));
    }

    private static HubMenuModel.Dashboard parseDashboard(JsonObject obj) {
        if (!onlyKeys(obj, DASHBOARD_KEYS)) {
            return null;
        }
        String balanceText = stringField(obj, "balanceText");
        Boolean balanceKnown = booleanField(obj, "balanceKnown");
        Integer mailboxPending = intField(obj, "mailboxPending");
        Integer serverDay = intField(obj, "serverDay");
        Integer difficultyPercent = intField(obj, "difficultyPercent");
        Integer onlineCount = intField(obj, "onlineCount");
        String worldName = stringField(obj, "worldName");
        if (balanceText == null
                || balanceKnown == null
                || mailboxPending == null
                || serverDay == null
                || difficultyPercent == null
                || onlineCount == null
                || worldName == null) {
            return null;
        }
        return new HubMenuModel.Dashboard(
                balanceText,
                balanceKnown,
                mailboxPending,
                serverDay,
                difficultyPercent,
                onlineCount,
                worldName);
    }

    private static HubMenuModel.Category parseCategory(JsonObject obj) {
        if (!onlyKeys(obj, CATEGORY_KEYS)) {
            return null;
        }
        String id = stringField(obj, "id");
        String title = stringField(obj, "title");
        String shortTitle = stringField(obj, "shortTitle");
        String icon = stringField(obj, "icon");
        String background = stringField(obj, "background");
        String description = stringField(obj, "description");
        if (id == null
                || id.isBlank()
                || title == null
                || shortTitle == null
                || icon == null
                || background == null
                || description == null) {
            return null;
        }
        boolean opOnly = false;
        if (obj.has("opOnly")) {
            Boolean parsedOpOnly = booleanField(obj, "opOnly");
            if (parsedOpOnly == null) {
                return null;
            }
            opOnly = parsedOpOnly;
        }
        return new HubMenuModel.Category(id, title, shortTitle, icon, background, description, opOnly);
    }

    private static HubMenuModel.Entry parseEntry(JsonObject obj) {
        if (!onlyKeys(obj, ENTRY_KEYS)) {
            return null;
        }
        String id = stringField(obj, "id");
        String category = stringField(obj, "category");
        String icon = stringField(obj, "icon");
        String iconKind = stringField(obj, "iconKind");
        String title = stringField(obj, "title");
        String summary = stringField(obj, "summary");
        String detail = stringField(obj, "detail");
        String keywords = stringField(obj, "keywords");
        String commandHint = stringField(obj, "commandHint");
        Boolean keepOpen = booleanField(obj, "keepOpen");
        Boolean defaultPinned = booleanField(obj, "defaultPinned");
        if (!isValidEntryId(id)
                || category == null
                || category.isBlank()
                || icon == null
                || iconKind == null
                || title == null
                || summary == null
                || detail == null
                || keywords == null
                || commandHint == null
                || keepOpen == null
                || defaultPinned == null) {
            return null;
        }
        boolean inlineView = keepOpen;
        if (obj.has("inlineView")) {
            Boolean parsedInlineView = booleanField(obj, "inlineView");
            if (parsedInlineView == null) {
                return null;
            }
            inlineView = parsedInlineView;
        }
        boolean opOnly = false;
        if (obj.has("opOnly")) {
            Boolean parsedOpOnly = booleanField(obj, "opOnly");
            if (parsedOpOnly == null) {
                return null;
            }
            opOnly = parsedOpOnly;
        }
        return new HubMenuModel.Entry(
                id,
                category,
                icon,
                iconKind,
                title,
                summary,
                detail,
                keywords,
                commandHint,
                keepOpen,
                defaultPinned,
                inlineView,
                opOnly);
    }

    private static Optional<HubMenuModel.S2cMessage> decodePanelView(JsonObject object) {
        if (!onlyKeys(object, PANEL_VIEW_ROOT_KEYS)) {
            return Optional.empty();
        }
        JsonObject viewObj = objectField(object, "view");
        if (viewObj == null || !onlyKeys(viewObj, PANEL_VIEW_KEYS)) {
            return Optional.empty();
        }
        String entryId = stringField(viewObj, "entryId");
        String title = stringField(viewObj, "title");
        String subtitle = stringField(viewObj, "subtitle");
        String statusBadge = stringField(viewObj, "statusBadge");
        String statusTone = stringField(viewObj, "statusTone");
        JsonArray metricsArr = arrayField(viewObj, "metrics");
        JsonArray sectionsArr = arrayField(viewObj, "sections");
        JsonArray actionsArr = arrayField(viewObj, "actions");
        String notice = stringField(viewObj, "notice");
        String noticeTone = stringField(viewObj, "noticeTone");
        if (!isValidEntryId(entryId)
                || title == null
                || subtitle == null
                || statusBadge == null
                || statusTone == null
                || metricsArr == null
                || sectionsArr == null
                || actionsArr == null
                || notice == null
                || noticeTone == null) {
            return Optional.empty();
        }

        List<HubMenuModel.PanelMetric> metrics = new ArrayList<>(metricsArr.size());
        for (JsonElement el : metricsArr) {
            if (el == null || !el.isJsonObject()) {
                return Optional.empty();
            }
            HubMenuModel.PanelMetric metric = parsePanelMetric(el.getAsJsonObject());
            if (metric == null) {
                return Optional.empty();
            }
            metrics.add(metric);
        }

        List<HubMenuModel.PanelSection> sections = new ArrayList<>(sectionsArr.size());
        for (JsonElement el : sectionsArr) {
            if (el == null || !el.isJsonObject()) {
                return Optional.empty();
            }
            HubMenuModel.PanelSection section = parsePanelSection(el.getAsJsonObject());
            if (section == null) {
                return Optional.empty();
            }
            sections.add(section);
        }

        List<HubMenuModel.PanelAction> actions = new ArrayList<>(actionsArr.size());
        for (JsonElement el : actionsArr) {
            if (el == null || !el.isJsonObject()) {
                return Optional.empty();
            }
            HubMenuModel.PanelAction action = parsePanelAction(el.getAsJsonObject());
            if (action == null) {
                return Optional.empty();
            }
            actions.add(action);
        }

        HubMenuModel.PanelInput input = null;
        if (viewObj.has("input")) {
            JsonObject inputObj = objectField(viewObj, "input");
            if (inputObj == null) {
                return Optional.empty();
            }
            input = parsePanelInput(inputObj);
            if (input == null) {
                return Optional.empty();
            }
        }

        return Optional.of(
                new HubMenuModel.PanelViewMessage(
                        new HubMenuModel.PanelView(
                                entryId,
                                title,
                                subtitle,
                                statusBadge,
                                statusTone,
                                metrics,
                                sections,
                                actions,
                                notice,
                                noticeTone,
                                input)));
    }

    private static HubMenuModel.PanelInput parsePanelInput(JsonObject obj) {
        if (!onlyKeys(obj, PANEL_INPUT_KEYS)) {
            return null;
        }
        String placeholder = stringField(obj, "placeholder");
        String value = stringField(obj, "value");
        String mode = stringField(obj, "mode");
        Integer maxLength = intField(obj, "maxLength");
        if (placeholder == null || value == null || mode == null || maxLength == null) {
            return null;
        }
        return new HubMenuModel.PanelInput(placeholder, value, mode, maxLength);
    }

    private static HubMenuModel.PanelMetric parsePanelMetric(JsonObject obj) {
        if (!onlyKeys(obj, PANEL_METRIC_KEYS)) {
            return null;
        }
        String label = stringField(obj, "label");
        String value = stringField(obj, "value");
        String tone = stringField(obj, "tone");
        if (label == null || value == null || tone == null) {
            return null;
        }
        return new HubMenuModel.PanelMetric(label, value, tone);
    }

    private static HubMenuModel.PanelSection parsePanelSection(JsonObject obj) {
        if (!onlyKeys(obj, PANEL_SECTION_KEYS)) {
            return null;
        }
        String heading = stringField(obj, "heading");
        JsonArray rowsArr = arrayField(obj, "rows");
        if (heading == null || rowsArr == null) {
            return null;
        }
        List<HubMenuModel.PanelRow> rows = new ArrayList<>(rowsArr.size());
        for (JsonElement el : rowsArr) {
            if (el == null || !el.isJsonObject()) {
                return null;
            }
            HubMenuModel.PanelRow row = parsePanelRow(el.getAsJsonObject());
            if (row == null) {
                return null;
            }
            rows.add(row);
        }
        return new HubMenuModel.PanelSection(heading, rows);
    }

    private static HubMenuModel.PanelRow parsePanelRow(JsonObject obj) {
        if (!onlyKeys(obj, PANEL_ROW_KEYS)) {
            return null;
        }
        String label = stringField(obj, "label");
        String value = stringField(obj, "value");
        String subtext = stringField(obj, "subtext");
        String tone = stringField(obj, "tone");
        if (label == null || value == null || subtext == null || tone == null) {
            return null;
        }
        String actionId = "";
        if (obj.has("actionId")) {
            String parsedActionId = stringField(obj, "actionId");
            if (parsedActionId == null || (!parsedActionId.isEmpty() && !isValidActionId(parsedActionId))) {
                return null;
            }
            actionId = parsedActionId;
        }
        return new HubMenuModel.PanelRow(label, value, subtext, tone, actionId);
    }

    private static HubMenuModel.PanelAction parsePanelAction(JsonObject obj) {
        if (!onlyKeys(obj, PANEL_ACTION_KEYS)) {
            return null;
        }
        String id = stringField(obj, "id");
        String label = stringField(obj, "label");
        String style = stringField(obj, "style");
        Boolean enabled = booleanField(obj, "enabled");
        if (!isValidActionId(id) || label == null || style == null || enabled == null) {
            return null;
        }
        return new HubMenuModel.PanelAction(id, label, style, enabled);
    }

    private static byte[] encodeC2s(JsonObject object) {
        byte[] bytes = GSON.toJson(object).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException("c2s payload exceeds max bytes: " + bytes.length);
        }
        return bytes;
    }

    private static boolean isVersion1(JsonObject object) {
        Integer v = intField(object, "v");
        return v != null && v == PROTOCOL_VERSION;
    }

    private static String stringField(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive prim = element.getAsJsonPrimitive();
        if (!prim.isString()) {
            return null;
        }
        try {
            return prim.getAsString();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Boolean booleanField(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive prim = element.getAsJsonPrimitive();
        if (!prim.isBoolean()) {
            return null;
        }
        return prim.getAsBoolean();
    }

    private static Integer intField(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive prim = element.getAsJsonPrimitive();
        if (!prim.isNumber()) {
            return null;
        }
        try {
            double d = prim.getAsDouble();
            int i = prim.getAsInt();
            if (!Double.isFinite(d) || d != (double) i) {
                return null;
            }
            return i;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static JsonObject objectField(JsonObject object, String name) {
        JsonElement element = object.get(name);
        return (element != null && element.isJsonObject()) ? element.getAsJsonObject() : null;
    }

    private static JsonArray arrayField(JsonObject object, String name) {
        JsonElement element = object.get(name);
        return (element != null && element.isJsonArray()) ? element.getAsJsonArray() : null;
    }

    private static boolean onlyKeys(JsonObject object, Set<String> allowed) {
        for (String key : object.keySet()) {
            if (!allowed.contains(key)) {
                return false;
            }
        }
        return true;
    }

    private static String strictUtf8(byte[] data) {
        CharsetDecoder decoder =
                StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }
}
