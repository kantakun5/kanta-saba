package dev.fugu.api.hub;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Structured inline panel snapshot rendered in the Companion 2-pane {@code /menu} inspector.
 */
public record HubPanelView(
        String entryId,
        String title,
        String subtitle,
        String statusBadge,
        String statusTone,
        List<Metric> metrics,
        List<Section> sections,
        List<Action> actions,
        String notice,
        String noticeTone,
        boolean refreshDashboard,
        Input input) {

    public static final String TONE_INFO = "info";
    public static final String TONE_OK = "ok";
    public static final String TONE_WARN = "warn";
    public static final String TONE_DANGER = "danger";

    public static final String STYLE_PRIMARY = "primary";
    public static final String STYLE_SECONDARY = "secondary";
    public static final String STYLE_DANGER = "danger";

    public static final int MAX_METRICS = 4;
    public static final int MAX_SECTIONS = 6;
    public static final int MAX_ROWS_PER_SECTION = 24;
    public static final int MAX_ACTIONS = 8;

    public HubPanelView {
        entryId = nonNull(entryId);
        title = nonNull(title);
        subtitle = nonNull(subtitle);
        statusBadge = nonNull(statusBadge);
        statusTone = normalizeTone(statusTone);
        metrics = clampCopy(metrics, MAX_METRICS);
        sections = clampCopy(sections, MAX_SECTIONS);
        actions = clampCopy(actions, MAX_ACTIONS);
        notice = nonNull(notice);
        noticeTone = normalizeTone(noticeTone);
    }

    public HubPanelView(
            String entryId,
            String title,
            String subtitle,
            String statusBadge,
            String statusTone,
            List<Metric> metrics,
            List<Section> sections,
            List<Action> actions,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        this(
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
                refreshDashboard,
                null);
    }

    public record Metric(String label, String value, String tone) {
        public Metric {
            label = nonNull(label);
            value = nonNull(value);
            tone = normalizeTone(tone);
        }

        public Metric(String label, String value) {
            this(label, value, TONE_INFO);
        }
    }

    public record Row(String label, String value, String subtext, String tone, String actionId) {
        public Row {
            label = nonNull(label);
            value = nonNull(value);
            subtext = nonNull(subtext);
            tone = normalizeTone(tone);
            actionId = nonNull(actionId);
        }

        public Row(String label, String value, String subtext, String tone) {
            this(label, value, subtext, tone, "");
        }

        public Row(String label, String value, String tone) {
            this(label, value, "", tone, "");
        }

        public boolean hasAction() {
            return !actionId.isEmpty();
        }
    }

    public record Input(String placeholder, String value, String mode, int maxLength) {
        public static final String MODE_TEXT = "text";
        public static final String MODE_NUMBER = "number";
        public static final String MODE_PLAYER = "player";

        public Input {
            placeholder = nonNull(placeholder);
            value = nonNull(value);
            mode = normalizeMode(mode);
            maxLength = Math.max(1, Math.min(64, maxLength <= 0 ? 48 : maxLength));
        }

        public Input(String placeholder, String value, String mode) {
            this(placeholder, value, mode, 48);
        }

        public static String normalizeMode(String raw) {
            if (raw == null) {
                return MODE_TEXT;
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            return switch (normalized) {
                case MODE_NUMBER, MODE_PLAYER -> normalized;
                default -> MODE_TEXT;
            };
        }
    }

    public record Section(String heading, List<Row> rows) {
        public Section {
            heading = nonNull(heading);
            rows = clampCopy(rows, MAX_ROWS_PER_SECTION);
        }
    }

    public record Action(String id, String label, String style, boolean enabled) {
        public Action {
            id = nonNull(id);
            label = nonNull(label);
            style = normalizeStyle(style);
        }

        public Action(String id, String label, String style) {
            this(id, label, style, true);
        }
    }

    public static String normalizeTone(String raw) {
        if (raw == null) {
            return TONE_INFO;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case TONE_OK, TONE_WARN, TONE_DANGER -> normalized;
            default -> TONE_INFO;
        };
    }

    public static String normalizeStyle(String raw) {
        if (raw == null) {
            return STYLE_SECONDARY;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case STYLE_PRIMARY, STYLE_DANGER -> normalized;
            default -> STYLE_SECONDARY;
        };
    }

    public static HubPanelView message(
            String entryId,
            String title,
            String subtitle,
            String statusBadge,
            String statusTone,
            String heading,
            String rowLabel,
            String rowValue,
            String rowSubtext) {
        String tone = normalizeTone(statusTone);
        return new HubPanelView(
                entryId,
                title,
                subtitle,
                statusBadge,
                tone,
                List.of(),
                List.of(new Section(heading, List.of(new Row(rowLabel, rowValue, rowSubtext, tone)))),
                List.of(),
                "",
                TONE_INFO,
                false);
    }

    public HubPanelView withNotice(String notice, String noticeTone, boolean refreshDashboard) {
        return new HubPanelView(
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
                refreshDashboard,
                input);
    }

    public HubPanelView withInput(Input input) {
        return new HubPanelView(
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
                refreshDashboard,
                input);
    }

    private static String nonNull(String raw) {
        return raw == null ? "" : raw;
    }

    private static <T> List<T> clampCopy(List<T> source, int maxSize) {
        if (source == null || source.isEmpty() || maxSize <= 0) {
            return List.of();
        }
        List<T> copy = new ArrayList<>(Math.min(source.size(), maxSize));
        for (T item : source) {
            if (item == null) {
                continue;
            }
            copy.add(item);
            if (copy.size() >= maxSize) {
                break;
            }
        }
        return List.copyOf(copy);
    }
}
