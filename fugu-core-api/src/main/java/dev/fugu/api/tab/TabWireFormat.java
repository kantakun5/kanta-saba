package dev.fugu.api.tab;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Builds the one-line B-135 response for a single target.
 *
 * <p>Shape: {@code FGT1|detail|<nonce>|<uuid>|<json>}. The JSON payload contains only the masked
 * {@link TabPlayerSummary} fields. Values are sanitized before they are written, so a provider
 * value cannot add a {@code |} separator, a newline, a {@code %} placeholder marker, or a control
 * character. No {@code String.format} or other format parser is used.
 *
 * <p>The nonce is client supplied and is therefore validated strictly instead of being escaped.
 * Invalid nonces are rejected so a response cannot be redirected or split.
 */
public final class TabWireFormat {
    public static final String PREFIX = "FGT1";
    public static final String DETAIL = "detail";
    public static final String TRADE = "trade";
    public static final String PAY = "pay";
    public static final String ERROR = "error";
    public static final int MAX_FIELD_TEXT = 96;
    public static final int MAX_RESULT_TEXT = 40;

    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{1,32}");
    private static final Pattern RESULT = Pattern.compile("[A-Za-z0-9_-]{1,40}");

    private TabWireFormat() {}

    public static String encodeDetail(
            String nonce, TabPlayerSummary summary, List<TabFieldKind> kinds) {
        Objects.requireNonNull(summary, "summary");
        String safeNonce = requireNonce(nonce);
        EnumSet<TabFieldKind> ordered = EnumSet.noneOf(TabFieldKind.class);
        if (kinds != null) {
            for (TabFieldKind kind : kinds) {
                if (!ordered.add(Objects.requireNonNull(kind, "kind"))) {
                    throw new IllegalArgumentException("duplicate kind " + kind);
                }
            }
        }

        StringBuilder sb = new StringBuilder(384);
        sb.append(PREFIX).append('|').append(DETAIL).append('|').append(safeNonce).append('|');
        sb.append(summary.playerId()).append('|');
        sb.append("{\"name\":\"").append(json(sanitizeFieldText(summary.name()))).append('"');
        sb.append(",\"online\":").append(summary.online() ? 1 : 0);
        sb.append(",\"lastSeen\":").append(summary.lastSeenEpochMs());
        sb.append(",\"at\":").append(summary.builtAtEpochMs());
        sb.append(",\"fields\":[");
        boolean first = true;
        for (TabFieldKind kind : ordered) {
            TabFieldValue field =
                    summary.field(kind)
                            .orElseGet(
                                    () ->
                                            TabFieldValue.unknown(
                                                    kind, summary.builtAtEpochMs()));
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"k\":\"").append(kind.name()).append("\",\"s\":\"");
            sb.append(field.state().name()).append('"');
            if (field.state() == TabState.VISIBLE) {
                if (field.textValue() != null) {
                    sb.append(",\"t\":\"")
                            .append(json(sanitizeFieldText(field.textValue())))
                            .append('"');
                } else {
                    sb.append(",\"n\":").append(field.numberValue());
                }
            }
            sb.append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    /** One safe {@code FGT1|error|<nonce>|<code>|<message>} line for a failed lookup. */
    public static String encodeError(String nonce, String code, String message) {
        return encodeResult(ERROR, nonce, code, message);
    }

    /** One safe {@code FGT1|trade|<nonce>|<result>|<message>} line for the trade bridge. */
    public static String encodeTrade(String nonce, String result, String message) {
        return encodeResult(TRADE, nonce, result, message);
    }

    /** One safe {@code FGT1|pay|<nonce>|<result>|<message>} line for the pay bridge. */
    public static String encodePay(String nonce, String result, String message) {
        return encodeResult(PAY, nonce, result, message);
    }

    private static String encodeResult(String kind, String nonce, String result, String message) {
        String safeNonce = requireNonce(nonce);
        if (result == null || !RESULT.matcher(result).matches()) {
            throw new IllegalArgumentException("result must be 1-40 chars of [A-Za-z0-9_-]");
        }
        String safeMessage = sanitizeFieldText(message);
        StringBuilder sb = new StringBuilder(96);
        sb.append(PREFIX).append('|').append(kind).append('|').append(safeNonce).append('|');
        sb.append(result).append('|').append(safeMessage);
        return sb.toString();
    }

    /** True for a nonce that can be echoed in a response. */
    public static boolean isValidNonce(String nonce) {
        return nonce != null && NONCE.matcher(nonce).matches();
    }

    /**
     * Makes a provider value safe for one FGT1 segment. {@code |} becomes {@code /}, {@code %}
     * becomes the full-width {@code ％}, and line breaks or control characters become spaces. The
     * result is capped at {@link #MAX_FIELD_TEXT} code points.
     */
    public static String sanitizeFieldText(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(Math.min(raw.length(), MAX_FIELD_TEXT));
        int written = 0;
        for (int i = 0; i < raw.length() && written < MAX_FIELD_TEXT; ) {
            int codePoint = raw.codePointAt(i);
            i += Character.charCount(codePoint);
            written++;
            if (codePoint == '|') {
                out.append('/');
            } else if (codePoint == '%') {
                out.append('％');
            } else if (codePoint == '\n' || codePoint == '\r' || codePoint == '\t') {
                out.append(' ');
            } else if (Character.isISOControl(codePoint)
                    || codePoint == 0xA7
                    || codePoint == 0x2028
                    || codePoint == 0x2029) {
                out.append(' ');
            } else {
                out.appendCodePoint(codePoint);
            }
        }
        return out.toString().strip();
    }

    private static String requireNonce(String nonce) {
        if (!isValidNonce(nonce)) {
            throw new IllegalArgumentException("nonce must be 1-32 chars of [A-Za-z0-9_-]");
        }
        return nonce;
    }

    private static String json(String sanitized) {
        StringBuilder out = new StringBuilder(sanitized.length() + 8);
        for (int i = 0; i < sanitized.length(); i++) {
            char c = sanitized.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
