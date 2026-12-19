package dev.fugu.potions.actionbar;

import dev.fugu.api.actionbar.ActionBarOutbox;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Lazily loaded bridge to the canonical FuguCore action-bar arbiter (B-272).
 *
 * <p>This class is the only FuguPotions class that references the FuguCore API. {@link
 * PotionsActionBarCompat} references it only on the path where the {@code FuguCore} plugin is
 * present, so it is never loaded in the Core-absent configuration. {@code ActionBarOutbox.show}
 * itself fails closed (sends nothing) when no verified canonical service exists.
 */
final class PotionsActionBarArbiterLink {
    private PotionsActionBarArbiterLink() {}

    static void show(String owner, Player player, Component component) {
        ActionBarOutbox.show(owner, player, component);
    }
}
