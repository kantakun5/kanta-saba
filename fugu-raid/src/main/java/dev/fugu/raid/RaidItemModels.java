package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Single source of truth for Minecraft 26.2 {@code item_model} keys under the {@code fugu_raid}
 * resource pack namespace (25 appraised artifacts + 5 tactical utilities + 1 raid key = 31 models).
 *
 * <p>Sealed Skill Tomes are intentionally excluded from custom item models in B-198.
 */
public final class RaidItemModels {
    public static final String NAMESPACE = "fugu_raid";

    public static final NamespacedKey TACTICAL_MEDKIT = key("tactical_medkit");
    public static final NamespacedKey TACTICAL_EXTRACT_FLARE = key("tactical_extract_flare");
    public static final NamespacedKey TACTICAL_SMOKE_BOMB = key("tactical_smoke_bomb");
    public static final NamespacedKey TACTICAL_SONAR_COMPASS = key("tactical_sonar_compass");
    public static final NamespacedKey TACTICAL_REVIVE_SYRINGE = key("tactical_revive_syringe");
    public static final NamespacedKey RAID_KEY = key("raid_key");

    private static final List<NamespacedKey> ALL_KEYS = buildAllKeys();

    private RaidItemModels() {}

    private static NamespacedKey key(String path) {
        return new NamespacedKey(NAMESPACE, path);
    }

    private static List<NamespacedKey> buildAllKeys() {
        List<NamespacedKey> list = new ArrayList<>(31);
        for (RaidArtifactCatalog.ArtifactSpec spec : RaidArtifactCatalog.allSpecs()) {
            list.add(artifactModel(spec.id()));
        }
        list.add(TACTICAL_MEDKIT);
        list.add(TACTICAL_EXTRACT_FLARE);
        list.add(TACTICAL_SMOKE_BOMB);
        list.add(TACTICAL_SONAR_COMPASS);
        list.add(TACTICAL_REVIVE_SYRINGE);
        list.add(RAID_KEY);
        return List.copyOf(list);
    }

    public static NamespacedKey artifactModel(String artifactId) {
        if (artifactId == null || artifactId.isBlank()) {
            return null;
        }
        return key(artifactId.toLowerCase(Locale.ROOT));
    }

    public static NamespacedKey tacticalModel(String tacticalKind) {
        if (tacticalKind == null || tacticalKind.isBlank()) {
            return null;
        }
        return switch (tacticalKind.toLowerCase(Locale.ROOT)) {
            case RaidTacticalItems.KIND_MEDKIT -> TACTICAL_MEDKIT;
            case RaidTacticalItems.KIND_EXTRACT_FLARE -> TACTICAL_EXTRACT_FLARE;
            case RaidTacticalItems.KIND_SMOKE_BOMB -> TACTICAL_SMOKE_BOMB;
            case RaidTacticalItems.KIND_SONAR_COMPASS -> TACTICAL_SONAR_COMPASS;
            case RaidTacticalItems.KIND_REVIVE_SYRINGE -> TACTICAL_REVIVE_SYRINGE;
            default -> null;
        };
    }

    /** Returns all 31 custom item model keys in deterministic order. */
    public static List<NamespacedKey> allModelKeys() {
        return ALL_KEYS;
    }

    /** Safely assigns {@code item_model} on Paper 26.2 while staying resilient in mock runtimes. */
    public static void apply(ItemMeta meta, NamespacedKey modelKey) {
        if (meta == null || modelKey == null) {
            return;
        }
        try {
            meta.setItemModel(modelKey);
        } catch (Throwable ignored) {
            // Mock/legacy fallback
        }
    }
}
