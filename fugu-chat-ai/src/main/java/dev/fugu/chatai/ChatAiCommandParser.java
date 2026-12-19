package dev.fugu.chatai;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure parser for {@code /ai} and {@code /a} arguments (reserved words:
 * {@code help/docs/persona/clear/consent/history/status/reload}).
 *
 * <p>Consent revocation is parsed here but never gated by use permission in the service layer:
 * the player identity alone authorizes {@code consent revoke}.
 *
 * <p>Field conventions for {@link ParsedCommand}: {@code text} carries the joined question,
 * persona text, docs keyword or (for {@code UNKNOWN}) the joined raw args; {@code argument}
 * carries the docs number/keyword (keyword inputs set both fields), or the consent nonce.
 * {@code historyCount} is the requested turn count for {@code HISTORY} (default {@code 5})
 * and {@code 0} otherwise.
 *
 * <p>This parser is deliberately configuration-free: the question-length limit
 * ({@code limits.max-question-chars}) and persona-length limit ({@code persona.max-chars})
 * are enforced by the command/service layer using live config, so over-long input is parsed
 * faithfully here (never truncated) and rejected there.
 */
public final class ChatAiCommandParser {

    public enum Kind {
        HELP,
        QUESTION,
        DOCS,
        PERSONA_SHOW,
        PERSONA_RESET,
        PERSONA_SET,
        CLEAR,
        CONSENT_SHOW,
        CONSENT_GRANT,
        CONSENT_DENY,
        CONSENT_REVOKE,
        HISTORY,
        STATUS,
        RELOAD,
        UNKNOWN
    }

    /**
     * @param kind parsed intent
     * @param text question text, persona text or docs keyword, depending on {@code kind}
     * @param argument docs argument, consent nonce, or empty string
     * @param historyCount requested history turns ({@code 0} when not applicable)
     */
    public record ParsedCommand(Kind kind, String text, String argument, int historyCount) {

        public ParsedCommand {
            kind = kind == null ? Kind.UNKNOWN : kind;
            text = text == null ? "" : text;
            argument = argument == null ? "" : argument;
        }

        public static ParsedCommand of(Kind kind) {
            return new ParsedCommand(kind, "", "", 0);
        }
    }

    private static final List<String> RESERVED =
            List.of("help", "docs", "persona", "clear", "consent", "history", "status", "reload");
    private static final List<String> FIRST_ARG_USER =
            List.of("help", "docs", "persona", "clear", "consent", "history");
    private static final List<String> FIRST_ARG_ADMIN =
            List.of("help", "docs", "persona", "clear", "consent", "history", "status", "reload");
    private static final List<String> CONSENT_VERBS = List.of("grant", "deny", "revoke");
    private static final List<String> HISTORY_COUNTS = List.of("1", "5", "10", "20");

    public static final int DEFAULT_HISTORY_COUNT = 5;
    public static final int MAX_HISTORY_COUNT = 20;

    public ChatAiCommandParser() {}

    /** Parses raw command args. Null/empty/blank-only input means {@code HELP}. */
    public ParsedCommand parse(String[] args) {
        String[] safe = sanitize(args);
        if (safe.length == 0) {
            return ParsedCommand.of(Kind.HELP);
        }
        String first = safe[0].toLowerCase(Locale.ROOT);
        return switch (first) {
            case "help" -> ParsedCommand.of(Kind.HELP);
            case "clear" -> ParsedCommand.of(Kind.CLEAR);
            case "status" -> ParsedCommand.of(Kind.STATUS);
            case "reload" -> ParsedCommand.of(Kind.RELOAD);
            case "docs" -> parseDocs(safe);
            case "persona" -> parsePersona(safe);
            case "consent" -> parseConsent(safe);
            case "history" -> parseHistory(safe);
            default -> new ParsedCommand(Kind.QUESTION, joinFrom(safe, 0), "", 0);
        };
    }

    private static ParsedCommand parseDocs(String[] args) {
        if (args.length < 2) {
            return ParsedCommand.of(Kind.DOCS);
        }
        String rest = joinFrom(args, 1).strip();
        Integer number = parseDocsNumber(rest);
        if (number != null) {
            return new ParsedCommand(Kind.DOCS, "", Integer.toString(number), 0);
        }
        return new ParsedCommand(Kind.DOCS, rest, rest, 0);
    }

    private static ParsedCommand parsePersona(String[] args) {
        if (args.length < 2) {
            return ParsedCommand.of(Kind.PERSONA_SHOW);
        }
        // Exact "/ai persona reset" resets; any further words make it free text to save.
        if (args.length == 2 && args[1].equalsIgnoreCase("reset")) {
            return ParsedCommand.of(Kind.PERSONA_RESET);
        }
        return new ParsedCommand(Kind.PERSONA_SET, joinFrom(args, 1), "", 0);
    }

    private static ParsedCommand parseConsent(String[] args) {
        if (args.length < 2) {
            return ParsedCommand.of(Kind.CONSENT_SHOW);
        }
        String verb = args[1].toLowerCase(Locale.ROOT);
        return switch (verb) {
            case "grant" -> new ParsedCommand(
                    Kind.CONSENT_GRANT, "", nonceAt(args, 2), 0);
            case "deny" -> new ParsedCommand(Kind.CONSENT_DENY, "", nonceAt(args, 2), 0);
            case "revoke" -> ParsedCommand.of(Kind.CONSENT_REVOKE);
            default -> new ParsedCommand(Kind.UNKNOWN, joinFrom(args, 0), "", 0);
        };
    }

    private static ParsedCommand parseHistory(String[] args) {
        if (args.length < 2) {
            return new ParsedCommand(Kind.HISTORY, "", "", DEFAULT_HISTORY_COUNT);
        }
        if (args.length == 2) {
            Integer count = parseHistoryCount(args[1]);
            if (count != null) {
                return new ParsedCommand(Kind.HISTORY, "", "", count);
            }
        }
        return new ParsedCommand(Kind.UNKNOWN, joinFrom(args, 0), args[1], 0);
    }

    /** Returns the parsed count, or {@code null} when not an integer in {@code 1..20}. */
    private static Integer parseHistoryCount(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.strip();
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) {
                return null;
            }
        }
        try {
            int value = Integer.parseInt(text);
            return value >= 1 && value <= MAX_HISTORY_COUNT ? value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Integer parseDocsNumber(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        for (int i = 0; i < raw.length(); i++) {
            if (!Character.isDigit(raw.charAt(i))) {
                return null;
            }
        }
        try {
            long value = Long.parseLong(raw);
            return value <= 1_000_000L ? (int) value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String nonceAt(String[] args, int index) {
        return args.length > index ? args[index].strip() : "";
    }

    public static boolean isReservedWord(String firstArg) {
        if (firstArg == null || firstArg.isBlank()) {
            return false;
        }
        String word = firstArg.strip().toLowerCase(Locale.ROOT);
        return RESERVED.contains(word);
    }

    /**
     * Tab completion candidates. First argument: reserved words (admin-only words only when
     * {@code admin}). Second argument: {@code persona reset}, consent verbs, docs numbers
     * {@code 1..docsCount}, or history counts.
     *
     * <p>{@code args} follows Bukkit {@code TabCompleter} semantics: the last element is the
     * partial input being completed (possibly empty). Consent nonces and free text are never
     * suggested.
     */
    public List<String> complete(String[] args, int docsCount, boolean admin) {
        String[] safe = args == null ? new String[0] : args;
        if (safe.length == 0) {
            return filterPrefix(admin ? FIRST_ARG_ADMIN : FIRST_ARG_USER, "");
        }
        if (safe.length == 1) {
            return filterPrefix(admin ? FIRST_ARG_ADMIN : FIRST_ARG_USER, safe[0]);
        }
        String head = safe[0] == null ? "" : safe[0].strip().toLowerCase(Locale.ROOT);
        String current = safe[safe.length - 1] == null ? "" : safe[safe.length - 1];
        if (safe.length > 2) {
            return List.of();
        }
        return switch (head) {
            case "persona" -> filterPrefix(List.of("reset"), current);
            case "consent" -> filterPrefix(CONSENT_VERBS, current);
            case "docs" -> docsNumbers(docsCount, current);
            case "history" -> filterPrefix(HISTORY_COUNTS, current);
            default -> List.of();
        };
    }

    private static List<String> docsNumbers(int docsCount, String prefix) {
        if (docsCount <= 0) {
            return List.of();
        }
        String needle = prefix == null ? "" : prefix.strip();
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= docsCount; i++) {
            String candidate = Integer.toString(i);
            if (candidate.startsWith(needle)) {
                out.add(candidate);
            }
        }
        return out;
    }

    private static List<String> filterPrefix(List<String> candidates, String prefix) {
        String needle = prefix == null ? "" : prefix.strip().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            return List.copyOf(candidates);
        }
        List<String> out = new ArrayList<>();
        for (String candidate : candidates) {
            if (candidate.startsWith(needle)) {
                out.add(candidate);
            }
        }
        return out;
    }

    private static String[] sanitize(String[] args) {
        if (args == null || args.length == 0) {
            return new String[0];
        }
        List<String> cleaned = new ArrayList<>(args.length);
        for (String arg : args) {
            cleaned.add(arg == null ? "" : arg);
        }
        // A lone blank token is the same as no arguments (defensive; Bukkit rarely sends it).
        if (cleaned.size() == 1 && cleaned.get(0).isBlank()) {
            return new String[0];
        }
        return cleaned.toArray(new String[0]);
    }

    private static String joinFrom(String[] args, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (i > from) {
                sb.append(' ');
            }
            sb.append(args[i] == null ? "" : args[i]);
        }
        return sb.toString().strip();
    }
}
