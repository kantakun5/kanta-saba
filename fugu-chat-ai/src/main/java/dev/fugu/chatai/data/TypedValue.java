package dev.fugu.chatai.data;

import java.util.Optional;

/**
 * One typed value in the player-data allow-list (additional-design section 2.1). Free-form
 * text is not a numeric/catalog value: {@link #catalogText(String)} accepts only catalog
 * display names (job/tier/title/material names already resolved by the readers) and L3
 * rejects anything that looks like free-form metadata.
 */
public record TypedValue(Kind kind, long numericValue, String textValue, boolean booleanValue) {

    public enum Kind {
        INTEGER,
        CATALOG_TEXT,
        BOOLEAN
    }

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

    /** Catalog display text only; empty when the candidate is not a plain catalog name. */
    public static Optional<TypedValue> catalogText(String value) {
        throw new UnsupportedOperationException("L0 skeleton");
    }
}
