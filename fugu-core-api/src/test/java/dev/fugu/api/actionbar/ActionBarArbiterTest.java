package dev.fugu.api.actionbar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ActionBarArbiterTest {
    private static final long ENABLE_GEN = 7L;

    private final AtomicLong now = new AtomicLong(1_000_000L);
    private final AtomicBoolean mainThread = new AtomicBoolean(true);
    private RecordingPublisher publisher;
    private ActionBarArbiter arbiter;

    private static final class RecordingPublisher implements ActionBarPublisher {
        private ActionBarPublishResult nextResult = ActionBarPublishResult.ACCEPTED;
        private RuntimeException toThrow;
        private Runnable onPublish;
        private int calls;
        private final List<Component> texts = new ArrayList<>();
        private final List<SessionRef> sessions = new ArrayList<>();

        @Override
        public ActionBarPublishResult publish(SessionRef session, Component text) {
            calls++;
            sessions.add(session);
            texts.add(text);
            if (onPublish != null) {
                onPublish.run();
            }
            if (toThrow != null) {
                throw toThrow;
            }
            return nextResult;
        }
    }

    @BeforeEach
    void setUp() {
        publisher = new RecordingPublisher();
        arbiter = new ActionBarArbiter(publisher, now::get, mainThread::get, ENABLE_GEN);
    }

    private SessionRef session(UUID playerId) {
        return new SessionRef(playerId, 1L, ENABLE_GEN);
    }

    /**
     * Direct state-map size. After {@code invalidateAll} every public operation fails closed,
     * so non-mutation off-main cannot be observed through the public API alone.
     */
    private int stateCount() {
        try {
            Field states = ActionBarArbiter.class.getDeclaredField("states");
            states.setAccessible(true);
            return ((Map<?, ?>) states.get(arbiter)).size();
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    void showAcceptedCreatesActiveLeaseWithRemainingTime() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        Component text = Component.text("hello");

        Optional<LeaseToken> token = arbiter.show("FuguCombat", ref, text, 2_000L);

        assertTrue(token.isPresent());
        assertEquals(1, publisher.calls);
        assertEquals(text, publisher.texts.get(0));
        ActionBarStatus status = arbiter.status(ref);
        assertEquals(ActionBarStatus.State.ACTIVE, status.state());
        assertEquals("FuguCombat", status.owner());
        assertEquals("L-1", status.leaseId());
        assertEquals(2_000L, status.remainingMs());

        now.addAndGet(500L);
        assertEquals(1_500L, arbiter.status(ref).remainingMs());
    }

    @Test
    void showIgnoresNullEmptyAndWhitespaceOnlyTextWithoutTouchingExistingLease() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        arbiter.show("OwnerA", ref, Component.text("first"), 5_000L);
        int callsAfterFirst = publisher.calls;

        assertTrue(arbiter.show("OwnerB", ref, null, 5_000L).isEmpty());
        assertTrue(arbiter.show("OwnerB", ref, Component.empty(), 5_000L).isEmpty());
        assertTrue(arbiter.show("OwnerB", ref, Component.text("   \t "), 5_000L).isEmpty());
        assertTrue(
                arbiter
                        .show(
                                "OwnerB",
                                ref,
                                Component.text("").append(Component.text("  ")).append(Component.empty()),
                                5_000L)
                        .isEmpty());

        assertEquals(callsAfterFirst, publisher.calls);
        ActionBarStatus status = arbiter.status(ref);
        assertEquals(ActionBarStatus.State.ACTIVE, status.state());
        assertEquals("OwnerA", status.owner());
    }

    @Test
    void showWithNonBreakingSpaceOnlyTextIsNotSent() {
        // U+00A0 is a space char but not Java whitespace, so String.isBlank() would miss it.
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("first"), 5_000L).orElseThrow();
        int callsAfterFirst = publisher.calls;

        assertTrue(arbiter.show("OwnerB", ref, Component.text("\u00A0"), 5_000L).isEmpty());
        assertTrue(
                arbiter
                        .show(
                                "OwnerB",
                                ref,
                                Component.text(" ").append(Component.text("\u00A0")),
                                5_000L)
                        .isEmpty());
        assertFalse(arbiter.renew(ref, token, Component.text("\u00A0")));

        assertEquals(callsAfterFirst, publisher.calls);
        ActionBarStatus status = arbiter.status(ref);
        assertEquals(ActionBarStatus.State.ACTIVE, status.state());
        assertEquals("OwnerA", status.owner());
    }

    @Test
    void indeterminateComponentsAreSentEvenWhenPlainTextIsEmpty() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);

        assertTrue(arbiter.show("T", ref, Component.translatable("some.key"), 2_000L).isPresent());
        assertTrue(arbiter.show("S", ref, Component.score("objective", "entry"), 2_000L).isPresent());
        assertTrue(arbiter.show("Sel", ref, Component.selector("@p"), 2_000L).isPresent());
        assertTrue(arbiter.show("K", ref, Component.keybind("key.jump"), 2_000L).isPresent());
        assertTrue(
                arbiter
                        .show(
                                "Mixed",
                                ref,
                                Component.text(" ").append(Component.translatable("k")),
                                2_000L)
                        .isPresent());
        assertEquals(5, publisher.calls);
    }

    @Test
    void acquireRequiresAcceptedFirstSendAndSupportsPostWins() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);

        LeaseToken tokenA =
                arbiter.acquire("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();
        LeaseToken tokenB =
                arbiter.acquire("OwnerB", ref, Component.text("B"), 5_000L).orElseThrow();
        assertNotEquals(tokenA, tokenB);

        // Old token lost ownership: renew fails without sending, release cannot drop B.
        int calls = publisher.calls;
        assertFalse(arbiter.renew(ref, tokenA, Component.text("A again")));
        assertEquals(calls, publisher.calls);
        arbiter.release(ref, tokenA);
        ActionBarStatus status = arbiter.status(ref);
        assertEquals(ActionBarStatus.State.ACTIVE, status.state());
        assertEquals("OwnerB", status.owner());

        assertTrue(arbiter.renew(ref, tokenB, Component.text("B again")));
    }

    @Test
    void notSentKeepsValidPreviousLeaseAndCreatesNothingWhenAbsent() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();

        publisher.nextResult = ActionBarPublishResult.NOT_SENT;
        assertTrue(arbiter.show("OwnerB", ref, Component.text("B"), 5_000L).isEmpty());
        ActionBarStatus status = arbiter.status(ref);
        assertEquals(ActionBarStatus.State.ACTIVE, status.state());
        assertEquals("OwnerA", status.owner());

        // Previously issued token still renews (publisher back to ACCEPTED).
        publisher.nextResult = ActionBarPublishResult.ACCEPTED;
        assertTrue(arbiter.renew(ref, token, Component.text("A2")));

        // No prior lease + NOT_SENT -> NONE.
        SessionRef other = session(UUID.randomUUID());
        publisher.nextResult = ActionBarPublishResult.NOT_SENT;
        assertTrue(arbiter.show("OwnerC", other, Component.text("C"), 5_000L).isEmpty());
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(other).state());
    }

    @Test
    void unknownDiscardsLeaseMarksUnavailableAndRecoversOnNextAcceptedSend() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();

        publisher.nextResult = ActionBarPublishResult.UNKNOWN;
        assertTrue(arbiter.show("OwnerB", ref, Component.text("B"), 5_000L).isEmpty());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(ref).state());
        assertEquals(ActionBarStatus.unavailable(), arbiter.status(ref));

        // Old token no longer renews; NOT_SENT does not clear the unavailable marker.
        assertFalse(arbiter.renew(ref, token, Component.text("A2")));
        publisher.nextResult = ActionBarPublishResult.NOT_SENT;
        assertTrue(arbiter.show("OwnerC", ref, Component.text("C"), 5_000L).isEmpty());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(ref).state());

        // A new explicitly accepted send recovers the session.
        publisher.nextResult = ActionBarPublishResult.ACCEPTED;
        assertTrue(arbiter.show("OwnerD", ref, Component.text("D"), 5_000L).isPresent());
        ActionBarStatus recovered = arbiter.status(ref);
        assertEquals(ActionBarStatus.State.ACTIVE, recovered.state());
        assertEquals("OwnerD", recovered.owner());
    }

    @Test
    void renewUnknownMarksUnavailable() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();

        publisher.nextResult = ActionBarPublishResult.UNKNOWN;
        assertFalse(arbiter.renew(ref, token, Component.text("A2")));
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(ref).state());
    }

    @Test
    void renewNotSentReturnsFalseAndKeepsLeaseAndDeadline() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();
        now.addAndGet(1_000L);

        publisher.nextResult = ActionBarPublishResult.NOT_SENT;
        assertFalse(arbiter.renew(ref, token, Component.text("A2")));
        ActionBarStatus status = arbiter.status(ref);
        assertEquals(ActionBarStatus.State.ACTIVE, status.state());
        assertEquals("OwnerA", status.owner());
        assertEquals(4_000L, status.remainingMs());

        // The previous token is still the current lease once sending works again.
        publisher.nextResult = ActionBarPublishResult.ACCEPTED;
        assertTrue(arbiter.renew(ref, token, Component.text("A3")));
        assertEquals(5_000L, arbiter.status(ref).remainingMs());
    }

    @Test
    void clearRecoversUnavailableSessionToNone() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();

        publisher.nextResult = ActionBarPublishResult.UNKNOWN;
        assertTrue(arbiter.show("OwnerB", ref, Component.text("B"), 5_000L).isEmpty());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(ref).state());

        arbiter.clear(ref);
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(ref).state());

        publisher.nextResult = ActionBarPublishResult.ACCEPTED;
        assertTrue(arbiter.show("OwnerC", ref, Component.text("C"), 5_000L).isPresent());
        ActionBarStatus recovered = arbiter.status(ref);
        assertEquals(ActionBarStatus.State.ACTIVE, recovered.state());
        assertEquals("OwnerC", recovered.owner());
    }

    @Test
    void publisherReceivesSameComponentInstanceForShowAndRenew() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        Component showText = Component.text("same-show");
        LeaseToken token = arbiter.show("OwnerA", ref, showText, 5_000L).orElseThrow();
        assertSame(showText, publisher.texts.get(0));

        Component renewText = Component.text("same-renew");
        assertTrue(arbiter.renew(ref, token, renewText));
        assertSame(renewText, publisher.texts.get(1));
    }

    @Test
    void publisherExceptionAndNullResultAreTreatedAsUnknown() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);

        publisher.toThrow = new IllegalStateException("boom");
        assertTrue(arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).isEmpty());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(ref).state());

        publisher.toThrow = null;
        publisher.nextResult = null;
        assertTrue(arbiter.show("OwnerB", ref, Component.text("B"), 5_000L).isEmpty());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(ref).state());
    }

    @Test
    void renewExtendsDeadlineByRememberedTtlAndRejectsAtDeadlineBoundary() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 1_000L).orElseThrow();

        now.addAndGet(900L); // 100ms left
        assertTrue(arbiter.renew(ref, token, Component.text("A2")));
        // Deadline moved to now+1000 (remembered TTL), not extended beyond it.
        assertEquals(1_000L, arbiter.status(ref).remainingMs());

        now.addAndGet(999L); // 1ms left
        assertEquals(1L, arbiter.status(ref).remainingMs());
        now.addAndGet(1L); // exactly at deadline: now < deadline is false
        assertFalse(arbiter.renew(ref, token, Component.text("A3")));
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(ref).state());
    }

    @Test
    void renewFailsAndDropsLeaseWhenOldDeadlinePassesDuringPublish() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 1_000L).orElseThrow();

        now.addAndGet(900L); // 100ms left on the old lease
        // The injected clock advances past the old deadline while publishing.
        publisher.onPublish = () -> now.addAndGet(500L);
        try {
            assertFalse(arbiter.renew(ref, token, Component.text("A2")));
        } finally {
            publisher.onPublish = null;
        }
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(ref).state());
    }

    @Test
    void renewExtendsFromTimeAfterPublishWhenStillInsideOldDeadline() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 1_000L).orElseThrow();

        now.addAndGet(500L); // 500ms left on the old lease
        publisher.onPublish = () -> now.addAndGet(100L);
        try {
            assertTrue(arbiter.renew(ref, token, Component.text("A2")));
        } finally {
            publisher.onPublish = null;
        }
        // Deadline is nowAfterPublish + remembered TTL, so a full TTL remains.
        assertEquals(1_000L, arbiter.status(ref).remainingMs());
    }

    @Test
    void renewRejectsBlankWrongTokenWrongGenerationAndExpiredLease() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 1_000L).orElseThrow();
        int calls = publisher.calls;

        assertFalse(arbiter.renew(ref, token, Component.text("  ")));
        assertFalse(arbiter.renew(ref, token, null));
        assertEquals(calls, publisher.calls);

        // Token of another session.
        SessionRef other = session(UUID.randomUUID());
        LeaseToken otherToken =
                arbiter.show("OwnerB", other, Component.text("B"), 1_000L).orElseThrow();
        assertFalse(arbiter.renew(ref, otherToken, Component.text("X")));
        assertFalse(arbiter.renew(other, token, Component.text("X")));

        // Session generation mismatch.
        SessionRef staleGen = new SessionRef(id, 99L, ENABLE_GEN);
        assertFalse(arbiter.renew(staleGen, token, Component.text("X")));
        assertFalse(arbiter.renew(null, token, Component.text("X")));
        assertFalse(arbiter.renew(ref, null, Component.text("X")));

        // Expired: renew prunes and reports NONE afterwards.
        now.addAndGet(1_001L);
        assertFalse(arbiter.renew(ref, token, Component.text("late")));
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(ref).state());
    }

    @Test
    void ttlIsClampedTo100To15000Ms() {
        assertEquals(100L, ActionBarArbiter.clampTtlMs(1L));
        assertEquals(100L, ActionBarArbiter.clampTtlMs(-5L));
        assertEquals(100L, ActionBarArbiter.clampTtlMs(100L));
        assertEquals(2_000L, ActionBarArbiter.clampTtlMs(2_000L));
        assertEquals(15_000L, ActionBarArbiter.clampTtlMs(15_000L));
        assertEquals(15_000L, ActionBarArbiter.clampTtlMs(999_999L));

        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        arbiter.show("Fast", ref, Component.text("x"), 1L);
        assertEquals(100L, arbiter.status(ref).remainingMs());
        arbiter.show("Slow", ref, Component.text("y"), 999_999L);
        assertEquals(15_000L, arbiter.status(ref).remainingMs());
    }

    @Test
    void offMainThreadCallsFailClosedWithoutSendingOrMutating() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();
        int calls = publisher.calls;

        mainThread.set(false);
        assertTrue(arbiter.show("OwnerB", ref, Component.text("B"), 5_000L).isEmpty());
        assertFalse(arbiter.renew(ref, token, Component.text("A2")));
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(ref).state());
        arbiter.release(ref, token);
        arbiter.clear(ref);
        assertEquals(calls, publisher.calls);

        mainThread.set(true);
        // Neither release nor clear took effect while off-main.
        ActionBarStatus status = arbiter.status(ref);
        assertEquals(ActionBarStatus.State.ACTIVE, status.state());
        assertEquals("OwnerA", status.owner());
    }

    @Test
    void clearRemovesOnlyTheGivenConnectionGeneration() {
        UUID id = UUID.randomUUID();
        SessionRef gen1 = new SessionRef(id, 1L, ENABLE_GEN);
        arbiter.show("OwnerA", gen1, Component.text("A"), 5_000L);

        arbiter.clear(gen1);
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(gen1).state());

        // Reconnect with a new login generation; a delayed clear of gen1 must not drop it.
        SessionRef gen2 = new SessionRef(id, 2L, ENABLE_GEN);
        arbiter.show("OwnerB", gen2, Component.text("B"), 5_000L);
        arbiter.clear(gen1);
        ActionBarStatus status = arbiter.status(gen2);
        assertEquals(ActionBarStatus.State.ACTIVE, status.state());
        assertEquals("OwnerB", status.owner());

        arbiter.clear(gen2);
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(gen2).state());
    }

    @Test
    void invalidateAllStopsAcceptingAndReportsUnavailable() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();
        int calls = publisher.calls;

        arbiter.invalidateAll();

        assertTrue(arbiter.isInvalidated());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(ref).state());
        assertTrue(arbiter.show("OwnerB", ref, Component.text("B"), 5_000L).isEmpty());
        assertFalse(arbiter.renew(ref, token, Component.text("A2")));
        assertEquals(calls, publisher.calls);
    }

    @Test
    void invalidateAllOffMainThreadSetsFlagOnlyWithoutMutatingStateOrSending() {
        // The disable path is assumed to be called on the main thread, but an off-main
        // call must stay safe-side: only the volatile flag is set, the state map is not
        // mutated, nothing is sent, and later main-thread operations are rejected.
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();
        int calls = publisher.calls;
        assertEquals(1, stateCount());

        mainThread.set(false);
        arbiter.invalidateAll();
        assertTrue(arbiter.isInvalidated());
        assertEquals(calls, publisher.calls);
        assertEquals(1, stateCount());

        mainThread.set(true);
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(ref).state());
        assertTrue(arbiter.show("OwnerB", ref, Component.text("B"), 5_000L).isEmpty());
        assertFalse(arbiter.renew(ref, token, Component.text("A2")));
        assertEquals(calls, publisher.calls);
    }

    @Test
    void statusDistinguishesUnknownSessionAndStaleEnableGeneration() {
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(session(UUID.randomUUID())).state());
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(null).state());
        SessionRef staleEnable = new SessionRef(UUID.randomUUID(), 1L, ENABLE_GEN + 1L);
        assertEquals(ActionBarStatus.State.UNAVAILABLE, arbiter.status(staleEnable).state());
        assertTrue(arbiter.show("X", staleEnable, Component.text("x"), 1_000L).isEmpty());
        assertEquals(0, publisher.calls);
    }

    @Test
    void ownerIsNormalizedForDisplayAndTokenStaysRedacted() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);

        LeaseToken first = arbiter.show(null, ref, Component.text("A"), 1_000L).orElseThrow();
        assertEquals("unknown", arbiter.status(ref).owner());
        assertEquals("unknown", first.owner());

        arbiter.show("   ", ref, Component.text("B"), 1_000L);
        assertEquals("unknown", arbiter.status(ref).owner());

        String longOwner = "x".repeat(50);
        arbiter.show(longOwner, ref, Component.text("C"), 1_000L);
        assertEquals(32, arbiter.status(ref).owner().length());

        arbiter.show("  Trimmed  ", ref, Component.text("D"), 1_000L);
        assertEquals("Trimmed", arbiter.status(ref).owner());

        LeaseToken token = arbiter.show("Owner", ref, Component.text("E"), 1_000L).orElseThrow();
        assertEquals("ActionBarLeaseToken(redacted)", token.toString());
        assertFalse(token.toString().contains(id.toString()));
        assertFalse(token.toString().contains(arbiter.status(ref).leaseId()));
        assertTrue(token.matchesSession(ref));
        assertFalse(token.matchesSession(session(UUID.randomUUID())));
    }

    @Test
    void releaseOnlyRemovesCurrentToken() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        LeaseToken token =
                arbiter.show("OwnerA", ref, Component.text("A"), 5_000L).orElseThrow();

        arbiter.release(ref, null);
        arbiter.release(null, token);
        assertEquals(ActionBarStatus.State.ACTIVE, arbiter.status(ref).state());

        arbiter.release(ref, token);
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(ref).state());
        assertNull(arbiter.status(ref).owner());
        assertNull(arbiter.status(ref).leaseId());
    }

    @Test
    void separatePlayersAreIndependentAndNotSentPrunesExpiredLease() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        SessionRef refA = session(a);
        SessionRef refB = session(b);
        arbiter.show("OwnerA", refA, Component.text("A"), 1_000L);
        arbiter.show("OwnerB", refB, Component.text("B"), 1_000L);

        arbiter.clear(refA);
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(refA).state());
        assertEquals(ActionBarStatus.State.ACTIVE, arbiter.status(refB).state());

        // B's lease expired; a NOT_SENT show must not resurrect it.
        now.addAndGet(2_000L);
        publisher.nextResult = ActionBarPublishResult.NOT_SENT;
        assertTrue(arbiter.show("OwnerC", refB, Component.text("C"), 1_000L).isEmpty());
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(refB).state());
    }

    @Test
    void leaseDoesNotExpireWithoutMonotonicClockAdvancing() {
        UUID id = UUID.randomUUID();
        SessionRef ref = session(id);
        arbiter.show("OwnerA", ref, Component.text("A"), 100L);
        // Wall-clock time passing is irrelevant: only the injected supplier drives expiry.
        assertEquals(ActionBarStatus.State.ACTIVE, arbiter.status(ref).state());
        now.addAndGet(100L); // exactly at the deadline
        assertEquals(ActionBarStatus.State.NONE, arbiter.status(ref).state());
    }
}
