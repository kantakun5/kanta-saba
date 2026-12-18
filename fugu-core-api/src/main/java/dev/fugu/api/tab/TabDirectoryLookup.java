package dev.fugu.api.tab;

import java.util.Objects;
import java.util.Optional;

/** Lookup by UUID. {@code OK} always has an entry; every other status has none. */
public record TabDirectoryLookup(TabDirectoryStatus status, Optional<TabDirectoryEntry> entry) {
    public TabDirectoryLookup {
        Objects.requireNonNull(status, "status");
        entry = entry == null ? Optional.empty() : entry;
        if ((status == TabDirectoryStatus.OK) != entry.isPresent()) {
            throw new IllegalArgumentException(
                    "OK requires an entry and non-OK must not carry one: " + status);
        }
    }

    public static TabDirectoryLookup ok(TabDirectoryEntry entry) {
        return new TabDirectoryLookup(TabDirectoryStatus.OK, Optional.of(entry));
    }

    public static TabDirectoryLookup notFound() {
        return new TabDirectoryLookup(TabDirectoryStatus.NOT_FOUND, Optional.empty());
    }

    public static TabDirectoryLookup unavailable() {
        return new TabDirectoryLookup(TabDirectoryStatus.UNAVAILABLE, Optional.empty());
    }
}
