package dev.fugu.playerux.plaza;

import dev.fugu.api.plaza.AdventurePlazaConstants;
import org.bukkit.configuration.ConfigurationSection;

/**
 * B-304「冒険者広場」のランタイム設定（{@code config.yml} の {@code plaza:} セクション）。
 *
 * <p>既定は {@code enabled: false}（fail-closed）。{@code enabled=false} のときは
 * ワールド作成・ロード・所有記録を一切行わず、{@code /hub} は従来の {@code /menu}
 * へ委譲される（`PlazaCommand` 参照）。不正値は安全側へ丸める。
 */
public final class PlazaConfig {

    public static final boolean DEFAULT_ENABLED = false;
    public static final long DEFAULT_CAST_TICKS = 60L;
    public static final long DEFAULT_COOLDOWN_MS = 10_000L;
    public static final long MAX_CAST_TICKS = 1200L;

    private final boolean enabled;
    private final String worldName;
    private final long castTicks;
    private final long cooldownMs;
    private final boolean trialKitEnabled;
    private final boolean regenPracticeEnabled;

    public PlazaConfig(boolean enabled, String worldName, long castTicks, long cooldownMs,
            boolean trialKitEnabled, boolean regenPracticeEnabled) {
        this.enabled = enabled;
        this.worldName = sanitizeWorldName(worldName);
        this.castTicks = sanitizeCastTicks(castTicks);
        this.cooldownMs = Math.max(0L, cooldownMs);
        this.trialKitEnabled = trialKitEnabled;
        this.regenPracticeEnabled = regenPracticeEnabled;
    }

    /** {@code null}/欠落セクションは全て既定値（OFF）として解釈する。 */
    public static PlazaConfig from(ConfigurationSection section) {
        if (section == null) {
            return defaults();
        }
        return new PlazaConfig(
                section.getBoolean("enabled", DEFAULT_ENABLED),
                section.getString("world-name", AdventurePlazaConstants.DEFAULT_WORLD_NAME),
                section.getLong("cast-ticks", DEFAULT_CAST_TICKS),
                section.getLong("cooldown-ms", DEFAULT_COOLDOWN_MS),
                section.getBoolean("trial-kit.enabled", true),
                section.getBoolean("regen-practice.enabled", true));
    }

    public static PlazaConfig defaults() {
        return new PlazaConfig(DEFAULT_ENABLED, AdventurePlazaConstants.DEFAULT_WORLD_NAME,
                DEFAULT_CAST_TICKS, DEFAULT_COOLDOWN_MS, true, true);
    }

    public boolean enabled() {
        return enabled;
    }

    public String worldName() {
        return worldName;
    }

    public long castTicks() {
        return castTicks;
    }

    public long cooldownMs() {
        return cooldownMs;
    }

    public boolean trialKitEnabled() {
        return trialKitEnabled;
    }

    public boolean regenPracticeEnabled() {
        return regenPracticeEnabled;
    }

    static String sanitizeWorldName(String raw) {
        if (raw == null) {
            return AdventurePlazaConstants.DEFAULT_WORLD_NAME;
        }
        String name = raw.trim();
        if (name.isEmpty() || name.length() > 64 || name.contains("/") || name.contains("\\")
                || name.contains(":") || name.chars().anyMatch(Character::isWhitespace)) {
            return AdventurePlazaConstants.DEFAULT_WORLD_NAME;
        }
        return name;
    }

    static long sanitizeCastTicks(long raw) {
        if (raw <= 0L) {
            return DEFAULT_CAST_TICKS;
        }
        return Math.min(raw, MAX_CAST_TICKS);
    }
}
