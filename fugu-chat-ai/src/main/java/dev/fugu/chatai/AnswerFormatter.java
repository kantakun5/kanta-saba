package dev.fugu.chatai;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns a raw model answer into executable-nothing plain text for the asking player only:
 * Markdown decoration removed, bullets normalized, capped at the configured character/line
 * limits without splitting surrogate pairs. No click/hover/link events are ever attached
 * here; chat rendering belongs to the service/notifier layer.
 *
 * <p>Pipeline: null/blank yields {@code ""}; line endings are normalized; fenced-code marker
 * lines are dropped (inner lines kept as plain text); headings, blockquotes and horizontal
 * rules are unwrapped/dropped; {@code -}/{@code *}/{@code +} bullets become {@code ・}
 * (numbered lists keep their numbers); inline links/images/autolinks keep only their visible
 * text; bold/italic/code/strikethrough markers are removed. Trailing whitespace is trimmed
 * per line, leading/trailing empty lines are dropped, and runs of 3+ empty lines collapse
 * to 2. Truncation applies the line cap first, then the character cap; no ellipsis marker is
 * appended. Non-positive configured limits fall back to the defaults (1200 chars / 25 lines).
 */
public final class AnswerFormatter {

    private static final Pattern IMAGE_LINK = Pattern.compile("!\\[([^\\]]*)\\]\\([^)]*\\)");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)\\]\\([^)]*\\)");
    private static final Pattern AUTOLINK = Pattern.compile("<((?:https?|ftp)://[^>\\s]+)>");
    private static final Pattern BOLD_STAR = Pattern.compile("\\*\\*([^*]+)\\*\\*");
    private static final Pattern BOLD_UNDER = Pattern.compile("__([^_]+)__");
    private static final Pattern STRIKE = Pattern.compile("~~([^~]+)~~");
    private static final Pattern ITALIC_STAR = Pattern.compile("\\*([^\\s*][^*]*[^\\s*]|\\S)\\*");
    private static final Pattern ITALIC_UNDER =
            Pattern.compile("(?<![A-Za-z0-9])_([^_\\s][^_]*[^_\\s]|\\S)_(?![A-Za-z0-9])");
    private static final Pattern BULLET = Pattern.compile("^\\s*[-*+]\\s+(.*)$");
    private static final Pattern HEADING = Pattern.compile("^\\s*#{1,6}\\s+(.*)$");
    private static final Pattern NUMBERED = Pattern.compile("^(\\s*\\d+[.)]\\s+)(.*)$");
    private static final Pattern HORIZONTAL_RULE =
            Pattern.compile("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$");

    private final ChatAiConfig.Answer answer;

    public AnswerFormatter() {
        this(ChatAiConfig.defaults().answer());
    }

    public AnswerFormatter(ChatAiConfig.Answer answer) {
        this.answer = answer == null ? ChatAiConfig.defaults().answer() : answer;
    }

    /** Formats one answer. Empty/blank input yields an empty string. */
    public String format(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        int maxLines = answer.maxLines() > 0 ? answer.maxLines() : 25;
        int maxChars = answer.maxChars() > 0 ? answer.maxChars() : 1200;

        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>();
        for (String rawLine : normalized.split("\n", -1)) {
            String stripped = rawLine.strip();
            if (stripped.startsWith("```")) {
                // Fence marker line: dropped; the lines between fences are kept below.
                continue;
            }
            // Fence content lines fall through the same plain-text cleanup below.
            String line = cleanupLine(rawLine);
            if (line == null) {
                continue;
            }
            lines.add(line);
        }

        // Drop leading/trailing empty lines, then collapse 3+ empty runs to 2.
        List<String> trimmed = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (trimmed.isEmpty() && line.isEmpty()) {
                continue;
            }
            trimmed.add(line);
        }
        while (!trimmed.isEmpty() && trimmed.get(trimmed.size() - 1).isEmpty()) {
            trimmed.remove(trimmed.size() - 1);
        }
        List<String> collapsed = new ArrayList<>(trimmed.size());
        int emptyRun = 0;
        for (String line : trimmed) {
            if (line.isEmpty()) {
                emptyRun++;
                if (emptyRun > 2) {
                    continue;
                }
            } else {
                emptyRun = 0;
            }
            collapsed.add(line);
        }

        List<String> limited =
                collapsed.size() > maxLines ? collapsed.subList(0, maxLines) : collapsed;
        String joined = String.join("\n", limited);
        return truncateChars(joined, maxChars);
    }

    /** Returns the cleaned line, or {@code null} when the line must disappear entirely. */
    private static String cleanupLine(String rawLine) {
        String line = stripControls(rawLine);
        if (HORIZONTAL_RULE.matcher(line).matches()) {
            return null;
        }
        String work = line;
        // Unwrap stacked blockquotes, then headings, before bullet detection.
        String strippedLeft = work.stripLeading();
        while (strippedLeft.startsWith(">")) {
            strippedLeft = strippedLeft.substring(1).stripLeading();
        }
        work = strippedLeft;
        var heading = HEADING.matcher(work);
        if (heading.matches()) {
            work = heading.group(1);
        }
        var bullet = BULLET.matcher(work);
        String prefix = "";
        if (bullet.matches()) {
            prefix = "・";
            work = bullet.group(1);
        } else {
            var numbered = NUMBERED.matcher(work);
            if (numbered.matches()) {
                work = numbered.group(2);
                // Trailing trim happens at the end; keep the original number marker.
                String marker = numbered.group(1).strip();
                return finishInline(marker + " " + work);
            }
        }
        String finished = finishInline(work);
        if (prefix.length() > 0) {
            finished = prefix + finished.stripLeading();
        }
        return finished.stripTrailing();
    }

    private static String finishInline(String text) {
        String out = text;
        out = IMAGE_LINK.matcher(out).replaceAll("$1");
        out = LINK.matcher(out).replaceAll("$1");
        out = AUTOLINK.matcher(out).replaceAll("$1");
        out = BOLD_STAR.matcher(out).replaceAll("$1");
        out = BOLD_UNDER.matcher(out).replaceAll("$1");
        out = STRIKE.matcher(out).replaceAll("$1");
        out = ITALIC_STAR.matcher(out).replaceAll("$1");
        out = ITALIC_UNDER.matcher(out).replaceAll("$1");
        out = out.replace("`", "");
        return out.stripTrailing();
    }

    private static String stripControls(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\t') {
                sb.append(' ');
            } else if (c < 0x20 || c == 0x7F) {
                // Drop other control characters.
                continue;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Truncates to {@code maxChars} UTF-16 units without splitting a surrogate pair. */
    private static String truncateChars(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        int end = maxChars;
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    public ChatAiConfig.Answer limits() {
        return answer;
    }
}
