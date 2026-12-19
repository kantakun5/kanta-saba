package dev.fugu.chatai.data;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * One typed value in the player-data allow-list (additional-design section 2.1). Free-form
 * text is not a numeric/catalog value: {@link #catalogText(String)} accepts only catalog
 * display names (job/tier/title/material names already resolved by the readers) and L3
 * rejects anything that looks like free-form metadata.
 *
 * <p>A catalog candidate is rejected when it is blank, too long, contains control
 * characters, ASCII or full-width CJK sentence/markup punctuation (for example {@code 。} or
 * {@code 、}, which mark prose rather than a catalog name), a URL, a UUID-like or long-hex
 * token, or is a bare number. Numbers belong in {@link Kind#INTEGER} fields, never in
 * catalog text.
 *
 * <p>This gate is the second layer, not the source guarantee: short punctuation-free free
 * text can still pass it, so readers must feed only fixed catalog enumerations (job/tier/
 * template/title/material names resolved by the readers) into catalog fields.
 */
public record TypedValue(Kind kind, long numericValue, String textValue, boolean booleanValue) {

    public enum Kind {
        INTEGER,
        CATALOG_TEXT,
        BOOLEAN
    }

    private static final int MAX_CATALOG_LENGTH = 64;

    private static final Pattern UUID_LIKE =
            Pattern.compile(
                    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern LONG_HEX = Pattern.compile("[0-9a-fA-F]{32,}");
    private static final Pattern BARE_NUMBER = Pattern.compile("-?\\d+");

    /**
     * ASCII punctuation (plus the Bukkit color marker and full-width CJK sentence
     * punctuation) that never appears in a plain catalog name. Full-width {@code ！}/{@code ？}
     * are deliberately not listed: real catalog titles (for example Minecraft advancement
     * titles) can end with them, while {@code 。}/{@code 、} only occur in prose sentences.
     */
    private static final String REJECTED_CHARS = ".,;:!?\"'`~@#$%^&*+=|\\<>[]{}()§。、，．：；…";

    public TypedValue {
        kind = kind == null ? Kind.INTEGER : kind;
        textValue = textValue == null ? "" : textValue;
    }

    public static TypedValue ofInt(int value) {
        return new TypedValue(Kind.INTEGER, value, "", false);
    }

    public static TypedValue ofLong(long value) {
        return new TypedValue(Kind.INTEGER, value, "", false);
    }

    public static TypedValue ofBoolean(boolean value) {
        return new TypedValue(Kind.BOOLEAN, 0L, "", value);
    }

    /**
     * Catalog display text only; empty when the candidate is not a plain catalog name.
     * Surrounding whitespace is trimmed before validation, and the stored text is the
     * trimmed form.
     */
    public static Optional<TypedValue> catalogText(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_CATALOG_LENGTH) {
            return Optional.empty();
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return Optional.empty();
            }
            if (REJECTED_CHARS.indexOf(c) >= 0) {
                return Optional.empty();
            }
        }
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("://") || lower.contains("www.")) {
            return Optional.empty();
        }
        if (UUID_LIKE.matcher(trimmed).find() || LONG_HEX.matcher(trimmed).find()) {
            return Optional.empty();
        }
        if (BARE_NUMBER.matcher(trimmed).matches()) {
            return Optional.empty();
        }
        return Optional.of(new TypedValue(Kind.CATALOG_TEXT, 0L, trimmed, false));
    }
}
