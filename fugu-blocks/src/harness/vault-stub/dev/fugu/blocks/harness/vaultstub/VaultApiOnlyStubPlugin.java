package dev.fugu.blocks.harness.vaultstub;

import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-233b N-INNER-02b fixture plugin (Lane V).
 *
 * <p>Deliberately registers <b>nothing</b>: no {@code Economy} provider, no
 * services, no commands. Its {@code plugin.yml} name is
 * {@code VaultApiOnlyStub} — neither {@code Vault} nor {@code VaultUnlocked} —
 * so {@code FuguVaultEconomyRegistrar.register(...)} sees both plugin names
 * absent and skips provider registration, while the bundled
 * {@code net.milkbowl.vault.economy.*} API classes let {@code FuguCore}
 * resolve {@code Economy.class}. Result: {@code FuguCore} registers its three
 * services and reaches ACTIVE, {@code ServicesManager} holds no {@code Economy}
 * registration, and inner gate rank 2 fires {@code GATE_INNER_VAULT_MISSING}.
 *
 * <p>Supply mode for the isolated run: place {@code VaultApiOnlyStub.jar} on
 * the Paper server launch classpath (parent-first visibility for
 * {@code Economy.class}) and/or in the isolated {@code plugins/} directory
 * under this inert plugin name. If class resolution still fails on the target
 * Paper build, the run is scored {@code OBSERVED_DEPENDENCY_LOAD_HALT}
 * (N-INNER-02a), never as an N-INNER-02b pass.
 */
public final class VaultApiOnlyStubPlugin extends JavaPlugin {

    @Override
    public void onEnable() {
        getLogger().info("VaultApiOnlyStub: API classes only; no Economy provider registered (N-INNER-02b fixture)");
    }

    @Override
    public void onDisable() {
        getLogger().info("VaultApiOnlyStub: disabled (no provider was ever registered)");
    }
}
