package dev.fugu.api.tab;

import java.util.Objects;
import java.util.UUID;

/**
 * One TAB lookup. The viewer and the target are separate on purpose: row placeholders must answer
 * for the target, and a provider must never read the viewer's value for the target's row.
 */
public record TabQuery(UUID viewerId, UUID targetId) {
    public TabQuery {
        Objects.requireNonNull(viewerId, "viewerId");
        Objects.requireNonNull(targetId, "targetId");
    }

    public boolean isSelf() {
        return viewerId.equals(targetId);
    }
}
