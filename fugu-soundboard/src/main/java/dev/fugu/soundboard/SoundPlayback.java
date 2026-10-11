package dev.fugu.soundboard;

import java.util.Map;
import java.util.OptionalDouble;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;

/**
 * Plays a positioned sound ({@code sound_effect} / ClientboundSoundPacket) at the horn user's feet.
 * Each listener gets their own packet volume so the client attenuation matches {@link SoundFalloff}.
 * Preview ignores the listener volume setting so a player at 0 can still hear the choice.
 */
final class SoundPlayback {
    private final SoundboardSettings settings;
    private final HornItems horns;

    SoundPlayback(SoundboardSettings settings, HornItems horns) {
        this.settings = settings;
        this.horns = horns;
    }

    void playToListeners(Player source, Sound sound) {
        Location origin = source.getLocation();
        SoundCategory category = settings.category;
        for (Player listener : source.getServer().getOnlinePlayers()) {
            if (!listener.getWorld().equals(source.getWorld())) {
                continue;
            }
            double distance = listener.getUniqueId().equals(source.getUniqueId())
                    ? 0.0d
                    : listener.getLocation().distance(origin);
            OptionalDouble packet = SoundFalloff.packetVolume(
                    distance, horns.volume(listener), settings.rangeBlocks, settings.attenuationBlocks);
            if (packet.isEmpty()) {
                continue;
            }
            float volume = (float) packet.getAsDouble();
            if (!Float.isFinite(volume) || !(volume > 0.0f)) {
                continue;
            }
            listener.playSound(origin, sound, category, volume, settings.pitch);
        }
    }

    void preview(Player player, Sound sound) {
        player.playSound(player.getLocation(), sound, settings.category, settings.previewVolume, settings.pitch);
    }

    Sound sound(Map<String, Sound> byKey, String key) {
        if (key == null) {
            return null;
        }
        return byKey.get(key);
    }
}
