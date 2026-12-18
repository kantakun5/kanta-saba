package dev.fugu.companion.client.tab;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Client-side view of one masked target from the server-authoritative TAB detail (B-134 {@code
 * TabWireFormat}). It never carries a raw line, a viewer id, or a value for a non-visible state.
 */
public record TabDetail(
        UUID playerId,
        String name,
        boolean online,
        long lastSeenEpochMs,
        long builtAtEpochMs,
        List<Field> fields) {

    public TabDetail {
        fields = List.copyOf(fields);
    }

    /**
     * One wire field. {@code text}/{@code number} are non-null only for {@code VISIBLE}; the parser
     * rejects a HIDDEN value, so a masked value cannot exist on the client at all.
     */
    public record Field(String kind, String state, String text, Long number) {
        public boolean visible() {
            return "VISIBLE".equals(state);
        }

        public boolean hidden() {
            return "HIDDEN".equals(state);
        }
    }

    public Optional<Field> field(String kind) {
        for (Field field : fields) {
            if (field.kind().equals(kind)) {
                return Optional.of(field);
            }
        }
        return Optional.empty();
    }

    /** The server re-checks; this is only the UX pre-check for the trade button. */
    public boolean tradeEligible(UUID viewerId) {
        return online && viewerId != null && !playerId.equals(viewerId);
    }

    /** Counts only, so a hidden value cannot ride along in a log line. */
    public String describe() {
        return "detail(" + playerId + ", online=" + online + ", fields=" + fields.size() + ")";
    }

    @Override
    public String toString() {
        return describe();
    }
}
