package dev.fugu.soundboard;

import org.bukkit.NamespacedKey;

final class SoundKeys {
    private SoundKeys() {}

    static NamespacedKey parse(String canonical) {
        if (canonical == null) {
            return null;
        }
        try {
            if (canonical.indexOf(':') >= 0) {
                return NamespacedKey.fromString(canonical);
            }
            return NamespacedKey.minecraft(canonical);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
