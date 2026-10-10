package dev.fugu.paper.vault;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Documents vault-exclusive fail-closed policy used by FuguCorePlugin.enforceVaultExclusive. */
class VaultExclusivePolicyTest {
    @Test
    void exclusiveWithForeignProvidersDisables() {
        assertEquals(true, shouldDisable(true, 1));
        assertEquals(false, shouldDisable(true, 0));
        assertEquals(false, shouldDisable(false, 2));
    }

    static boolean shouldDisable(boolean exclusive, int foreignCount) {
        return exclusive && foreignCount > 0;
    }
}
