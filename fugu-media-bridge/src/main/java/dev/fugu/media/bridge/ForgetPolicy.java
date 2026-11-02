package dev.fugu.media.bridge;

import java.util.UUID;

/** Pure ownership decision for {@code /media forget}. */
final class ForgetPolicy {
    enum Decision {
        ALLOW,
        UNKNOWN,
        NOT_OWNER
    }

    private ForgetPolicy() {}

    static Decision decide(boolean admin, UUID ownerId, UUID playerId) {
        if (admin) {
            return Decision.ALLOW;
        }
        if (ownerId == null) {
            return Decision.UNKNOWN;
        }
        return ownerId.equals(playerId) ? Decision.ALLOW : Decision.NOT_OWNER;
    }
}
