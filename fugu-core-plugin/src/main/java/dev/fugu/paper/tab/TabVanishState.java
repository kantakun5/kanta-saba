package dev.fugu.paper.tab;

import java.util.List;
import java.util.Set;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.metadata.MetadataValue;

/**
 * The single definition of "vanished" used by TAB and by entity hiding (B-134 F-3).
 *
 * <p>Only two facts count:
 *
 * <ul>
 *   <li>{@link GameMode#SPECTATOR}
 *   <li>an explicit vanish metadata flag ({@code vanished} / {@code vanish}) with a true value
 * </ul>
 *
 * <p>{@link Player#isInvisible()} is deliberately <strong>not</strong> used. It is also true for a
 * plain invisibility potion (and for spectators), so treating it as vanish would hide ordinary
 * potion users and remove them from TAB. A potion-invisible player keeps their entity, tab entry and
 * row; the client renders the transparent model, which is vanilla behaviour.
 *
 * <p>No compatibility with a vanish product that is not installed is assumed. A product that wants
 * to participate must expose one of the documented metadata keys (or set spectator mode).
 */
public final class TabVanishState {
    /** Common metadata key used by EssentialsX / VanishNoPacket / SuperVanish-style plugins. */
    public static final String METADATA_VANISHED = "vanished";

    /** Short alias accepted by some vanish plugins. */
    public static final String METADATA_VANISH = "vanish";

    public static final Set<String> METADATA_KEYS = Set.of(METADATA_VANISHED, METADATA_VANISH);

    private TabVanishState() {}

    /** Main-thread only: reads the game mode and metadata of a live player. */
    public static boolean isVanished(Player player) {
        if (player == null) {
            return false;
        }
        return isVanished(player.getGameMode() == GameMode.SPECTATOR, hasVanishMetadata(player));
    }

    /** Pure rule, safe to unit test without Bukkit. */
    public static boolean isVanished(boolean spectator, boolean vanishMetadata) {
        return spectator || vanishMetadata;
    }

    /** True when at least one vanish metadata key has a value whose boolean form is true. */
    public static boolean hasVanishMetadata(Player player) {
        for (String key : METADATA_KEYS) {
            if (!player.hasMetadata(key)) {
                continue;
            }
            List<MetadataValue> values = player.getMetadata(key);
            for (MetadataValue value : values) {
                if (value != null && value.asBoolean()) {
                    return true;
                }
            }
        }
        return false;
    }
}
