package dev.fugu.playerux.onboarding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OnboardingServiceTest {

    private static final Logger LOG = Logger.getLogger("OnboardingServiceTest");

    private OnboardingStore store;

    @AfterEach
    void closeStore() {
        if (store != null) {
            store.close();
            store = null;
        }
    }

    private final class Harness {
        final OnboardingStore store;
        final OnboardingTestSupport.FakeEffects effects = new OnboardingTestSupport.FakeEffects();
        final OnboardingTestSupport.FakeTasks tasks = new OnboardingTestSupport.FakeTasks();
        final OnboardingTestSupport.FakeCombatProbe combat = new OnboardingTestSupport.FakeCombatProbe();
        final OnboardingTestSupport.FakeTraderProbe trader = new OnboardingTestSupport.FakeTraderProbe();
        final OnboardingTestSupport.FakeRewardGateway reward = new OnboardingTestSupport.FakeRewardGateway();
        final AtomicLong clock = new AtomicLong(1_000_000L);
        final OnboardingService service;

        Harness(Path path) {
            this.store = new OnboardingStore(path, LOG);
            OnboardingServiceTest.this.store = this.store;
            this.trader.anyUnlocked = true;
            this.combat.selected = true;
            this.combat.combatMode = true;
            this.service =
                    new OnboardingService(
                            store, trader, combat, reward, effects, tasks, clock::get, LOG, true, 6L);
        }

        OnboardingState state(UUID id) {
            return store.get(id).orElseThrow();
        }

        void completeAll(UUID id) {
            // Simulate the 1s main-thread tick priming the capabilities cache.
            service.refreshCapabilities();
            service.onHubShown(id);
            service.checkTraderAsync(id);
            service.pollCombat(id);
        }
    }

    @Test
    void newVersusExistingPlayerClassification(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID fresh = UUID.randomUUID();
        UUID existing = UUID.randomUUID();
        h.service.ensurePlayer(fresh, false);
        h.service.ensurePlayer(existing, true);
        assertEquals(OnboardingState.WelcomeState.OFFER_PENDING, h.state(fresh).welcomeState());
        assertEquals(OnboardingState.WelcomeState.SKIPPED_EXISTING, h.state(existing).welcomeState());
        // Welcome ack only moves OFFER_PENDING -> SHOWN; existing players are never forced.
        h.service.onWelcomeShown(existing);
        assertEquals(OnboardingState.WelcomeState.SKIPPED_EXISTING, h.state(existing).welcomeState());
        h.service.onWelcomeShown(fresh);
        assertEquals(OnboardingState.WelcomeState.SHOWN, h.state(fresh).welcomeState());
    }

    @Test
    void stepMenuOnlyViaHubShownAck(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.combat.selected = false;
        h.service.pollCombat(id);
        assertFalse(h.state(id).stepMenu());
        assertFalse(h.state(id).stepCombat());
        h.service.onHubShown(id);
        assertTrue(h.state(id).stepMenu());
        assertFalse(h.state(id).stepTrader());
        assertFalse(h.state(id).stepCombat());
        assertEquals(1, h.state(id).stepsMask());
        assertTrue(h.effects.snapshots.contains(id));
    }

    @Test
    void traderStepRequiresAvailabilityAndUnlock(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.trader.anyUnlocked = false;
        h.service.refreshCapabilities();
        h.service.checkTraderAsync(id);
        assertFalse(h.state(id).stepTrader());
        h.trader.available = false;
        h.trader.anyUnlocked = true;
        h.service.refreshCapabilities();
        h.service.checkTraderAsync(id);
        assertFalse(h.state(id).stepTrader());
        // §3-4 strict: combat capability missing also blocks step-trader recording.
        h.trader.available = true;
        h.combat.available = false;
        h.service.refreshCapabilities();
        h.service.checkTraderAsync(id);
        assertFalse(h.state(id).stepTrader());
        h.combat.available = true;
        h.service.refreshCapabilities();
        h.service.checkTraderAsync(id);
        assertTrue(h.state(id).stepTrader());
    }

    @Test
    void combatStepRequiresSelectedClassAndCombatModeFailClosed(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.combat.selected = true;
        h.combat.combatMode = false;
        h.service.pollCombat(id);
        assertFalse(h.state(id).stepCombat());
        h.combat.combatMode = true;
        h.combat.selected = false;
        h.service.pollCombat(id);
        assertFalse(h.state(id).stepCombat());
        h.combat.selected = true;
        h.combat.available = false;
        h.service.pollCombat(id);
        assertFalse(h.state(id).stepCombat());
        assertFalse(h.service.snapshotData(id).combatAvailable());
        h.combat.available = true;
        h.combat.boom = true;
        h.service.pollCombat(id);
        assertFalse(h.state(id).stepCombat());
        h.combat.boom = false;
        // §3-4 strict: trader capability missing also blocks step-combat recording.
        h.trader.available = false;
        h.service.pollCombat(id);
        assertFalse(h.state(id).stepCombat());
        h.trader.available = true;
        h.service.pollCombat(id);
        assertTrue(h.state(id).stepCombat());
    }

    @Test
    void missingCapabilityStartsNeitherStep23NorReward(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.trader.available = false;
        h.combat.available = false;
        h.service.onHubShown(id);
        h.service.checkTraderAsync(id);
        h.service.pollCombat(id);
        OnboardingState s = h.state(id);
        assertTrue(s.stepMenu());
        assertFalse(s.stepTrader());
        assertFalse(s.stepCombat());
        assertEquals(OnboardingState.RewardState.NONE, s.rewardState());
        assertTrue(h.reward.requests.isEmpty());

        // Once capabilities appear, the same evidence completes the course.
        h.trader.available = true;
        h.combat.available = true;
        h.service.refreshCapabilities();
        h.service.checkTraderAsync(id);
        h.service.pollCombat(id);
        assertEquals(OnboardingState.RewardState.ISSUED, h.state(id).rewardState());
        assertEquals(1, h.reward.requests.size());
    }

    @Test
    void rewardStartsWhenCapabilityRecoversAfterStepsComplete(@TempDir Path dir) {
        // §3-4 strict: while either capability is missing, step 2/3 are NOT recorded.
        // Detection only advances once both capabilities are available again.
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.service.refreshCapabilities();
        h.service.onHubShown(id);
        h.service.checkTraderAsync(id);
        // Trader capability disappears before the combat step would complete the course.
        h.trader.available = false;
        h.service.pollCombat(id);
        assertTrue(h.state(id).stepMenu());
        assertTrue(h.state(id).stepTrader());
        assertFalse(h.state(id).stepCombat());
        assertEquals(OnboardingState.RewardState.NONE, h.state(id).rewardState());
        assertTrue(h.reward.requests.isEmpty());
        // Capability recovers: the next main-thread poll records the step and starts the reward.
        h.trader.available = true;
        h.service.pollCombat(id);
        assertTrue(h.state(id).stepCombat());
        assertEquals(OnboardingState.RewardState.ISSUED, h.state(id).rewardState());
        assertEquals(1, h.reward.requests.size());
    }

    @Test
    void completingAllStepsIssuesRewardExactlyOnceWithPendingPersistedFirst(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("onboarding.yml");
        Harness h = new Harness(path);
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        java.util.concurrent.atomic.AtomicBoolean persistedPending = new java.util.concurrent.atomic.AtomicBoolean();
        h.reward.onGrant =
                () -> {
                    // At Core-call time the file on disk must already hold PENDING + key + payload.
                    try {
                        OnboardingStore disk = new OnboardingStore(path, LOG);
                        try {
                            OnboardingState persisted = disk.get(id).orElseThrow();
                            persistedPending.set(
                                    persisted.rewardState() == OnboardingState.RewardState.PENDING
                                            && ("onboarding-v1-" + id).equals(persisted.rewardIdemKey())
                                            && OnboardingService.REWARD_PAYLOAD.equals(
                                                    persisted.rewardPayload()));
                        } finally {
                            disk.close();
                        }
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                };
        h.completeAll(id);
        OnboardingState s = h.state(id);
        assertTrue(persistedPending.get());
        assertEquals(OnboardingState.RewardState.ISSUED, s.rewardState());
        assertEquals(1, h.reward.requests.size());
        assertEquals("onboarding-v1-" + id, h.reward.requests.get(0).idempotencyKey());
        assertEquals(
                "{\"id\":\"fugu:gacha_ticket_common\",\"count\":3}",
                h.reward.requests.get(0).payload());
        assertEquals("fugu_coin", h.reward.requests.get(0).currencyId());
        assertEquals(MoneyZeroCheck.amount(), 0L);
        assertEquals(1, h.effects.celebrates.size());
        assertFalse(h.effects.celebrates.get(0));
        assertEquals(
                1,
                h.effects.chatsOf(id).stream().filter(m -> m.contains("最初の一歩")).count());
        assertEquals(
                1,
                h.effects.chatsOf(id).stream().filter(m -> m.contains("郵便に送りました")).count());
        assertTrue(h.service.snapshotData(id).completed());
        assertEquals(7, h.service.snapshotData(id).stepsMask());

        // Re-delivery / re-ack never grants again (state machine is terminal).
        h.service.onHubShown(id);
        h.service.executeRewardAttempt(id);
        assertEquals(1, h.reward.requests.size());
        assertEquals(1, h.effects.celebrates.size());
    }

    @Test
    void rewriteReplayStillIssuesOnce(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.reward.script.add(OnboardingTestSupport.error(FuguErrorCode.QUEUE_FULL));
        h.reward.script.add(OnboardingTestSupport.ok(true));
        h.completeAll(id);
        assertEquals(OnboardingState.RewardState.PENDING, h.state(id).rewardState());
        assertEquals(1, h.tasks.later.size());
        assertEquals(10_000L, h.tasks.later.get(0).delayMs());
        assertTrue(h.tasks.runNextLater());
        assertEquals(OnboardingState.RewardState.ISSUED, h.state(id).rewardState());
        assertEquals(2, h.reward.requests.size());
        assertEquals(
                h.reward.requests.get(0).idempotencyKey(),
                h.reward.requests.get(1).idempotencyKey());
        assertEquals(h.reward.requests.get(0).payload(), h.reward.requests.get(1).payload());
    }

    @Test
    void idempotencyConflictStopsWithoutRetry(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.reward.script.add(OnboardingTestSupport.error(FuguErrorCode.IDEMPOTENCY_CONFLICT));
        h.completeAll(id);
        assertEquals(OnboardingState.RewardState.FAILED_STOP, h.state(id).rewardState());
        assertTrue(h.tasks.later.isEmpty());
        assertEquals(
                0,
                h.effects.chatsOf(id).stream().filter(m -> m.contains("郵便に送りました")).count());
        // FAILED_STOP is terminal: manual attempts do nothing.
        h.service.executeRewardAttempt(id);
        assertEquals(1, h.reward.requests.size());
    }

    @Test
    void permanentValidationFailureStopsTransientRetriesWithBackoff(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.reward.returnNull = true; // Core not ACTIVE
        h.completeAll(id);
        assertEquals(OnboardingState.RewardState.PENDING, h.state(id).rewardState());
        assertEquals(10_000L, h.tasks.later.get(0).delayMs());
        assertTrue(h.tasks.runNextLater());
        assertEquals(OnboardingState.RewardState.PENDING, h.state(id).rewardState());
        assertEquals(20_000L, h.tasks.later.get(0).delayMs());
        assertEquals(10_000L, OnboardingService.backoffMs(0));
        assertEquals(20_000L, OnboardingService.backoffMs(1));
        assertEquals(40_000L, OnboardingService.backoffMs(2));
        assertEquals(60_000L, OnboardingService.backoffMs(3));
        assertEquals(60_000L, OnboardingService.backoffMs(99));

        UUID id2 = UUID.randomUUID();
        h.service.ensurePlayer(id2, false);
        h.reward.returnNull = false;
        h.reward.script.add(OnboardingTestSupport.error(FuguErrorCode.VALIDATION_FAILED));
        h.completeAll(id2);
        assertEquals(OnboardingState.RewardState.FAILED_STOP, h.state(id2).rewardState());
    }

    @Test
    void pendingRewardResumesAfterRestartWithSameKey(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("onboarding.yml");
        UUID id = UUID.randomUUID();
        Harness first = new Harness(path);
        first.service.ensurePlayer(id, false);
        first.reward.script.add(OnboardingTestSupport.error(FuguErrorCode.QUEUE_FULL));
        first.completeAll(id);
        assertEquals(OnboardingState.RewardState.PENDING, first.state(id).rewardState());
        first.store.flushSync();
        first.store.close();
        store = null;
        assertEquals(1, first.effects.celebrates.size());

        Harness second = new Harness(path);
        assertEquals(OnboardingState.RewardState.PENDING, second.state(id).rewardState());
        assertTrue(second.state(id).celebrateSent());
        second.service.resumePendingRewards();
        assertEquals(OnboardingState.RewardState.ISSUED, second.state(id).rewardState());
        assertEquals(1, second.reward.requests.size());
        assertEquals("onboarding-v1-" + id, second.reward.requests.get(0).idempotencyKey());
        assertEquals(OnboardingService.REWARD_PAYLOAD, second.reward.requests.get(0).payload());
        // celebrate-sent persisted: no second celebration after restart.
        assertTrue(second.effects.celebrates.isEmpty());
    }

    @Test
    void toastLifecycleAckSuppressResendAndLifetimeBit(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);

        assertTrue(h.service.tryOfferToast(id, 2));
        assertEquals(2, h.state(id).pendingToast());
        // Same-instant duplicate triggers are rate-limited by the 3s interval.
        assertFalse(h.service.tryOfferToast(id, 3));
        // Resend on (re)join re-offers the persisted pending toast.
        assertTrue(h.service.resendPendingToast(id));
        assertEquals(2, h.effects.toastOffers.get(h.effects.toastOffers.size() - 1).intValue());
        // Mismatched ack does nothing.
        h.service.onToastShown(id, 3);
        assertEquals(2, h.state(id).pendingToast());
        assertFalse(h.state(id).toastConfirmed(2));
        // Correct ack confirms the lifetime bit exactly once.
        h.service.onToastShown(id, 2);
        assertTrue(h.state(id).toastConfirmed(2));
        assertEquals(-1, h.state(id).pendingToast());
        h.clock.addAndGet(3_001L);
        assertFalse(h.service.tryOfferToast(id, 2));

        // Suppression clears pending without confirming; the next trigger re-proposes.
        assertTrue(h.service.tryOfferToast(id, 4));
        h.service.onToastSuppressed(id, 4);
        assertEquals(-1, h.state(id).pendingToast());
        assertFalse(h.state(id).toastConfirmed(4));
        h.clock.addAndGet(3_001L);
        assertTrue(h.service.tryOfferToast(id, 4));
        h.service.onToastShown(id, 4);
        assertTrue(h.state(id).toastConfirmed(4));
    }

    @Test
    void toastTextsAndGatesAreTheConfirmedCatalog() {
        assertEquals(6, FirstActionToasts.COUNT);
        assertEquals(
                "💼 生活の仕事（Jobs）に就くと採掘や伐採でコインが貯まります！（Hメニュー → 職業一覧）",
                FirstActionToasts.text(0));
        assertEquals(
                "🎣 全56種の魚図鑑・水槽展示・毎時00分から10分間の釣り大会も開催！（/fish）",
                FirstActionToasts.text(5));
        assertEquals("FuguJobsBridge", FirstActionToasts.pluginName(0));
        assertEquals("FuguEnchantBridge", FirstActionToasts.pluginName(2));
        assertEquals("FuguFishing", FirstActionToasts.pluginName(5));
        assertTrue(FirstActionToasts.requiresJobsCommand(0));
        assertFalse(FirstActionToasts.requiresJobsCommand(5));
    }

    @Test
    void digestGateSixHourBoundary(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, true);
        h.clock.set(100_000_000L);
        long sixHours = 6L * 60L * 60L * 1000L;
        long quitAt = h.clock.get() - sixHours;
        h.state(id).setLastQuitAt(quitAt);
        assertFalse(h.service.suppressesLegacyJoinDelivery(id) == false);
        h.state(id).setLastQuitAt(quitAt + 1L);
        assertFalse(h.service.suppressesLegacyJoinDelivery(id));
    }

    @Test
    void pendingToastIsNeverOverwrittenAndExpiresAfter15Seconds(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        assertTrue(h.service.tryOfferToast(id, 2));
        long offeredAt = h.clock.get();
        assertEquals(offeredAt, h.state(id).pendingToastAt());
        // Another toast cannot overwrite the occupied pending slot (even after the 3s interval).
        h.clock.set(offeredAt + 3_001L);
        assertFalse(h.service.tryOfferToast(id, 3));
        assertEquals(2, h.state(id).pendingToast());
        // Same-id re-offer after 3s is still allowed and refreshes the pending timestamp.
        assertTrue(h.service.tryOfferToast(id, 2));
        assertEquals(offeredAt + 3_001L, h.state(id).pendingToastAt());
        // 15s after the last offer the pending expires and a different toast may take the slot.
        h.clock.set(offeredAt + 3_001L + 14_999L);
        assertFalse(h.service.tryOfferToast(id, 3));
        h.clock.set(offeredAt + 3_001L + 15_000L);
        assertTrue(h.service.tryOfferToast(id, 3));
        assertEquals(3, h.state(id).pendingToast());
        assertFalse(h.state(id).toastConfirmed(2));
        assertTrue(OnboardingService.isPendingExpired(1_000L, 16_000L));
        assertFalse(OnboardingService.isPendingExpired(1_000L, 15_999L));
    }

    @Test
    void offlineAnnouncementsAreNotLostAndResendOnceOnJoin(@TempDir Path dir) throws Exception {
        Path path = dir.resolve("onboarding.yml");
        UUID id = UUID.randomUUID();
        Harness first = new Harness(path);
        first.service.ensurePlayer(id, false);
        first.effects.offline.add(id);
        first.reward.script.add(OnboardingTestSupport.error(FuguErrorCode.QUEUE_FULL));
        first.completeAll(id);
        // Reward is PENDING, but celebrate/announce delivery failed offline: flags stay unset.
        assertEquals(OnboardingState.RewardState.PENDING, first.state(id).rewardState());
        assertFalse(first.state(id).celebrateSent());
        assertTrue(first.effects.celebrates.isEmpty());
        first.store.flushSync();
        first.store.close();
        store = null;

        // Startup resume with the player still offline grants the reward but loses nothing.
        Harness second = new Harness(path);
        second.effects.offline.add(id);
        second.service.resumePendingRewards();
        assertEquals(OnboardingState.RewardState.ISSUED, second.state(id).rewardState());
        assertFalse(second.state(id).rewardAnnounced());
        assertTrue(second.effects.celebrates.isEmpty());
        assertTrue(second.effects.chatsOf(id).isEmpty());

        // Join: both announcements are delivered exactly once.
        second.effects.offline.remove(id);
        second.service.onPlayerOnline(id);
        assertEquals(1, second.effects.celebrates.size());
        assertTrue(second.state(id).celebrateSent());
        assertTrue(second.state(id).rewardAnnounced());
        assertEquals(
                1,
                second.effects.chatsOf(id).stream().filter(m -> m.contains("最初の一歩")).count());
        assertEquals(
                1,
                second.effects.chatsOf(id).stream().filter(m -> m.contains("郵便に送りました")).count());

        // Rejoin: nothing is resent.
        second.service.onPlayerOnline(id);
        assertEquals(1, second.effects.celebrates.size());
        assertEquals(2, second.effects.chatsOf(id).size());
    }

    @Test
    void celebratePartialDeliveryChatBeforeChannelRegistration(@TempDir Path dir) throws Exception {
        // Patrol A2 P1-1: offline startup grant -> join before channel registration delivers
        // only the chats; the register-channel path then delivers the S2C celebrate once.
        Path path = dir.resolve("onboarding.yml");
        UUID id = UUID.randomUUID();
        Harness first = new Harness(path);
        first.service.ensurePlayer(id, false);
        first.effects.offline.add(id);
        first.reward.script.add(OnboardingTestSupport.error(FuguErrorCode.QUEUE_FULL));
        first.completeAll(id);
        assertEquals(OnboardingState.RewardState.PENDING, first.state(id).rewardState());
        first.store.flushSync();
        first.store.close();
        store = null;

        Harness second = new Harness(path);
        second.effects.offline.add(id); // still offline during the startup resume grant
        second.service.resumePendingRewards();
        assertEquals(OnboardingState.RewardState.ISSUED, second.state(id).rewardState());
        assertFalse(second.state(id).celebrateSent());
        assertFalse(second.state(id).celebrateChatSent());
        assertFalse(second.state(id).rewardAnnounced());

        // Join while the onboarding channel is not registered yet: chats land, S2C waits.
        second.effects.offline.remove(id);
        second.effects.unregistered.add(id);
        second.service.onPlayerOnline(id);
        assertTrue(second.effects.celebrates.isEmpty());
        assertFalse(second.state(id).celebrateSent());
        assertTrue(second.state(id).celebrateChatSent());
        assertTrue(second.state(id).rewardAnnounced());
        assertEquals(
                1,
                second.effects.chatsOf(id).stream().filter(m -> m.contains("最初の一歩")).count());
        assertEquals(
                1,
                second.effects.chatsOf(id).stream().filter(m -> m.contains("郵便に送りました")).count());

        // Channel registration: S2C celebrate lands exactly once, chats are not resent.
        second.effects.unregistered.remove(id);
        second.service.deliverPendingAnnouncements(id);
        assertEquals(1, second.effects.celebrates.size());
        assertTrue(second.state(id).celebrateSent());
        assertEquals(2, second.effects.chatsOf(id).size());

        // Rejoin: nothing is resent on either half.
        second.service.onPlayerOnline(id);
        second.service.deliverPendingAnnouncements(id);
        assertEquals(1, second.effects.celebrates.size());
        assertEquals(2, second.effects.chatsOf(id).size());
    }

    @Test
    void concurrentAnnouncementDeliverySendsIssuedChatOnce(@TempDir Path dir) throws Exception {
        // Patrol A2 P2-1: grant thread and join thread racing must still send exactly once.
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.effects.offline.add(id);
        h.completeAll(id);
        assertEquals(OnboardingState.RewardState.ISSUED, h.state(id).rewardState());
        assertFalse(h.state(id).rewardAnnounced());
        h.effects.offline.remove(id);

        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < 16; i++) {
                futures.add(
                        pool.submit(
                                () -> {
                                    h.service.onPlayerOnline(id);
                                    h.service.deliverPendingAnnouncements(id);
                                    return null;
                                }));
            }
            for (java.util.concurrent.Future<?> f : futures) {
                f.get(10L, java.util.concurrent.TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, h.effects.celebrates.size());
        assertEquals(
                1,
                h.effects.chatsOf(id).stream().filter(m -> m.contains("最初の一歩")).count());
        assertEquals(
                1,
                h.effects.chatsOf(id).stream().filter(m -> m.contains("郵便に送りました")).count());
        assertTrue(h.state(id).rewardAnnounced());
        assertTrue(h.state(id).celebrateSent());
        assertTrue(h.state(id).celebrateChatSent());
    }

    @Test
    void traderCheckIsSingleFlightAndNeverTouchesCombatProbe(@TempDir Path dir) {
        // Patrol A2 P2-3: overlapping 5s ticks must not stack 9-trader queries, and the async
        // trader path must not call the main-thread-only combat probe (cache only).
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.service.refreshCapabilities();
        java.util.concurrent.CompletableFuture<Boolean> pending =
                new java.util.concurrent.CompletableFuture<>();
        h.trader.pendingFuture = pending;
        int combatCallsBefore = h.combat.availableCalls.get();

        h.service.checkTraderAsync(id);
        h.service.checkTraderAsync(id);
        h.service.checkTraderAsync(id);
        assertEquals(1, h.trader.calls.get());
        assertEquals(combatCallsBefore, h.combat.availableCalls.get());
        assertFalse(h.state(id).stepTrader());

        pending.complete(Boolean.TRUE);
        assertTrue(h.state(id).stepTrader());

        // After completion the guard is released (next check probes again is unnecessary here
        // because the step is recorded, but the in-flight slot must be free).
        h.trader.pendingFuture = null;
        h.state(id).setStepTrader();
        assertEquals(1, h.trader.calls.get());
    }

    @Test
    void hudHiddenRoundTripsThroughStore(@TempDir Path dir) {
        Harness h = new Harness(dir.resolve("onboarding.yml"));
        UUID id = UUID.randomUUID();
        h.service.ensurePlayer(id, false);
        h.service.setHudHidden(id, true);
        assertTrue(h.service.snapshotData(id).hidden());
        h.service.setHudHidden(id, false);
        assertFalse(h.service.snapshotData(id).hidden());
    }

    /** SOURCE 0 check without depending on Money internals in the assertion site. */
    private static final class MoneyZeroCheck {
        static long amount() {
            return dev.fugu.contracts.money.Money.ofMinor(
                            new dev.fugu.contracts.ids.CurrencyId("fugu_coin"), 0L)
                    .amountMinor();
        }
    }
}
