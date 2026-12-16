package dev.fugu.life.plugin;

import org.bukkit.plugin.java.JavaPlugin;

/**
 * Isolated sandbox plugin entry point (spec 3.8). Live registration and world
 * effects are structurally absent in this phase by design.
 */
public final class FuguLifePlugin extends JavaPlugin {

    /** Sandbox structure is fixed: this value never becomes {@code false}. */
    public static final boolean SANDBOX_MODE = true;

    public boolean isSandboxMode() {
        return SANDBOX_MODE;
    }

    @Override
    public void onEnable() {
        // Isolated structure: no registration and no live effect of any kind.
    }

    @Override
    public void onDisable() {
        // Isolated structure: nothing was acquired, so nothing is released.
    }
}
