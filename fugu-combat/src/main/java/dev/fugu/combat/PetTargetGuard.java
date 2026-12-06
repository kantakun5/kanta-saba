package dev.fugu.combat;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fox;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Tameable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Identifies player-owned or trusted pets that must be protected from friendly-fire combat targeting. */
public final class PetTargetGuard {
    static final NamespacedKey PET_OWNER_KEY = NamespacedKey.fromString("fuguplayerux:pet_owner");

    private PetTargetGuard() {}

    public static boolean isProtectedPet(Entity entity) {
        if (entity == null) {
            return false;
        }
        if (entity instanceof Tameable tameable && tameable.isTamed()) {
            return true;
        }
        if (entity instanceof Fox fox
                && (fox.getFirstTrustedPlayer() != null || fox.getSecondTrustedPlayer() != null)) {
            return true;
        }
        if (entity instanceof LivingEntity living && PET_OWNER_KEY != null) {
            PersistentDataContainer pdc = living.getPersistentDataContainer();
            if (pdc != null) {
                String owner = pdc.get(PET_OWNER_KEY, PersistentDataType.STRING);
                if (owner != null && !owner.isBlank()) {
                    return true;
                }
            }
        }
        return false;
    }
}
