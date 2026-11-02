package dev.fugu.soundboard;

import java.util.List;
import java.util.Map;

final class SoundboardRuntime {
    final SoundboardSettings settings;
    final List<String> sounds;
    final Map<String, String> byKey;
    final RepeatFilter repeats;
    final HornItems horns;
    final SoundboardGui gui;
    final SoundPlayback playback;
    final CustomSoundCatalog custom;
    final ResourcePackHost packHost;

    SoundboardRuntime(
            SoundboardSettings settings,
            List<String> sounds,
            Map<String, String> byKey,
            RepeatFilter repeats,
            HornItems horns,
            SoundboardGui gui,
            SoundPlayback playback,
            CustomSoundCatalog custom,
            ResourcePackHost packHost) {
        this.settings = settings;
        this.sounds = sounds;
        this.byKey = byKey;
        this.repeats = repeats;
        this.horns = horns;
        this.gui = gui;
        this.playback = playback;
        this.custom = custom;
        this.packHost = packHost;
    }

    boolean known(String key) {
        return key != null && byKey.containsKey(key);
    }
}
