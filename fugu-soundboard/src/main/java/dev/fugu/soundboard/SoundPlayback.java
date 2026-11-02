package dev.fugu.soundboard;

import java.util.Map;
import java.util.OptionalDouble;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;

/**
 * Plays a positioned sound ({@code sound_effect} / ClientboundSoundPacket) at the horn user's feet.
 * The source hears their own slider. Every other listener hears that listener's others slider.
 * Preview ignores both sliders so a player at 0 can still hear the choice.
 */
final class SoundPlayback {
    private final SoundboardSettings settings;
    private final HornItems horns;

    SoundPlayback(SoundboardSettings settings, HornItems horns) {
        this.settings = settings;
        this.horns = horns;
    }

    void playToListeners(Player source, String soundKey) {
        Location origin = source.getLocation();
        SoundCategory category = settings.category;
        for (Player listener : source.getServer().getOnlinePlayers()) {
            if (!listener.getWorld().equals(source.getWorld())) {
                continue;
            }
            boolean listenerIsSource = listener.getUniqueId().equals(source.getUniqueId());
            double distance = listenerIsSource ? 0.0d : listener.getLocation().distance(origin);
            int setting = listenerIsSource ? horns.volumeSelf(listener) : horns.volumeOthers(listener);
            OptionalDouble packet = SoundFalloff.packetVolume(
                    distance, setting, settings.rangeBlocks, settings.attenuationBlocks);
            if (packet.isEmpty()) {
                continue;
            }
            float volume = (float) packet.getAsDouble();
            if (!Float.isFinite(volume) || !(volume > 0.0f)) {
                continue;
            }
            listener.playSound(origin, soundKey, category, volume, settings.pitch);
        }
    }

    void preview(Player player, String soundKey) {
        player.playSound(
                player.getLocation(),
                soundKey,
                settings.category,
                previewLoudness(settings.previewVolume),
                settings.pitch);
    }

    /** Configured preview loudness. Player sliders are not an input, including 0. */
    static float previewLoudness(float configuredPreview) {
        if (!Float.isFinite(configuredPreview) || !(configuredPreview > 0.0f)) {
            return 1.0f;
        }
        return configuredPreview;
    }

    String sound(Map<String, String> byKey, String key) {
        if (key == null) {
            return null;
        }
        return byKey.get(key);
    }
}
