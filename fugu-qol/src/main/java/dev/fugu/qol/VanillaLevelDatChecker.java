package dev.fugu.qol;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * Q-12 vanilla-standard preset gate over {@code level.dat} (B-243a section 4.2 (2)): every
 * {@code WorldGenSettings.dimensions.<dim>.generator} must be a vanilla standard preset
 * ({@code type == minecraft:noise} with {@code settings} in
 * {@code minecraft:overworld} / {@code minecraft:nether} / {@code minecraft:the_nether} /
 * {@code minecraft:end} / {@code minecraft:the_end} — both Paper/vanilla spellings of the
 * nether and end presets are accepted).
 * Any missing, unreadable, oversized or non-standard structure fails closed ({@code false}).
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

    /** True only when {@code levelDat} parses and every dimension generator is a standard preset. */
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
            PureJavaNbt.Tag dimensions = settings == null ? null : settings.child("dimensions");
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
        } catch (Throwable ex) {
            return false;
        }
    }
}
