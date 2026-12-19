package dev.fugu.qol;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * Q-12 vanilla-standard preset gate over {@code level.dat} (B-243a section 4.2 (2)): every
 * dimension generator must be a vanilla standard preset ({@code type == minecraft:noise}
 * with {@code settings} in {@code minecraft:overworld} / {@code minecraft:nether} /
 * {@code minecraft:the_nether} / {@code minecraft:end} / {@code minecraft:the_end} — both
 * Paper/vanilla spellings of the nether and end presets are accepted).
 *
 * <p>Two layouts are recognised, both fail-closed ({@code false}) on any missing,
 * unreadable, oversized or non-standard structure:
 * <ul>
 *   <li>Legacy (pre-26.2): {@code level.dat} carries
 *       {@code Data.WorldGenSettings.dimensions}. When that tag is present it alone
 *       decides the verdict.</li>
 *   <li>Paper 26.2 (new SavedData layout): {@code WorldGenSettings} moved out of
 *       {@code level.dat} into the gzip NBT SavedData file
 *       {@code <worldRoot>/dimensions/minecraft/overworld/data/minecraft/world_gen_settings.dat}
 *       (root {@code data.dimensions}, same generator structure as legacy), with
 *       {@code <worldRoot>/data/minecraft/world_gen_settings.dat} as fallback. This layout
 *       is consulted only when {@code level.dat} has no {@code WorldGenSettings} tag.</li>
 * </ul>
 * Pure Java (same-package {@link PureJavaNbt}); no Bukkit or SPI types.
 */
public final class VanillaLevelDatChecker {

    private static final long MAX_LEVEL_DAT_BYTES = 4L * 1024L * 1024L;
    private static final Set<String> STANDARD_SETTINGS =
            Set.of(
                    "minecraft:overworld",
                    "minecraft:nether",
                    "minecraft:the_nether",
                    "minecraft:end",
                    "minecraft:the_end");

    private VanillaLevelDatChecker() {}

    /**
     * True only when the dimension generators are standard presets: in the legacy
     * {@code level.dat} {@code Data.WorldGenSettings.dimensions} when that tag exists, or
     * in the Paper 26.2 SavedData {@code world_gen_settings.dat} ({@code root.data.dimensions})
     * when {@code level.dat} has no {@code WorldGenSettings}.
     */
    public static boolean hasOnlyStandardGeneratorPresets(Path levelDat) {
        try {
            if (levelDat == null || !Files.isRegularFile(levelDat)) {
                return false;
            }
            if (Files.size(levelDat) > MAX_LEVEL_DAT_BYTES) {
                return false;
            }
            PureJavaNbt.Tag root = PureJavaNbt.parseGzip(Files.readAllBytes(levelDat));
            PureJavaNbt.Tag data = root == null ? null : root.child("Data");
            PureJavaNbt.Tag settings = data == null ? null : data.child("WorldGenSettings");
            if (settings != null) {
                // Legacy layout: a present-but-invalid WorldGenSettings fails closed
                // and never falls through to the SavedData lookup below.
                return hasOnlyStandardPresets(settings.child("dimensions"));
            }
            // Paper 26.2: WorldGenSettings lives in SavedData under the world root.
            Path worldRoot = levelDat.getParent();
            if (worldRoot == null) {
                return false;
            }
            Path primary = worldRoot
                    .resolve("dimensions")
                    .resolve("minecraft")
                    .resolve("overworld")
                    .resolve("data")
                    .resolve("minecraft")
                    .resolve("world_gen_settings.dat");
            if (Files.isRegularFile(primary)) {
                return hasOnlyStandardPresetsInSavedData(primary);
            }
            Path fallback = worldRoot
                    .resolve("data")
                    .resolve("minecraft")
                    .resolve("world_gen_settings.dat");
            if (Files.isRegularFile(fallback)) {
                return hasOnlyStandardPresetsInSavedData(fallback);
            }
            return false;
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Validates {@code root.data.dimensions} of a 26.2 SavedData {@code world_gen_settings.dat}. */
    private static boolean hasOnlyStandardPresetsInSavedData(Path savedData) {
        try {
            if (savedData == null || !Files.isRegularFile(savedData)) {
                return false;
            }
            if (Files.size(savedData) > MAX_LEVEL_DAT_BYTES) {
                return false;
            }
            PureJavaNbt.Tag root = PureJavaNbt.parseGzip(Files.readAllBytes(savedData));
            PureJavaNbt.Tag data = root == null ? null : root.child("data");
            PureJavaNbt.Tag dimensions = data == null ? null : data.child("dimensions");
            return hasOnlyStandardPresets(dimensions);
        } catch (Throwable ex) {
            return false;
        }
    }

    private static boolean hasOnlyStandardPresets(PureJavaNbt.Tag dimensions) {
        if (dimensions == null || !dimensions.isCompound() || dimensions.compound().isEmpty()) {
            return false;
        }
        for (Map.Entry<String, PureJavaNbt.Tag> entry : dimensions.compound().entrySet()) {
            PureJavaNbt.Tag dimension = entry.getValue();
            if (dimension == null || !dimension.isCompound()) {
                return false;
            }
            PureJavaNbt.Tag generator = dimension.child("generator");
            if (generator == null || !generator.isCompound()) {
                return false;
            }
            PureJavaNbt.Tag type = generator.child("type");
            if (type == null || !"minecraft:noise".equals(type.stringValue(null))) {
                return false;
            }
            PureJavaNbt.Tag preset = generator.child("settings");
            String presetName = preset == null ? null : preset.stringValue(null);
            if (presetName == null || !STANDARD_SETTINGS.contains(presetName)) {
                return false;
            }
        }
        return true;
    }
}
