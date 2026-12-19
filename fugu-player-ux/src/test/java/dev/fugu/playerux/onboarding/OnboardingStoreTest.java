package dev.fugu.playerux.onboarding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OnboardingStoreTest {

    private static final Logger LOG = Logger.getLogger("OnboardingStoreTest");

    @Test
    void savesAndReloadsAtomically(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("onboarding.yml");
        UUID player = UUID.randomUUID();
        OnboardingStore store = new OnboardingStore(path, LOG);
        OnboardingState state = store.getOrCreate(player, false);
        assertEquals(OnboardingState.WelcomeState.OFFER_PENDING, state.welcomeState());
        state.setStepMenu();
        state.setStepTrader();
        state.setHudHidden(true);
        state.markCelebrateSent();
        state.markCelebrateChatSent();
        state.setPendingToast(4, 456L);
        state.setLastQuitAt(123_456L);
        state.tryBeginReward(
                "onboarding-v1-" + player, OnboardingService.REWARD_PAYLOAD, "fugu_coin", 999L);
        store.saveSync();
        store.close();

        assertTrue(Files.exists(path));
        String yaml = Files.readString(path);
        assertTrue(yaml.contains("schema-version: 1"), yaml);
        assertFalse(Files.exists(tempDir.resolve("onboarding.yml.tmp")));

        OnboardingStore reloaded = new OnboardingStore(path, LOG);
        try {
            OnboardingState restored = reloaded.get(player).orElseThrow();
            assertTrue(restored.stepMenu());
            assertTrue(restored.stepTrader());
            assertFalse(restored.stepCombat());
            assertTrue(restored.hudHidden());
            assertTrue(restored.celebrateSent());
            assertTrue(restored.celebrateChatSent());
            assertEquals(4, restored.pendingToast());
            assertEquals(456L, restored.pendingToastAt());
            assertEquals(123_456L, restored.lastQuitAt());
            assertEquals(OnboardingState.RewardState.PENDING, restored.rewardState());
            assertEquals("onboarding-v1-" + player, restored.rewardIdemKey());
            assertEquals(OnboardingService.REWARD_PAYLOAD, restored.rewardPayload());
            assertEquals("fugu_coin", restored.rewardCurrencyId());
            assertEquals(999L, restored.rewardUpdatedAt());
        } finally {
            reloaded.close();
        }
    }

    @Test
    void existingPlayersAreSkippedNewPlayersOfferedOnce(@TempDir Path tempDir) {
        OnboardingStore store = new OnboardingStore(tempDir.resolve("onboarding.yml"), LOG);
        try {
            UUID existing = UUID.randomUUID();
            UUID fresh = UUID.randomUUID();
            assertEquals(
                    OnboardingState.WelcomeState.SKIPPED_EXISTING,
                    store.getOrCreate(existing, true).welcomeState());
            assertEquals(
                    OnboardingState.WelcomeState.OFFER_PENDING,
                    store.getOrCreate(fresh, false).welcomeState());
            // A later join never rewrites the first classification.
            assertEquals(
                    OnboardingState.WelcomeState.SKIPPED_EXISTING,
                    store.getOrCreate(existing, false).welcomeState());
            assertEquals(
                    OnboardingState.WelcomeState.OFFER_PENDING,
                    store.getOrCreate(fresh, true).welcomeState());
        } finally {
            store.close();
        }
    }

    @Test
    void asyncSaveCompletesAndCorruptFileIsBackedUp(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("onboarding.yml");
        UUID player = UUID.randomUUID();
        OnboardingStore store = new OnboardingStore(path, LOG);
        store.getOrCreate(player, false).setStepMenu();
        store.saveAsync().get();
        assertTrue(store.awaitIdle(5_000L));
        store.close();

        Path corrupt = tempDir.resolve("corrupt.yml");
        Files.writeString(corrupt, "players:\n  bad: [unclosed");
        OnboardingStore corruptStore = new OnboardingStore(corrupt, LOG);
        try {
            assertTrue(corruptStore.states().isEmpty());
        } finally {
            corruptStore.close();
        }
        try (var stream = Files.list(tempDir)) {
            assertTrue(
                    stream.anyMatch(p -> p.getFileName().toString().startsWith("corrupt.yml.corrupt-")));
        }
    }

    @Test
    void unsupportedSchemaVersionIsBackedUpAndReinitialized(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("onboarding.yml");
        UUID player = UUID.randomUUID();
        Files.writeString(
                path,
                "schema-version: 99\nplayers:\n  " + player + ":\n    welcome-state: SHOWN\n");
        OnboardingStore store = new OnboardingStore(path, LOG);
        try {
            assertTrue(store.states().isEmpty());
            assertFalse(store.contains(player));
        } finally {
            store.close();
        }
        try (var stream = Files.list(tempDir)) {
            assertTrue(
                    stream.anyMatch(p -> p.getFileName().toString().startsWith("onboarding.yml.corrupt-")));
        }
        assertFalse(OnboardingStore.hasSupportedSchema(99, true));
        assertFalse(OnboardingStore.hasSupportedSchema(1, false));
        assertTrue(OnboardingStore.hasSupportedSchema(1, true));
    }

    @Test
    void missingSchemaVersionIsBackedUpAndReinitialized(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("onboarding.yml");
        UUID player = UUID.randomUUID();
        Files.writeString(path, "players:\n  " + player + ":\n    welcome-state: SHOWN\n");
        OnboardingStore store = new OnboardingStore(path, LOG);
        try {
            assertTrue(store.states().isEmpty());
        } finally {
            store.close();
        }
        try (var stream = Files.list(tempDir)) {
            assertTrue(
                    stream.anyMatch(p -> p.getFileName().toString().startsWith("onboarding.yml.corrupt-")));
        }
    }

    @Test
    void newerSnapshotWinsAfterConcurrentAsyncSaves(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("onboarding.yml");
        UUID player = UUID.randomUUID();
        OnboardingStore store = new OnboardingStore(path, LOG);
        OnboardingState state = store.getOrCreate(player, false);
        for (int i = 0; i < 20; i++) {
            store.saveAsync();
        }
        state.setStepCombat();
        store.flushSync();
        store.close();

        OnboardingStore reloaded = new OnboardingStore(path, LOG);
        try {
            assertTrue(reloaded.get(player).orElseThrow().stepCombat());
        } finally {
            reloaded.close();
        }
    }
}
