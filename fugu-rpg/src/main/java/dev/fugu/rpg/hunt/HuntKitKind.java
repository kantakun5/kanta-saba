package dev.fugu.rpg.hunt;

import java.util.Locale;
import java.util.Optional;
import org.bukkit.configuration.file.FileConfiguration;

/** Which hunt boss to spawn. Nikillum stays available. */
public enum HuntKitKind {
    NIKILLUM("nikillum", "ニッキルム", "nikillum", 5.0),
    CHOGATH("chogath", "チョガス", "chogath", 2.2);

    private final String id;
    private final String displayName;
    private final String modelId;
    private final double bossScale;

    HuntKitKind(String id, String displayName, String modelId, double bossScale) {
        this.id = id;
        this.displayName = displayName;
        this.modelId = modelId;
        this.bossScale = bossScale;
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
