package dev.fugu.playerux;

import java.util.UUID;

/** Owner checks for tameable pets and trusted foxes. Gear stays on the pet when the owner changes. */
public final class PetOwnership {
    private PetOwnership() {}

    public static boolean isTamedOwner(boolean tamed, UUID ownerId, UUID actorId) {
        return actorId != null && tamed && ownerId != null && ownerId.equals(actorId);
    }

    public static boolean isFoxOwner(UUID firstTrusted, UUID secondTrusted, UUID actorId) {
        if (actorId == null) {
            return false;
        }
        return actorId.equals(firstTrusted) || actorId.equals(secondTrusted);
    }
}
