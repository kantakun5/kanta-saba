package dev.fugu.media.bridge;

import java.util.UUID;

/** Pure owner check for Gateway metadata. */
final class MediaOwnership {
    private MediaOwnership() {}

    static boolean owns(String metaSubject, UUID playerId) {
        if (metaSubject == null || playerId == null) {
            return false;
        }
        String owner = ImageIds.canonicalUuid(metaSubject);
        return owner != null && owner.equalsIgnoreCase(playerId.toString());
    }
}
