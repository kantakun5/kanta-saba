package dev.fugu.blocks.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CoexistenceAndVaultGateTest {

    private static Map<String, OptionalPluginPresence> allAbsent() {
        Map<String, OptionalPluginPresence> map = new LinkedHashMap<>();
        for (String plugin : CoexistenceGate.DENIED_COPRESENCE_PLUGINS) {
            map.put(plugin, OptionalPluginPresence.NOT_INSTALLED);
        }
        return map;
    }

    @Test
    void allAbsentPasses() {
        assertEquals(CoexistenceGate.Decision.PASS, CoexistenceGate.classify(allAbsent()));
        assertNull(CoexistenceGate.innerGateCode(CoexistenceGate.Decision.PASS));
        assertEquals(3, CoexistenceGate.DENIED_COPRESENCE_PLUGINS.size());
    }

    @Test
    void anyEnabledCopresenceIsDeniedInWave2() {
        Map<String, OptionalPluginPresence> map = allAbsent();
        map.put("FuguEnchantBridge", OptionalPluginPresence.INSTALLED_ENABLED);
        assertEquals(CoexistenceGate.Decision.DENY_COPRESENCE, CoexistenceGate.classify(map));
        assertEquals("GATE_INNER_COEXIST_DENY",
                CoexistenceGate.innerGateCode(CoexistenceGate.Decision.DENY_COPRESENCE));
        assertEquals("GATE_OUTER_COEXIST_DENY",
                CoexistenceGate.outerGateCode(CoexistenceGate.Decision.DENY_COPRESENCE));
    }

    @Test
    void invalidCopresenceOutranksDenyAsRank3() {
        Map<String, OptionalPluginPresence> map = allAbsent();
        map.put("FuguSignShop", OptionalPluginPresence.INSTALLED_INVALID);
        map.put("FuguCombat", OptionalPluginPresence.INSTALLED_ENABLED);
        assertEquals(CoexistenceGate.Decision.DEPENDENCY_INVALID, CoexistenceGate.classify(map));
        assertEquals("GATE_INNER_DEPENDENCY_INVALID",
                CoexistenceGate.innerGateCode(CoexistenceGate.Decision.DEPENDENCY_INVALID));
    }

    @Test
    void notEnabledAndMissingEntriesAreInvalidNeverAbsent() {
        Map<String, OptionalPluginPresence> notEnabled = allAbsent();
        notEnabled.put("FuguSignShop", OptionalPluginPresence.INSTALLED_NOT_ENABLED);
        assertEquals(CoexistenceGate.Decision.DEPENDENCY_INVALID, CoexistenceGate.classify(notEnabled));

        Map<String, OptionalPluginPresence> missing = allAbsent();
        missing.remove("FuguCombat");
        assertEquals(CoexistenceGate.Decision.DEPENDENCY_INVALID, CoexistenceGate.classify(missing));
    }

    @Test
    void detectorSeamClassifies() {
        assertEquals(CoexistenceGate.Decision.PASS,
                CoexistenceGate.classifyWith(name -> OptionalPluginPresence.NOT_INSTALLED));
        assertEquals(CoexistenceGate.Decision.DENY_COPRESENCE,
                CoexistenceGate.classifyWith(name -> "FuguCombat".equals(name)
                        ? OptionalPluginPresence.INSTALLED_ENABLED
                        : OptionalPluginPresence.NOT_INSTALLED));
    }

    // ----- Vault gate -----

    @Test
    void vaultApiMissingIsLoadHaltNeverRank2() {
        VaultEconomyGate.VaultProbeFacts facts =
                new VaultEconomyGate.VaultProbeFacts(false, false, false, false, false);
        assertEquals(VaultEconomyGate.Observation.OBSERVED_DEPENDENCY_LOAD_HALT,
                VaultEconomyGate.classify(facts));
        assertEquals("OBSERVED_DEPENDENCY_LOAD_HALT",
                VaultEconomyGate.innerGateCode(VaultEconomyGate.Observation.OBSERVED_DEPENDENCY_LOAD_HALT));
    }

    @Test
    void vaultApiOnlyStubShapeIsInnerVaultMissing() {
        // API resolvable + rank 1 passed + Core ACTIVE, but no Vault plugin/provider.
        VaultEconomyGate.VaultProbeFacts stub =
                new VaultEconomyGate.VaultProbeFacts(true, true, true, false, false);
        assertEquals(VaultEconomyGate.Observation.GATE_INNER_VAULT_MISSING,
                VaultEconomyGate.classify(stub));
        assertEquals("GATE_INNER_VAULT_MISSING",
                VaultEconomyGate.innerGateCode(VaultEconomyGate.Observation.GATE_INNER_VAULT_MISSING));

        VaultEconomyGate.VaultProbeFacts enabledNoProvider =
                new VaultEconomyGate.VaultProbeFacts(true, true, true, true, false);
        assertEquals(VaultEconomyGate.Observation.GATE_INNER_VAULT_MISSING,
                VaultEconomyGate.classify(enabledNoProvider));
    }

    @Test
    void vaultReadyRequiresAllFactsAndRank1Precedes() {
        assertEquals(VaultEconomyGate.Observation.NOT_REACHED_RANK1,
                VaultEconomyGate.classify(new VaultEconomyGate.VaultProbeFacts(true, false, true, true, true)));
        assertEquals(VaultEconomyGate.Observation.NOT_REACHED_RANK1,
                VaultEconomyGate.classify(new VaultEconomyGate.VaultProbeFacts(true, true, false, true, true)));
        assertEquals(VaultEconomyGate.Observation.VAULT_READY,
                VaultEconomyGate.classify(new VaultEconomyGate.VaultProbeFacts(true, true, true, true, true)));
        assertNull(VaultEconomyGate.innerGateCode(VaultEconomyGate.Observation.VAULT_READY));
    }
}
