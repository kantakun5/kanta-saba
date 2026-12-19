package dev.fugu.chatai.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.actionbar.LeaseToken;
import dev.fugu.api.actionbar.SessionRef;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * Additional-design section 5 / section 8 arbitration cases. Rendering is never asserted:
 * renew results are server-acceptance signals only, and {@code false} never proves the
 * client did or did not draw. Direct {@code sendActionBar} calls are counted on the fake
 * player and must stay at zero in every case.
 */
class ActionBarLeaseTest {

    private static final long START_NANOS = 1_000_000_000L;
    private static final long SECOND_NANOS = 1_000_000_000L;

    /** Records direct sends so tests can prove this adapter never sends directly. */
    private static final class FakePlayer {
        final Player proxy;
        final UUID uuid = UUID.randomUUID();
        final AtomicInteger directSends = new AtomicInteger();

        FakePlayer() {
            this.proxy =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (ref, method, args) ->
                                            switch (method.getName()) {
                                                case "getUniqueId" -> uuid;
                                                case "getName" -> "tester";
                                                case "isOnline" -> true;
                                                case "sendActionBar" -> {
                                                    directSends.incrementAndGet();
                                                    yield null;
                                                }
                                                case "equals" -> ref == args[0];
                                                case "hashCode" -> System.identityHashCode(ref);
                                                case "toString" -> "FakePlayer(test)";
                                                default -> {
                                                    Class<?> type = method.getReturnType();
                                                    if (type == boolean.class) {
                                                        yield false;
                                                    }
                                                    if (type == int.class) {
                                                        yield 0;
                                                    }
                                                    if (type == long.class) {
                                                        yield 0L;
                                                    }
                                                    yield null;
                                                }
                                            });
        }
    }

    private static final class FakeGateway implements ActionBarLease.Gateway {
        boolean free = true;
        boolean acquireToken = true;
        boolean renewResult = true;
        Throwable throwOnIsFree;
        Throwable throwOnAcquire;
        Throwable throwOnRenew;
        Throwable throwOnRelease;
        int isFreeCalls;
        int acquireCalls;
        int renewCalls;
        int releaseCalls;
        long lastTtl = Long.MIN_VALUE;
        LeaseToken lastAcquired;
        Component lastRenewText;
        final List<LeaseToken> releasedTokens = new ArrayList<>();
        private final UUID playerId;

        FakeGateway(UUID playerId) {
            this.playerId = playerId;
        }

        private static void maybeThrow(Throwable error) {
            if (error == null) {
                return;
            }
            if (error instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (error instanceof LinkageError linkage) {
                throw linkage;
            }
            throw new IllegalStateException(error);
        }

        @Override
        public boolean isFree(Player player) {
            isFreeCalls++;
            maybeThrow(throwOnIsFree);
            return free;
        }

        @Override
        public Optional<LeaseToken> acquire(Player player, Component firstText, long ttlMs) {
            acquireCalls++;
            lastTtl = ttlMs;
            maybeThrow(throwOnAcquire);
            if (!acquireToken) {
                return Optional.empty();
            }
            lastAcquired = mint(playerId);
            return Optional.of(lastAcquired);
        }

        @Override
        public boolean renew(Player player, LeaseToken token, Component text) {
            renewCalls++;
            lastRenewText = text;
            maybeThrow(throwOnRenew);
            return renewResult;
        }

        @Override
        public void release(Player player, LeaseToken token) {
            releaseCalls++;
            releasedTokens.add(token);
            maybeThrow(throwOnRelease);
        }
    }

    /** {@code LeaseToken.issue} is package-private in fugu-core-api; mint via reflection. */
    private static LeaseToken mint(UUID playerId) {
        try {
            Method issue =
                    LeaseToken.class.getDeclaredMethod("issue", SessionRef.class, String.class);
            issue.setAccessible(true);
            return (LeaseToken)
                    issue.invoke(
                            null,
                            new SessionRef(playerId, 1L, 1L),
                            ActionBarLease.OWNER);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("test token minting failed", ex);
        }
    }

    private static Optional<ActionBarLease> start(
            FakeGateway gateway, FakePlayer player, UUID requestId) {
        return ActionBarLease.tryStart(
                gateway, requestId, player.proxy, Component.text("思考中..."), 100L, START_NANOS);
    }

    @Test
    void ownerConstantAndLimitsAreFixed() {
        assertEquals("FuguChatAi", ActionBarLease.OWNER);
        assertEquals(30_000L, ActionBarLease.MAX_DISPLAY_MS);
        assertEquals(4L, ActionBarLease.MIN_RENEW_INTERVAL_TICKS);
    }

    @Test
    void freeBarAcquiresExactlyOnceAndHoldsToken() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        UUID requestId = UUID.randomUUID();

        var lease = start(gateway, player, requestId);
        assertTrue(lease.isPresent());
        assertTrue(lease.get().isHeld());
        assertEquals(requestId, lease.get().requestId());
        assertSame(player.proxy, lease.get().player());
        assertEquals(1, gateway.isFreeCalls);
        assertEquals(1, gateway.acquireCalls);
        assertEquals(2_000L, gateway.lastTtl);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void existingOtherOwnerMeansNoInitialSend() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        gateway.free = false; // verified status is ACTIVE (other owner), never NONE

        assertTrue(start(gateway, player, UUID.randomUUID()).isEmpty());
        assertEquals(0, gateway.acquireCalls, "must not steal an existing lease");
        assertEquals(0, gateway.renewCalls);
        assertEquals(0, gateway.releaseCalls);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void blankOrNullFirstTextNeverConsultsGateway() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        UUID requestId = UUID.randomUUID();

        assertTrue(
                ActionBarLease.tryStart(
                                gateway, requestId, player.proxy, Component.text("   "), 1L, START_NANOS)
                        .isEmpty());
        assertTrue(
                ActionBarLease.tryStart(
                                gateway, requestId, player.proxy, Component.empty(), 1L, START_NANOS)
                        .isEmpty());
        assertTrue(
                ActionBarLease.tryStart(gateway, requestId, player.proxy, null, 1L, START_NANOS)
                        .isEmpty());
        assertEquals(0, gateway.isFreeCalls);
        assertEquals(0, gateway.acquireCalls);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void indeterminateComponentIsSendable() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        var lease =
                ActionBarLease.tryStart(
                        gateway,
                        UUID.randomUUID(),
                        player.proxy,
                        Component.translatable("chat.type.text"),
                        5L,
                        START_NANOS);
        assertTrue(lease.isPresent());
        assertEquals(1, gateway.acquireCalls);
    }

    @Test
    void nullArgumentsFailClosed() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        assertTrue(
                ActionBarLease.tryStart(
                                null, UUID.randomUUID(), player.proxy, Component.text("x"), 1L, 0L)
                        .isEmpty());
        assertTrue(
                ActionBarLease.tryStart(
                                gateway, null, player.proxy, Component.text("x"), 1L, 0L)
                        .isEmpty());
        assertTrue(
                ActionBarLease.tryStart(
                                gateway, UUID.randomUUID(), null, Component.text("x"), 1L, 0L)
                        .isEmpty());
        assertEquals(0, gateway.acquireCalls);
    }

    @Test
    void acquireRefusalMeansChatOnly() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        gateway.acquireToken = false;
        assertTrue(start(gateway, player, UUID.randomUUID()).isEmpty());
        assertEquals(1, gateway.isFreeCalls);
        assertEquals(1, gateway.acquireCalls);
        assertEquals(0, gateway.renewCalls);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void renewRequiresFourTicksSinceInitialSend() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        ActionBarLease lease = start(gateway, player, UUID.randomUUID()).orElseThrow();

        assertFalse(lease.renew(Component.text("調査中..."), 103L, START_NANOS + SECOND_NANOS));
        assertEquals(0, gateway.renewCalls, "too-early renew must not reach the gateway");
        assertTrue(lease.isHeld(), "interval rejection does not stop the lease");

        assertTrue(lease.renew(Component.text("調査中..."), 104L, START_NANOS + SECOND_NANOS));
        assertEquals(1, gateway.renewCalls);

        // The successful renew resets the interval origin.
        assertFalse(lease.renew(Component.text("回答作成中..."), 107L, START_NANOS + 2 * SECOND_NANOS));
        assertEquals(1, gateway.renewCalls);
        assertTrue(
                lease.renew(Component.text("回答作成中..."), 108L, START_NANOS + 2 * SECOND_NANOS));
        assertEquals(2, gateway.renewCalls);
    }

    @Test
    void terminalWithinFourTicksOmitsBarRenewButReleasesOwnToken() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        ActionBarLease lease = start(gateway, player, UUID.randomUUID()).orElseThrow();

        // Completion lands inside the 4-tick interval: no bar completion is sent,
        // chat proceeds immediately, and only this lease's token is released.
        assertFalse(lease.renew(Component.text("完了"), 102L, START_NANOS + 1));
        assertEquals(0, gateway.renewCalls);
        lease.release();
        assertEquals(1, gateway.releaseCalls);
        assertEquals(List.of(gateway.lastAcquired), gateway.releasedTokens);
        assertFalse(lease.isHeld());
    }

    @Test
    void renewAllowedJustUnderThirtySecondsAndRejectedAtThirty() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        ActionBarLease lease = start(gateway, player, UUID.randomUUID()).orElseThrow();

        long justUnder = START_NANOS + ActionBarLease.MAX_DISPLAY_MS * 1_000_000L - 1L;
        assertTrue(lease.renew(Component.text("回答作成中..."), 200L, justUnder));
        assertEquals(1, gateway.renewCalls);

        FakePlayer player2 = new FakePlayer();
        FakeGateway gateway2 = new FakeGateway(player2.uuid);
        ActionBarLease lease2 = start(gateway2, player2, UUID.randomUUID()).orElseThrow();
        long atBoundary = START_NANOS + ActionBarLease.MAX_DISPLAY_MS * 1_000_000L;
        assertFalse(lease2.renew(Component.text("回答作成中..."), 200L, atBoundary));
        assertEquals(0, gateway2.renewCalls, "30s boundary must not send");
        assertFalse(lease2.isHeld(), "expired window stops the lease permanently");
        assertFalse(
                lease2.renew(Component.text("回答作成中..."), 300L, atBoundary + SECOND_NANOS));
        assertEquals(0, gateway2.renewCalls, "no re-acquire/retry after expiry");
        // Release of the own token is still attempted exactly once.
        lease2.release();
        assertEquals(1, gateway2.releaseCalls);
    }

    @Test
    void gatewayRenewFalseStopsPermanentlyWithoutReacquire() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        ActionBarLease lease = start(gateway, player, UUID.randomUUID()).orElseThrow();

        gateway.renewResult = false; // e.g. another owner took over / generation switched
        assertFalse(lease.renew(Component.text("調査中..."), 200L, START_NANOS + SECOND_NANOS));
        assertEquals(1, gateway.renewCalls);
        assertFalse(lease.isHeld());

        gateway.renewResult = true; // even if the gateway would accept again, no retry
        assertFalse(lease.renew(Component.text("調査中..."), 300L, START_NANOS + 2 * SECOND_NANOS));
        assertEquals(1, gateway.renewCalls);
        assertEquals(1, gateway.acquireCalls, "never re-acquires");
    }

    @Test
    void blankRenewNeverSendsAndStopsLease() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        ActionBarLease lease = start(gateway, player, UUID.randomUUID()).orElseThrow();
        assertFalse(lease.renew(Component.text(" "), 200L, START_NANOS + SECOND_NANOS));
        assertEquals(0, gateway.renewCalls);
        assertFalse(lease.isHeld());
        assertEquals(0, player.directSends.get());
    }

    @Test
    void releaseIsIdempotentAndOnlyOwnToken() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        ActionBarLease lease = start(gateway, player, UUID.randomUUID()).orElseThrow();
        LeaseToken ownToken = gateway.lastAcquired;

        lease.release();
        lease.release();
        lease.release();
        assertEquals(1, gateway.releaseCalls);
        assertEquals(List.of(ownToken), gateway.releasedTokens);
        assertFalse(lease.isHeld());
        assertFalse(lease.renew(Component.text("調査中..."), 500L, START_NANOS + SECOND_NANOS));
        assertEquals(0, gateway.renewCalls, "no renew after release");
    }

    @Test
    void releaseStillAttemptedAfterRenewFailure() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        ActionBarLease lease = start(gateway, player, UUID.randomUUID()).orElseThrow();
        gateway.renewResult = false;
        assertFalse(lease.renew(Component.text("調査中..."), 200L, START_NANOS + SECOND_NANOS));
        lease.release();
        assertEquals(1, gateway.releaseCalls);
        assertEquals(List.of(gateway.lastAcquired), gateway.releasedTokens);
    }

    @Test
    void gatewayFailuresFailClosedToChatOnly() {
        FakePlayer player = new FakePlayer();

        FakeGateway freeThrows = new FakeGateway(player.uuid);
        freeThrows.throwOnIsFree = new IllegalStateException("core gone");
        assertTrue(start(freeThrows, player, UUID.randomUUID()).isEmpty());
        assertEquals(0, freeThrows.acquireCalls);

        FakeGateway acquireThrows = new FakeGateway(player.uuid);
        acquireThrows.throwOnAcquire = new NoSuchMethodError("old API");
        assertTrue(start(acquireThrows, player, UUID.randomUUID()).isEmpty());

        FakeGateway renewThrows = new FakeGateway(player.uuid);
        ActionBarLease lease = start(renewThrows, player, UUID.randomUUID()).orElseThrow();
        renewThrows.throwOnRenew = new NoClassDefFoundError("ActionBarOutbox");
        assertFalse(lease.renew(Component.text("調査中..."), 200L, START_NANOS + SECOND_NANOS));
        assertFalse(lease.isHeld());

        FakeGateway releaseThrows = new FakeGateway(player.uuid);
        ActionBarLease lease2 = start(releaseThrows, player, UUID.randomUUID()).orElseThrow();
        releaseThrows.throwOnRelease = new IllegalStateException("stop");
        lease2.release(); // must not throw
        assertEquals(1, releaseThrows.releaseCalls);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void oldRequestCleanupDoesNotTouchNewerLease() {
        FakePlayer player = new FakePlayer();
        FakeGateway gateway = new FakeGateway(player.uuid);
        ActionBarLease oldLease = start(gateway, player, UUID.randomUUID()).orElseThrow();
        LeaseToken oldToken = gateway.lastAcquired;
        ActionBarLease newLease = start(gateway, player, UUID.randomUUID()).orElseThrow();
        LeaseToken newToken = gateway.lastAcquired;

        oldLease.release();
        assertEquals(List.of(oldToken), gateway.releasedTokens);
        assertTrue(newLease.isHeld(), "stale cleanup must not stop the newer request");
        assertTrue(
                newLease.renew(
                        Component.text("回答作成中..."), 200L, START_NANOS + SECOND_NANOS));
        newLease.release();
        assertEquals(List.of(oldToken, newToken), gateway.releasedTokens);
        assertEquals(0, player.directSends.get());
    }

    @Test
    void defaultOutboxGatewayIsDisabledChatOnly() {
        FakePlayer player = new FakePlayer();
        UUID requestId = UUID.randomUUID();
        assertTrue(
                ActionBarLease.tryStart(
                                ActionBarLease.outboxGateway(),
                                requestId,
                                player.proxy,
                                Component.text("思考中..."),
                                1L,
                                START_NANOS)
                        .isEmpty());
        assertEquals(0, player.directSends.get());
    }

    @Test
    void approvedOutboxGatewayWithoutVerifiedCoreStillFailsClosed() {
        // No Bukkit server / no registered canonical service in the unit-test JVM:
        // status is UNAVAILABLE (never NONE), so tryStart must stay chat-only and
        // must never fall back to a direct send.
        FakePlayer player = new FakePlayer();
        assertTrue(
                ActionBarLease.tryStart(
                                ActionBarLease.outboxGateway(true),
                                UUID.randomUUID(),
                                player.proxy,
                                Component.text("思考中..."),
                                1L,
                                START_NANOS)
                        .isEmpty());
        assertEquals(0, player.directSends.get());
    }

    @Test
    void disabledOutboxGatewayDirectCallsAreInert() {
        FakePlayer player = new FakePlayer();
        ActionBarLease.Gateway gateway = ActionBarLease.outboxGateway(false);
        assertFalse(gateway.isFree(player.proxy));
        assertTrue(gateway.acquire(player.proxy, Component.text("x"), 2_000L).isEmpty());
        gateway.release(player.proxy, mint(player.uuid)); // must not throw or send
        assertEquals(0, player.directSends.get());
    }
}
