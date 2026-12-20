package dev.fugu.lounge.actionbar;

import dev.fugu.api.actionbar.ActionBarOutbox;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Lazily loaded bridge to the canonical FuguCore action-bar arbiter (B-272).
 *
 * <p>This class is the only FuguLounge class that references the FuguCore API. {@link
 * LoungeActionBarCompat} references it only on the path where the {@code FuguCore} plugin is
 * present, so it is never loaded in the Core-absent configuration. {@code ActionBarOutbox.show}
 * itself fails closed (sends nothing) when no verified canonical service exists.
 */
final class LoungeActionBarArbiterLink {
    private LoungeActionBarArbiterLink() {}

    static void show(String owner, Player player, Component component) {
        ActionBarOutbox.show(owner, player, component);
    }
}
