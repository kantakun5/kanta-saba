package dev.fugu.raid;

import dev.fugu.api.combat.BossStanceRules;
import dev.fugu.api.combat.BossStanceTuning;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/** Typed view of FuguRaid config with P3 normalization rules. */
public final class RaidConfig {
    public static final int P3_INTERIOR_HEIGHT = 4;
    public static final double MIN_LOOT_ROLLS_MULTIPLIER = RaidTreasureGenerator.MIN_ROLLS_MULTIPLIER;
    public static final double MAX_LOOT_ROLLS_MULTIPLIER = RaidTreasureGenerator.MAX_ROLLS_MULTIPLIER;
    public static final int DEFAULT_MAX_MOBS_PER_FLOOR = 12;
    public static final int MAX_MOBS_PER_FLOOR_CAP = 32;

    /**
     * B-230 canonical currency unit for all NEW raid transactions: scale 2, i.e. 100 minor
     * units per coin. This matches {@code RaidArtifactCatalog.MINOR_PER_COIN} and the Core
     * economy scale. Existing unresolved transactions keep their own stored unit/scale and
     * must not be reconverted through these getters.
     */
    public static final int CANONICAL_ENTRY_CURRENCY_SCALE = 2;

    public static final long CANONICAL_MINOR_PER_COIN = 100L;

    private final JavaPlugin plugin;

    private volatile boolean currencyScaleWarningLogged;

    public RaidConfig(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    private FileConfiguration config() {
        return plugin.getConfig();
    }

    public boolean enabled() {
        return config().getBoolean("enabled", true);
    }

    public String worldName() {
        String value = config().getString("raid.world", "fugu_raid");
        return value == null || value.isBlank() ? "fugu_raid" : value;
    }

    public int moduleSize() {
        return clampSize(config().getInt("raid.module.size", 16));
    }

    public int minRoomSize() {
        if (!config().isSet("raid.module.min-size")
                && !config().isSet("raid.module.max-size")) {
            return moduleSize();
        }
        return clampSize(config().getInt("raid.module.min-size", RaidRoomSize.MIN_SIZE));
    }

    public int maxRoomSize() {
        if (!config().isSet("raid.module.min-size")
                && !config().isSet("raid.module.max-size")) {
            return moduleSize();
        }
        int min = minRoomSize();
        int max = clampSize(config().getInt("raid.module.max-size", RaidRoomSize.MAX_SIZE));
        return Math.max(min, max);
    }

    private static int clampSize(int value) {
        return Math.max(RaidRoomSize.MIN_SIZE, Math.min(RaidRoomSize.MAX_SIZE, value));
    }

    public int layoutWidth() {
        return Math.max(2, Math.min(8, config().getInt("raid.layout.width", 3)));
    }

    public int layoutDepth() {
        return Math.max(2, Math.min(8, config().getInt("raid.layout.depth", 4)));
    }

    /**
     * Legacy accessor for {@code raid.layout.floors} (B-230 patrol P2: dead setting). Floor
     * count is tier-driven ({@code RaidTier.floors()}; tier-unspecified test builds resolve
     * to TIER_1), and the shipped {@code config.yml} no longer carries this key. Retained
     * only for API compatibility; new code must not use it to size a build.
     *
     * @deprecated dead setting; use {@code RaidTier.floors()}
     */
    @Deprecated(forRemoval = false)
    public int layoutFloors() {
        return Math.max(2, Math.min(4, config().getInt("raid.layout.floors", 3)));
    }

    public int floorSeparationX() {
        int minSep = Math.max(128, layoutWidth() * maxRoomSize() + 32);
        return Math.max(
                minSep, Math.min(1024, config().getInt("raid.layout.floor-separation-x", 256)));
    }

    public int bottomFloorY() {
        return Math.max(-60, Math.min(300, config().getInt("raid.module.bottom-floor-y", 63)));
    }

    /**
     * Legacy/unused (B-230): floors are separated along X and share {@link #bottomFloorY()},
     * so {@code raid.module.top-floor-y} has no effect. Retained only for API compatibility;
     * do not wire new code to it. The shipped {@code config.yml} key should be removed by the
     * plugin wiring lane.
     *
     * @deprecated unused; all floors share {@link #bottomFloorY()}
     */
    @Deprecated(forRemoval = false)
    public int topFloorY() {
        return Math.max(bottomFloorY() + 8, config().getInt("raid.module.top-floor-y", 79));
    }

    /**
     * Always {@link RaidRoomHeight#MAX_INTERIOR_HEIGHT} (B-230): {@code
     * raid.module.interior-height} is ignored because interior height is per-room-type
     * (see {@code RaidRoomHeight.interiorHeightForCell}). The shipped {@code config.yml} key
     * should be removed by the plugin wiring lane.
     */
    public int interiorHeight() {
        return RaidRoomHeight.MAX_INTERIOR_HEIGHT;
    }

    public long elevatorCooldownMillis() {
        return Math.max(0L, config().getLong("raid.elevator.cooldown-ms", 1_000L));
    }

    public int workerThreads() {
        int configured = config().getInt("raid.generation.worker-threads", 0);
        if (configured <= 0) {
            int auto = Runtime.getRuntime().availableProcessors() - 1;
            return Math.max(1, Math.min(4, auto));
        }
        return Math.max(1, Math.min(8, configured));
    }

    public double batchBudgetMillis() {
        double configured = config().getDouble("raid.generation.batch-budget-ms", 3.0);
        if (Double.isNaN(configured) || Double.isInfinite(configured)) {
            return 3.0;
        }
        return Math.max(0.5, Math.min(20.0, configured));
    }

    public int maxBlocksPerTick() {
        int configured = config().getInt("raid.generation.max-blocks-per-tick", 4096);
        return Math.max(64, Math.min(65_536, configured));
    }

    /**
     * Legacy accessor for {@code raid.run.duration-seconds} (B-230 patrol P2: dead setting).
     * Run duration is tier-driven ({@code RaidTier.durationSeconds()}), and the shipped
     * {@code config.yml} no longer carries this key. Retained only for API compatibility;
     * new code must not use it to time a run.
     *
     * @deprecated dead setting; use {@code RaidTier.durationSeconds()}
     */
    @Deprecated(forRemoval = false)
    public int runDurationSeconds() {
        int configured = config().getInt("raid.run.duration-seconds", 1200);
        return Math.max(30, Math.min(7200, configured));
    }

    /**
     * Legacy accessor for {@code raid.run.extract-seconds} (B-230: dead setting). The shipped
     * config always sets {@code primary-extract-seconds}, so this value never drove the
     * primary extraction timer. Retained only for API compatibility; new code must use
     * {@link #primaryExtractSeconds()}.
     *
     * @deprecated dead setting; use {@link #primaryExtractSeconds()}
     */
    @Deprecated(forRemoval = false)
    public int extractSeconds() {
        int configured = config().getInt("raid.run.extract-seconds", 5);
        return Math.max(1, Math.min(60, configured));
    }

    /**
     * Primary extraction seconds (default 15). B-230: the legacy {@code
     * raid.run.extract-seconds} fallback is removed — when {@code primary-extract-seconds}
     * is unset the default 15 applies regardless of the dead legacy key, so the shipped
     * config (which sets both) behaves exactly as before.
     */
    public int primaryExtractSeconds() {
        if (config().isSet("raid.run.primary-extract-seconds")) {
            int configured = config().getInt("raid.run.primary-extract-seconds", 15);
            return Math.max(1, Math.min(60, configured));
        }
        return 15;
    }

    public int secondaryExtractSeconds() {
        int configured = config().getInt("raid.run.secondary-extract-seconds", 8);
        return Math.max(1, Math.min(60, configured));
    }

    public double primaryDefenseRadius() {
        return Math.max(4.0, extractRadius());
    }

    public double extractRadius() {
        double configured = config().getDouble("raid.run.extract-radius", 3.0);
        if (Double.isNaN(configured) || Double.isInfinite(configured)) {
            return 3.0;
        }
        return Math.max(1.0, Math.min(10.0, configured));
    }

    public double timeoutKeepRatio() {
        double configured = config().getDouble("raid.run.timeout-keep-ratio", 0.5);
        if (Double.isNaN(configured) || Double.isInfinite(configured)) {
            return 0.5;
        }
        return Math.max(0.0, Math.min(1.0, configured));
    }

    public boolean secondaryExtractEnabled() {
        return config().getBoolean("raid.run.secondary-extract", true);
    }

    public boolean blockCommandsForOp() {
        return config().getBoolean("raid.run.block-commands-for-op", true);
    }

    public Set<String> allowedCommands() {
        List<String> configured = config().getStringList("raid.run.allowed-commands");
        if (configured == null || configured.isEmpty()) {
            return RaidCommandGuard.DEFAULT_ALLOWED_ROOTS;
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String entry : configured) {
            if (entry == null) {
                continue;
            }
            String clean = entry.trim().toLowerCase(Locale.ROOT);
            while (clean.startsWith("/")) {
                clean = clean.substring(1).trim();
            }
            int colon = clean.indexOf(':');
            if (colon >= 0) {
                clean = colon + 1 < clean.length() ? clean.substring(colon + 1) : "";
            }
            if (!clean.isEmpty()) {
                normalized.add(clean);
            }
        }
        return normalized.isEmpty() ? RaidCommandGuard.DEFAULT_ALLOWED_ROOTS : Set.copyOf(normalized);
    }

    public boolean customTreasureEnabled() {
        return config().getBoolean("raid.loot.custom-treasure", true);
    }

    public double lootRollsMultiplier() {
        double configured = config().getDouble("raid.loot.rolls-multiplier", 1.0);
        if (Double.isNaN(configured) || Double.isInfinite(configured)) {
            return 1.0;
        }
        return RaidTreasureGenerator.clampRollsMultiplier(configured);
    }

    public boolean mobsEnabled() {
        return config().getBoolean("raid.mobs.enabled", true);
    }

    public boolean mobsSpawnInTest() {
        return config().getBoolean("raid.mobs.spawn-in-test", false);
    }

    public int maxMobsPerFloor() {
        int configured = config().getInt("raid.mobs.max-per-floor", DEFAULT_MAX_MOBS_PER_FLOOR);
        return Math.max(0, Math.min(MAX_MOBS_PER_FLOOR_CAP, configured));
    }

    public boolean entryChargeEnabled() {
        return config().getBoolean("raid.entry.charge-enabled", true);
    }

    public boolean entryCooldownEnabled() {
        return config().getBoolean("raid.entry.cooldown-enabled", true);
    }

    public String entryCurrencyId() {
        String raw = config().getString("raid.entry.currency-id", "fugu_coin");
        return raw == null || raw.isBlank() ? "fugu_coin" : raw.trim();
    }

    /**
     * Raw {@code raid.entry.currency-scale} value clamped to {@code 0..6} (B-230 diagnostics
     * and Core comparison only). New raid transactions must not convert with a non-canonical
     * value; use {@link #canStartNewCurrencyTransaction(Integer)} to gate them.
     */
    public int configuredEntryCurrencyScale() {
        int scale = config().getInt("raid.entry.currency-scale", CANONICAL_ENTRY_CURRENCY_SCALE);
        return Math.max(0, Math.min(6, scale));
    }

    /** Whether the raid-side configured scale is the canonical 2 (B-230). */
    public boolean isEntryCurrencyScaleCanonicalConfigured() {
        return configuredEntryCurrencyScale() == CANONICAL_ENTRY_CURRENCY_SCALE;
    }

    /**
     * Canonical entry currency scale for NEW transactions (B-230): always
     * {@link #CANONICAL_ENTRY_CURRENCY_SCALE}. A non-canonical configured value is normalized
     * here (with a one-time warning) instead of silently rescaling amounts; callers starting
     * new transactions must additionally pass {@link #canStartNewCurrencyTransaction(Integer)}.
     * Legacy replay of already-recorded operations must use their stored scale (see
     * {@link #minorPerCoinForScale(int)}), never this normalized value.
     */
    public int entryCurrencyScale() {
        if (!isEntryCurrencyScaleCanonicalConfigured()) {
            warnCurrencyScaleMismatchOnce();
        }
        return CANONICAL_ENTRY_CURRENCY_SCALE;
    }

    /**
     * Canonical minor units per coin for NEW transactions (B-230): always
     * {@link #CANONICAL_MINOR_PER_COIN} (100), matching {@code RaidArtifactCatalog}.
     */
    public long minorPerCoin() {
        entryCurrencyScale();
        return CANONICAL_MINOR_PER_COIN;
    }

    /** Minor-per-coin for an explicit scale (legacy replay/diagnostics only). */
    public static long minorPerCoinForScale(int scale) {
        int clamped = Math.max(0, Math.min(6, scale));
        long mult = 1L;
        for (int i = 0; i < clamped; i++) {
            mult *= 10L;
        }
        return mult;
    }

    /** Whether {@code scale} is the canonical scale 2; {@code null} (unknown) is not canonical. */
    public static boolean isCanonicalCurrencyScale(Integer scale) {
        return scale != null && scale == CANONICAL_ENTRY_CURRENCY_SCALE;
    }

    /**
     * B-230 gate for starting a NEW raid currency transaction (entry charge, refund of a new
     * charge, artifact exchange): the raid-side configured scale must be canonical 2 AND the
     * Core effective scale (as verified by the caller against Core, e.g. FuguCore config/API)
     * must be canonical 2. {@code null} means the Core effective unit could not be verified,
     * so the new transaction must be stopped. This never applies to replaying an
     * already-recorded unresolved operation, which keeps its stored amount/unit/operation id.
     */
    public boolean canStartNewCurrencyTransaction(Integer coreEffectiveScale) {
        return isEntryCurrencyScaleCanonicalConfigured()
                && isCanonicalCurrencyScale(coreEffectiveScale);
    }

    private void warnCurrencyScaleMismatchOnce() {
        if (currencyScaleWarningLogged) {
            return;
        }
        currencyScaleWarningLogged = true;
        if (plugin != null && plugin.getLogger() != null) {
            plugin.getLogger()
                    .warning(
                            "[FuguRaid] raid.entry.currency-scale="
                                    + configuredEntryCurrencyScale()
                                    + " is not canonical scale 2. New raid transactions use"
                                    + " canonical 100 minor/coin and must be gated via"
                                    + " canStartNewCurrencyTransaction(coreScale); legacy"
                                    + " unresolved operations keep their stored unit.");
        }
    }

    public int bossTelegraphTier1Ticks() {
        return readBossTelegraphTicks("tier1-ticks", RaidBossTelegraphMath.DEFAULT_TIER_1_TICKS);
    }

    public int bossTelegraphTier2Ticks() {
        return readBossTelegraphTicks("tier2-ticks", RaidBossTelegraphMath.DEFAULT_TIER_2_TICKS);
    }

    public int bossTelegraphTier3Ticks() {
        return readBossTelegraphTicks("tier3-ticks", RaidBossTelegraphMath.DEFAULT_TIER_3_TICKS);
    }

    public int bossTelegraphTier4Ticks() {
        return readBossTelegraphTicks("tier4-ticks", RaidBossTelegraphMath.DEFAULT_TIER_4_TICKS);
    }

    public int bossTelegraphTier4FastTicks() {
        return readBossTelegraphTicks(
                "tier4-fast-ticks", RaidBossTelegraphMath.DEFAULT_TIER_4_FAST_TICKS);
    }

    public int bossTelegraphWindupTicks(RaidTier tier, boolean fastSkill) {
        RaidTier effective = tier != null ? tier : RaidTier.TIER_1;
        return switch (effective) {
            case TIER_1 -> bossTelegraphTier1Ticks();
            case TIER_2 -> bossTelegraphTier2Ticks();
            case TIER_3 -> bossTelegraphTier3Ticks();
            case TIER_4 -> fastSkill ? bossTelegraphTier4FastTicks() : bossTelegraphTier4Ticks();
        };
    }

    /**
     * B-275 共通体勢ゲージのチューニング（{@code raid.stance.*}）。
     *
     * <p>未設定時は {@link BossStanceRules} の既定値、範囲外・非有限値は
     * {@link BossStanceTuning} 側で既定へクランプされる。ミリ秒系は {@code getDouble}
     * で読み long へ変換する（小数部は切り捨て）。</p>
     */
    public BossStanceTuning stanceTuning() {
        FileConfiguration cfg = config();
        if (cfg == null) {
            return BossStanceTuning.defaults();
        }
        double gainNormal = cfg.getDouble("raid.stance.gain-normal", BossStanceRules.GAIN_NORMAL);
        double gainWeak = cfg.getDouble("raid.stance.gain-weak", BossStanceRules.GAIN_WEAK);
        double gainJustDodge =
                cfg.getDouble("raid.stance.gain-just-dodge", BossStanceRules.GAIN_JUST_DODGE);
        double gainCounter =
                cfg.getDouble("raid.stance.gain-counter", BossStanceRules.GAIN_COUNTER);
        double gainPartBreak =
                cfg.getDouble("raid.stance.gain-part-break", BossStanceRules.GAIN_PART_BREAK);
        long breakDurationMs =
                (long)
                        cfg.getDouble(
                                "raid.stance.break-duration-ms",
                                (double) BossStanceRules.BREAK_DURATION_MS);
        double breakDamageMultiplier =
                cfg.getDouble(
                        "raid.stance.break-damage-multiplier",
                        BossStanceRules.BREAK_DAMAGE_MULTIPLIER);
        long lockDurationMs =
                (long)
                        cfg.getDouble(
                                "raid.stance.lock-duration-ms",
                                (double) BossStanceRules.LOCK_DURATION_MS);
        return BossStanceTuning.of(
                gainNormal,
                gainWeak,
                gainJustDodge,
                gainCounter,
                gainPartBreak,
                breakDurationMs,
                breakDamageMultiplier,
                lockDurationMs);
    }

    private int readBossTelegraphTicks(String key, int defaultValue) {
        FileConfiguration cfg = config();
        if (cfg == null) {
            return RaidBossTelegraphMath.clampConfigTicks(defaultValue);
        }
        String directPath = "boss.telegraph." + key;
        if (cfg.isSet(directPath)) {
            return RaidBossTelegraphMath.clampConfigTicks(cfg.getInt(directPath, defaultValue));
        }
        String nestedPath = "raid.boss.telegraph." + key;
        if (cfg.isSet(nestedPath)) {
            return RaidBossTelegraphMath.clampConfigTicks(cfg.getInt(nestedPath, defaultValue));
        }
        return RaidBossTelegraphMath.clampConfigTicks(defaultValue);
    }
}
