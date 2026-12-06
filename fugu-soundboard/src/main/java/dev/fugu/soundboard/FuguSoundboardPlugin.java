package dev.fugu.soundboard;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.MusicInstrument;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguSoundboardPlugin extends JavaPlugin {
    private volatile SoundboardRuntime runtime;
    private volatile SoundboardPackSettings packSettings;
    private volatile DiscordImportSettings discordSettings;
    private volatile ResourcePackHost packHost;
    private final SoundboardCommand command = new SoundboardCommand(this);
    private final DiscordSoundImporter discordImporter = new DiscordSoundImporter(this);
    private final RepeatFilter repeats = new RepeatFilter();
    private Object opPanelProvider;

    @Override
    public void onLoad() {
        registerCommand("soundboard", SoundboardTexts.commandDescription(), command);
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        if (!reloadAll()) {
            return;
        }
        getServer().getPluginManager().registerEvents(new SoundboardListener(this), this);
        getServer()
                .getPluginManager()
                .registerEvents(new SoundboardPackListener(this), this);
        registerOpPanelIfAvailable();
        getLogger().info("FuguSoundboard enabled (" + runtime.sounds.size() + " sounds)");
    }

    @Override
    public void onDisable() {
        unregisterOpPanel();
        runtime = null;
        ResourcePackHost host = packHost;
        packHost = null;
        if (host != null) {
            host.stop();
        }
    }

    /**
     * Reloads config, the custom-sound manifest, the pack, and the runtime.
     * Listeners keep calling {@link #runtime()}, so they do not need re-registering.
     */
    boolean reloadAll() {
        return reloadInternal(null, null, false);
    }

    /**
     * Swaps in a resource pack ZIP that was built asynchronously off the main thread (BUG-056).
     * Must be invoked on the main server thread.
     */
    boolean applyPrebuiltReload(CustomSoundCatalog preloadedCustom, byte[] prebuiltPack) {
        return reloadInternal(preloadedCustom, prebuiltPack, true);
    }

    private boolean reloadInternal(
            CustomSoundCatalog preloadedCustom, byte[] prebuiltPack, boolean hasPrebuiltPack) {
        try {
            reloadConfig();
        } catch (RuntimeException ex) {
            getLogger().warning("Failed to reload config: " + ex.getClass().getSimpleName());
        }
        SoundboardSettings settings = SoundboardSettings.load(getConfig(), getLogger());
        CustomSoundCatalog custom =
                preloadedCustom != null
                        ? preloadedCustom
                        : CustomSoundCatalog.load(getDataFolder().toPath(), getLogger());
        SoundboardPackSettings nextPack = SoundboardPackSettings.load(getConfig(), getLogger());
        DiscordImportSettings nextDiscord = DiscordImportSettings.load(getConfig(), getLogger());
        SoundboardPackSettings oldPack = packSettings;
        packSettings = nextPack;
        discordSettings = nextDiscord;

        ResourcePackHost nextHost = null;
        ResourcePackHost oldHost = packHost;
        if (nextPack.enabled() && !custom.isEmpty()) {
            try {
                byte[] pack = hasPrebuiltPack ? prebuiltPack : ResourcePackBuilder.build(custom);
                if (pack == null) {
                    pack = ResourcePackBuilder.build(custom);
                }
                if (oldHost != null && nextPack.equals(oldPack) && oldHost.running()) {
                    oldHost.reload(pack);
                    nextHost = oldHost;
                } else {
                    if (oldHost != null) {
                        oldHost.stop();
                    }
                    ResourcePackHost host = new ResourcePackHost(this, nextPack);
                    if (host.start(pack)) {
                        nextHost = host;
                    }
                }
            } catch (IOException ex) {
                if (oldHost != null) {
                    oldHost.stop();
                }
                getLogger().warning("Failed to build custom sound pack: " + ex.getClass().getSimpleName());
            }
        } else if (oldHost != null) {
            oldHost.stop();
        }
        packHost = nextHost;

        MusicInstrument silent = Instruments.registry().get(NamespacedKey.fromString(SilentHorn.KEY));
        if (silent == null) {
            getLogger().severe(
                    "Silent instrument " + SilentHorn.KEY
                            + " is missing. Assigned horns still cancel the server horn, but the user may hear a short vanilla sound.");
        } else if (!SilentHorn.clientVolumeUnderflowsToZero() || !SilentHorn.cooldownTicksFloorToZero()) {
            getLogger().severe("Silent instrument constants no longer underflow to a silent, cooldown-free horn.");
        }

        SoundKeyList.Selection selection =
                SoundKeyList.select(settings.configuredSounds, key -> registeredVanilla(key) || custom.known(key));
        for (String skipped : selection.skipped()) {
            getLogger().warning("Skipping unknown sound key: " + skipped);
        }
        List<String> active = new ArrayList<>(selection.active());
        for (CustomSoundCatalog.Entry entry : custom.entries()) {
            if (!active.contains(entry.key())) {
                active.add(entry.key());
            }
        }
        Map<String, String> byKey = new LinkedHashMap<>();
        for (String key : active) {
            if (registeredVanilla(key) || custom.known(key)) {
                byKey.put(key, key);
            }
        }

        HornItems horns = new HornItems(this, silent, settings, custom);
        SoundboardGui gui = new SoundboardGui(this, silent, settings.guiSize, custom);
        SoundPlayback playback = new SoundPlayback(settings, horns);
        runtime = new SoundboardRuntime(
                settings,
                List.copyOf(byKey.keySet()),
                byKey,
                repeats,
                horns,
                gui,
                playback,
                custom,
                nextHost);
        if (nextHost != null) {
            nextHost.sendToAll();
        }
        return true;
    }

    SoundboardRuntime runtime() {
        return runtime;
    }

    ResourcePackHost packHost() {
        return packHost;
    }

    SoundboardPackSettings packSettings() {
        return packSettings;
    }

    DiscordImportSettings discordSettings() {
        return discordSettings;
    }

    DiscordSoundImporter discordImporter() {
        return discordImporter;
    }

    private void registerOpPanelIfAvailable() {
        try {
            SoundboardOpHubPanelProvider provider = new SoundboardOpHubPanelProvider(this);
            getServer().getPluginManager().registerEvents(provider, this);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.hub.HubPanelProvider.class,
                            provider,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
            opPanelProvider = provider;
        } catch (LinkageError ignored) {
            // FuguCore optional dependency absent.
        }
    }

    private void unregisterOpPanel() {
        if (opPanelProvider == null) {
            return;
        }
        try {
            SoundboardOpHubPanelProvider provider = (SoundboardOpHubPanelProvider) opPanelProvider;
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.hub.HubPanelProvider.class, provider);
            provider.clearState();
        } catch (LinkageError ignored) {
            // FuguCore optional dependency absent.
        } finally {
            opPanelProvider = null;
        }
    }

    private boolean registeredVanilla(String canonical) {
        NamespacedKey key = SoundKeys.parse(canonical);
        if (key == null) {
            return false;
        }
        Sound sound = Registry.SOUND_EVENT.get(key);
        return sound != null;
    }
}
