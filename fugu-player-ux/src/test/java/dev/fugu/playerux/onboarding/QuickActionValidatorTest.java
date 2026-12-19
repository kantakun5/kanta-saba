package dev.fugu.playerux.onboarding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class QuickActionValidatorTest {

    private static final class Builder {
        boolean targetResolved = true;
        boolean targetIsSelf;
        boolean actorSpectator;
        boolean targetSpectator;
        boolean actorCanSeeTarget = true;
        boolean targetHasNpcMetadata;
        boolean sameWorld = true;
        boolean restrictedWorld;
        boolean combatSpiAvailable = true;
        boolean combatQueryFailed;
        boolean actorInCombatMode;
        boolean actorInCombat;
        boolean targetInCombatMode;
        boolean targetInCombat;
        boolean actorRiding;
        boolean targetRiding;
        boolean actorDead;
        boolean targetDead;
        double distanceSquared = 9.0d;
        boolean lineOfSightBlocked;
        double viewDot = 1.0d;

        QuickActionValidator.Input build() {
            return new QuickActionValidator.Input(
                    targetResolved, targetIsSelf, actorSpectator, targetSpectator, actorCanSeeTarget,
                    targetHasNpcMetadata, sameWorld, restrictedWorld, combatSpiAvailable,
                    combatQueryFailed, actorInCombatMode, actorInCombat, targetInCombatMode,
                    targetInCombat, actorRiding, targetRiding, actorDead, targetDead,
                    distanceSquared, lineOfSightBlocked, viewDot);
        }
    }

    private static Optional<QuickActionWireCodec.ResultCode> decide(
            java.util.function.Consumer<Builder> tweak) {
        Builder b = new Builder();
        tweak.accept(b);
        return QuickActionValidator.decide(b.build());
    }

    private static final QuickActionWireCodec.ResultCode UNAVAILABLE =
            QuickActionWireCodec.ResultCode.UNAVAILABLE;

    @Test
    void happyPathAndDistanceBoundary() {
        assertEquals(Optional.empty(), decide(b -> {}));
        assertEquals(Optional.empty(), decide(b -> b.distanceSquared = 25.0d));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.TOO_FAR),
                decide(b -> b.distanceSquared = 25.000_001d));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.TOO_FAR),
                decide(b -> b.distanceSquared = 36.0d));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.TOO_FAR),
                decide(b -> b.distanceSquared = Double.NaN));
    }

    @Test
    void identityAndVisibilityRejectionsAreUnavailable() {
        assertEquals(Optional.of(UNAVAILABLE), decide(b -> b.targetResolved = false));
        assertEquals(Optional.of(UNAVAILABLE), decide(b -> b.targetIsSelf = true));
        assertEquals(Optional.of(UNAVAILABLE), decide(b -> b.actorSpectator = true));
        assertEquals(Optional.of(UNAVAILABLE), decide(b -> b.targetSpectator = true));
        assertEquals(Optional.of(UNAVAILABLE), decide(b -> b.actorCanSeeTarget = false));
        assertEquals(Optional.of(UNAVAILABLE), decide(b -> b.targetHasNpcMetadata = true));
        assertEquals(Optional.of(UNAVAILABLE), decide(b -> b.sameWorld = false));
        assertEquals(Optional.of(UNAVAILABLE), QuickActionValidator.decide(null));
    }

    @Test
    void restrictedCombatRidingDeadAndLosRejections() {
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.RESTRICTED),
                decide(b -> b.restrictedWorld = true));
        // Restricted wins over combat (world gate first).
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.RESTRICTED),
                decide(b -> {
                    b.restrictedWorld = true;
                    b.combatSpiAvailable = false;
                }));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.COMBAT),
                decide(b -> b.combatSpiAvailable = false));
        // Patrol A2 P2-2: a failed/thrown combat query is fail-closed COMBAT, never "not in combat".
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.COMBAT),
                decide(b -> b.combatQueryFailed = true));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.COMBAT),
                decide(b -> b.actorInCombatMode = true));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.COMBAT),
                decide(b -> b.actorInCombat = true));
        // Target-side combat also refuses (patrol fix: both parties are checked).
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.COMBAT),
                decide(b -> b.targetInCombatMode = true));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.COMBAT),
                decide(b -> b.targetInCombat = true));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.BLOCKED),
                decide(b -> b.actorRiding = true));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.BLOCKED),
                decide(b -> b.targetRiding = true));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.BLOCKED),
                decide(b -> b.actorDead = true));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.BLOCKED),
                decide(b -> b.targetDead = true));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.BLOCKED),
                decide(b -> b.lineOfSightBlocked = true));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.BLOCKED),
                decide(b -> b.viewDot = 0.5d));
        // NaN view dot fails closed.
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.BLOCKED),
                decide(b -> b.viewDot = Double.NaN));
        assertEquals(
                Optional.empty(),
                decide(b -> b.viewDot = QuickActionValidator.MIN_VIEW_DOT));
        // Distance is reported before LOS when both fail.
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.TOO_FAR),
                decide(b -> {
                    b.distanceSquared = 100.0d;
                    b.lineOfSightBlocked = true;
                }));
    }

    @Test
    void restrictedWorldNames() {
        assertTrue(QuickActionValidator.isRestrictedWorldName("fugu_raid"));
        assertTrue(QuickActionValidator.isRestrictedWorldName("fugu_raid_3"));
        assertTrue(QuickActionValidator.isRestrictedWorldName("fugu_hunt_arena"));
        assertFalse(QuickActionValidator.isRestrictedWorldName("world"));
        assertFalse(QuickActionValidator.isRestrictedWorldName("fugu_hunt_arena_2"));
        assertFalse(QuickActionValidator.isRestrictedWorldName(null));
    }

    @Test
    void lineOfSightEitherSegmentBlockedAndTightTolerance() {
        // Patrol fix: either segment blocked refuses (previously both segments had to block).
        assertTrue(QuickActionBridge.eitherBlocked(true, false));
        assertTrue(QuickActionBridge.eitherBlocked(false, true));
        assertTrue(QuickActionBridge.eitherBlocked(true, true));
        assertFalse(QuickActionBridge.eitherBlocked(false, false));
        // A block just in front of the target (0.5m before it) now counts as blocking...
        assertTrue(QuickActionBridge.segmentBlocked(4.5d, 5.0d));
        // ...while a hit within the 0.1 tolerance of the target point does not.
        assertFalse(QuickActionBridge.segmentBlocked(4.95d, 5.0d));
        assertFalse(QuickActionBridge.segmentBlocked(5.0d, 5.0d));
        assertTrue(QuickActionBridge.segmentBlocked(0.0d, 5.0d));
        assertEquals(
                Optional.of(QuickActionWireCodec.ResultCode.BLOCKED),
                decide(b -> b.lineOfSightBlocked = true));
    }

    @Test
    void initialSyncGuardIsOneShotUntilCleared() {
        InitialSyncGuard guard = new InitialSyncGuard();
        UUID id = UUID.randomUUID();
        assertTrue(guard.tryMark(id));
        assertFalse(guard.tryMark(id));
        assertTrue(guard.contains(id));
        guard.clear(id);
        assertFalse(guard.contains(id));
        assertTrue(guard.tryMark(id));
        assertFalse(guard.tryMark(null));
    }

    @Test
    void traderSyncFallbackContinuesPastPerTraderFailures() {
        PlayerId pid = new PlayerId(UUID.randomUUID().toString());
        TraderStateService firstThrows =
                new TraderStateService() {
                    @Override
                    public State get(PlayerId playerId, String traderId) {
                        return new State(0, null, null, null);
                    }

                    @Override
                    public int addReputation(
                            PlayerId playerId, String traderId, int delta, Instant nowUtc) {
                        return 0;
                    }

                    @Override
                    public boolean completeDelivery(
                            PlayerId playerId,
                            String traderId,
                            String periodId,
                            String orderKey,
                            Instant nowUtc) {
                        return false;
                    }

                    @Override
                    public int purchased(
                            PlayerId playerId, String traderId, String itemKey, String periodId) {
                        return 0;
                    }

                    @Override
                    public boolean tryRecordPurchase(
                            PlayerId playerId,
                            String traderId,
                            String itemKey,
                            String periodId,
                            int limit,
                            Instant nowUtc) {
                        return false;
                    }

                    @Override
                    public void reset(PlayerId playerId, String traderId) {}

                    @Override
                    public boolean isUnlocked(PlayerId playerId, String traderId) {
                        if ("weapons".equals(traderId)) {
                            throw new IllegalStateException("per-trader failure");
                        }
                        return "food".equals(traderId);
                    }
                };
        // The weapons exception must not stop the remaining traders from being checked.
        assertTrue(
                OnboardingSpiBindings.anyUnlockedSyncFallback(
                        firstThrows, pid, List.of("weapons", "food", "armor")));
        assertFalse(
                OnboardingSpiBindings.anyUnlockedSyncFallback(
                        firstThrows, pid, List.of("weapons", "armor")));
        assertFalse(
                OnboardingSpiBindings.anyUnlockedSyncFallback(
                        null, pid, List.of("weapons")));
    }

    @Test
    void fixedCommandTableAndPayRefusal() {
        assertEquals(Optional.of("/chinchiro bob"), QuickActionValidator.commandFor(0, "bob"));
        assertEquals(Optional.of("/cointoss bob"), QuickActionValidator.commandFor(1, "bob"));
        assertEquals(Optional.of("/trade bob"), QuickActionValidator.commandFor(2, "bob"));
        assertEquals(Optional.empty(), QuickActionValidator.commandFor(3, "bob"));
        assertEquals(
                Optional.of("/party invite bob"), QuickActionValidator.commandFor(4, "bob"));
        assertEquals(Optional.empty(), QuickActionValidator.commandFor(5, "bob"));
        assertEquals(Optional.empty(), QuickActionValidator.commandFor(-1, "bob"));
        assertEquals(Optional.empty(), QuickActionValidator.commandFor(0, ""));
        assertEquals(Optional.empty(), QuickActionValidator.commandFor(0, null));
    }

    @Test
    void capabilitiesNeverIncludePay() {
        assertEquals(0, QuickActionValidator.capabilities(false, false, false, false));
        assertEquals(0x17, QuickActionValidator.capabilities(true, true, true, true));
        assertEquals(0x01, QuickActionValidator.capabilities(true, false, false, false));
        assertEquals(0x10, QuickActionValidator.capabilities(false, false, false, true));
        assertEquals(
                0,
                QuickActionValidator.capabilities(true, true, true, true)
                        & QuickActionWireCodec.CAP_PAY);
    }

    @Test
    void combatQueryFactsFailClosedOnExceptions() {
        UUID actor = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        OnboardingPorts.CombatProbe throwingOnTarget =
                new OnboardingPorts.CombatProbe() {
                    @Override
                    public boolean available() {
                        return true;
                    }

                    @Override
                    public boolean hasSelectedClass(UUID playerId) {
                        return true;
                    }

                    @Override
                    public boolean isCombatMode(UUID playerId) {
                        if (target.equals(playerId)) {
                            throw new IllegalStateException("target query boom");
                        }
                        return false;
                    }

                    @Override
                    public boolean isInCombat(UUID playerId) {
                        return false;
                    }
                };
        QuickActionBridge.CombatFacts failed =
                QuickActionBridge.queryCombatFacts(throwingOnTarget, actor, target);
        assertTrue(failed.available());
        assertTrue(failed.queryFailed());

        OnboardingPorts.CombatProbe throwingAvailable =
                new OnboardingPorts.CombatProbe() {
                    @Override
                    public boolean available() {
                        throw new IllegalStateException("available boom");
                    }

                    @Override
                    public boolean hasSelectedClass(UUID playerId) {
                        return false;
                    }

                    @Override
                    public boolean isCombatMode(UUID playerId) {
                        return false;
                    }

                    @Override
                    public boolean isInCombat(UUID playerId) {
                        return false;
                    }
                };
        QuickActionBridge.CombatFacts unavailable =
                QuickActionBridge.queryCombatFacts(throwingAvailable, actor, target);
        assertFalse(unavailable.available());
        assertTrue(unavailable.queryFailed());

        QuickActionBridge.CombatFacts noProbe =
                QuickActionBridge.queryCombatFacts(null, actor, target);
        assertFalse(noProbe.available());
        assertTrue(noProbe.queryFailed());

        OnboardingPorts.CombatProbe healthy =
                new OnboardingPorts.CombatProbe() {
                    @Override
                    public boolean available() {
                        return true;
                    }

                    @Override
                    public boolean hasSelectedClass(UUID playerId) {
                        return true;
                    }

                    @Override
                    public boolean isCombatMode(UUID playerId) {
                        return actor.equals(playerId);
                    }

                    @Override
                    public boolean isInCombat(UUID playerId) {
                        return false;
                    }
                };
        QuickActionBridge.CombatFacts ok =
                QuickActionBridge.queryCombatFacts(healthy, actor, target);
        assertTrue(ok.available());
        assertFalse(ok.queryFailed());
        assertTrue(ok.actorInCombatMode());
        assertFalse(ok.targetInCombatMode());
    }

    @Test
    void sessionsTtlSingleConsumptionReplacementAndRateLimit() {
        AtomicLong clock = new AtomicLong(5_000L);
        AtomicLong ids = new AtomicLong(100L);
        QuickActionSessions sessions =
                new QuickActionSessions(clock::get, now -> ids.incrementAndGet());
        UUID actor = UUID.randomUUID();
        UUID target = UUID.randomUUID();

        QuickActionSessions.Session first =
                sessions.create(actor, target, 42, "bob", UUID.randomUUID());
        assertTrue(first.sessionId() != 0L);
        assertTrue(sessions.findValid(actor, first.sessionId()).isPresent());
        assertTrue(sessions.findValid(actor, first.sessionId() + 1).isEmpty());
        assertTrue(sessions.findValid(UUID.randomUUID(), first.sessionId()).isEmpty());

        // New OPEN replaces the old session.
        QuickActionSessions.Session second =
                sessions.create(actor, target, 42, "bob", UUID.randomUUID());
        assertTrue(sessions.findValid(actor, first.sessionId()).isEmpty());
        // Double-tap: exactly one consumption succeeds.
        assertTrue(sessions.consume(actor, second.sessionId()).isPresent());
        assertTrue(sessions.consume(actor, second.sessionId()).isEmpty());
        assertTrue(sessions.findValid(actor, second.sessionId()).isEmpty());

        // TTL: valid at 29,999ms, expired at exactly 30,000ms.
        QuickActionSessions.Session third =
                sessions.create(actor, target, 42, "bob", UUID.randomUUID());
        clock.addAndGet(29_999L);
        assertTrue(sessions.findValid(actor, third.sessionId()).isPresent());
        clock.addAndGet(1L);
        assertTrue(sessions.findValid(actor, third.sessionId()).isEmpty());

        // Zero-generating ids still produce a non-zero session id.
        QuickActionSessions zeroSessions = new QuickActionSessions(clock::get, now -> 0L);
        assertTrue(zeroSessions.create(actor, target, 1, "bob", UUID.randomUUID()).sessionId() != 0L);

        // 500ms OPEN rate limit.
        assertTrue(sessions.tryPassOpenRateLimit(actor));
        assertFalse(sessions.tryPassOpenRateLimit(actor));
        clock.addAndGet(499L);
        assertFalse(sessions.tryPassOpenRateLimit(actor));
        clock.addAndGet(1L);
        assertTrue(sessions.tryPassOpenRateLimit(actor));

        sessions.clearPlayer(actor);
        assertEquals(0, sessions.size());
        assertTrue(sessions.tryPassOpenRateLimit(actor));
    }
}
