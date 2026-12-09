package dev.fugu.companion.fabric.raid;

import dev.fugu.companion.client.ui.McUiPalette;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.ToIntFunction;

/**
 * Pure Java display, status-mapping, and sticky-notice TTL helpers for {@code FuguRaidScreen}.
 */
public final class RaidUiViewHelpers {
    public static final long DEFAULT_NOTICE_TTL_MS = 4_500L;

    private RaidUiViewHelpers() {}

    /** Maps server {@code RaidRunState} enum names to concise Japanese status labels. */
    public static String formatRunStateJa(String runState) {
        if (runState == null || runState.isBlank()) {
            return "待機中";
        }
        return switch (runState.trim().toUpperCase(Locale.ROOT)) {
            case "STARTING" -> "準備中";
            case "ACTIVE", "RUNNING" -> "探索中";
            case "FINISHING", "ENDING" -> "精算終了中";
            case "ENDED" -> "終了済み";
            default -> "待機中";
        };
    }

    /** Returns {@code true} when {@code runState} represents an active or transitioning run. */
    public static boolean isRunInProgress(String runState) {
        if (runState == null || runState.isBlank()) {
            return false;
        }
        return switch (runState.trim().toUpperCase(Locale.ROOT)) {
            case "STARTING", "ACTIVE", "RUNNING", "FINISHING", "ENDING" -> true;
            default -> false;
        };
    }

    /** Returns the light-surface text color for the Left Dock run status label. */
    public static int runStatusTextColor(String runState, boolean runBusy) {
        if (runState != null && !runState.isBlank()) {
            switch (runState.trim().toUpperCase(Locale.ROOT)) {
                case "ACTIVE", "RUNNING":
                    return McUiPalette.INK_GREEN;
                case "STARTING", "FINISHING", "ENDING":
                    return McUiPalette.INK_AMBER;
                case "IDLE", "ENDED":
                    return McUiPalette.TEXT_TITLE;
                default:
                    break;
            }
        }
        return runBusy ? McUiPalette.INK_GREEN : McUiPalette.TEXT_TITLE;
    }

    /** Returns the Left Dock run status card 2px top ribbon accent color. */
    public static int runStatusAccentColor(String runState, boolean inRaidWorld, boolean runBusy) {
        if (inRaidWorld) {
            return McUiPalette.BAR_MID;
        }
        if (runState != null && !runState.isBlank()) {
            switch (runState.trim().toUpperCase(Locale.ROOT)) {
                case "ACTIVE", "RUNNING":
                    return McUiPalette.BAR_GOOD;
                case "STARTING", "FINISHING", "ENDING":
                    return McUiPalette.BAR_MID;
                case "IDLE", "ENDED":
                    return McUiPalette.ACCENT_NONE;
                default:
                    break;
            }
        }
        return runBusy ? McUiPalette.BAR_GOOD : McUiPalette.ACCENT_NONE;
    }

    /**
     * Extracts the quoted boss name inside {@code 「...」} for compact Tier cards, falling back to
     * the trimmed full string when no brackets are present.
     */
    public static String compactBossName(String bossName) {
        if (bossName == null) {
            return "";
        }
        String trimmed = bossName.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        int open = trimmed.indexOf('「');
        if (open >= 0) {
            int close = trimmed.indexOf('」', open + 1);
            if (close > open + 1) {
                String inner = trimmed.substring(open + 1, close).trim();
                if (!inner.isEmpty()) {
                    return inner;
                }
            }
        }
        return trimmed;
    }

    /**
     * Wraps text at ASCII space boundaries so key=value tokens stay intact whenever possible,
     * only breaking mid-token when a single token exceeds {@code maxWidth}.
     */
    public static List<String> wrapText(String text, int maxWidth, ToIntFunction<String> widthOf) {
        Objects.requireNonNull(widthOf, "widthOf");
        if (text == null || text.isEmpty() || maxWidth <= 4) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (String paragraph : text.split("\\r?\\n", -1)) {
            if (paragraph.isBlank()) {
                continue;
            }
            if (widthOf.applyAsInt(paragraph) <= maxWidth) {
                lines.add(paragraph);
                continue;
            }
            StringBuilder current = new StringBuilder();
            for (String token : paragraph.trim().split(" +")) {
                if (token.isEmpty()) {
                    continue;
                }
                if (current.length() > 0) {
                    String candidate = current + " " + token;
                    if (widthOf.applyAsInt(candidate) <= maxWidth) {
                        current.append(' ').append(token);
                        continue;
                    }
                    lines.add(current.toString());
                    current.setLength(0);
                }
                if (widthOf.applyAsInt(token) <= maxWidth) {
                    current.append(token);
                    continue;
                }
                String rem = token;
                while (!rem.isEmpty()) {
                    if (widthOf.applyAsInt(rem) <= maxWidth) {
                        current.append(rem);
                        break;
                    }
                    int splitIdx = findMaxPrefixLength(rem, maxWidth, widthOf);
                    lines.add(rem.substring(0, splitIdx));
                    rem = rem.substring(splitIdx);
                }
            }
            if (current.length() > 0) {
                lines.add(current.toString());
            }
        }
        return lines;
    }

    private static int findMaxPrefixLength(String s, int maxWidth, ToIntFunction<String> widthOf) {
        int len = s.length();
        if (len == 0) {
            return 0;
        }
        int[] ends = new int[len];
        int count = 0;
        for (int i = 0; i < len; ) {
            i += Character.charCount(s.codePointAt(i));
            ends[count++] = i;
        }
        int lo = 0;
        int hi = count - 1;
        int best = ends[0];
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int endIdx = ends[mid];
            if (widthOf.applyAsInt(s.substring(0, endIdx)) <= maxWidth) {
                best = endIdx;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    /**
     * Retains non-blank action notices across periodic empty-notice snapshots until their TTL expires.
     */
    public static final class StickyNotice {
        private final long ttlMs;
        private String text = "";
        private String tone = "info";
        private long expiresAtMs;

        public StickyNotice() {
            this(DEFAULT_NOTICE_TTL_MS);
        }

        public StickyNotice(long ttlMs) {
            this.ttlMs = Math.max(1L, ttlMs);
        }

        public void onSnapshot(String notice, String noticeTone, long nowMs) {
            if (notice != null && !notice.isBlank()) {
                this.text = notice.trim();
                this.tone = (noticeTone == null || noticeTone.isBlank()) ? "info" : noticeTone.trim();
                this.expiresAtMs = nowMs + ttlMs;
                return;
            }
            if (nowMs >= expiresAtMs) {
                clear();
            }
        }

        public String activeText(long nowMs, String fallback) {
            if (!text.isBlank() && nowMs < expiresAtMs) {
                return text;
            }
            return fallback == null ? "" : fallback;
        }

        public String activeTone(long nowMs) {
            if (!text.isBlank() && nowMs < expiresAtMs) {
                return tone;
            }
            return "info";
        }

        public void clear() {
            this.text = "";
            this.tone = "info";
            this.expiresAtMs = 0L;
        }
    }
}
