package dev.fugu.rpg.hunt;

import java.util.Locale;
import java.util.Optional;
import org.bukkit.configuration.file.FileConfiguration;

/** Which hunt boss to spawn. Nikillum stays available. */
public enum HuntKitKind {
    NIKILLUM("nikillum", "ニッキルム", "nikillum", 5.0, "nikillum 4技。横に歩く。職が正解"),
    CHOGATH("chogath", "チョガス", "chogath", 2.2, "chogath 4技。地割れ・棘。横に歩く。職スキルが正解");

    private final String id;
    private final String displayName;
    private final String modelId;
    private final double bossScale;
    private final String hint;

    HuntKitKind(
            String id, String displayName, String modelId, double bossScale, String hint) {
        this.id = id;
        this.displayName = displayName;
        this.modelId = modelId;
        this.bossScale = bossScale;
        this.hint = hint;
    }

    public String id() {
        return id;
    }

    public String displayName() {
        return displayName;
    }

    public String modelId() {
        return modelId;
    }

    public double bossScale() {
        return bossScale;
    }

    /** Per-kit scale from config, falling back to the built-in value. */
    public double bossScale(FileConfiguration config) {
        if (config == null) {
            return bossScale;
        }
        double configured =
                this == CHOGATH
                        ? config.getDouble("hunt.chogath-scale", bossScale)
                        : config.getDouble("hunt.boss-scale", bossScale);
        return Double.isFinite(configured) && configured > 0.0d ? configured : bossScale;
    }

    public String hint() {
        return hint;
    }

    public boolean hasDefeatClip() {
        return this == CHOGATH;
    }

    public long defeatTicks() {
        return 70L;
    }

    public static HuntKitKind fromConfig(FileConfiguration config) {
        if (config == null) {
            return NIKILLUM;
        }
        return parse(config.getString("hunt.kit", "nikillum")).orElse(NIKILLUM);
    }

    public static Optional<HuntKitKind> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String key = raw.trim().toLowerCase(Locale.ROOT);
        for (HuntKitKind kind : values()) {
            if (kind.id.equals(key) || kind.displayName.equals(raw.trim())) {
                return Optional.of(kind);
            }
        }
        if ("cho".equals(key) || "chogath".equals(key) || "チョガス".equals(raw.trim())) {
            return Optional.of(CHOGATH);
        }
        return Optional.empty();
    }
}
