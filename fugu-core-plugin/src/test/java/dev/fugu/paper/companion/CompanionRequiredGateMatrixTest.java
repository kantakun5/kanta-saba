package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.destroystokyo.paper.profile.PlayerProfile;
import dev.fugu.companion.bridge.HandshakeGate;
import dev.fugu.companion.bridge.HandshakeRejectReason;
import dev.fugu.companion.protocol.HelloC2S;
import dev.fugu.companion.protocol.HelloS2C;
import dev.fugu.contracts.ids.ClientContractId;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.event.connection.configuration.AsyncPlayerConnectionConfigureEvent;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class CompanionRequiredGateMatrixTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void missingModRejectedWhenRequired() {
        HandshakeGate gate = new HandshakeGate();
        var result =
                gate.evaluate(
                        new HandshakeGate.HelloMessage(
                                false,
                                false,
                                "0.1.0",
                                1,
                                Set.of("hud"),
                                new ClientContractId("cc-s0-s3-v1"),
                                "deploy-s3-paper-26.2-87"),
                        new HandshakeGate.ServerContract(
                                new ClientContractId("cc-s0-s3-v1"),
                                1,
                                1,
                                "0.1.0",
                                Set.of("hud")));
        assertEquals(HandshakeGate.DisconnectReason.MISSING_MOD, result.reason());
    }

    @Test
    void bypassWhenCompanionRequiredIsFalse() {
        CompanionHandshakeListener listener = newListener(false, 200L);
        FakeConfigConn conn = new FakeConfigConn(UUID.randomUUID(), Set.of());
        listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy));
        assertNull(conn.disconnectedReason.get());
        assertEquals(0, listener.activeSessionCount());
    }

    @Test
    void acceptsEarlyProactiveConfigurationHelloImmediately() {
        CompanionHandshakeListener listener = newListener(true, 1_500L);
        FakeConfigConn conn = new FakeConfigConn(UUID.randomUUID(), Set.of());

        listener.handleInitialConfigure(conn.proxy);
        HelloC2S valid = new HelloC2S(1, 1, "0.1.0", List.of("hud", "media"), "cc-s0-s3-v1", 0L);
        listener.onPluginMessageReceived(
                CompanionHandshakeListener.HELLO_C2S_CHANNEL, conn.proxy, valid.encode());

        long t0 = System.nanoTime();
        listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        assertNull(conn.disconnectedReason.get());
        assertTrue(elapsedMs < 500L, "Early hello should be accepted immediately, elapsed=" + elapsedMs);
        assertEquals(0, listener.activeSessionCount());
    }

    @Test
    void acceptsLateConfigurationHelloArrivingDuringConfigureWait() throws Exception {
        CompanionHandshakeListener listener = newListener(true, 2_000L);
        FakeConfigConn conn = new FakeConfigConn(UUID.randomUUID(), Set.of());
        CountDownLatch entered = new CountDownLatch(1);

        Thread t =
                new Thread(
                        () -> {
                            entered.countDown();
                            listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy));
                        });
        t.start();
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        Thread.sleep(60L);
        HelloC2S valid = new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-s0-s3-v1", 0L);
        listener.onPluginMessageReceived(
                CompanionHandshakeListener.HELLO_C2S_CHANNEL, conn.proxy, valid.encode());
        t.join(2_000L);

        assertNull(conn.disconnectedReason.get());
        assertEquals(0, listener.activeSessionCount());
    }

    @Test
    void rejectsVanillaClientWithMissingModAndJapaneseGuidance() {
        CompanionHandshakeListener listener = newListener(true, 120L);
        FakeConfigConn conn = new FakeConfigConn(UUID.randomUUID(), Set.of());

        listener.handleInitialConfigure(conn.proxy);
        listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy));

        Component reason = conn.disconnectedReason.get();
        assertNotNull(reason);
        String text = PLAIN.serialize(reason);
        assertTrue(text.contains("Fugu Companion"), text);
        assertTrue(text.contains("[Fugu Companion required: MISSING_MOD]"), text);
        assertTrue(text.contains("導入"), text);
        assertEquals(0, listener.activeSessionCount());
    }

    @Test
    void rejectsVersionProtocolFeatureContractAndMalformedPayloads() {
        CompanionHandshakeListener listener = newListener(true, 300L);

        assertRejectReason(
                listener,
                new HelloC2S(1, 1, "9.9.9", List.of("hud"), "cc-s0-s3-v1", 0L).encode(),
                HandshakeRejectReason.VERSION_MISMATCH);
        assertRejectReason(
                listener,
                new HelloC2S(9, 9, "0.1.0", List.of("hud"), "cc-s0-s3-v1", 0L).encode(),
                HandshakeRejectReason.PROTOCOL_MISMATCH);
        assertRejectReason(
                listener,
                new HelloC2S(1, 1, "0.1.0", List.of(), "cc-s0-s3-v1", 0L).encode(),
                HandshakeRejectReason.FEATURE_MISMATCH);
        assertRejectReason(
                listener,
                new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-wrong", 0L).encode(),
                HandshakeRejectReason.CLIENT_CONTRACT_MISMATCH);
        assertRejectReason(
                listener, new byte[] {1, 2, 3, 4}, HandshakeRejectReason.MALFORMED_PAYLOAD);
        assertRejectReason(
                listener,
                new byte[CompanionHandshakeListener.MAX_HELLO_BYTES + 1],
                HandshakeRejectReason.MALFORMED_PAYLOAD);
    }

    @Test
    void challengeFlowRequiresMatchingNonceAndAcceptsEchoAfterProactiveHello() {
        CompanionHandshakeListener listener = newListener(true, 1_500L);
        AtomicReference<byte[]> sentChallenge = new AtomicReference<>();
        listener.setChallengeSenderForTest((connection, payload) -> sentChallenge.set(payload));

        FakeConfigConn conn =
                new FakeConfigConn(
                        UUID.randomUUID(), Set.of(CompanionHandshakeListener.HELLO_S2C_CHANNEL));
        listener.handleInitialConfigure(conn.proxy);
        assertNotNull(sentChallenge.get(), "Server should issue HelloS2C when channel is listening");
        HelloS2C challenge = HelloS2C.decode(sentChallenge.get());
        assertTrue(challenge.nonce() != 0L);

        // Proactive zero-nonce hello arrives first, then echoed-nonce reply.
        HelloC2S proactive = new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-s0-s3-v1", 0L);
        listener.onPluginMessageReceived(
                CompanionHandshakeListener.HELLO_C2S_CHANNEL, conn.proxy, proactive.encode());
        HelloC2S echoed =
                new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-s0-s3-v1", challenge.nonce());
        listener.onPluginMessageReceived(
                CompanionHandshakeListener.HELLO_C2S_CHANNEL, conn.proxy, echoed.encode());

        listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy));
        assertNull(conn.disconnectedReason.get());
    }

    @Test
    void challengeFlowRejectsWrongNonZeroNonce() {
        CompanionHandshakeListener listener = newListener(true, 500L);
        AtomicReference<byte[]> sentChallenge = new AtomicReference<>();
        listener.setChallengeSenderForTest((connection, payload) -> sentChallenge.set(payload));

        FakeConfigConn conn =
                new FakeConfigConn(
                        UUID.randomUUID(), Set.of(CompanionHandshakeListener.HELLO_S2C_CHANNEL));
        listener.handleInitialConfigure(conn.proxy);
        HelloS2C challenge = HelloS2C.decode(sentChallenge.get());
        long badNonce = challenge.nonce() ^ 0x55AA55AAL;
        if (badNonce == 0L || badNonce == challenge.nonce()) {
            badNonce = challenge.nonce() + 7L;
        }
        HelloC2S wrongNonce =
                new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-s0-s3-v1", badNonce);
        listener.onPluginMessageReceived(
                CompanionHandshakeListener.HELLO_C2S_CHANNEL, conn.proxy, wrongNonce.encode());

        listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy));
        Component reason = conn.disconnectedReason.get();
        assertNotNull(reason);
        assertTrue(PLAIN.serialize(reason).contains("NONCE_MISMATCH"));
    }

    @Test
    void clientDisconnectAbortsWaitWithoutSendingDisconnect() throws Exception {
        CompanionHandshakeListener listener = newListener(true, 5_000L);
        UUID id = UUID.randomUUID();
        FakeConfigConn conn = new FakeConfigConn(id, Set.of());
        listener.handleInitialConfigure(conn.proxy);

        Thread t = new Thread(() -> listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy)));
        long t0 = System.nanoTime();
        t.start();
        Thread.sleep(60L);
        conn.connected.set(false);
        listener.handleConnectionClose(id);
        t.join(2_000L);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);

        assertTrue(elapsedMs < 1_000L, "Disconnect should abort wait early, elapsed=" + elapsedMs);
        assertNull(conn.disconnectedReason.get());
        assertEquals(0, listener.activeSessionCount());
    }

    @Test
    void concurrentSameUuidNonModConnectionsAreBothRejectedFailClosed() throws Exception {
        CompanionHandshakeListener listener = newListener(true, 180L);
        UUID sharedUuid = UUID.randomUUID();
        FakeConfigConn conn1 = new FakeConfigConn(sharedUuid, Set.of());
        FakeConfigConn conn2 = new FakeConfigConn(sharedUuid, Set.of());

        listener.handleInitialConfigure(conn1.proxy);
        Thread t1 = new Thread(() -> listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn1.proxy)));
        t1.start();
        Thread.sleep(40L);

        // Second concurrent connection with the same UUID must NOT cause conn1 to bypass fail-open.
        listener.handleInitialConfigure(conn2.proxy);
        Thread t2 = new Thread(() -> listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn2.proxy)));
        t2.start();

        t1.join(3_000L);
        t2.join(3_000L);
        assertNotNull(conn1.disconnectedReason.get(), "conn1 must be rejected fail-closed");
        assertNotNull(conn2.disconnectedReason.get(), "conn2 must be rejected fail-closed");
        assertTrue(PLAIN.serialize(conn1.disconnectedReason.get()).contains("MISSING_MOD"));
        assertTrue(PLAIN.serialize(conn2.disconnectedReason.get()).contains("MISSING_MOD"));
        assertEquals(0, listener.activeSessionCount());
    }

    @Test
    void stopDuringConfigureWaitRejectsConnectedClientFailClosed() throws Exception {
        CompanionHandshakeListener listener = newListener(true, 5_000L);
        FakeConfigConn conn = new FakeConfigConn(UUID.randomUUID(), Set.of());
        listener.handleInitialConfigure(conn.proxy);

        Thread t = new Thread(() -> listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy)));
        t.start();
        Thread.sleep(60L);
        listener.stop();
        t.join(2_000L);

        Component reason = conn.disconnectedReason.get();
        assertNotNull(reason, "Connected session must be disconnected fail-closed on stop()");
        assertTrue(PLAIN.serialize(reason).contains("TIMEOUT"));
        assertEquals(0, listener.activeSessionCount());
    }

    @Test
    void lateZeroNonceProactiveHelloDoesNotOverwriteValidChallengeEcho() {
        CompanionHandshakeListener listener = newListener(true, 1_000L);
        AtomicReference<byte[]> sentChallenge = new AtomicReference<>();
        listener.setChallengeSenderForTest((connection, payload) -> sentChallenge.set(payload));

        FakeConfigConn conn =
                new FakeConfigConn(
                        UUID.randomUUID(), Set.of(CompanionHandshakeListener.HELLO_S2C_CHANNEL));
        listener.handleInitialConfigure(conn.proxy);
        HelloS2C challenge = HelloS2C.decode(sentChallenge.get());

        HelloC2S echoed =
                new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-s0-s3-v1", challenge.nonce());
        listener.onPluginMessageReceived(
                CompanionHandshakeListener.HELLO_C2S_CHANNEL, conn.proxy, echoed.encode());
        // Late duplicate proactive zero-nonce hello arrives after valid challenge echo.
        HelloC2S lateProactive =
                new HelloC2S(1, 1, "0.1.0", List.of("hud"), "cc-s0-s3-v1", 0L);
        listener.onPluginMessageReceived(
                CompanionHandshakeListener.HELLO_C2S_CHANNEL, conn.proxy, lateProactive.encode());

        listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy));
        assertNull(conn.disconnectedReason.get());
        assertEquals(0, listener.activeSessionCount());
    }

    private static void assertRejectReason(
            CompanionHandshakeListener listener, byte[] payload, HandshakeRejectReason expected) {
        FakeConfigConn conn = new FakeConfigConn(UUID.randomUUID(), Set.of());
        listener.handleInitialConfigure(conn.proxy);
        listener.onPluginMessageReceived(
                CompanionHandshakeListener.HELLO_C2S_CHANNEL, conn.proxy, payload);
        listener.onConfigure(new AsyncPlayerConnectionConfigureEvent(conn.proxy));
        Component reason = conn.disconnectedReason.get();
        assertNotNull(reason, "Expected disconnect for " + expected);
        assertTrue(
                PLAIN.serialize(reason).contains("[Fugu Companion required: " + expected.name() + "]"),
                "Unexpected reason: " + PLAIN.serialize(reason));
        assertEquals(0, listener.activeSessionCount());
    }

    private static CompanionHandshakeListener newListener(boolean required, long timeoutMs) {
        return new CompanionHandshakeListener(
                Logger.getLogger("test"),
                required,
                timeoutMs,
                "0.1.0",
                List.of("hud"),
                "cc-s0-s3-v1",
                "deploy-s3-paper-26.2-87");
    }

    private static final class FakeConfigConn {
        final UUID id;
        final Set<String> listeningChannels;
        final AtomicBoolean connected = new AtomicBoolean(true);
        final AtomicReference<Component> disconnectedReason = new AtomicReference<>();
        final PlayerConfigurationConnection proxy;

        FakeConfigConn(UUID id, Set<String> listeningChannels) {
            this.id = id;
            this.listeningChannels = listeningChannels;
            PlayerProfile profile =
                    (PlayerProfile)
                            Proxy.newProxyInstance(
                                    PlayerProfile.class.getClassLoader(),
                                    new Class<?>[] {PlayerProfile.class},
                                    (p, m, args) -> {
                                        if ("getId".equals(m.getName())) return id;
                                        if ("getName".equals(m.getName())) return "fugubot1";
                                        return defaultValue(m.getReturnType());
                                    });
            this.proxy =
                    (PlayerConfigurationConnection)
                            Proxy.newProxyInstance(
                                    PlayerConfigurationConnection.class.getClassLoader(),
                                    new Class<?>[] {PlayerConfigurationConnection.class},
                                    (p, m, args) -> {
                                        return switch (m.getName()) {
                                            case "getProfile" -> profile;
                                            case "isConnected" -> connected.get();
                                            case "getListeningPluginChannels" -> listeningChannels;
                                            case "disconnect" -> {
                                                disconnectedReason.set((Component) args[0]);
                                                connected.set(false);
                                                yield null;
                                            }
                                            case "equals" -> p == args[0];
                                            case "hashCode" -> System.identityHashCode(p);
                                            case "toString" -> "FakeConfigConn[" + id + "]";
                                            default -> defaultValue(m.getReturnType());
                                        };
                                    });
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) return false;
            if (type == int.class) return 0;
            if (type == long.class) return 0L;
            return null;
        }
    }
}
