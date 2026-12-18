package dev.fugu.combat.onboarding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.PlayerCombatStore;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPlayer;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CombatOnboardingQueryProviderTest {
    @TempDir Path tempDir;

    private PlayerCombatStore newStore() {
        return new PlayerCombatStore(
                tempDir.toFile(), Logger.getLogger("CombatOnboardingQueryProviderTest"));
    }

    @Test
    void identityIsStableAndHealthy() {
        CombatOnboardingQueryProvider provider =
                new CombatOnboardingQueryProvider(newStore(), (Predicate<UUID>) id -> false);
        assertNotNull(provider.providerId());
        assertFalse(provider.providerId().isBlank());
        assertEquals(CombatOnboardingQueryProvider.PROVIDER_ID, provider.providerId());
        assertTrue(provider.providerGeneration() >= 1L);
    }

    @Test
    void unknownUuidReportsFalseAndCreatesNoState() {
        PlayerCombatStore store = newStore();
        CombatOnboardingQueryProvider provider =
                new CombatOnboardingQueryProvider(store, (Predicate<UUID>) id -> true);
        UUID unknown = UUID.randomUUID();
        assertFalse(provider.hasSelectedClass(unknown));
        assertFalse(provider.isCombatMode(unknown));
        // The probe would say true, but the store-backed answers must stay false and the
        // queries must not have created a row (getOrCreate would have).
        assertNull(store.get(unknown), "queries must not create player state");
        assertFalse(provider.hasSelectedClass(null));
        assertFalse(provider.isCombatMode(null));
        assertFalse(provider.isInCombat(null));
    }

    @Test
    void classAndModeReflectStoredPlayer() {
        PlayerCombatStore store = newStore();
        UUID playerId = UUID.randomUUID();
        CombatPlayer data = store.getOrCreate(playerId);
        CombatOnboardingQueryProvider provider =
                new CombatOnboardingQueryProvider(store, (Predicate<UUID>) id -> false);

        assertFalse(provider.hasSelectedClass(playerId), "no job selected yet");
        assertFalse(provider.isCombatMode(playerId), "default mode is LIFE");

        data.job(CombatJob.HUNTER);
        assertTrue(provider.hasSelectedClass(playerId));

        data.mode(CombatMode.COMBAT);
        assertTrue(provider.isCombatMode(playerId));

        data.mode(CombatMode.LIFE);
        assertFalse(provider.isCombatMode(playerId));
        assertTrue(provider.hasSelectedClass(playerId), "class survives mode switches");
    }

    @Test
    void inCombatFollowsProbeAndFailsClosedOnException() {
        PlayerCombatStore store = newStore();
        UUID playerId = UUID.randomUUID();

        CombatOnboardingQueryProvider recent =
                new CombatOnboardingQueryProvider(store, (Predicate<UUID>) id -> true);
        assertTrue(recent.isInCombat(playerId));

        CombatOnboardingQueryProvider quiet =
                new CombatOnboardingQueryProvider(store, (Predicate<UUID>) id -> false);
        assertFalse(quiet.isInCombat(playerId));

        CombatOnboardingQueryProvider broken =
                new CombatOnboardingQueryProvider(
                        store,
                        (Predicate<UUID>) id -> {
                            throw new IllegalStateException("boom");
                        });
        assertFalse(broken.isInCombat(playerId), "probe failure must fail closed");
        assertFalse(broken.hasSelectedClass(playerId));
        assertFalse(broken.isCombatMode(playerId));
    }

    @Test
    void nullStoreFailsClosedAndInvalidateDropsGeneration() {
        CombatOnboardingQueryProvider provider =
                new CombatOnboardingQueryProvider(null, (Predicate<UUID>) id -> true);
        UUID playerId = UUID.randomUUID();
        assertFalse(provider.hasSelectedClass(playerId));
        assertFalse(provider.isCombatMode(playerId));
        assertTrue(provider.providerGeneration() >= 1L);

        provider.invalidate();
        assertEquals(0L, provider.providerGeneration());
    }
}
