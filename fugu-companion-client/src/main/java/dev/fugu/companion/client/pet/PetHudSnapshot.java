package dev.fugu.companion.client.pet;

import java.util.List;
import java.util.Objects;

/**
 * Immutable companion mini HUD snapshot pushed over {@code fugu:pet_hud_s2c} ({@code FPH1} v1),
 * capped at {@value #MAX_ENTRIES} active companions.
 */
public record PetHudSnapshot(boolean visible, List<HudPetEntry> entries) {

    public static final int MAX_ENTRIES = 3;
    public static final PetHudSnapshot EMPTY = new PetHudSnapshot(false, List.of());

    public PetHudSnapshot {
        entries =
                entries == null || entries.isEmpty()
                        ? List.of()
                        : entries.stream().filter(Objects::nonNull).limit(MAX_ENTRIES).toList();
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static double finiteNonNegative(double value) {
        return Double.isFinite(value) && value > 0.0 ? value : 0.0;
    }

    public record HudPetEntry(
            String id,
            String name,
            String species,
            String iconMaterial,
            int bondLevel,
            double hp,
            double maxHp,
            String status,
            String behavior) {

        public HudPetEntry {
            id = safe(id);
            name = safe(name);
            species = safe(species);
            iconMaterial = safe(iconMaterial);
            bondLevel = Math.max(0, bondLevel);
            hp = finiteNonNegative(hp);
            maxHp = finiteNonNegative(maxHp);
            status = PetSnapshot.normalizeStatus(status);
            behavior = PetSnapshot.normalizeBehavior(behavior);
        }
    }
}
