package dev.fugu.api.tab;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure aggregator for provider slices.
 *
 * <p>This is the only place that decides how duplicate kinds combine. It has no Bukkit dependency,
 * so the safety rules can be unit tested:
 *
 * <ul>
 *   <li>A slice for another viewer/target pair is ignored, never merged.
 *   <li>{@link TabState#HIDDEN} wins over every other state, so a privacy opt-out cannot be
 *       overwritten by a second provider.
 *   <li>Other states use a fixed precedence: VISIBLE, NONE, UNKNOWN, UNAVAILABLE, UNSUPPORTED.
 *       Ties keep the first slice's value.
 *   <li>Missing required kinds become the caller's {@code missingState} (UNKNOWN, UNAVAILABLE, or
 *       UNSUPPORTED) and carry no value.
 * </ul>
 *
 * <p>The returned list is in {@link TabFieldKind} declaration order for a stable wire response.
 */
public final class TabDataMerger {
    private TabDataMerger() {}

    public static List<TabFieldValue> mergeFields(
            TabQuery query,
            List<TabDataSlice> slices,
            List<TabFieldKind> requiredKinds,
            TabState missingState,
            long builtAtEpochMs) {
        Objects.requireNonNull(query, "query");
        Objects.requireNonNull(missingState, "missingState");
        if (missingState != TabState.UNKNOWN
                && missingState != TabState.UNAVAILABLE
                && missingState != TabState.UNSUPPORTED) {
            throw new IllegalArgumentException(
                    "missingState must be UNKNOWN, UNAVAILABLE, or UNSUPPORTED");
        }
        if (builtAtEpochMs < 0) {
            throw new IllegalArgumentException("builtAtEpochMs must be >= 0");
        }

        EnumSet<TabFieldKind> required = EnumSet.noneOf(TabFieldKind.class);
        if (requiredKinds != null) {
            for (TabFieldKind kind : requiredKinds) {
                if (!required.add(Objects.requireNonNull(kind, "required kind"))) {
                    throw new IllegalArgumentException("duplicate required kind " + kind);
                }
            }
        }

        Map<TabFieldKind, TabFieldValue> chosen = new EnumMap<>(TabFieldKind.class);
        if (slices != null) {
            for (TabDataSlice slice : slices) {
                if (slice == null || !query.equals(slice.query())) {
                    continue;
                }
                for (TabFieldValue field : slice.fields()) {
                    TabFieldValue current = chosen.get(field.kind());
                    if (current == null || rank(field.state()) > rank(current.state())) {
                        chosen.put(field.kind(), field);
                    }
                }
            }
        }

        List<TabFieldValue> out = new ArrayList<>(TabFieldKind.values().length);
        for (TabFieldKind kind : TabFieldKind.values()) {
            TabFieldValue field = chosen.get(kind);
            if (field != null) {
                out.add(field);
            } else if (required.contains(kind)) {
                out.add(TabFieldValue.withoutValue(kind, missingState, builtAtEpochMs));
            }
        }
        return List.copyOf(out);
    }

    private static int rank(TabState state) {
        return switch (state) {
            case HIDDEN -> 5;
            case VISIBLE -> 4;
            case NONE -> 3;
            case UNKNOWN -> 2;
            case UNAVAILABLE -> 1;
            case UNSUPPORTED -> 0;
        };
    }
}
