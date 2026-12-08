package dev.fugu.companion.client.jukebox;

import java.util.Locale;

/** Visual presets for the customizable Jukebox Now-Playing HUD bar. */
public enum JukeboxHudStyle {
    STONE_FULL("stone_full", "石造りフル", 198, 90, false),
    WOOD_JUKEBOX("wood_jukebox", "トウヒ木＆金縁", 198, 90, false),
    GLASS_MINIMAL("glass_minimal", "透過ミニマル", 196, 66, false),
    COMPACT_BAR("compact_bar", "コンパクト横長", 184, 34, true),
    SLIM_SEEK("slim_seek", "超スリムバー", 172, 24, true);

    private final String key;
    private final String displayName;
    private final int baseWidth;
    private final int baseHeight;
    private final boolean compactLayout;

    JukeboxHudStyle(
            String key,
            String displayName,
            int baseWidth,
            int baseHeight,
            boolean compactLayout) {
        this.key = key;
        this.displayName = displayName;
        this.baseWidth = baseWidth;
        this.baseHeight = baseHeight;
        this.compactLayout = compactLayout;
    }

    public String key() {
        return key;
    }

    public String displayName() {
        return displayName;
    }

    public int baseWidth() {
        return baseWidth;
    }

    public int baseHeight() {
        return baseHeight;
    }

    public boolean compactLayout() {
        return compactLayout;
    }

    public JukeboxHudStyle next() {
        JukeboxHudStyle[] all = values();
        return all[(ordinal() + 1) % all.length];
    }

    public static JukeboxHudStyle fromKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return STONE_FULL;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (JukeboxHudStyle style : values()) {
            if (style.key.equals(normalized) || style.name().toLowerCase(Locale.ROOT).equals(normalized)) {
                return style;
            }
        }
        return STONE_FULL;
    }
}
