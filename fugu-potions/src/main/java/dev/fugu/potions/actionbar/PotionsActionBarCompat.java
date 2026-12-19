package dev.fugu.potions.actionbar;

import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Single action-bar boundary for FuguPotions (B-272, softdepend on FuguCore).
 *
 * <p>This class deliberately never references the FuguCore action-bar API: it must load and
 * run in the Core-absent configuration, where the FuguCore API classes may not exist at all. When
 * no {@code FuguCore} plugin is present (including the JUnit case {@code Bukkit.getServer() ==
 * null}) a non-blank component is sent once as the pre-existing one-shot {@code sendActionBar}.
 * When {@code FuguCore} is present, the call is delegated to the separately loaded {@link
 * PotionsActionBarArbiterLink} and the Core arbiter alone decides; if that delegation is
 * unregistered, stopped, incompatible or throws, nothing is sent and there is no direct-send
 * fallback. Null and definitely-blank components (empty, or a text-only tree whose concatenated
 * content is whitespace-only) are never sent; components with indeterminate content such as
 * translatable keys or scores are always sendable, exactly as in {@code ActionBarArbiter}.
 */
public final class PotionsActionBarCompat {
    private static final Logger LOG = Logger.getLogger(PotionsActionBarCompat.class.getName());

    private PotionsActionBarCompat() {}

    /** Test-only replacement for the real arbiter link; never set in production. */
    interface ArbiterLinkCaller {
        void show(String owner, Player player, Component component);
    }

    private static volatile BooleanSupplier corePresentForTests;
    private static volatile ArbiterLinkCaller arbiterLinkForTests;

    public static void show(String owner, Player player, Component component) {
        if (player == null || isDefinitelyBlank(component)) {
            return;
        }
        if (!isCorePresent()) {
            player.sendActionBar(component);
            return;
        }
        ArbiterLinkCaller override = arbiterLinkForTests;
        try {
            if (override != null) {
                override.show(owner, player, component);
            } else {
                // Reached only when FuguCore is present, so this separate class (and the Core
                // API it references) is never loaded in the Core-absent configuration.
                PotionsActionBarArbiterLink.show(owner, player, component);
            }
        } catch (RuntimeException ex) {
            LOG.log(Level.FINE, "FuguPotions actionbar arbiter delegation failed; not sending", ex);
        } catch (LinkageError ex) {
            // Narrowed to this delegation call only: a missing or incompatible FuguCore API
            // fails closed here and must never fall back to a direct send or be disguised as
            // the Core-absent compat path.
            LOG.log(Level.FINE, "FuguPotions actionbar arbiter link unavailable; not sending", ex);
        }
    }

    private static boolean isCorePresent() {
        BooleanSupplier override = corePresentForTests;
        if (override != null) {
            return override.getAsBoolean();
        }
        if (Bukkit.getServer() == null) {
            return false;
        }
        var pluginManager = Bukkit.getPluginManager();
        return pluginManager != null && pluginManager.getPlugin("FuguCore") != null;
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

    /** Test seam: forces the Core-present check. Tests must call {@link #resetForTests()}. */
    static void setCorePresentForTests(BooleanSupplier corePresent) {
        corePresentForTests = corePresent;
    }

    /** Test seam: replaces the real arbiter link. Tests must call {@link #resetForTests()}. */
    static void setArbiterLinkForTests(ArbiterLinkCaller link) {
        arbiterLinkForTests = link;
    }

    static void resetForTests() {
        corePresentForTests = null;
        arbiterLinkForTests = null;
    }
}
