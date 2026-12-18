package dev.fugu.api.tab;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Immutable server-side summary for exactly one target player.
 *
 * <p>This is the post-masking model used by the detail response. It contains no viewer id, so a
 * viewer value cannot be sent on another player's row. A {@link TabState#HIDDEN} field carries no
 * payload. {@code lastSeenEpochMs} is 0 when unknown (for example while online).
 */
public record TabPlayerSummary(
        UUID playerId,
        String name,
        boolean online,
        long lastSeenEpochMs,
        List<TabFieldValue> fields,
        long builtAtEpochMs) {

    public TabPlayerSummary {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (lastSeenEpochMs < 0) {
            throw new IllegalArgumentException("lastSeenEpochMs must be >= 0");
        }
        if (builtAtEpochMs < 0) {
            throw new IllegalArgumentException("builtAtEpochMs must be >= 0");
        }
        fields = List.copyOf(fields);
        EnumSet<TabFieldKind> seen = EnumSet.noneOf(TabFieldKind.class);
        for (TabFieldValue field : fields) {
            if (!seen.add(field.kind())) {
                throw new IllegalArgumentException("duplicate kind " + field.kind());
            }
        }
    }

    public Optional<TabFieldValue> field(TabFieldKind kind) {
        for (TabFieldValue field : fields) {
            if (field.kind() == kind) {
                return Optional.of(field);
            }
        }
        return Optional.empty();
    }
}
