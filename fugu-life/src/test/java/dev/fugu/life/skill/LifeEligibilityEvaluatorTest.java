package dev.fugu.life.skill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.CombatModeQuerySpi;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeEligibilityEvaluatorTest {

    private static final UUID CASTER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BENEF = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");

    private static CombatModeQuerySpi provider(String id, boolean combat, boolean restricted, long generation) {
        return new CombatModeQuerySpi() {
            @Override public String providerId() { return id; }
            @Override public boolean isInCombatMode(UUID playerId) { return combat; }
            @Override public boolean isInRestrictedEncounter(UUID playerId) { return restricted; }
            @Override public long providerGeneration() { return generation; }
        };
    }

    private static CombatModeQuerySpi throwingProvider() {
        return new CombatModeQuerySpi() {
            @Override public String providerId() { return "RPG"; }
            @Override public boolean isInCombatMode(UUID playerId) {
                throw new IllegalStateException("boom");
            }
            @Override public boolean isInRestrictedEncounter(UUID playerId) { return false; }
            @Override public long providerGeneration() { return 1L; }
        };
    }

    private static List<CombatModeQuerySpi> healthy() {
        return List.of(provider("COMBAT", false, false, 1L),
            provider("RPG", false, false, 2L),
            provider("RAID", false, false, 3L));
    }

    private static LifeEligibilityEvaluator.Evaluation eval(List<CombatModeQuerySpi> providers,
                                                            ProtectionQueryResult protection,
                                                            UUID worldId, boolean consentValid) {
        return LifeEligibilityEvaluator.evaluate(CASTER, BENEF, providers, protection,
            Set.of(WORLD), worldId, consentValid);
    }

    @Test
    void healthyCompositeAllows() {
        ProtectionQueryResult protection = ProtectionQueryResult.allowed(1L);
        assertTrue(eval(healthy(), protection, WORLD, true).allowed());
        assertEquals("OK", eval(healthy(), protection, WORLD, true).reasonCode());
    }

    @Test
    void missingRequiredProviderFailsClosed() {
        List<CombatModeQuerySpi> missingRaid = List.of(
            provider("COMBAT", false, false, 1L), provider("RPG", false, false, 1L));
        assertEquals("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY",
            eval(missingRaid, ProtectionQueryResult.allowed(1L), WORLD, true).reasonCode());
        assertEquals("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY",
            eval(List.of(), ProtectionQueryResult.allowed(1L), WORLD, true).reasonCode());
        assertEquals("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY",
            eval(null, ProtectionQueryResult.allowed(1L), WORLD, true).reasonCode());
    }

    @Test
    void unhealthyGenerationsAndExceptionsFailClosed() {
        List<CombatModeQuerySpi> zeroGeneration = List.of(
            provider("COMBAT", false, false, 1L), provider("RPG", false, false, 0L),
            provider("RAID", false, false, 1L));
        assertEquals("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY",
            eval(zeroGeneration, ProtectionQueryResult.allowed(1L), WORLD, true).reasonCode());

        List<CombatModeQuerySpi> throwing = List.of(
            provider("COMBAT", false, false, 1L), throwingProvider(),
            provider("RAID", false, false, 1L));
        assertEquals("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY",
            eval(throwing, ProtectionQueryResult.allowed(1L), WORLD, true).reasonCode());

        List<CombatModeQuerySpi> inconsistentGeneration = List.of(
            provider("COMBAT", false, false, 1L), provider("RPG", false, false, 1L),
            provider("RPG", false, false, 2L), provider("RAID", false, false, 1L));
        assertEquals("DENIED_COMBAT_PROVIDER_MISSING_OR_UNHEALTHY",
            eval(inconsistentGeneration, ProtectionQueryResult.allowed(1L), WORLD, true).reasonCode());
    }

    @Test
    void anyCombatOrRestrictedReportDenies() {
        List<CombatModeQuerySpi> combat = List.of(
            provider("COMBAT", false, false, 1L), provider("RPG", true, false, 1L),
            provider("RAID", false, false, 1L));
        assertFalse(eval(combat, ProtectionQueryResult.allowed(1L), WORLD, true).allowed());
        assertEquals("DENIED_COMBAT_OR_RESTRICTED",
            eval(combat, ProtectionQueryResult.allowed(1L), WORLD, true).reasonCode());

        List<CombatModeQuerySpi> restricted = List.of(
            provider("COMBAT", false, false, 1L), provider("RPG", false, false, 1L),
            provider("RAID", false, true, 1L));
        assertEquals("DENIED_COMBAT_OR_RESTRICTED",
            eval(restricted, ProtectionQueryResult.allowed(1L), WORLD, true).reasonCode());
    }

    @Test
    void worldAndProtectionGatesAreDefaultDeny() {
        assertEquals("DENIED_WORLD_NOT_ALLOWED",
            eval(healthy(), ProtectionQueryResult.allowed(1L), null, true).reasonCode());
        assertEquals("DENIED_WORLD_NOT_ALLOWED",
            eval(healthy(), ProtectionQueryResult.allowed(1L),
                UUID.fromString("00000000-0000-4000-8000-000000000099"), true).reasonCode());
        assertEquals("DENIED_PROTECTION_PROVIDER_MISSING",
            eval(healthy(), null, WORLD, true).reasonCode());
        assertEquals("DENIED_PROTECTION_PROVIDER_MISSING",
            eval(healthy(), ProtectionQueryResult.notRegistered(), WORLD, true).reasonCode());
        assertEquals("DENIED_PROTECTION_PROVIDER_MISSING",
            eval(healthy(), new ProtectionQueryResult(true, true, 0L, "OK"), WORLD, true).reasonCode());
        assertEquals("DENIED_PROTECTION",
            eval(healthy(), ProtectionQueryResult.denied(1L), WORLD, true).reasonCode());
    }

    @Test
    void consentGateAppliesOnlyToOtherPlayerTargets() {
        assertEquals("DENIED_CONSENT_INVALID",
            eval(healthy(), ProtectionQueryResult.allowed(1L), WORLD, false).reasonCode());
        LifeEligibilityEvaluator.Evaluation self = LifeEligibilityEvaluator.evaluate(
            CASTER, null, healthy(), ProtectionQueryResult.allowed(1L), Set.of(WORLD), WORLD, false);
        assertTrue(self.allowed());
    }
}
