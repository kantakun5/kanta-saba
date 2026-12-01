package dev.fugu.paper.vault;

import java.util.UUID;
import org.bukkit.OfflinePlayer;

/** Null-safe OfflinePlayer name/UUID formatting shared by Vault bridge (BUG-140). */
public final class VaultPlayerNames {
    private VaultPlayerNames() {}

    public static String nameOf(OfflinePlayer player) {
        if (player == null) {
            return null;
        }
        String name = player.getName();
        if (name != null) {
            return name;
        }
        UUID id = player.getUniqueId();
        return id != null ? id.toString() : null;
    }
}
