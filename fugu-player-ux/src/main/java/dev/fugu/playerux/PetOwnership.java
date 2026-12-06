package dev.fugu.playerux;

import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AnimalTamer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Tameable;
import org.bukkit.persistence.PersistentDataType;

/** Owner checks for tameable pets, trusted foxes, and PDC-contracted pets. */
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

    public static boolean isContractOwner(UUID contractOwnerId, UUID actorId) {
        return actorId != null && contractOwnerId != null && contractOwnerId.equals(actorId);
    }

    public static UUID resolveOwner(Entity entity, NamespacedKey petOwnerKey) {
        if (entity == null) {
            return null;
        }
        if (entity instanceof Tameable tameable) {
            return tameable.isTamed() ? tameable.getOwnerUniqueId() : null;
        }
        if (entity instanceof Fox fox) {
            UUID first = idOf(fox.getFirstTrustedPlayer());
            if (first != null) {
                return first;
            }
            return idOf(fox.getSecondTrustedPlayer());
        }
        if (petOwnerKey != null && PetSpecies.isContractPet(entity.getType())) {
            return readUuid(entity, petOwnerKey);
        }
        return null;
    }

    public static boolean isOwnedBy(Entity entity, UUID actorId, NamespacedKey petOwnerKey) {
        if (entity == null || actorId == null) {
            return false;
        }
        if (entity instanceof Tameable tameable) {
            return isTamedOwner(tameable.isTamed(), tameable.getOwnerUniqueId(), actorId);
        }
        if (entity instanceof Fox fox) {
            return isFoxOwner(
                    idOf(fox.getFirstTrustedPlayer()),
                    idOf(fox.getSecondTrustedPlayer()),
                    actorId);
        }
        if (petOwnerKey != null && PetSpecies.isContractPet(entity.getType())) {
            return isContractOwner(readUuid(entity, petOwnerKey), actorId);
        }
        return false;
    }

    public static boolean isOwnedByAnyone(Entity entity, NamespacedKey petOwnerKey) {
        return resolveOwner(entity, petOwnerKey) != null;
    }

    private static UUID readUuid(Entity entity, NamespacedKey key) {
        String raw = entity.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static UUID idOf(AnimalTamer tamer) {
        return tamer == null ? null : tamer.getUniqueId();
    }
}
