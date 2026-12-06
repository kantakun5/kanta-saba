package dev.fugu.companion.fabric.hub;

import java.util.List;
import java.util.Locale;

/** Immutable data model mirroring {@code fugu:hub_s2c} payloads from {@code HubWireCodec}. */
public final class HubMenuModel {
    private HubMenuModel() {}

    public record Dashboard(
            String balanceText,
            boolean balanceKnown,
            int mailboxPending,
            int serverDay,
            int difficultyPercent,
            int onlineCount,
            String worldName) {

        public Dashboard {
            balanceText = balanceText == null ? "確認中..." : balanceText;
            mailboxPending = Math.max(0, mailboxPending);
            serverDay = Math.max(1, serverDay);
            difficultyPercent = Math.max(0, difficultyPercent);
            onlineCount = Math.max(0, onlineCount);
            worldName = worldName == null ? "オーバーワールド" : worldName;
        }

        public static Dashboard unknown(String worldName, int onlineCount) {
            return new Dashboard("確認中...", false, 0, 1, 0, onlineCount, worldName);
        }
    }

    public record Category(
            String id,
            String title,
            String shortTitle,
            String icon,
            String background,
            String description,
            boolean opOnly) {

        public Category(
                String id,
                String title,
                String shortTitle,
                String icon,
                String background,
                String description) {
            this(id, title, shortTitle, icon, background, description, false);
        }

        public Category {
            id = id == null ? "" : id;
            title = title == null ? "" : title;
            shortTitle = shortTitle == null ? "" : shortTitle;
            icon = icon == null ? "minecraft:paper" : icon;
            background = background == null ? "adventure" : background;
            description = description == null ? "" : description;
        }
    }

    public record Entry(
            String id,
            String category,
            String icon,
            String iconKind,
            String title,
            String summary,
            String detail,
            String keywords,
            String commandHint,
            boolean keepOpen,
            boolean defaultPinned,
            boolean inlineView,
            boolean opOnly) {

        public Entry(
                String id,
                String category,
                String icon,
                String iconKind,
                String title,
                String summary,
                String detail,
                String keywords,
                String commandHint,
                boolean keepOpen,
                boolean defaultPinned) {
            this(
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
                    keepOpen,
                    false);
        }

        public Entry(
                String id,
                String category,
                String icon,
                String iconKind,
                String title,
                String summary,
                String detail,
                String keywords,
                String commandHint,
                boolean keepOpen,
                boolean defaultPinned,
                boolean inlineView) {
            this(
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
                    false);
        }

        public Entry {
            id = id == null ? "" : id;
            category = category == null ? "" : category;
            icon = icon == null ? "minecraft:paper" : icon;
            iconKind = iconKind == null ? "ITEM" : iconKind;
            title = title == null ? "" : title;
            summary = summary == null ? "" : summary;
            detail = detail == null ? "" : detail;
            keywords = keywords == null ? "" : keywords;
            commandHint = commandHint == null ? "" : commandHint;
        }

        public boolean isMailboxState() {
            return "MAILBOX_STATE".equals(iconKind);
        }
    }

    public record PanelMetric(String label, String value, String tone) {
        public PanelMetric {
            label = label == null ? "" : label;
            value = value == null ? "" : value;
            tone = normalizeTone(tone);
        }
    }

    public record PanelRow(String label, String value, String subtext, String tone, String actionId) {
        public PanelRow(String label, String value, String subtext, String tone) {
            this(label, value, subtext, tone, "");
        }

        public PanelRow {
            label = label == null ? "" : label;
            value = value == null ? "" : value;
            subtext = subtext == null ? "" : subtext;
            tone = normalizeTone(tone);
            actionId = actionId == null ? "" : actionId;
        }

        public boolean hasAction() {
            return HubProtocolClient.isValidActionId(actionId);
        }
    }

    public record PanelInput(String placeholder, String value, String mode, int maxLength) {
        public static final int MIN_MAX_LENGTH = 1;
        public static final int MAX_MAX_LENGTH = 64;

        public PanelInput {
            placeholder = placeholder == null ? "" : placeholder;
            value = value == null ? "" : value;
            mode = normalizeInputMode(mode);
            maxLength = Math.max(MIN_MAX_LENGTH, Math.min(MAX_MAX_LENGTH, maxLength));
        }
    }

    public record PanelSection(String heading, List<PanelRow> rows) {
        public PanelSection {
            heading = heading == null ? "" : heading;
            rows = rows == null ? List.of() : List.copyOf(rows);
        }
    }

    public record PanelAction(String id, String label, String style, boolean enabled) {
        public PanelAction {
            id = id == null ? "" : id;
            label = label == null ? "" : label;
            style = normalizeStyle(style);
        }
    }

    public record PanelView(
            String entryId,
            String title,
            String subtitle,
            String statusBadge,
            String statusTone,
            List<PanelMetric> metrics,
            List<PanelSection> sections,
            List<PanelAction> actions,
            String notice,
            String noticeTone,
            PanelInput input) {

        public PanelView(
                String entryId,
                String title,
                String subtitle,
                String statusBadge,
                String statusTone,
                List<PanelMetric> metrics,
                List<PanelSection> sections,
                List<PanelAction> actions,
                String notice,
                String noticeTone) {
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
                    null);
        }

        public PanelView {
            entryId = entryId == null ? "" : entryId;
            title = title == null ? "" : title;
            subtitle = subtitle == null ? "" : subtitle;
            statusBadge = statusBadge == null ? "" : statusBadge;
            statusTone = normalizeTone(statusTone);
            metrics = metrics == null ? List.of() : List.copyOf(metrics);
            sections = sections == null ? List.of() : List.copyOf(sections);
            actions = actions == null ? List.of() : List.copyOf(actions);
            notice = notice == null ? "" : notice;
            noticeTone = normalizeTone(noticeTone);
        }
    }

    public static String normalizeInputMode(String raw) {
        if (raw == null) {
            return "text";
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "number", "player" -> normalized;
            default -> "text";
        };
    }

    public static String normalizeTone(String raw) {
        return switch (raw == null ? "" : raw) {
            case "ok", "warn", "danger" -> raw;
            default -> "info";
        };
    }

    public static String normalizeStyle(String raw) {
        return switch (raw == null ? "" : raw) {
            case "primary", "danger" -> raw;
            default -> "secondary";
        };
    }

    public record MenuSnapshot(
            String initialTab,
            Dashboard dashboard,
            List<Category> categories,
            List<Entry> entries) {

        public MenuSnapshot {
            initialTab = (initialTab == null || initialTab.isBlank()) ? "home" : initialTab;
            dashboard = dashboard == null ? Dashboard.unknown("オーバーワールド", 1) : dashboard;
            categories = categories == null ? List.of() : List.copyOf(categories);
            entries = entries == null ? List.of() : List.copyOf(entries);
        }

        public MenuSnapshot withDashboard(Dashboard nextDashboard) {
            return new MenuSnapshot(initialTab, nextDashboard, categories, entries);
        }
    }

    public sealed interface S2cMessage permits HelloAck, OpenMenu, StateUpdate, PanelViewMessage {}

    public record HelloAck(String serverVersion) implements S2cMessage {
        public HelloAck {
            serverVersion = serverVersion == null ? "" : serverVersion;
        }
    }

    public record OpenMenu(MenuSnapshot snapshot) implements S2cMessage {}

    public record StateUpdate(Dashboard dashboard) implements S2cMessage {}

    public record PanelViewMessage(PanelView view) implements S2cMessage {}
}
