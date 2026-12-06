package dev.fugu.hub;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.fugu.api.hub.HubPanelView;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Strict wire codec for the Companion hub channels.
 *
 * <ul>
 *   <li>{@code fugu:hub_c2s}: HELLO / OPEN_REQUEST / REFRESH_REQUEST / EXECUTE / INSPECT /
 *       PANEL_ACTION. Max 4096 UTF-8 bytes. Raw commands are rejected.
 *   <li>{@code fugu:hub_s2c}: HELLO_ACK / OPEN_MENU / STATE_UPDATE / PANEL_VIEW. Max 65536 UTF-8
 *       bytes ({@code PANEL_VIEW} is trimmed to {@link #MAX_PANEL_VIEW_BYTES}).
 * </ul>
 */
public final class HubWireCodec {
    public static final int MAX_C2S_BYTES = 4096;
    public static final int MAX_S2C_BYTES = 65536;
    public static final int MAX_PANEL_VIEW_BYTES = 32000;
    public static final String SERVER_VERSION = "1";
    private static final String ELLIPSIS_ROW_LABEL = "…ほか省略";

    public enum InboundType {
        HELLO,
        OPEN_REQUEST,
        REFRESH_REQUEST,
        EXECUTE,
        INSPECT,
        PANEL_ACTION
    }

    /**
     * Validated client request. {@code id} is non-null for EXECUTE/INSPECT/PANEL_ACTION; {@code
     * action} is non-null only for {@link InboundType#PANEL_ACTION}.
     */
    public record Inbound(InboundType type, String id, String action, String input) {
        public Inbound {
            input = input == null ? "" : input;
        }

        public Inbound(InboundType type, String id) {
            this(type, id, null, "");
        }

        public Inbound(InboundType type, String id, String action) {
            this(type, id, action, "");
        }
    }

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Pattern ENTRY_ID = Pattern.compile("[a-z0-9_]{1,32}");

    private static final Set<String> HELLO_KEYS = Set.of("v", "type", "clientVersion");
    private static final Set<String> SIMPLE_KEYS = Set.of("v", "type");
    private static final Set<String> ID_KEYS = Set.of("v", "type", "id");
    private static final Set<String> PANEL_ACTION_KEYS =
            Set.of("v", "type", "id", "action", "input");

    private HubWireCodec() {}

    /**
     * Decodes and validates a C2S payload. Returns {@code null} for malformed, oversized, unknown or
     * unsafe input so callers can fail closed without throwing.
     */
    public static Inbound decodeC2S(byte[] data) {
        if (data == null || data.length == 0 || data.length > MAX_C2S_BYTES) {
            return null;
        }
        String text = strictUtf8(data);
        if (text == null) {
            return null;
        }
        JsonObject object;
        try {
            JsonElement parsed = JsonParser.parseString(text);
            if (parsed == null || !parsed.isJsonObject()) {
                return null;
            }
            object = parsed.getAsJsonObject();
        } catch (RuntimeException ex) {
            return null;
        }
        if (!isVersion1(object)) {
            return null;
        }
        String type = stringField(object, "type");
        if (type == null) {
            return null;
        }
        return switch (type) {
            case "HELLO" -> {
                if (!onlyKeys(object, HELLO_KEYS)) {
                    yield null;
                }
                if (object.has("clientVersion") && stringField(object, "clientVersion") == null) {
                    yield null;
                }
                yield new Inbound(InboundType.HELLO, null);
            }
            case "OPEN_REQUEST" -> onlyKeys(object, SIMPLE_KEYS)
                    ? new Inbound(InboundType.OPEN_REQUEST, null)
                    : null;
            case "REFRESH_REQUEST" -> onlyKeys(object, SIMPLE_KEYS)
                    ? new Inbound(InboundType.REFRESH_REQUEST, null)
                    : null;
            case "EXECUTE" -> decodeIdRequest(object, InboundType.EXECUTE);
            case "INSPECT" -> decodeIdRequest(object, InboundType.INSPECT);
            case "PANEL_ACTION" -> decodePanelAction(object);
            default -> null;
        };
    }

    private static Inbound decodeIdRequest(JsonObject object, InboundType type) {
        if (!onlyKeys(object, ID_KEYS)) {
            return null;
        }
        String id = validCatalogEntryId(object);
        if (id == null) {
            return null;
        }
        return new Inbound(type, id, null);
    }

    private static Inbound decodePanelAction(JsonObject object) {
        if (!onlyKeys(object, PANEL_ACTION_KEYS)) {
            return null;
        }
        String id = validCatalogEntryId(object);
        if (id == null) {
            return null;
        }
        String action = validToken(stringField(object, "action"));
        if (action == null) {
            return null;
        }
        String input = "";
        if (object.has("input")) {
            input = validPanelInput(stringField(object, "input"));
            if (input == null) {
                return null;
            }
        }
        return new Inbound(InboundType.PANEL_ACTION, id, action, input);
    }

    private static String validPanelInput(String raw) {
        if (raw == null || raw.codePointCount(0, raw.length()) > 64) {
            return null;
        }
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            if (Character.isISOControl(cp)) {
                return null;
            }
            i += Character.charCount(cp);
        }
        return raw;
    }

    private static String validCatalogEntryId(JsonObject object) {
        String id = validToken(stringField(object, "id"));
        if (id == null || HubCatalog.byId(id).isEmpty()) {
            return null;
        }
        return id;
    }

    private static String validToken(String token) {
        if (token == null || !ENTRY_ID.matcher(token).matches()) {
            return null;
        }
        // An entry/action id can never be a command line; reject path/shell-like payloads explicitly.
        if (token.indexOf('/') >= 0 || token.indexOf(' ') >= 0 || token.indexOf(':') >= 0) {
            return null;
        }
        return token;
    }

    public static byte[] helloAck() {
        JsonObject object = new JsonObject();
        object.addProperty("v", 1);
        object.addProperty("type", "HELLO_ACK");
        object.addProperty("serverVersion", SERVER_VERSION);
        return encode(object);
    }

    public static byte[] stateUpdate(HubDashboard dashboard) {
        JsonObject object = new JsonObject();
        object.addProperty("v", 1);
        object.addProperty("type", "STATE_UPDATE");
        object.add("dashboard", dashboardJson(dashboard));
        return encode(object);
    }

    public static byte[] openMenu(
            String initialTab,
            HubDashboard dashboard,
            List<HubCategory> categories,
            List<HubCatalog.Entry> entries) {
        return openMenu(initialTab, dashboard, categories, entries, entryId -> true);
    }

    /**
     * Same as {@link #openMenu(String, HubDashboard, List, List)} but an entry is only sent as an
     * inline (keep-open) panel when {@code hasInlineProvider} accepts its id; otherwise the client
     * falls back to running the command and closing the hub.
     */
    public static byte[] openMenu(
            String initialTab,
            HubDashboard dashboard,
            List<HubCategory> categories,
            List<HubCatalog.Entry> entries,
            Predicate<String> hasInlineProvider) {
        Predicate<String> inline = hasInlineProvider == null ? entryId -> false : hasInlineProvider;
        JsonObject object = new JsonObject();
        object.addProperty("v", 1);
        object.addProperty("type", "OPEN_MENU");
        object.addProperty("initialTab", initialTab == null || initialTab.isBlank() ? HubCatalog.HOME : initialTab);
        object.add("dashboard", dashboardJson(dashboard));

        JsonArray categoryArray = new JsonArray();
        if (categories != null) {
            for (HubCategory category : categories) {
                JsonObject row = new JsonObject();
                row.addProperty("id", category.id());
                row.addProperty("title", category.title());
                row.addProperty("shortTitle", category.shortTitle());
                row.addProperty("icon", category.icon());
                row.addProperty("background", category.background());
                row.addProperty("description", category.description());
                row.addProperty("opOnly", category.opOnly());
                categoryArray.add(row);
            }
        }
        object.add("categories", categoryArray);

        JsonArray entryArray = new JsonArray();
        if (entries != null) {
            for (HubCatalog.Entry entry : entries) {
                JsonObject row = new JsonObject();
                row.addProperty("id", entry.id());
                row.addProperty("category", entry.categoryId());
                row.addProperty("icon", entry.icon());
                row.addProperty("iconKind", entry.iconKind());
                row.addProperty("title", entry.title());
                row.addProperty("summary", entry.summary());
                row.addProperty("detail", entry.detail());
                row.addProperty("keywords", entry.keywords());
                row.addProperty("commandHint", entry.commandHint());
                boolean inlineView = entry.keepOpen() && inline.test(entry.id());
                row.addProperty("keepOpen", inlineView);
                row.addProperty("inlineView", inlineView);
                row.addProperty("defaultPinned", entry.defaultPinned());
                row.addProperty("opOnly", entry.opOnly());
                entryArray.add(row);
            }
        }
        object.add("entries", entryArray);
        return encode(object);
    }

    /**
     * Encodes a {@link HubPanelView} for {@code fugu:hub_s2c} without emitting {@code
     * refreshDashboard}. Deterministically trims trailing rows and, if still oversized, truncates
     * strings so the result always fits within {@link #MAX_PANEL_VIEW_BYTES} and never returns
     * {@code null}.
     */
    public static byte[] panelView(HubPanelView view) {
        MutableView working = MutableView.from(view);
        byte[] bytes = encodeRaw(working.toWireJson());
        if (bytes.length <= MAX_PANEL_VIEW_BYTES) {
            return bytes;
        }

        // 1. Deterministically trim trailing rows across sections, adding an ellipsis notice row.
        while (bytes.length > MAX_PANEL_VIEW_BYTES && working.trimOneTrailingRow()) {
            bytes = encodeRaw(working.toWireJson());
        }
        if (bytes.length <= MAX_PANEL_VIEW_BYTES) {
            return bytes;
        }

        // 2. If still oversized (e.g. huge strings in header/metrics/actions/notice), cap strings.
        for (int cap : new int[] {512, 256, 128, 64, 32, 16, 8}) {
            working.truncateStrings(cap);
            bytes = encodeRaw(working.toWireJson());
            if (bytes.length <= MAX_PANEL_VIEW_BYTES) {
                return bytes;
            }
        }

        // 3. Final safety net: drop remaining optional collections so payload is never > 32000B.
        while (bytes.length > MAX_PANEL_VIEW_BYTES && working.dropLastOptionalElement()) {
            bytes = encodeRaw(working.toWireJson());
        }
        if (bytes.length <= MAX_PANEL_VIEW_BYTES) {
            return bytes;
        }
        MutableView minimal =
                MutableView.from(
                        HubPanelView.message(
                                safeEntryId(working.entryId),
                                truncateCodePoints(nonNull(working.title), 32),
                                "",
                                "省略",
                                HubPanelView.TONE_WARN,
                                "状態",
                                ELLIPSIS_ROW_LABEL,
                                "",
                                ""));
        return encodeRaw(minimal.toWireJson());
    }

    private static byte[] encodeRaw(JsonObject object) {
        return GSON.toJson(object).getBytes(StandardCharsets.UTF_8);
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    private static String safeEntryId(String raw) {
        String valid = validToken(raw);
        return valid != null ? valid : "unknown";
    }

    private static String truncateCodePoints(String value, int maxCodePoints) {
        if (value == null || value.isEmpty() || maxCodePoints <= 0) {
            return "";
        }
        int count = value.codePointCount(0, value.length());
        if (count <= maxCodePoints) {
            return value;
        }
        if (maxCodePoints <= 1) {
            return "…";
        }
        int endOffset = value.offsetByCodePoints(0, maxCodePoints - 1);
        return value.substring(0, endOffset) + "…";
    }

    private static final class MutableMetric {
        String label;
        String value;
        final String tone;

        MutableMetric(String label, String value, String tone) {
            this.label = nonNull(label);
            this.value = nonNull(value);
            this.tone = HubPanelView.normalizeTone(tone);
        }
    }

    private static final class MutableRow {
        String label;
        String value;
        String subtext;
        final String tone;
        final String actionId;
        final boolean ellipsis;

        MutableRow(
                String label,
                String value,
                String subtext,
                String tone,
                String actionId,
                boolean ellipsis) {
            this.label = nonNull(label);
            this.value = nonNull(value);
            this.subtext = nonNull(subtext);
            this.tone = HubPanelView.normalizeTone(tone);
            this.actionId = actionId;
            this.ellipsis = ellipsis;
        }
    }

    private static final class MutableInput {
        String placeholder;
        String value;
        final String mode;
        final int maxLength;

        MutableInput(String placeholder, String value, String mode, int maxLength) {
            this.placeholder = nonNull(placeholder);
            this.value = nonNull(value);
            this.mode = HubPanelView.Input.normalizeMode(mode);
            this.maxLength = Math.max(1, Math.min(64, maxLength <= 0 ? 48 : maxLength));
        }
    }

    private static final class MutableSection {
        String heading;
        final List<MutableRow> rows;
        boolean trimmed;

        MutableSection(String heading, List<MutableRow> rows) {
            this.heading = nonNull(heading);
            this.rows = rows;
        }
    }

    private static final class MutableAction {
        String id;
        String label;
        final String style;
        final boolean enabled;

        MutableAction(String id, String label, String style, boolean enabled) {
            this.id = nonNull(id);
            this.label = nonNull(label);
            this.style = HubPanelView.normalizeStyle(style);
            this.enabled = enabled;
        }
    }

    private static final class MutableView {
        String entryId;
        String title;
        String subtitle;
        String statusBadge;
        final String statusTone;
        final List<MutableMetric> metrics;
        final List<MutableSection> sections;
        final List<MutableAction> actions;
        String notice;
        final String noticeTone;
        MutableInput input;

        private MutableView(
                String entryId,
                String title,
                String subtitle,
                String statusBadge,
                String statusTone,
                List<MutableMetric> metrics,
                List<MutableSection> sections,
                List<MutableAction> actions,
                String notice,
                String noticeTone,
                MutableInput input) {
            this.entryId = safeEntryId(entryId);
            this.title = nonNull(title);
            this.subtitle = nonNull(subtitle);
            this.statusBadge = nonNull(statusBadge);
            this.statusTone = HubPanelView.normalizeTone(statusTone);
            this.metrics = metrics;
            this.sections = sections;
            this.actions = actions;
            this.notice = nonNull(notice);
            this.noticeTone = HubPanelView.normalizeTone(noticeTone);
            this.input = input;
        }

        static MutableView from(HubPanelView raw) {
            HubPanelView source =
                    raw != null
                            ? raw
                            : HubPanelView.message(
                                    "unknown",
                                    "パネル",
                                    "",
                                    "取得エラー",
                                    HubPanelView.TONE_DANGER,
                                    "状態",
                                    "表示データなし",
                                    "",
                                    "");
            List<MutableMetric> metrics = new ArrayList<>();
            if (source.metrics() != null) {
                for (HubPanelView.Metric metric : source.metrics()) {
                    if (metric == null) {
                        continue;
                    }
                    if (metrics.size() >= HubPanelView.MAX_METRICS) {
                        break;
                    }
                    metrics.add(new MutableMetric(metric.label(), metric.value(), metric.tone()));
                }
            }
            List<MutableSection> sections = new ArrayList<>();
            if (source.sections() != null) {
                for (HubPanelView.Section section : source.sections()) {
                    if (section == null) {
                        continue;
                    }
                    if (sections.size() >= HubPanelView.MAX_SECTIONS) {
                        break;
                    }
                    List<MutableRow> rows = new ArrayList<>();
                    if (section.rows() != null) {
                        for (HubPanelView.Row row : section.rows()) {
                            if (row == null) {
                                continue;
                            }
                            if (rows.size() >= HubPanelView.MAX_ROWS_PER_SECTION) {
                                break;
                            }
                            rows.add(
                                    new MutableRow(
                                            row.label(),
                                            row.value(),
                                            row.subtext(),
                                            row.tone(),
                                            validToken(row.actionId()),
                                            false));
                        }
                    }
                    sections.add(new MutableSection(section.heading(), rows));
                }
            }
            List<MutableAction> actions = new ArrayList<>();
            if (source.actions() != null) {
                for (HubPanelView.Action action : source.actions()) {
                    if (action == null) {
                        continue;
                    }
                    String validId = validToken(action.id());
                    if (validId == null) {
                        continue;
                    }
                    if (actions.size() >= HubPanelView.MAX_ACTIONS) {
                        break;
                    }
                    actions.add(
                            new MutableAction(
                                    validId, action.label(), action.style(), action.enabled()));
                }
            }
            MutableInput input =
                    source.input() == null
                            ? null
                            : new MutableInput(
                                    source.input().placeholder(),
                                    source.input().value(),
                                    source.input().mode(),
                                    source.input().maxLength());
            return new MutableView(
                    source.entryId(),
                    source.title(),
                    source.subtitle(),
                    source.statusBadge(),
                    source.statusTone(),
                    metrics,
                    sections,
                    actions,
                    source.notice(),
                    source.noticeTone(),
                    input);
        }

        boolean trimOneTrailingRow() {
            for (int s = sections.size() - 1; s >= 0; s--) {
                MutableSection section = sections.get(s);
                if (!section.trimmed) {
                    if (section.rows.isEmpty()) {
                        continue;
                    }
                    section.rows.remove(section.rows.size() - 1);
                    section.rows.add(
                            new MutableRow(
                                    ELLIPSIS_ROW_LABEL, "", "", HubPanelView.TONE_INFO, null, true));
                    section.trimmed = true;
                    return true;
                }
                // Already trimmed once: ellipsis row sits at the tail; drop the last real row.
                int realCount = section.rows.size() - 1;
                if (realCount > 0) {
                    section.rows.remove(realCount - 1);
                    return true;
                }
            }
            return false;
        }

        void truncateStrings(int maxCodePoints) {
            title = truncateCodePoints(title, maxCodePoints);
            subtitle = truncateCodePoints(subtitle, maxCodePoints);
            statusBadge = truncateCodePoints(statusBadge, maxCodePoints);
            notice = truncateCodePoints(notice, maxCodePoints);
            for (MutableMetric metric : metrics) {
                metric.label = truncateCodePoints(metric.label, maxCodePoints);
                metric.value = truncateCodePoints(metric.value, maxCodePoints);
            }
            for (MutableSection section : sections) {
                section.heading = truncateCodePoints(section.heading, maxCodePoints);
                for (MutableRow row : section.rows) {
                    if (!row.ellipsis) {
                        row.label = truncateCodePoints(row.label, maxCodePoints);
                        row.value = truncateCodePoints(row.value, maxCodePoints);
                        row.subtext = truncateCodePoints(row.subtext, maxCodePoints);
                    }
                }
            }
            for (MutableAction action : actions) {
                action.label = truncateCodePoints(action.label, maxCodePoints);
            }
            if (input != null) {
                input.placeholder = truncateCodePoints(input.placeholder, maxCodePoints);
                input.value = truncateCodePoints(input.value, maxCodePoints);
            }
        }

        boolean dropLastOptionalElement() {
            if (!sections.isEmpty()) {
                sections.remove(sections.size() - 1);
                return true;
            }
            if (!actions.isEmpty()) {
                actions.remove(actions.size() - 1);
                return true;
            }
            if (!metrics.isEmpty()) {
                metrics.remove(metrics.size() - 1);
                return true;
            }
            if (input != null) {
                input = null;
                return true;
            }
            if (!notice.isEmpty()) {
                notice = "";
                return true;
            }
            if (!subtitle.isEmpty()) {
                subtitle = "";
                return true;
            }
            return false;
        }

        JsonObject toWireJson() {
            JsonObject viewObj = new JsonObject();
            viewObj.addProperty("entryId", entryId);
            viewObj.addProperty("title", title);
            viewObj.addProperty("subtitle", subtitle);
            viewObj.addProperty("statusBadge", statusBadge);
            viewObj.addProperty("statusTone", statusTone);

            JsonArray metricsArr = new JsonArray();
            for (MutableMetric metric : metrics) {
                JsonObject obj = new JsonObject();
                obj.addProperty("label", metric.label);
                obj.addProperty("value", metric.value);
                obj.addProperty("tone", metric.tone);
                metricsArr.add(obj);
            }
            viewObj.add("metrics", metricsArr);

            JsonArray sectionsArr = new JsonArray();
            for (MutableSection section : sections) {
                JsonObject secObj = new JsonObject();
                secObj.addProperty("heading", section.heading);
                JsonArray rowsArr = new JsonArray();
                for (MutableRow row : section.rows) {
                    JsonObject rowObj = new JsonObject();
                    rowObj.addProperty("label", row.label);
                    rowObj.addProperty("value", row.value);
                    rowObj.addProperty("subtext", row.subtext);
                    rowObj.addProperty("tone", row.tone);
                    if (row.actionId != null) {
                        rowObj.addProperty("actionId", row.actionId);
                    }
                    rowsArr.add(rowObj);
                }
                secObj.add("rows", rowsArr);
                sectionsArr.add(secObj);
            }
            viewObj.add("sections", sectionsArr);

            JsonArray actionsArr = new JsonArray();
            for (MutableAction action : actions) {
                JsonObject actObj = new JsonObject();
                actObj.addProperty("id", action.id);
                actObj.addProperty("label", action.label);
                actObj.addProperty("style", action.style);
                actObj.addProperty("enabled", action.enabled);
                actionsArr.add(actObj);
            }
            viewObj.add("actions", actionsArr);

            viewObj.addProperty("notice", notice);
            viewObj.addProperty("noticeTone", noticeTone);
            if (input != null) {
                JsonObject inputObj = new JsonObject();
                inputObj.addProperty("placeholder", input.placeholder);
                inputObj.addProperty("value", input.value);
                inputObj.addProperty("mode", input.mode);
                inputObj.addProperty("maxLength", input.maxLength);
                viewObj.add("input", inputObj);
            }

            JsonObject root = new JsonObject();
            root.addProperty("v", 1);
            root.addProperty("type", "PANEL_VIEW");
            root.add("view", viewObj);
            return root;
        }
    }

    private static JsonObject dashboardJson(HubDashboard dashboard) {
        HubDashboard value = dashboard == null ? HubDashboard.unknown("オーバーワールド", 1) : dashboard;
        JsonObject row = new JsonObject();
        row.addProperty("balanceText", value.balanceText());
        row.addProperty("balanceKnown", value.balanceKnown());
        row.addProperty("mailboxPending", Math.max(0, value.mailboxPending()));
        row.addProperty("serverDay", value.serverDay());
        row.addProperty("difficultyPercent", value.difficultyPercent());
        row.addProperty("onlineCount", value.onlineCount());
        row.addProperty("worldName", value.worldName());
        return row;
    }

    private static byte[] encode(JsonObject object) {
        byte[] bytes = GSON.toJson(object).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_S2C_BYTES) {
            return null;
        }
        return bytes;
    }

    private static boolean isVersion1(JsonObject object) {
        JsonElement version = object.get("v");
        if (version == null || !version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber()) {
            return false;
        }
        try {
            return version.getAsBigDecimal().intValueExact() == 1;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static String stringField(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            return null;
        }
        try {
            return element.getAsString();
        } catch (RuntimeException ex) {
            return null;
        }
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
