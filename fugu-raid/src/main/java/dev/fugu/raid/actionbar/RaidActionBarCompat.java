package dev.fugu.raid.actionbar;

import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Single action-bar entry point for FuguRaid (B-272).
 *
 * <p>FuguRaid declares FuguCore as an optional dependency, so this class must be loadable and
 * fully functional in a server without FuguCore. It therefore never references FuguCore
 * actionbar API types: when the {@code FuguCore} plugin is absent (or no server is
 * installed, as in unit tests) a non-blank component is sent exactly once via the existing
 * one-shot {@link Player#sendActionBar}. When FuguCore is present, the call is delegated to
 * {@link RaidActionBarArbiterLink}, which is only loaded on that path; if the canonical arbiter
 * service is unregistered, stopped, mismatched or fails to load, nothing is sent and no failure
 * propagates to the caller. This boundary is deliberately not arbitration-capable: it exposes no
 * lease or ownership reporting.
 */
public final class RaidActionBarCompat {
    private static final Logger LOG = Logger.getLogger(RaidActionBarCompat.class.getName());

    /** Test seam replacing the core-present delegation path; never set in production. */
    interface Backend {
        void show(String owner, Player player, Component component);
    }

    private static volatile Backend backend;

    private RaidActionBarCompat() {}

    public static void show(String owner, Player player, Component component) {
        if (player == null || isDefinitelyBlank(component)) {
            return;
        }
        Backend injected = backend;
        if (injected != null) {
            try {
                injected.show(owner, player, component);
            } catch (RuntimeException | LinkageError ex) {
                LOG.log(Level.FINE, "raid actionbar arbiter delegation failed; message not sent", ex);
            }
            return;
        }
        if (isCoreAbsent()) {
            player.sendActionBar(component);
            return;
        }
        try {
            RaidActionBarArbiterLink.show(owner, player, component);
        } catch (RuntimeException | LinkageError ex) {
            // Core is present but the arbiter path failed (unregistered, stopped, old version,
            // provider mismatch, or linkage failure). Fail closed: never fall back to a direct
            // send, which would bypass arbitration while Core is deployed.
            LOG.log(Level.FINE, "raid actionbar arbiter delegation failed; message not sent", ex);
        }
    }

    static void setBackendForTest(Backend backend) {
        RaidActionBarCompat.backend = backend;
    }

    static void clearBackendForTest() {
        backend = null;
    }

    private static boolean isCoreAbsent() {
        if (Bukkit.getServer() == null) {
            return true;
        }
        var pluginManager = Bukkit.getPluginManager();
        return pluginManager == null || pluginManager.getPlugin("FuguCore") == null;
    }

    /**
     * Same safe blank detection as the arbiter: only a tree made solely of {@link TextComponent}
     * nodes whose concatenated content is empty or whitespace-only counts as blank. Any other
     * node type (translatable, score, selector, keybind, ...) has indeterminate visible content
     * and is always sendable.
     */
    private static boolean isDefinitelyBlank(Component component) {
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
