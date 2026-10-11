package dev.fugu.soundboard;

import io.papermc.paper.registry.event.RegistryEvents;
import io.papermc.paper.registry.keys.InstrumentKeys;
import io.papermc.paper.registry.keys.SoundEventKeys;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.bukkit.plugin.java.JavaPlugin;

public final class FuguSoundboardBootstrap implements io.papermc.paper.plugin.bootstrap.PluginBootstrap {
    @Override
    public void bootstrap(io.papermc.paper.plugin.bootstrap.BootstrapContext context) {
        context.getLifecycleManager().registerEventHandler(RegistryEvents.INSTRUMENT.compose(), event -> {
            event.registry().register(
                    InstrumentKeys.create(Key.key(SilentHorn.NAMESPACE, SilentHorn.PATH)), builder -> {
                        builder.soundEvent(SoundEventKeys.UI_BUTTON_CLICK)
                                .duration(SilentHorn.DURATION)
                                .range(SilentHorn.RANGE)
                                .description(Component.empty());
                    });
        });
    }

    @Override
    public JavaPlugin createPlugin(io.papermc.paper.plugin.bootstrap.PluginProviderContext context) {
        return new FuguSoundboardPlugin();
    }
}
