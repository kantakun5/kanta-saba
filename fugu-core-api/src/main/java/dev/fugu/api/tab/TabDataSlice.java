package dev.fugu.api.tab;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One provider's immutable answer for a single {@link TabQuery}.
 *
 * <p>The query is kept with the slice so the aggregator can reject a slice that belongs to a
 * different viewer/target pair. Duplicate kinds are rejected to avoid ambiguous merges.
 */
public record TabDataSlice(
        TabQuery query, String providerId, List<TabFieldValue> fields, long builtAtEpochMs) {

    public TabDataSlice {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(providerId, "providerId");
        if (providerId.isBlank()) {
            throw new IllegalArgumentException("providerId must not be blank");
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
