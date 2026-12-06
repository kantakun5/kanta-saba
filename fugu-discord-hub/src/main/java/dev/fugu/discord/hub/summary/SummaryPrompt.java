package dev.fugu.discord.hub.summary;

import dev.fugu.discord.hub.HubTexts;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Builds the Kimi prompt and clamps the reply. The prompt is not logged. */
public final class SummaryPrompt {
    public static final String SYSTEM =
            "あなたは友達サーバーの不在中の記録をまとめる係です。\n"
                    + "材料は、ゲームのチャット、つながっているDiscord、VCの文字チャット、サーバーの出来事です。\n"
                    + "行の出典はゲーム、Discord、VC、出来事です。\n"
                    + "話題、誰が話したか、約束や予定、チケット、ガチャ、実績、落札、作業台の出来事を短く入れてください。\n"
                    + "材料に無いことは書かないでください。\n"
                    + "名前は材料に出たものだけを使ってください。\n"
                    + "前置きは書かず、1行に1つの話題を書いてください。";

    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.of("Asia/Tokyo"));
    private static final Pattern SECRET = Pattern.compile("sk-[A-Za-z0-9_\\-]{8,}");
    private static final Pattern SNOWFLAKE = Pattern.compile("\\b\\d{17,20}\\b");
    private static final Pattern UUID =
            Pattern.compile(
                    "\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b");
    private static final Pattern SECTION_COLOR = Pattern.compile("§[0-9a-fA-Fk-oK-OrRxX]");
    private static final Pattern CONTROL_CHARS =
            Pattern.compile("[\\u0000-\\u0009\\u000B-\\u001F\\u007F]");
    private static final int BODY_LINES = 4;
    private static final int LINE_CHARS = 80;

    private SummaryPrompt() {}

    public static String userMessage(List<ChatLog.Line> lines, int maxChars) {
        List<ChatLog.Line> slice = truncateOldest(lines, Math.max(0, maxChars));
        StringBuilder out = new StringBuilder();
        out.append("話してよい名前: ");
        out.append(String.join("、", names(slice)));
        out.append('\n');
        for (ChatLog.Line line : slice) {
            if (out.length() >= maxChars) {
                break;
            }
            out.append(render(line));
            out.append('\n');
        }
        if (out.length() > maxChars) {
            return out.substring(out.length() - maxChars);
        }
        return out.toString();
    }

    public static List<ChatLog.Line> truncateOldest(List<ChatLog.Line> lines, int maxChars) {
        if (lines == null || lines.isEmpty() || maxChars <= 0) {
            return List.of();
        }
        int size = 0;
        int start = lines.size();
        for (int i = lines.size() - 1; i >= 0; i--) {
            int row = render(lines.get(i)).length() + 1;
            if (size + row > maxChars && start != lines.size()) {
                break;
            }
            size += row;
            start = i;
            if (size >= maxChars) {
                break;
            }
        }
        return List.copyOf(lines.subList(start, lines.size()));
    }

    public static List<String> chatLines(String modelText) {
        List<String> body = clampBody(modelText, BODY_LINES, LINE_CHARS);
        if (body.isEmpty()) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        lines.add(HubTexts.SUMMARY_HEADER);
        lines.addAll(body);
        return List.copyOf(lines);
    }

    static List<String> clampBody(String raw, int maxLines, int maxChars) {
        String text = stripFences(raw).replace("\r\n", "\n").replace('\r', '\n');
        text = redact(text);
        if (text.isEmpty()) {
            return List.of();
        }
        List<String> pieces = new ArrayList<>();
        for (String line : text.split("\n")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.equals(HubTexts.SUMMARY_HEADER)) {
                continue;
            }
            pieces.addAll(wrap(trimmed, maxChars, maxLines - pieces.size()));
            if (pieces.size() >= maxLines) {
                break;
            }
        }
        if (pieces.size() > maxLines) {
            return List.copyOf(pieces.subList(0, maxLines));
        }
        return List.copyOf(pieces);
    }

    static String redact(String raw) {
        String cleaned = SECTION_COLOR.matcher(raw == null ? "" : raw).replaceAll("");
        cleaned = cleaned.replace("§", "");
        cleaned = CONTROL_CHARS.matcher(cleaned).replaceAll("");
        String hidden = SECRET.matcher(cleaned).replaceAll("[secret]");
        hidden = SNOWFLAKE.matcher(hidden).replaceAll("[id]");
        return UUID.matcher(hidden).replaceAll("[uuid]");
    }

    private static String render(ChatLog.Line line) {
        String clock = CLOCK.format(Instant.ofEpochMilli(line.epochMs()));
        String label = SummarySources.label(line.source());
        if (SummarySources.EVENT.equals(line.source())) {
            return clock + " [" + label + "] " + redact(line.message());
        }
        return clock + " [" + label + "] " + redact(line.sender()) + ": " + redact(line.message());
    }

    private static Set<String> names(List<ChatLog.Line> lines) {
        Set<String> names = new LinkedHashSet<>();
        for (ChatLog.Line line : lines) {
            if (SummarySources.EVENT.equals(line.source())) {
                addEventName(line.message(), names);
            } else if (line.sender() != null && !line.sender().isBlank()) {
                names.add(redact(line.sender()));
            }
            if (names.size() >= 30) {
                break;
            }
        }
        return names;
    }

    private static void addEventName(String message, Set<String> names) {
        String text = message == null ? "" : message;
        int mark = text.indexOf('が');
        if (mark > 0 && mark <= 48) {
            names.add(redact(text.substring(0, mark)));
        }
    }

    private static List<String> wrap(String line, int maxChars, int room) {
        if (room <= 0) {
            return List.of();
        }
        if (line.length() <= maxChars) {
            return List.of(line);
        }
        List<String> out = new ArrayList<>();
        String rest = line;
        while (!rest.isEmpty() && out.size() < room) {
            if (rest.length() <= maxChars) {
                out.add(rest);
                break;
            }
            int cut = rest.lastIndexOf('。', maxChars);
            if (cut >= 8) {
                out.add(rest.substring(0, cut + 1).strip());
                rest = rest.substring(cut + 1).strip();
            } else {
                out.add(rest.substring(0, maxChars));
                rest = rest.substring(maxChars).strip();
            }
        }
        return out;
    }

    static String stripFences(String text) {
        String value = text == null ? "" : text.trim();
        if (!value.startsWith("```")) {
            return value;
        }
        int newline = value.indexOf('\n');
        if (newline < 0) {
            return value.replaceAll("^```[A-Za-z0-9_+-]*\\s?", "").replaceAll("```$", "").trim();
        }
        value = value.substring(newline + 1);
        if (value.endsWith("```")) {
            value = value.substring(0, value.length() - 3);
        }
        return value.trim();
    }
}
