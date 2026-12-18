package dev.fugu.companion.client.tab;

import dev.fugu.companion.bridge.CompanionHudContracts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Player-facing text for masked TAB values. The rules mirror the server's {@code TabFieldText}
 * (B-134) so the Companion never invents a different reading:
 *
 * <ul>
 *   <li>HIDDEN always renders {@code 非公開}; the value is not even present after parsing.
 *   <li>UNKNOWN / UNAVAILABLE render {@code 未定} (VC/AFK say {@code VC未定}/{@code AFK未定}) so a
 *       missing value cannot look like "not in voice" or "not joined".
 *   <li>NONE renders {@code —} (not joined / no class).
 *   <li>Jobs adds {@code +N} only when N is positive; a visible 0 never becomes {@code +0}.
 * </ul>
 *
 * <p>Words here are provisional; final copy belongs to the design owner.
 */
public final class TabFieldText {
    public static final String HIDDEN = "非公開";
    public static final String UNKNOWN = "未定";
    public static final String NONE = "—";
    public static final String UNAVAILABLE = "未定";
    public static final String STATUS_ONLINE = "online";
    public static final String STATUS_IDLE = "離席";
    public static final String STATUS_DND = "DND";
    public static final String STATUS_OFFLINE = "offline";
    public static final String STATUS_HIDDEN = "非表示";
    public static final String STATUS_UNKNOWN = "不明";
    public static final int CURRENCY_SCALE = CompanionHudContracts.CURRENCY_SCALE;

    public record Line(String label, String value) {}

    private TabFieldText() {}

    public static String display(TabDetail.Field field) {
        if (field == null) {
            return "";
        }
        if ("COOP".equals(field.kind())) {
            if (!"VISIBLE".equals(field.state())) {
                return "";
            }
            String text = field.text();
            if (text == null || text.isBlank()) {
                return "";
            }
            return "SAME_WORLD".equalsIgnoreCase(text) ? "同ワールド" : text;
        }
        return switch (field.state()) {
            case "VISIBLE" -> visibleText(field);
            case "HIDDEN" -> "PRESENCE".equals(field.kind()) ? STATUS_HIDDEN : HIDDEN;
            case "NONE" -> "PRESENCE".equals(field.kind()) ? STATUS_UNKNOWN : NONE;
            case "UNKNOWN" -> "PRESENCE".equals(field.kind())
                    ? STATUS_UNKNOWN
                    : switch (field.kind()) {
                        case "VOICE" -> "VC未定";
                        case "AFK" -> "AFK未定";
                        default -> UNKNOWN;
                    };
            case "UNAVAILABLE", "UNSUPPORTED" -> "PRESENCE".equals(field.kind())
                    ? STATUS_UNKNOWN
                    : switch (field.kind()) {
                        case "COMBAT_CLASS", "JOBS_PRIMARY" -> "?";
                        case "VOICE" -> "VC未定";
                        case "AFK" -> "AFK未定";
                        default -> UNAVAILABLE;
                    };
            default -> "";
        };
    }

    private static String visibleText(TabDetail.Field field) {
        if ("CASH_MINOR".equals(field.kind())) {
            return field.number() == null ? "" : "¥" + formatMinor(field.number(), CURRENCY_SCALE);
        }
        if ("LIFETIME_XP".equals(field.kind()) || "JOBS_DETAIL".equals(field.kind())) {
            return field.number() == null ? "" : Long.toString(field.number());
        }
        String text = field.text();
        if (text == null) {
            return "";
        }
        return switch (field.kind()) {
            case "PRESENCE" -> statusLabel(text);
            case "VOICE" -> switch (text.toUpperCase(Locale.ROOT)) {
                case "IN_VOICE" -> "VC中";
                case "NOT_IN_VOICE" -> "VC外";
                default -> text;
            };
            case "AFK" -> switch (text.toUpperCase(Locale.ROOT)) {
                case "ACTIVE" -> "活動中";
                case "AFK" -> "AFK";
                default -> text;
            };
            default -> text;
        };
    }

    public static String stripLegacy(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c == '\u00a7' || c == '&')
                    && i + 1 < raw.length()
                    && "0123456789abcdefklmnorABCDEFKLMNOR".indexOf(raw.charAt(i + 1)) >= 0) {
                i++;
                continue;
            }
            out.append(c);
        }
        return out.toString();
    }

    /** Presence label shared with the server TAB, including legacy words for compatibility. */
    public static String statusLabel(String raw) {
        if (raw == null) {
            return STATUS_UNKNOWN;
        }
        String text = stripLegacy(raw).strip();
        String upper = text.toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "ONLINE" -> STATUS_ONLINE;
            case "IDLE" -> STATUS_IDLE;
            case "DND" -> STATUS_DND;
            case "OFFLINE" -> STATUS_OFFLINE;
            case "HIDDEN", "非表示", "非公開" -> STATUS_HIDDEN;
            case "UNKNOWN", "UNSUPPORTED", "UNAVAILABLE", "不明", "未定" -> STATUS_UNKNOWN;
            case "オンライン" -> STATUS_ONLINE;
            case "待機" -> STATUS_IDLE;
            case "取込中" -> STATUS_DND;
            case "オフライン" -> STATUS_OFFLINE;
            default -> {
                if (text.equals(STATUS_ONLINE)
                        || text.equals(STATUS_IDLE)
                        || text.equals(STATUS_DND)
                        || text.equals(STATUS_OFFLINE)
                        || text.equals(STATUS_HIDDEN)
                        || text.equals(STATUS_UNKNOWN)) {
                    yield text;
                }
                yield STATUS_UNKNOWN;
            }
        };
    }

    /** Representative job plus {@code +N} other jobs; never {@code +0}. */
    public static String jobsLine(TabDetail detail) {
        Optional<TabDetail.Field> primary = detail.field("JOBS_PRIMARY");
        String label = display(primary.orElse(null));
        Optional<TabDetail.Field> extra = detail.field("JOBS_DETAIL");
        if (extra.isEmpty() || !extra.get().visible() || extra.get().number() == null) {
            return label;
        }
        long others = extra.get().number();
        if (others <= 0L) {
            return label;
        }
        return label.isEmpty() ? "+" + others : label + " +" + others;
    }

    /** Lines in a fixed order; a kind the server omitted is skipped. */
    public static List<Line> detailLines(TabDetail detail, long now) {
        return detailLines(detail, now, null);
    }

    /**
     * @param staleCashMinor last public cash value to show as {@code （更新中）} when the fresh
     *     detail has not produced a value yet (server cash cache is slower than the detail cache).
     *     HIDDEN (opt-out) always wins and never shows the old value.
     */
    public static List<Line> detailLines(TabDetail detail, long now, Long staleCashMinor) {
        List<Line> lines = new ArrayList<>(10);
        add(lines, detail, "PRESENCE", "状態");
        add(lines, detail, "VOICE", "VC");
        add(lines, detail, "AFK", "AFK");
        add(lines, detail, "COORDINATES", "座標");
        add(lines, detail, "COMBAT_CLASS", "戦闘職");
        Optional<TabDetail.Field> jobs = detail.field("JOBS_PRIMARY");
        if (jobs.isPresent()) {
            lines.add(new Line("Jobs", jobsLine(detail)));
        }
        add(lines, detail, "CASH_MINOR", "所持金");
        add(lines, detail, "LIFETIME_XP", "生涯XP");
        add(lines, detail, "COOP", "共同");
        if (!detail.online() && detail.lastSeenEpochMs() > 0L) {
            lines.add(new Line("最終ログイン", relativeTime(now, detail.lastSeenEpochMs())));
        }
        if (staleCashMinor != null && staleCashMinor >= 0L) {
            TabDetail.Field cash = detail.field("CASH_MINOR").orElse(null);
            boolean mayReplace = cash == null || (!cash.visible() && !cash.hidden());
            if (!mayReplace) {
                return List.copyOf(lines);
            }
            String value = "¥" + formatMinor(staleCashMinor, CURRENCY_SCALE) + "（更新中）";
            boolean replaced = false;
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).label().equals("所持金")) {
                    lines.set(i, new Line("所持金", value));
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                int at = 0;
                for (int i = 0; i < lines.size(); i++) {
                    if (lines.get(i).label().equals("Jobs")) {
                        at = i + 1;
                    }
                }
                lines.add(at, new Line("所持金", value));
            }
        }
        return List.copyOf(lines);
    }

    private static void add(List<Line> lines, TabDetail detail, String kind, String label) {
        Optional<TabDetail.Field> field = detail.field(kind);
        if (field.isEmpty()) {
            return;
        }
        String value = display(field.get());
        if (value.isEmpty()) {
            return;
        }
        lines.add(new Line(label, value));
    }

    public static String formatMinor(long minor, int scale) {
        int safeScale = Math.max(0, Math.min(6, scale));
        boolean negative = minor < 0;
        long magnitude = negative ? -minor : minor;
        if (safeScale == 0) {
            return (negative ? "-" : "") + group(magnitude);
        }
        long unit = 1L;
        for (int i = 0; i < safeScale; i++) {
            unit *= 10L;
        }
        long major = magnitude / unit;
        long fraction = magnitude % unit;
        String fractionText = Long.toString(fraction);
        StringBuilder padded = new StringBuilder(safeScale);
        for (int i = fractionText.length(); i < safeScale; i++) {
            padded.append('0');
        }
        padded.append(fractionText);
        return (negative ? "-" : "") + group(major) + "." + padded;
    }

    private static String group(long value) {
        String digits = Long.toString(value);
        StringBuilder out = new StringBuilder(digits.length() + digits.length() / 3);
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (digits.length() - i) % 3 == 0) {
                out.append(',');
            }
            out.append(digits.charAt(i));
        }
        return out.toString();
    }

    static String relativeTime(long now, long at) {
        long delta = Math.max(0L, now - at);
        long minutes = delta / 60_000L;
        if (minutes < 1L) {
            return "たった今";
        }
        if (minutes < 60L) {
            return minutes + "分前";
        }
        long hours = minutes / 60L;
        if (hours < 24L) {
            return hours + "時間前";
        }
        long days = hours / 24L;
        return days + "日前";
    }
}
