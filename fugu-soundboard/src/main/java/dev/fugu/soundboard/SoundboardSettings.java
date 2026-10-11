package dev.fugu.soundboard;

import java.util.List;
import java.util.Locale;
import java.util.logging.Logger;
import org.bukkit.SoundCategory;
import org.bukkit.configuration.file.FileConfiguration;

final class SoundboardSettings {
    final double rangeBlocks;
    final double attenuationBlocks;
    final long repeatWindowMillis;
    final int defaultVolume;
    final int minVolume;
    final int maxVolume;
    final float pitch;
    final float previewVolume;
    final int guiSize;
    final SoundCategory category;
    final List<String> configuredSounds;

    private SoundboardSettings(
            double rangeBlocks,
            double attenuationBlocks,
            long repeatWindowMillis,
            int defaultVolume,
            int minVolume,
            int maxVolume,
            float pitch,
            float previewVolume,
            int guiSize,
            SoundCategory category,
            List<String> configuredSounds) {
        this.rangeBlocks = rangeBlocks;
        this.attenuationBlocks = attenuationBlocks;
        this.repeatWindowMillis = repeatWindowMillis;
        this.defaultVolume = defaultVolume;
        this.minVolume = minVolume;
        this.maxVolume = maxVolume;
        this.pitch = pitch;
        this.previewVolume = previewVolume;
        this.guiSize = guiSize;
        this.category = category;
        this.configuredSounds = configuredSounds;
    }

    static SoundboardSettings load(FileConfiguration config, Logger logger) {
        double range = positive(config.getDouble("range-blocks", 32.0d), 32.0d, "range-blocks", logger);
        double attenuation = positive(
                config.getDouble("vanilla-attenuation-blocks", 16.0d),
                16.0d,
                "vanilla-attenuation-blocks",
                logger);
        long window = config.getLong("repeat-window-millis", 500L);
        if (window < 0L) {
            logger.warning("repeat-window-millis must be >= 0, using 500");
            window = 500L;
        }
        int min = config.getInt("min-volume", 0);
        int max = config.getInt("max-volume", 100);
        if (min > max) {
            logger.warning("min-volume is above max-volume, using 0 and 100");
            min = 0;
            max = 100;
        }
        int fallback = config.getInt("default-volume", 100);
        if (fallback < min || fallback > max) {
            logger.warning("default-volume is outside min/max, using max");
            fallback = max;
        }
        float pitch = (float) config.getDouble("pitch", 1.0d);
        if (!Float.isFinite(pitch) || pitch <= 0.0f) {
            logger.warning("pitch must be a positive number, using 1");
            pitch = 1.0f;
        }
        float preview = (float) config.getDouble("preview-volume", 1.0d);
        if (!Float.isFinite(preview) || preview <= 0.0f) {
            logger.warning("preview-volume must be a positive number, using 1");
            preview = 1.0f;
        }
        int gui = config.getInt("gui-size", 27);
        if (gui < 9 || gui > 54 || gui % 9 != 0) {
            logger.warning("gui-size must be a multiple of 9 from 9 to 54, using 27");
            gui = 27;
        }
        SoundCategory category = SoundCategory.RECORDS;
        String rawCategory = config.getString("sound-category", "RECORDS");
        if (rawCategory != null && !rawCategory.isBlank()) {
            try {
                category = SoundCategory.valueOf(rawCategory.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                logger.warning("Unknown sound-category " + rawCategory + ", using RECORDS");
            }
        }
        return new SoundboardSettings(
                range,
                attenuation,
                window,
                fallback,
                min,
                max,
                pitch,
                preview,
                gui,
                category,
                List.copyOf(config.getStringList("sounds")));
    }

    private static double positive(double value, double fallback, String name, Logger logger) {
        if (!Double.isFinite(value) || !(value > 0.0d)) {
            logger.warning(name + " must be a positive number, using " + fallback);
            return fallback;
        }
        return value;
    }
}
