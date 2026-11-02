package dev.fugu.combat.core;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.bukkit.Material;

/** Combat jobs. Only HUNTER is implemented in P1. */
public enum CombatJob {
    HUNTER("hunter", "ハンター", Material.CROSSBOW, "クロスボウ／剣", true),
    FARMER("farmer", "農家", Material.WHEAT, "クワ／鎌", false),
    MINER("miner", "鉱夫", Material.IRON_PICKAXE, "ツルハシ／ハンマー", false);

    private final String id;
    private final String display;
    private final Material icon;
    private final String weapons;
    private final boolean implemented;

    CombatJob(String id, String display, Material icon, String weapons, boolean implemented) {
        this.id = id;
        this.display = display;
        this.icon = icon;
        this.weapons = weapons;
        this.implemented = implemented;
    }

    public String id() {
        return id;
    }

    public String display() {
        return display;
    }

    public Material icon() {
        return icon;
    }

    public String weapons() {
        return weapons;
    }

    public boolean implemented() {
        return implemented;
    }

    public static Optional<CombatJob> fromId(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        for (CombatJob job : values()) {
            if (job.id.equals(key) || job.name().equalsIgnoreCase(key)) {
                return Optional.of(job);
            }
        }
        return Optional.empty();
    }

    public static List<CombatJob> all() {
        return List.of(values());
    }
}
