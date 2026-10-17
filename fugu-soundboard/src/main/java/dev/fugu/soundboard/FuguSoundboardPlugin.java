package dev.fugu.soundboard;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.MusicInstrument;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguSoundboardPlugin extends JavaPlugin {
    private SoundboardRuntime runtime;
    private SoundboardCommand command;

    public FuguSoundboardPlugin() {
        command = new SoundboardCommand(this);
    }

    @Override
    public void onLoad() {
        registerCommand("soundboard", SoundboardTexts.commandDescription(), command);
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        SoundboardSettings settings = SoundboardSettings.load(getConfig(), getLogger());
        MusicInstrument silent = Instruments.registry().get(NamespacedKey.fromString(SilentHorn.KEY));
        if (silent == null) {
            getLogger().severe(
                    "Silent instrument " + SilentHorn.KEY
                            + " is missing. Assigned horns still cancel the server horn, but the user may hear a short vanilla sound.");
        } else if (!SilentHorn.clientVolumeUnderflowsToZero() || !SilentHorn.cooldownTicksFloorToZero()) {
            getLogger().severe("Silent instrument constants no longer underflow to a silent, cooldown-free horn.");
        }
        SoundKeyList.Selection selection = SoundKeyList.select(settings.configuredSounds, this::registered);
        for (String skipped : selection.skipped()) {
            getLogger().warning("Skipping unknown sound key: " + skipped);
        }
        List<String> active = selection.active();
        int menuSounds = PlayerVolumes.soundSlots(settings.guiSize);
        if (active.size() > menuSounds) {
            getLogger().warning(
                    "Sound list has " + active.size() + " entries; the menu shows the first " + menuSounds);
            active = active.subList(0, menuSounds);
        }
        Map<String, Sound> byKey = new LinkedHashMap<>();
        for (String key : active) {
            Sound sound = Registry.SOUND_EVENT.get(SoundKeys.parse(key));
            if (sound != null) {
                byKey.put(key, sound);
            }
        }
        List<String> sounds = List.copyOf(byKey.keySet());
        HornItems horns = new HornItems(this, silent, settings);
        RepeatFilter repeats = new RepeatFilter();
        SoundboardGui gui = new SoundboardGui(this, silent, settings.guiSize);
        SoundPlayback playback = new SoundPlayback(settings, horns);
        runtime = new SoundboardRuntime(settings, sounds, byKey, repeats, horns, gui, playback);
        getServer().getPluginManager().registerEvents(new SoundboardListener(this), this);
        getLogger().info("FuguSoundboard enabled (" + sounds.size() + " sounds)");
    }

    SoundboardRuntime runtime() {
        return runtime;
    }

    private boolean registered(String canonical) {
        NamespacedKey key = SoundKeys.parse(canonical);
        return key != null && Registry.SOUND_EVENT.get(key) != null;
    }
}
