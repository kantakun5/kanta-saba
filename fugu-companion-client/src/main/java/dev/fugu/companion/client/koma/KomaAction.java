package dev.fugu.companion.client.koma;

import java.util.Locale;
import java.util.Set;

/**
 * Client-to-server action encoded onto {@code fugu:koma_c2s} ({@code FKA1} v1).
 */
public record KomaAction(String encounterId, String verb, String entryId) {
    public static final String VERB_SELECT = "SELECT";
    public static final String VERB_CANCEL = "CANCEL";
    public static final String VERB_CLASSIC = "CLASSIC";
    public static final String VERB_CLOSE = "CLOSE";

    public static final Set<String> VALID_VERBS =
            Set.of(VERB_SELECT, VERB_CANCEL, VERB_CLASSIC, VERB_CLOSE);

    public KomaAction {
        encounterId = encounterId == null ? "" : encounterId.trim();
        verb = verb == null ? "" : verb.trim().toUpperCase(Locale.ROOT);
        entryId = entryId == null ? "" : entryId.trim();
    }

    public boolean isValid() {
        if (!VALID_VERBS.contains(verb)) {
            return false;
        }
        if (VERB_SELECT.equals(verb)) {
            return !entryId.isBlank();
        }
        return entryId.isEmpty();
    }

    public static KomaAction select(String encounterId, String entryId) {
        return new KomaAction(encounterId, VERB_SELECT, entryId);
    }

    public static KomaAction cancel(String encounterId) {
        return new KomaAction(encounterId, VERB_CANCEL, "");
    }

    public static KomaAction classic(String encounterId) {
        return new KomaAction(encounterId, VERB_CLASSIC, "");
    }

    public static KomaAction close(String encounterId) {
        return new KomaAction(encounterId, VERB_CLOSE, "");
    }
}
