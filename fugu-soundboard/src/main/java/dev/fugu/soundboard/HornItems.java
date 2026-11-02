package dev.fugu.soundboard;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.MusicInstrument;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MusicInstrumentMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

final class HornItems {
    private final NamespacedKey soundKey;
    private final NamespacedKey originalKey;
    private final NamespacedKey volumeKey;
    private final NamespacedKey volumeSelfKey;
    private final MusicInstrument silent;
    private final int defaultVolume;
    private final int minVolume;
    private final int maxVolume;
    private final CustomSoundCatalog custom;

    HornItems(
            JavaPlugin plugin,
            MusicInstrument silent,
            SoundboardSettings settings,
            CustomSoundCatalog custom) {
        this.soundKey = new NamespacedKey(plugin, "sound");
        this.originalKey = new NamespacedKey(plugin, "original_instrument");
        this.volumeKey = new NamespacedKey(plugin, "volume");
        this.volumeSelfKey = new NamespacedKey(plugin, "volume_self");
        this.silent = silent;
        this.defaultVolume = settings.defaultVolume;
        this.minVolume = settings.minVolume;
        this.maxVolume = settings.maxVolume;
        this.custom = custom;
    }

    String readSound(ItemStack stack) {
        if (!isHorn(stack) || !stack.hasItemMeta()) {
            return null;
        }
        String raw = stack.getItemMeta().getPersistentDataContainer().get(soundKey, PersistentDataType.STRING);
        return HornAssignmentCodec.decodeSoundKey(raw);
    }

    boolean assign(ItemStack stack, String soundKeyRaw) {
        String encoded = HornAssignmentCodec.encodeSoundKey(soundKeyRaw);
        if (!isHorn(stack) || encoded == null) {
            return false;
        }
        boolean edited = stack.editMeta(MusicInstrumentMeta.class, meta -> {
            var pdc = meta.getPersistentDataContainer();
            String existingOriginal = HornAssignmentCodec.decodeSoundKey(pdc.get(originalKey, PersistentDataType.STRING));
            if (existingOriginal == null) {
                MusicInstrument current = meta.getInstrument();
                NamespacedKey currentKey = current == null ? null : Instruments.registry().getKey(current);
                if (currentKey != null && !SilentHorn.isSilentKey(currentKey.asString())) {
                    String original = HornAssignmentCodec.encodeSoundKey(currentKey.asString());
                    if (original != null) {
                        pdc.set(originalKey, PersistentDataType.STRING, original);
                    }
                }
            }
            pdc.set(soundKey, PersistentDataType.STRING, encoded);
            String customName = custom.displayName(encoded);
            String display = customName == null || customName.isBlank()
                    ? SoundboardTexts.displayName(encoded)
                    : customName;
            meta.lore(List.of(SoundboardMessages.hornLore(display)));
            if (silent != null) {
                meta.setInstrument(silent);
            }
        });
        return edited;
    }

    void restore(ItemStack stack) {
        if (!isHorn(stack) || !stack.hasItemMeta()) {
            return;
        }
        String originalId = stack.getItemMeta()
                .getPersistentDataContainer()
                .get(originalKey, PersistentDataType.STRING);
        MusicInstrument original = instrument(originalId);
        stack.editMeta(MusicInstrumentMeta.class, meta -> {
            meta.getPersistentDataContainer().remove(soundKey);
            meta.getPersistentDataContainer().remove(originalKey);
            meta.lore(List.of());
            if (original != null) {
                meta.setInstrument(original);
            }
        });
        if (original == null) {
            stack.resetData(io.papermc.paper.datacomponent.DataComponentTypes.INSTRUMENT);
        }
    }

    int volumeSelf(Player player) {
        return resolved(player).self();
    }

    int volumeOthers(Player player) {
        return resolved(player).others();
    }

    void setSelf(Player player, int volume) {
        migrate(player);
        player.getPersistentDataContainer()
                .set(volumeSelfKey, PersistentDataType.INTEGER, clamped(volume));
    }

    void setOthers(Player player, int volume) {
        migrate(player);
        player.getPersistentDataContainer().set(volumeKey, PersistentDataType.INTEGER, clamped(volume));
    }

    private PlayerVolumes.Resolved resolved(Player player) {
        migrate(player);
        var container = player.getPersistentDataContainer();
        return PlayerVolumes.resolve(
                container.get(volumeSelfKey, PersistentDataType.INTEGER),
                container.get(volumeKey, PersistentDataType.INTEGER),
                defaultVolume,
                minVolume,
                maxVolume);
    }

    private void migrate(Player player) {
        var container = player.getPersistentDataContainer();
        PlayerVolumes.Resolved resolved = PlayerVolumes.resolve(
                container.get(volumeSelfKey, PersistentDataType.INTEGER),
                container.get(volumeKey, PersistentDataType.INTEGER),
                defaultVolume,
                minVolume,
                maxVolume);
        if (resolved.writeSelf()) {
            container.set(volumeSelfKey, PersistentDataType.INTEGER, resolved.self());
        }
    }

    private int clamped(int volume) {
        return HornAssignmentCodec.decodeVolume(volume, defaultVolume, minVolume, maxVolume);
    }

    private static boolean isHorn(ItemStack stack) {
        return stack != null && stack.getType() == Material.GOAT_HORN && !stack.isEmpty();
    }

    private static MusicInstrument instrument(String key) {
        String canonical = HornAssignmentCodec.canonicalSoundKey(key);
        if (canonical == null || SilentHorn.isSilentKey(canonical)) {
            return null;
        }
        NamespacedKey namespaced = SoundKeys.parse(canonical);
        if (namespaced == null) {
            return null;
        }
        return Instruments.registry().get(namespaced);
    }
}
