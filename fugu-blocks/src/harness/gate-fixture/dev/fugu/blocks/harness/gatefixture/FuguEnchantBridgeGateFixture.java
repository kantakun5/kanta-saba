package dev.fugu.blocks.harness.gatefixture;

import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-233b N-* coexist-deny fixture plugin (Lane G3).
 *
 * <p>Deliberately a completely ordinary, valid Paper plugin named
 * {@code FuguEnchantBridge}: it enables cleanly and only logs
 * {@code GATE_COEXIST_FIXTURE_ENABLED}. {@code FuguBlocks} declares it as a
 * soft-depend, so Paper enables this fixture before {@code FuguBlocks}, whose
 * dependency gate (rank 3 inner / O4 outer) must then deny coexistence.
 * This class is compiled at run time by {@code run-gate-rejections.ps1} into
 * the isolated WorkDir only; it is never part of the production JAR or of any
 * layer-1 artifact.
 */
public final class FuguEnchantBridgeGateFixture extends JavaPlugin {

    @Override
    public void onEnable() {
        getLogger().info("GATE_COEXIST_FIXTURE_ENABLED");
    }

    @Override
    public void onDisable() {
        getLogger().info("GATE_COEXIST_FIXTURE_DISABLED");
    }
}
