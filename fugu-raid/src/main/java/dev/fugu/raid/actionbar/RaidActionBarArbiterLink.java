package dev.fugu.raid.actionbar;

import dev.fugu.api.actionbar.ActionBarOutbox;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Lazy-loaded bridge to the canonical FuguCore action-bar arbiter (B-272).
 *
 * <p>This is the only FuguRaid class that references {@code dev.fugu.api.actionbar} types. It is
 * loaded exclusively by {@link RaidActionBarCompat} on the path where the {@code FuguCore}
 * plugin is present, so a FuguCore-less server never loads it and cannot fail with {@link
 * NoClassDefFoundError}. {@link ActionBarOutbox#show} itself fails closed (sends nothing) when
 * no verified canonical service is available.
 */
final class RaidActionBarArbiterLink {

    private RaidActionBarArbiterLink() {}

    static void show(String owner, Player player, Component component) {
        ActionBarOutbox.show(owner, player, component);
    }
}
