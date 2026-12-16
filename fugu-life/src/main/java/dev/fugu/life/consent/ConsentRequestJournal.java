package dev.fugu.life.consent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * In-memory request journal for consent responses and casts. Keys are namespaced by
 * request kind ({@code consent_response} / {@code consent_cast}) exactly like the
 * persisted journal, and values pin the single canonical fingerprint (spec 3.6.5
 * evaluation step 0). Envelope fields never participate in fingerprints.
 */
public final class ConsentRequestJournal {

    public record JournalEntry(String fingerprintSha256, String outcome, String reasonCode) {
        public JournalEntry {
            Objects.requireNonNull(fingerprintSha256, "fingerprintSha256");
            Objects.requireNonNull(outcome, "outcome");
            Objects.requireNonNull(reasonCode, "reasonCode");
        }
    }

    private record JournalKey(String kind, UUID callerUuid, String prefixedRequestId) {
    }

    private final Map<JournalKey, JournalEntry> entries = new LinkedHashMap<>();

    public Optional<JournalEntry> find(String kind, UUID callerUuid, String requestId) {
        return Optional.ofNullable(entries.get(new JournalKey(kind, callerUuid, "c2s:" + requestId)));
    }

    public void record(String kind, UUID callerUuid, String requestId, JournalEntry entry) {
        Objects.requireNonNull(entry, "entry");
        entries.putIfAbsent(new JournalKey(kind, callerUuid, "c2s:" + requestId), entry);
    }

    public int size() {
        return entries.size();
    }
}
