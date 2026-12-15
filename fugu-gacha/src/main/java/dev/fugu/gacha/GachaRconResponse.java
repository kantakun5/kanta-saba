package dev.fugu.gacha;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict one-line RCON/console response contract (design contract 7.5): success lines match
 * {@code ^OK ...} and failure lines {@code ^ERR <code> <detail>}, after section-sign colour
 * codes are stripped by the caller.
 */
public final class GachaRconResponse {
    public static final String OK_PREFIX = "OK";
    public static final String ERR_PREFIX = "ERR";

    public static final String INVALID_SOURCE = "INVALID_SOURCE";
    public static final String NEGATIVE_COUNT = "NEGATIVE_COUNT";
    public static final String INVALID_COUNT = "INVALID_COUNT";
    public static final String UNKNOWN_PLAYER = "UNKNOWN_PLAYER";
    public static final String LEDGER_FROZEN = "LEDGER_FROZEN";
    public static final String PERMISSION_DENIED = "PERMISSION_DENIED";
    public static final String INVALID_STATE_OR_CAS = "INVALID_STATE_OR_CAS";
    public static final String CONTRADICTION_REQUIRES_AUDIT = "CONTRADICTION_REQUIRES_AUDIT";
    public static final String EMPTY_EVIDENCE = "EMPTY_EVIDENCE";

    /** Core error-code list fixed by design contract 7.5. */
    public static final Set<String> ERROR_CODES =
            Set.of(
                    INVALID_SOURCE,
                    NEGATIVE_COUNT,
                    INVALID_COUNT,
                    UNKNOWN_PLAYER,
                    LEDGER_FROZEN,
                    PERMISSION_DENIED,
                    INVALID_STATE_OR_CAS,
                    CONTRADICTION_REQUIRES_AUDIT,
                    EMPTY_EVIDENCE);

    private static final Pattern OK_PATTERN = Pattern.compile("^OK(?:\\s.*)?$");
    private static final Pattern ERR_PATTERN = Pattern.compile("^ERR\\s+(\\S+)(?:\\s.*)?$");

    private GachaRconResponse() {}

    public record Parsed(boolean ok, String code, String body) {}

    public static String ok(String body) {
        String cleaned = singleLine(body);
        return cleaned.isEmpty() ? OK_PREFIX : OK_PREFIX + " " + cleaned;
    }

    public static String err(String code, String detail) {
        if (code == null || !ERROR_CODES.contains(code)) {
            throw new IllegalArgumentException("unknown gacha RCON error code: " + code);
        }
        String cleaned = singleLine(detail);
        return cleaned.isEmpty() ? ERR_PREFIX + " " + code : ERR_PREFIX + " " + code + " " + cleaned;
    }

    public static boolean isOk(String line) {
        return line != null && OK_PATTERN.matcher(line.strip()).matches();
    }

    public static boolean isErr(String line) {
        return line != null && ERR_PATTERN.matcher(line.strip()).matches();
    }

    public static boolean isStrictOk(String line) {
        return isOk(line);
    }

    public static boolean isStrictErr(String line) {
        return isErr(line);
    }

    public static Parsed parse(String line) {
        if (line == null) {
            throw new IllegalArgumentException("empty RCON response");
        }
        String cleaned = line.strip();
        if (isOk(cleaned)) {
            String body = cleaned.length() <= 2 ? "" : cleaned.substring(2).strip();
            return new Parsed(true, "", body);
        }
        java.util.regex.Matcher m = ERR_PATTERN.matcher(cleaned);
        if (m.matches()) {
            String rest = cleaned.substring(3).strip();
            String code = m.group(1);
            String detail = rest.length() <= code.length() ? "" : rest.substring(code.length()).strip();
            return new Parsed(false, code, detail);
        }
        throw new IllegalArgumentException("not a strict gacha RCON response: " + line);
    }

    private static String singleLine(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("\\s+", " ").strip();
    }
}
