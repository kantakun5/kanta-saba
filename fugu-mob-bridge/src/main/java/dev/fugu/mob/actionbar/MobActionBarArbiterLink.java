package dev.fugu.mob.actionbar;

import dev.fugu.api.actionbar.ActionBarOutbox;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Lazy-loaded bridge to the B-272 action-bar arbiter (B-272 §4.3 compatibility boundary).
 *
 * <p>This class is referenced only from the FuguCore-present branch of {@link
 * MobActionBarCompat}, so neither this class nor the FuguCore API classes it uses are loaded in
 * configurations where FuguCore is absent. When the canonical arbiter service is unavailable,
 * {@link ActionBarOutbox#show} sends nothing and this link adds no fallback of its own.
 */
final class MobActionBarArbiterLink {
    private MobActionBarArbiterLink() {}

    static void show(String owner, Player player, Component component) {
        ActionBarOutbox.show(owner, player, component);
    }
}
