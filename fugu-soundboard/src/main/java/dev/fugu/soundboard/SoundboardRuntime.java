package dev.fugu.soundboard;

import java.util.List;
import java.util.Map;
import org.bukkit.Sound;

final class SoundboardRuntime {
    final SoundboardSettings settings;
    final List<String> sounds;
    final Map<String, Sound> byKey;
    final RepeatFilter repeats;
    final HornItems horns;
    final SoundboardGui gui;
    final SoundPlayback playback;

    SoundboardRuntime(
            SoundboardSettings settings,
            List<String> sounds,
            Map<String, Sound> byKey,
            RepeatFilter repeats,
            HornItems horns,
            SoundboardGui gui,
            SoundPlayback playback) {
        this.settings = settings;
        this.sounds = sounds;
        this.byKey = byKey;
        this.repeats = repeats;
        this.horns = horns;
        this.gui = gui;
        this.playback = playback;
    }

    boolean known(String key) {
        return key != null && byKey.containsKey(key);
    }
}
