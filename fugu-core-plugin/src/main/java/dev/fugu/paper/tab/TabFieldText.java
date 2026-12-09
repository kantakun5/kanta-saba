package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabState;
import dev.fugu.contracts.money.MoneyFormatter;
import java.util.Locale;

/**
 * Placeholder text for masked TAB values (B-134 §7.5).
 *
 * <p>These are interim player-facing words (surface copy is the design owner's job). They exist so
 * "not in voice" and "not fetched yet" cannot be confused: an unknown VC renders {@code VC未定},
 * never an empty cell that looks like "VC外".
 *
 * <p>HIDDEN always renders a mask word and never the value; the value is not even present in the
 * {@link TabFieldValue}.
 */
public final class TabFieldText {
    public static final String HIDDEN = "非公開";
    public static final String UNKNOWN = "未定";
    public static final String NONE = "—";
    public static final String UNAVAILABLE = "未定";

    /** Presence labels used by the server TAB and by the Companion's fixed status bracket. */
    public static final String STATUS_ONLINE = "online";
    public static final String STATUS_IDLE = "離席";
    public static final String STATUS_DND = "DND";
    public static final String STATUS_OFFLINE = "offline";
    public static final String STATUS_HIDDEN = "非表示";
    public static final String STATUS_UNKNOWN = "不明";
    public static final int STATUS_CELLS = 8;

    private TabFieldText() {}

    public static String display(TabFieldValue value, int currencyScale) {
        if (value == null) {
            return "";
        }
        TabFieldKind kind = value.kind();
        if (kind == TabFieldKind.COOP) {
            if (value.state() != TabState.VISIBLE) {
                return "";
            }
            String text = value.textValue();
            if (text == null || text.isBlank()) {
                return "";
            }
            return TabCoopSource.SAME_WORLD.equalsIgnoreCase(text) ? "同ワールド" : text;
        }
        if (value.state() == TabState.HIDDEN) {
            return kind == TabFieldKind.PRESENCE ? STATUS_HIDDEN : HIDDEN;
        }
        if (value.state() == TabState.VISIBLE) {
            String text = visibleText(value, currencyScale);
            return text == null ? "" : text;
        }
        if (kind == TabFieldKind.PRESENCE) {
            // Never expose raw UNKNOWN / UNSUPPORTED / HIDDEN words to the player.
            return STATUS_UNKNOWN;
        }
        return switch (value.state()) {
            case NONE -> NONE;
            case UNKNOWN -> switch (kind) {
                // "Not determined" is not "unavailable" (`?`) and not "not joined" (`—`).
                case VOICE -> "VC未定";
                case AFK -> "AFK未定";
                default -> UNKNOWN;
            };
            case UNAVAILABLE -> switch (kind) {
                case COMBAT_CLASS, JOBS_PRIMARY -> "?";
                case VOICE -> "VC未定";
                case AFK -> "AFK未定";
                default -> UNKNOWN;
            };
            case UNSUPPORTED -> switch (kind) {
                // VC is not provided by this environment: show that it is unsupported,
                // not "not in voice" (`VC外`) and not the generic undetermined (`VC未定`).
                case VOICE -> "VC未対応";
                case COMBAT_CLASS, JOBS_PRIMARY -> "?";
                case AFK -> "AFK未定";
                default -> UNKNOWN;
            };
            case VISIBLE, HIDDEN -> "";
        };
    }

    private static String visibleText(TabFieldValue value, int currencyScale) {
        TabFieldKind kind = value.kind();
        if (kind == TabFieldKind.CASH_MINOR) {
            return value.number().isPresent()
                    ? MoneyFormatter.formatMajorExact(value.number().getAsLong(), clampScale(currencyScale))
                    : null;
        }
        if (kind == TabFieldKind.LIFETIME_XP || kind == TabFieldKind.JOBS_DETAIL) {
            return value.number().isPresent() ? Long.toString(value.number().getAsLong()) : null;
        }
        String text = value.textValue();
        if (text == null) {
            return null;
        }
        return switch (kind) {
            case PRESENCE -> statusLabel(text);
            case VOICE -> switch (text.toUpperCase(Locale.ROOT)) {
                case "IN_VOICE" -> "VC中";
                case "NOT_IN_VOICE" -> "VC外";
                default -> text;
            };
            case AFK -> switch (text.toUpperCase(Locale.ROOT)) {
                case "ACTIVE" -> "活動中";
                case "AFK" -> "AFK";
                default -> text;
            };
            default -> text;
        };
    }

    /**
     * Presence label for both the server TAB and the Companion. Unknown/provider words are folded
     * to {@code 不明}; HIDDEN is {@code 非表示}, never the raw enum name.
     */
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
                // Already a display label (the placeholder path passes it back through here).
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

    /**
     * Fixed-cell status text for server-side TAB (full-width/half-width approximation). The
     * Companion does not copy this padding; it centers with {@code font.width}. Pixel-exact
     * alignment across fonts is not guaranteed on the server side.
     */
    public static String fixedStatus(String label) {
        String normalized = statusLabel(label);
        String padded = padStatusCells(normalized, STATUS_CELLS);
        return statusColor(normalized) + padded + "&r";
    }

    public static String padStatusCells(String label, int cells) {
        return padCells(label, cells);
    }

    /** Pads with half-width spaces to an approximate cell count. */
    public static String padCells(String text, int cells) {
        String value = text == null ? "" : text;
        int used = statusCells(value);
        int target = Math.max(used, cells);
        StringBuilder out = new StringBuilder(value);
        for (int i = used; i < target; i++) {
            out.append(' ');
        }
        return out.toString();
    }

    /** Approximate terminal cells: ASCII/Latin = 1, everything else = 2. */
    public static int statusCells(String label) {
        if (label == null) {
            return 0;
        }
        int cells = 0;
        for (int i = 0; i < label.length(); ) {
            int cp = label.codePointAt(i);
            i += Character.charCount(cp);
            cells += cp < 0x80 ? 1 : 2;
        }
        return cells;
    }

    /** Removes legacy {@code §x}/{@code &x} color sequences before matching a label. */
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

    public static String statusColor(String label) {        return switch (statusLabel(label)) {
            case STATUS_ONLINE -> "&a";
            case STATUS_IDLE -> "&e";
            case STATUS_DND -> "&c";
            case STATUS_OFFLINE -> "&7";
            default -> "&8";
        };
    }

    /** Jobs line: the one representative label plus {@code +N} other jobs (never {@code +0}). */
    public static String jobsLine(TabFieldValue primary, TabFieldValue detail, int currencyScale) {
        String label = display(primary, currencyScale);
        if (detail == null || detail.state() != TabState.VISIBLE) {
            return label;
        }
        long others = detail.number().orElse(0L);
        if (others <= 0L) {
            // One job: the representative alone. A visible 0 means "no other jobs", not "+0".
            return label;
        }
        String other = Long.toString(others);
        return label.isEmpty() ? "+" + other : label + " +" + other;
    }

    private static int clampScale(int currencyScale) {
        return Math.max(0, Math.min(6, currencyScale));
    }
}
