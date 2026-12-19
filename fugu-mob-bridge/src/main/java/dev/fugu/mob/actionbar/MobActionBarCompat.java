package dev.fugu.mob.actionbar;

import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * B-272 compatibility boundary for FuguMobBridge (softdepend on FuguCore).
 *
 * <p>This class deliberately never references the FuguCore action-bar API, so it loads and
 * links in configurations where FuguCore is absent. Behavior by configuration:
 *
 * <ul>
 *   <li>FuguCore not deployed ({@code Bukkit.getServer() == null}, as in unit tests, or no
 *       {@code FuguCore} plugin): the original one-shot behavior is kept — a non-blank component
 *       is sent once through the original direct action-bar send. This path is untracked and
 *       never reports ownership.
 *   <li>FuguCore deployed: the call is delegated to {@link MobActionBarArbiterLink}, which is
 *       only loaded on this path. If the arbiter is unregistered, stopped, mismatched, fails to
 *       load, or throws, nothing is sent — there is intentionally no fallback to the direct
 *       one-shot send on the Core-present path.
 * </ul>
 *
 * <p>Blank suppression mirrors the arbiter: null, {@code Component.empty()}, and components whose
 * entire tree consists of {@link TextComponent} nodes with whitespace-only content are never
 * sent. Any other node type (translatable, score, selector, keybind, ...) has indeterminate
 * visible content and is always sendable.
 */
public final class MobActionBarCompat {
    private static final Logger LOG = Logger.getLogger(MobActionBarCompat.class.getName());

    /** Test seam: overrides the FuguCore-presence lookup. Null means the Bukkit lookup. */
    static volatile BooleanSupplier corePresentOverride;

    /** Test seam: overrides arbiter delegation. Null means {@link MobActionBarArbiterLink}. */
    static volatile ArbiterLink arbiterLinkOverride;

    @FunctionalInterface
    interface ArbiterLink {
        void show(String owner, Player player, Component component);
    }

    private MobActionBarCompat() {}

    public static void show(String owner, Player player, Component component) {
        if (player == null || isDefinitelyBlank(component)) {
            return;
        }
        if (!isCorePresent()) {
            player.sendActionBar(component);
            return;
        }
        try {
            ArbiterLink link = arbiterLinkOverride;
            if (link != null) {
                link.show(owner, player, component);
            } else {
                MobActionBarArbiterLink.show(owner, player, component);
            }
        } catch (RuntimeException ex) {
            LOG.log(Level.FINE, "mob actionbar arbiter delegation failed; not sending", ex);
        } catch (LinkageError ex) {
            // FuguCore is present but the arbiter classes are unavailable or incompatible
            // (e.g. an older FuguCore). Fail closed: never fall back to a direct send here.
            LOG.log(Level.WARNING, "mob actionbar arbiter link unavailable; not sending", ex);
        }
    }

    private static boolean isCorePresent() {
        BooleanSupplier override = corePresentOverride;
        if (override != null) {
            return override.getAsBoolean();
        }
        if (Bukkit.getServer() == null) {
            return false;
        }
        return Bukkit.getPluginManager().getPlugin("FuguCore") != null;
    }

    /**
     * True only when every node is a {@link TextComponent} and the concatenated text content is
     * empty or whitespace-only. Any non-text node makes the visible content indeterminate.
     */
    static boolean isDefinitelyBlank(Component component) {
        if (component == null) {
            return true;
        }
        StringBuilder content = new StringBuilder();
        if (!collectTextOnly(component, content)) {
            return false;
        }
        return content.toString().isBlank();
    }

    private static boolean collectTextOnly(Component component, StringBuilder out) {
        if (!(component instanceof TextComponent text)) {
            return false;
        }
        String textContent = text.content();
        if (textContent != null) {
            out.append(textContent);
        }
        for (Component child : component.children()) {
            if (!collectTextOnly(child, out)) {
                return false;
            }
        }
        return true;
    }
}
