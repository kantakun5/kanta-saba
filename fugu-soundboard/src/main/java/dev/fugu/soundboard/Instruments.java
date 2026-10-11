package dev.fugu.soundboard;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.MusicInstrument;
import org.bukkit.Registry;

final class Instruments {
    private Instruments() {}

    static Registry<MusicInstrument> registry() {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.INSTRUMENT);
    }
}
