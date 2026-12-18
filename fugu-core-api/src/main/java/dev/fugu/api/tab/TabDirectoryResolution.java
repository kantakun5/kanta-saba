package dev.fugu.api.tab;

import java.util.List;
import java.util.Objects;

/**
 * Result of resolving a name or UUID.
 *
 * <p>{@code OK} has exactly one candidate. {@code AMBIGUOUS} has two or more and must never be
 * reduced to one by the caller. {@code NOT_FOUND} and {@code UNAVAILABLE} have no candidates.
 */
public record TabDirectoryResolution(
        TabDirectoryStatus status, List<TabDirectoryEntry> candidates) {
    public TabDirectoryResolution {
        Objects.requireNonNull(status, "status");
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        switch (status) {
            case OK -> {
                if (candidates.size() != 1) {
                    throw new IllegalArgumentException("OK needs exactly one candidate");
                }
            }
            case AMBIGUOUS -> {
                if (candidates.size() < 2) {
                    throw new IllegalArgumentException("AMBIGUOUS needs at least two candidates");
                }
            }
            case NOT_FOUND, UNAVAILABLE -> {
                if (!candidates.isEmpty()) {
                    throw new IllegalArgumentException(status + " must not carry candidates");
                }
            }
        }
    }

    public static TabDirectoryResolution ok(TabDirectoryEntry entry) {
        return new TabDirectoryResolution(TabDirectoryStatus.OK, List.of(entry));
    }

    public static TabDirectoryResolution ambiguous(List<TabDirectoryEntry> candidates) {
        return new TabDirectoryResolution(TabDirectoryStatus.AMBIGUOUS, candidates);
    }

    public static TabDirectoryResolution notFound() {
        return new TabDirectoryResolution(TabDirectoryStatus.NOT_FOUND, List.of());
    }

    public static TabDirectoryResolution unavailable() {
        return new TabDirectoryResolution(TabDirectoryStatus.UNAVAILABLE, List.of());
    }
}
