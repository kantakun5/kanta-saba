package dev.fugu.map.gateway;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.JukeboxMapSnapshotSpi;
import dev.fugu.map.FuguMapPlugin;
import dev.fugu.api.map.MapActorMotionListener;
import dev.fugu.map.core.protocol.MapGatewayHmacAuth;
import dev.fugu.map.core.protocol.MapGatewayStreamCodec;
import dev.fugu.map.core.protocol.MapProtocolConstants;
import dev.fugu.map.whisper.UnifiedWhisperService;
import dev.fugu.map.whisper.WebViewerRegistry;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InternalGatewayServerTest {
    private static final String DEPLOYMENT = "test-deploy";
    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    private Path dir;
    private InternalGatewayServer server;
    private TestClient client;

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("fugu-map-gateway-test");
        Path secretFile = dir.resolve("map-gateway.secret");
        Files.writeString(secretFile, SECRET, StandardCharsets.UTF_8);
        server = new InternalGatewayServer(secretFile, false, DEPLOYMENT, 0,
                () -> "FULL-SYNC-PAYLOAD".getBytes(StandardCharsets.UTF_8),
                (method, fields) -> {
                    Map<String, String> out = new LinkedHashMap<>();
                    out.put("ok", "true");
                    out.put("method", method);
                    out.put("echo", fields.getOrDefault("value", ""));
                    return out;
                });
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (client != null) {
            client.close();
            client = null;
        }
        if (server != null) {
            server.close();
            server = null;
        }
    }

    @Test
    void handshakeCompletesBidirectionalHmacThenFullSyncAckEstablishes() throws Exception {
        client = new TestClient(server.actualPort());
        MapGatewayStreamCodec.Frame paperChallenge = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.AUTH_CHALLENGE, paperChallenge.op());
        assertEquals(32, paperChallenge.nonce().length);

        // Answer Paper's challenge, then issue our own GATEWAY challenge.
        client.answerPaperChallenge(paperChallenge);
        MapGatewayStreamCodec.Frame paperResponse = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE, paperResponse.op());
        assertTrue(client.verifyPaperResponse(paperResponse));

        MapGatewayStreamCodec.Frame fullSync = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, fullSync.op());
        assertArrayEquals("FULL-SYNC-PAYLOAD".getBytes(StandardCharsets.UTF_8), fullSync.payload());
        assertFalse(server.isEstablished(), "stream must not establish before FULL_SYNC_ACK");

        client.writeFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, "full-sync", new byte[0], new byte[0], new byte[0]);
        await(() -> server.isEstablished(), "server established after FULL_SYNC_ACK");
        assertTrue(server.isAuthenticated());
    }

    @Test
    void forgedAuthResponseMacIsRejectedAndDisconnected() throws Exception {
        client = new TestClient(server.actualPort());
        MapGatewayStreamCodec.Frame paperChallenge = client.readFrame();
        byte[] gatewayNonce = MapGatewayHmacAuth.generateNonce();
        client.writeFrame(MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE, paperChallenge.correlationId(),
                gatewayNonce, new byte[32], new byte[0]);
        assertEof(client);
        await(() -> !server.hasActiveConnection(), "forged peer disconnected");
    }

    @Test
    void reflectedOwnNonceChallengeIsRejected() throws Exception {
        client = new TestClient(server.actualPort());
        MapGatewayStreamCodec.Frame paperChallenge = client.readFrame();
        // Answer Paper's challenge correctly, but then reflect Paper's own nonce back
        // as the gateway challenge instead of issuing a fresh one.
        MapGatewayHmacAuth.Challenge paperRecord = new MapGatewayHmacAuth.Challenge(
                paperChallenge.nonce(), paperChallenge.deploymentId(), paperChallenge.timestampMs(),
                MapGatewayHmacAuth.Role.PAPER);
        byte[] gatewayNonce = MapGatewayHmacAuth.generateNonce();
        byte[] mac = client.auth.computeResponse(paperRecord, gatewayNonce, System.currentTimeMillis());
        client.writeFrame(MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE, paperChallenge.correlationId(),
                gatewayNonce, mac, new byte[0]);
        client.writeFrame(MapGatewayStreamCodec.GatewayOp.AUTH_CHALLENGE, "reflect",
                paperChallenge.nonce(), new byte[0], new byte[0]);
        assertEof(client);
    }

    @Test
    void preAuthOrdinaryFrameIsRejected() throws Exception {
        client = new TestClient(server.actualPort());
        client.readFrame(); // Paper challenge
        client.writeFrame(MapGatewayStreamCodec.GatewayOp.HEARTBEAT, "early", new byte[0], new byte[0], new byte[0]);
        assertEof(client);
    }

    @Test
    void revocationPushAndMotionForwardAfterEstablish() throws Exception {
        client = establishClient();
        UUID revoked = UUID.randomUUID();
        assertTrue(server.pushRevocation(revoked, "12345", "BANNED", 999L));
        MapGatewayStreamCodec.Frame revocation = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.REVOCATION, revocation.op());
        Map<String, String> fields = GatewayPayloadCodec.decodeFields(revocation.payload());
        assertEquals(revoked.toString(), fields.get("mcUuid"));
        assertEquals("12345", fields.get("discordId"));
        assertEquals("BANNED", fields.get("reason"));
        assertEquals("999", fields.get("occurredAtMs"));

        MapActorMotionListener.ActorMotionEvent motion = new MapActorMotionListener.ActorMotionEvent(
                UUID.randomUUID(), MapActorMotionListener.ActorMotionOp.PLAY, "dash", 1.5f, 0,
                List.of(new MapActorMotionListener.MotionTargetPoint(1f, 2f, 3f)), 4242L);
        assertTrue(server.pushActorMotion(motion));
        MapGatewayStreamCodec.Frame delta = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, delta.op());
        Map<String, String> motionFields = GatewayPayloadCodec.decodeFields(delta.payload());
        assertEquals("dash", motionFields.get("motionId"));
        assertEquals("PLAY", motionFields.get("op"));
    }

    @Test
    void pushMeshDeltaCarriesWorldNameInCorrelationId() throws Exception {
        client = establishClient();
        byte[] meshBytes = "FM3D-SAMPLE".getBytes(StandardCharsets.UTF_8);

        assertTrue(server.pushMeshDelta("world_nether", meshBytes));
        MapGatewayStreamCodec.Frame nether = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.MESH_DELTA, nether.op());
        assertEquals("mesh:world_nether", nether.correlationId());
        assertArrayEquals(meshBytes, nether.payload());

        assertTrue(server.pushMeshDelta(meshBytes));
        MapGatewayStreamCodec.Frame legacy = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.MESH_DELTA, legacy.op());
        assertEquals("mesh", legacy.correlationId());
        assertArrayEquals(meshBytes, legacy.payload());

        assertTrue(server.pushMeshDelta("   ", meshBytes));
        MapGatewayStreamCodec.Frame blank = client.readFrame();
        assertEquals("mesh", blank.correlationId());
    }

    @Test
    void rpcIsSuppressedBeforeAckAndDispatchedAfter() throws Exception {
        client = new TestClient(server.actualPort());
        MapGatewayStreamCodec.Frame paperChallenge = client.readFrame();
        client.answerPaperChallenge(paperChallenge);
        client.readFrame(); // AUTH_RESPONSE
        MapGatewayStreamCodec.Frame fullSync = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, fullSync.op());

        Map<String, String> request = new LinkedHashMap<>();
        request.put("method", "echo");
        request.put("value", "hello-gateway");
        byte[] payload = GatewayPayloadCodec.encodeFields(request);
        client.writeFrame(MapGatewayStreamCodec.GatewayOp.RPC_REQUEST, "rpc-early", new byte[0], new byte[0], payload);
        client.socket.setSoTimeout(400);
        assertThrows(SocketTimeoutException.class, client::readFrame,
                "RPC before FULL_SYNC_ACK must be suppressed");
        client.socket.setSoTimeout(3_000);

        client.writeFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, "full-sync", new byte[0], new byte[0], new byte[0]);
        await(() -> server.isEstablished(), "established after ACK");
        client.writeFrame(MapGatewayStreamCodec.GatewayOp.RPC_REQUEST, "rpc-1", new byte[0], new byte[0], payload);
        MapGatewayStreamCodec.Frame response = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, response.op());
        assertEquals("rpc-1", response.correlationId());
        Map<String, String> responseFields = GatewayPayloadCodec.decodeFields(response.payload());
        assertEquals("true", responseFields.get("ok"));
        assertEquals("hello-gateway", responseFields.get("echo"));
    }

    @Test
    void pushBeforeEstablishedReturnsFalseAndPovRevokedUsesDeltaState() throws Exception {
        assertFalse(server.pushDeltaState(new byte[] {1}));
        assertFalse(server.pushRevocation(UUID.randomUUID(), "1", "BANNED", 1L));
        assertFalse(server.pushPovRevoked(UUID.randomUUID(), UUID.randomUUID(), "visibility_changed", 1L));
        assertFalse(server.pushWebWhisper("Alice", UUID.randomUUID(), "hi"));

        client = new TestClient(server.actualPort());
        MapGatewayStreamCodec.Frame paperChallenge = client.readFrame();
        client.answerPaperChallenge(paperChallenge);
        client.readFrame(); // AUTH_RESPONSE
        assertEquals(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, client.readFrame().op());
        // Handshake in progress (no ACK yet): pushes must still be refused and not pollute.
        assertFalse(server.pushPovRevoked(UUID.randomUUID(), UUID.randomUUID(), "early", 2L));
        client.socket.setSoTimeout(400);
        assertThrows(SocketTimeoutException.class, client::readFrame, "no frame may leak before ACK");
        client.socket.setSoTimeout(3_000);

        client.writeFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, "full-sync", new byte[0], new byte[0], new byte[0]);
        await(() -> server.isEstablished(), "established");
        UUID viewer = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        assertTrue(server.pushPovRevoked(viewer, target, "visibility_changed", 7_777L));
        MapGatewayStreamCodec.Frame pov = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, pov.op(),
                "POV revocation must be DELTA_STATE, never REVOCATION");
        Map<String, String> fields = GatewayPayloadCodec.decodeFields(pov.payload());
        assertEquals("pov_revoked", fields.get("_kind"));
        assertEquals(viewer.toString(), fields.get("viewerUuid"));
        assertEquals(target.toString(), fields.get("targetUuid"));
        assertEquals("7777", fields.get("serverTimeMs"));
    }

    @Test
    void secondConcurrentConnectionIsRejectedWhileFirstStaysEstablished() throws Exception {
        client = establishClient();
        TestClient second = new TestClient(server.actualPort());
        try {
            assertEof(second);
        } finally {
            second.close();
        }
        assertTrue(server.isEstablished(), "first connection must survive the rejected second peer");
        assertTrue(server.pushRevocation(UUID.randomUUID(), "9", "UNLINKED", 5L));
        assertEquals(MapGatewayStreamCodec.GatewayOp.REVOCATION, client.readFrame().op());
    }

    @Test
    void fullSyncAckTimeoutDisconnectsDespiteHeartbeatSpam() throws Exception {
        Path secret = dir.resolve("aux-ack.secret");
        Files.writeString(secret, SECRET, StandardCharsets.UTF_8);
        try (InternalGatewayServer aux = new InternalGatewayServer(secret, false, DEPLOYMENT, 0,
                () -> new byte[0], (method, fields) -> Map.of("ok", "true"),
                System::currentTimeMillis, 60_000L, 60_000L, 700L)) {
            aux.start();
            TestClient spam = new TestClient(aux.actualPort());
            try {
                MapGatewayStreamCodec.Frame paperChallenge = spam.readFrame();
                spam.answerPaperChallenge(paperChallenge);
                spam.readFrame(); // AUTH_RESPONSE
                assertEquals(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, spam.readFrame().op());
                // Never ACK; spam HEARTBEATs well past the 700ms auth timeout.
                for (int i = 0; i < 40; i++) {
                    try {
                        spam.writeFrame(MapGatewayStreamCodec.GatewayOp.HEARTBEAT, "spam",
                                new byte[0], new byte[0], new byte[0]);
                    } catch (IOException ignored) {
                        break;
                    }
                    Thread.sleep(50L);
                }
                // Disconnect may surface as EOF or RST (unread heartbeat bytes in flight).
                assertThrows(IOException.class, spam::readFrame, "server must disconnect after ACK timeout");
            } finally {
                spam.close();
            }
        }
    }

    @Test
    void oversizedRpcResponseShrinksToErrorAndSocketSurvives() throws Exception {
        Path secret = dir.resolve("aux-rpc.secret");
        Files.writeString(secret, SECRET, StandardCharsets.UTF_8);
        InternalGatewayServer.RpcDispatcher dispatcher = (method, fields) -> {
            Map<String, String> out = new LinkedHashMap<>();
            if ("big".equals(fields.get("value"))) {
                for (int i = 0; i < 300; i++) {
                    out.put("field." + i, "v" + i);
                }
                return out;
            }
            out.put("ok", "true");
            out.put("echo", fields.getOrDefault("value", ""));
            return out;
        };
        try (InternalGatewayServer aux = new InternalGatewayServer(secret, false, DEPLOYMENT, 0,
                () -> new byte[0], dispatcher)) {
            aux.start();
            TestClient c = new TestClient(aux.actualPort());
            try {
                MapGatewayStreamCodec.Frame paperChallenge = c.readFrame();
                c.answerPaperChallenge(paperChallenge);
                c.readFrame();
                c.readFrame(); // FULL_SYNC
                c.writeFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, "full-sync",
                        new byte[0], new byte[0], new byte[0]);
                long deadline = System.currentTimeMillis() + 3_000L;
                while (!aux.isEstablished() && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20L);
                }
                assertTrue(aux.isEstablished());

                Map<String, String> big = new LinkedHashMap<>();
                big.put("method", "echo");
                big.put("value", "big");
                c.writeFrame(MapGatewayStreamCodec.GatewayOp.RPC_REQUEST, "rpc-big",
                        new byte[0], new byte[0], GatewayPayloadCodec.encodeFields(big));
                Map<String, String> shrunk = GatewayPayloadCodec.decodeFields(c.readFrame().payload());
                assertEquals("false", shrunk.get("ok"));
                assertEquals("rpc_response_too_large", shrunk.get("error"));

                Map<String, String> small = new LinkedHashMap<>();
                small.put("method", "echo");
                small.put("value", "still-alive");
                c.writeFrame(MapGatewayStreamCodec.GatewayOp.RPC_REQUEST, "rpc-small",
                        new byte[0], new byte[0], GatewayPayloadCodec.encodeFields(small));
                Map<String, String> echo = GatewayPayloadCodec.decodeFields(c.readFrame().payload());
                assertEquals("true", echo.get("ok"));
                assertEquals("still-alive", echo.get("echo"));
            } finally {
                c.close();
            }
        }
    }

    @Test
    void nonLoopbackGatewayHostIsRejectedAtConstruction() throws Exception {
        Path secret = dir.resolve("host.secret");
        Files.writeString(secret, SECRET, StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> new InternalGatewayServer(
                secret, false, DEPLOYMENT, "0.0.0.0", 0, null, null));
    }

    @Test
    void webViewerRpcJoinLeaveSyncMaintainRegistry() {
        WebViewerRegistry viewers = new WebViewerRegistry();
        PaperGatewayRpc rpc = new PaperGatewayRpc(() -> null, () -> null, null, viewers);
        UUID uuid = UUID.randomUUID();
        Map<String, String> joined = rpc.dispatch(PaperGatewayRpc.METHOD_WEB_VIEWER_JOIN,
                Map.of("uuid", uuid.toString(), "name", "§aBadName"));
        assertEquals("true", joined.get("ok"));
        assertEquals("BadName", viewers.findByUuid(uuid).orElseThrow().name());

        assertEquals("true", rpc.dispatch(PaperGatewayRpc.METHOD_WEB_VIEWER_LEAVE,
                Map.of("uuid", uuid.toString())).get("ok"));
        assertTrue(viewers.snapshot().isEmpty());

        UUID other = UUID.randomUUID();
        Map<String, String> sync = rpc.dispatch(PaperGatewayRpc.METHOD_WEB_VIEWERS_SYNC,
                Map.of("count", "1", "viewer.0.uuid", other.toString(), "viewer.0.name", "SyncUser"));
        assertEquals("true", sync.get("ok"));
        assertEquals(1, viewers.size());
        assertEquals("SyncUser", viewers.findByUuid(other).orElseThrow().name());
    }

    @Test
    void jukeboxRpcFiltersRestrictedWorldAndDeniesMintWithoutVisibility() {
        UUID owner = UUID.randomUUID();
        JukeboxMapSnapshotSpi.JukeboxSessionSnapshot restricted =
                new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot("restricted-1",
                        JukeboxMapSnapshotSpi.JukeboxMode.BACKPACK, owner, "Owner", "fugu_raid",
                        0, 0, 0, 16, "t", "a", "", "", 0, 0, false, new byte[0]);
        JukeboxMapSnapshotSpi.JukeboxSessionSnapshot mapped =
                new JukeboxMapSnapshotSpi.JukeboxSessionSnapshot("mapped-1",
                        JukeboxMapSnapshotSpi.JukeboxMode.PLACED, owner, "Owner", "world",
                        0, 0, 0, 16, "t", "a", "h", "c", 0, 0, false, new byte[0]);
        int[] mintCalls = {0};
        JukeboxMapSnapshotSpi spi = new JukeboxMapSnapshotSpi() {
            @Override
            public List<JukeboxMapSnapshotSpi.JukeboxSessionSnapshot> snapshotActiveSessions() {
                return List.of(restricted, mapped);
            }

            @Override
            public JukeboxMapSnapshotSpi.JukeboxReadTokenResult mintReadToken(
                    UUID viewerMcUuid, String sessionId, JukeboxMapSnapshotSpi.JukeboxMediaKind kind, long nowMs) {
                mintCalls[0]++;
                return new JukeboxMapSnapshotSpi.JukeboxReadTokenResult(true, "", "tok", "hash", 9_999L);
            }
        };
        PaperGatewayRpc rpc = new PaperGatewayRpc(() -> null, () -> spi, null, new WebViewerRegistry());

        Map<String, String> snapshot = rpc.dispatch(PaperGatewayRpc.METHOD_JUKEBOX_SNAPSHOT, Map.of());
        assertEquals("1", snapshot.get("count"), "restricted-world session must be filtered out");
        assertEquals("mapped-1", snapshot.get("session.0.sessionId"));

        Map<String, String> deniedRestricted = rpc.dispatch(PaperGatewayRpc.METHOD_JUKEBOX_MINT_TOKEN,
                Map.of("viewerUuid", UUID.randomUUID().toString(), "sessionId", "restricted-1", "kind", "AUDIO"));
        assertEquals("false", deniedRestricted.get("allowed"));
        assertEquals("restricted_world", deniedRestricted.get("denialReason"));
        assertEquals(0, mintCalls[0], "SPI must not be called for a restricted session");

        Map<String, String> deniedNoTracker = rpc.dispatch(PaperGatewayRpc.METHOD_JUKEBOX_MINT_TOKEN,
                Map.of("viewerUuid", UUID.randomUUID().toString(), "sessionId", "mapped-1", "kind", "AUDIO"));
        assertEquals("false", deniedNoTracker.get("allowed"));
        assertEquals("visibility_denied", deniedNoTracker.get("denialReason"));
        assertEquals(0, mintCalls[0], "SPI must not be called without tracker visibility");
    }

    @Test
    void oversizedPushReturnsFalseAndSocketSurvives() throws Exception {
        client = establishClient();
        assertFalse(server.pushDeltaState(new byte[MapProtocolConstants.MAX_FMG1_BYTES + 1]),
                "oversized push payload must fail closed without throwing");
        assertTrue(server.isEstablished());
        assertTrue(server.pushRevocation(UUID.randomUUID(), "1", "BANNED", 3L));
        assertEquals(MapGatewayStreamCodec.GatewayOp.REVOCATION, client.readFrame().op());
    }

    @Test
    void reconnectAfterDisconnectRestablishesWithoutStateCorruption() throws Exception {
        TestClient first = establishClient();
        first.close();
        await(() -> !server.hasActiveConnection() && !server.isEstablished(),
                "slot released after first disconnect");
        client = establishClient();
        assertTrue(server.isEstablished());
        assertTrue(server.pushPovRevoked(UUID.randomUUID(), UUID.randomUUID(), "visibility_changed", 42L));
        MapGatewayStreamCodec.Frame pov = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, pov.op());
    }

    @Test
    void jukeboxSnapshotRejectsMalformedViewerUuid() {
        PaperGatewayRpc rpc = new PaperGatewayRpc(() -> null, () -> null, null, new WebViewerRegistry());
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_JUKEBOX_SNAPSHOT,
                Map.of("viewerMcUuid", "not-a-uuid"));
        assertEquals("false", out.get("ok"));
        assertEquals("invalid_viewer_uuid", out.get("error"));
    }

    @Test
    void povRevokedDispatchOnlyNotifiesChatWhenNavCancelled() {
        java.util.List<String> calls = new ArrayList<>();
        FuguMapPlugin.dispatchPovOrNavRevoked(
                () -> calls.add("push"), () -> calls.add("nav"), () -> calls.add("chat"), false);
        assertEquals(List.of("push"), calls,
                "non-nav viewers get the gateway push only: no nav resync, no chat spam");
        calls.clear();
        FuguMapPlugin.dispatchPovOrNavRevoked(
                () -> calls.add("push"), () -> calls.add("nav"), () -> calls.add("chat"), true);
        assertEquals(List.of("push", "nav", "chat"), calls);
    }

    @Test
    void webViewerLeaveKeepsReplyWhenMcOnlineAndForgetsWhenOffline() {
        // Case 1: viewer leaves web while still online on MC -> /r history preserved.
        WhisperFixture online = new WhisperFixture(true);
        online.seedConversation();
        Map<String, String> leaveOnline = online.rpc.dispatch(PaperGatewayRpc.METHOD_WEB_VIEWER_LEAVE,
                Map.of("uuid", online.bobUuid.toString()));
        assertEquals("true", leaveOnline.get("ok"));
        assertEquals(UnifiedWhisperService.Status.DELIVERED,
                online.service.reply(online.aliceUuid, "Alice", "still reachable", 2_000L).status(),
                "web leave must not forget /r while the player is online on MC");

        // Case 2: viewer leaves web while offline on MC -> whisper state forgotten.
        WhisperFixture offline = new WhisperFixture(false);
        offline.seedConversation();
        offline.rpc.dispatch(PaperGatewayRpc.METHOD_WEB_VIEWER_LEAVE,
                Map.of("uuid", offline.bobUuid.toString()));
        assertEquals(UnifiedWhisperService.Status.NO_RECENT_CONVERSATION,
                offline.service.reply(offline.aliceUuid, "Alice", "anyone?", 2_000L).status());
    }

    /** Minimal whisper wiring for the viewer-leave regression test. */
    private static final class WhisperFixture {
        final UUID aliceUuid = UUID.randomUUID();
        final UUID bobUuid = UUID.randomUUID();
        final UnifiedWhisperService service;
        final PaperGatewayRpc rpc;

        WhisperFixture(boolean bobOnlineOnMc) {
            WebViewerRegistry viewers = new WebViewerRegistry();
            viewers.register(bobUuid, "Bob");
            UnifiedWhisperService.McUser alice = new UnifiedWhisperService.McUser(aliceUuid, "Alice");
            UnifiedWhisperService.McUser bob = new UnifiedWhisperService.McUser(bobUuid, "Bob");
            java.util.Map<String, UnifiedWhisperService.McUser> byName = new java.util.HashMap<>();
            byName.put("alice", alice);
            byName.put("bob", bob);
            java.util.Map<UUID, UnifiedWhisperService.McUser> byUuid = new java.util.HashMap<>();
            byUuid.put(aliceUuid, alice);
            byUuid.put(bobUuid, bob);
            this.service = new UnifiedWhisperService(
                    new UnifiedWhisperService.McPlayerDirectory() {
                        @Override
                        public Optional<UnifiedWhisperService.McUser> findOnlineByName(String name) {
                            return Optional.ofNullable(byName.get(name.toLowerCase(java.util.Locale.ROOT)));
                        }

                        @Override
                        public Optional<UnifiedWhisperService.McUser> findOnlineByUuid(UUID uuid) {
                            return Optional.ofNullable(byUuid.get(uuid));
                        }
                    },
                    (uuid, message) -> { },
                    (uuid, from, message) -> true,
                    viewers);
            this.rpc = new PaperGatewayRpc(() -> null, () -> null, service, viewers, null,
                    System::currentTimeMillis, null, null, PaperGatewayRpc.DIRECT_CALLER,
                    uuid -> bobOnlineOnMc && bobUuid.equals(uuid));
        }

        void seedConversation() {
            var result = service.whisper(bobUuid, "Bob", "Alice", "hi alice", 1_000L);
            if (!result.delivered()) {
                throw new IllegalStateException("seed whisper failed: " + result.status());
            }
        }
    }

    @Test
    void chatBroadcastAndEmojiCatalogPushesUseDeltaState() throws Exception {
        client = establishClient();
        assertTrue(server.pushChatBroadcast("MC", "Alice", "hello web", 12_345L));
        MapGatewayStreamCodec.Frame chat = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, chat.op());
        Map<String, String> chatFields = GatewayPayloadCodec.decodeFields(chat.payload());
        assertEquals("chat", chatFields.get("_kind"));
        assertEquals("MC", chatFields.get("source"));
        assertEquals("Alice", chatFields.get("senderName"));
        assertEquals("hello web", chatFields.get("message"));
        assertEquals("12345", chatFields.get("timestampMs"));

        var entries = java.util.List.of(
                new GatewayPayloadCodec.EmojiEntry("12345678901234567", "smile", "smile", false),
                new GatewayPayloadCodec.EmojiEntry("123456789012345678", "wave", "handwave", true));
        assertTrue(server.pushEmojiCatalog("cat-v3", entries));
        MapGatewayStreamCodec.Frame catalog = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, catalog.op());
        Map<String, String> catalogFields = GatewayPayloadCodec.decodeFields(catalog.payload());
        assertEquals("emoji_catalog", catalogFields.get("_kind"));
        assertEquals("cat-v3", catalogFields.get("version"));
        assertEquals("1", catalogFields.get("chunkCount"));
        assertEquals("12345678901234567:smile:smile:0;123456789012345678:wave:handwave:1",
                catalogFields.get("chunk.0"));
    }

    @Test
    void chatAndEmojiPushesBeforeEstablishReturnFalse() {
        assertFalse(server.pushChatBroadcast("WEB", "Alice", "hi", 1L));
        assertFalse(server.pushEmojiCatalog("v1", java.util.List.of()));
    }

    @Test
    void onEstablishedFiresOncePerConnectionAfterAckAndCanPushCatalog() throws Exception {
        java.util.concurrent.atomic.AtomicInteger establishedCalls = new java.util.concurrent.atomic.AtomicInteger();
        server.setOnEstablished(() -> {
            establishedCalls.incrementAndGet();
            server.pushEmojiCatalog("init-v1", java.util.List.of(
                    new GatewayPayloadCodec.EmojiEntry("12345678901234567", "smile", "smile", false)));
        });
        client = new TestClient(server.actualPort());
        MapGatewayStreamCodec.Frame paperChallenge = client.readFrame();
        client.answerPaperChallenge(paperChallenge);
        client.readFrame(); // AUTH_RESPONSE
        assertEquals(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, client.readFrame().op());
        assertEquals(0, establishedCalls.get(), "callback must not fire before FULL_SYNC_ACK");

        client.writeFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, "full-sync",
                new byte[0], new byte[0], new byte[0]);
        MapGatewayStreamCodec.Frame initial = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, initial.op(),
                "initial catalog push from the onEstablished callback");
        assertEquals("emoji_catalog", GatewayPayloadCodec.decodeFields(initial.payload()).get("_kind"));
        assertEquals(1, establishedCalls.get());

        // A duplicate ACK on the established stream must not re-fire the callback.
        client.writeFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, "full-sync",
                new byte[0], new byte[0], new byte[0]);
        assertTrue(server.pushChatBroadcast("MC", "Alice", "after dup ack", 9L));
        assertEquals(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, client.readFrame().op());
        Thread.sleep(300L); // give the handler loop time to consume the duplicate ACK
        assertEquals(1, establishedCalls.get(), "duplicate ACK must not re-fire onEstablished");
    }

    @Test
    void onEstablishedExceptionIsIsolatedAndStreamStaysUsable() throws Exception {
        server.setOnEstablished(() -> {
            throw new IllegalStateException("boom");
        });
        client = establishClient();
        assertTrue(server.isEstablished(), "callback failure must not tear down the stream");
        assertTrue(server.pushChatBroadcast("MC", "Alice", "still alive", 3L));
        MapGatewayStreamCodec.Frame frame = client.readFrame();
        assertEquals(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, frame.op());
        assertEquals("chat", GatewayPayloadCodec.decodeFields(frame.payload()).get("_kind"));
    }

    @Test
    void closeWithActiveConnectionFiresOnDisconnectExactlyOnce() throws Exception {
        // E-P2-06: stopInternal must notify onDisconnect when the server is closed while a peer
        // is still connected, and the connection handler's finally must not fire it a 2nd time.
        Path secret = dir.resolve("aux-disconnect.secret");
        Files.writeString(secret, SECRET, StandardCharsets.UTF_8);
        java.util.concurrent.atomic.AtomicInteger disconnectCalls = new java.util.concurrent.atomic.AtomicInteger();
        InternalGatewayServer aux = new InternalGatewayServer(secret, false, DEPLOYMENT, 0,
                () -> new byte[0], (method, fields) -> Map.of("ok", "true"));
        aux.setOnDisconnect(disconnectCalls::incrementAndGet);
        aux.start();
        TestClient c = new TestClient(aux.actualPort());
        try {
            MapGatewayStreamCodec.Frame paperChallenge = c.readFrame();
            c.answerPaperChallenge(paperChallenge);
            c.readFrame(); // AUTH_RESPONSE
            assertEquals(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, c.readFrame().op());
            c.writeFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, "full-sync",
                    new byte[0], new byte[0], new byte[0]);
            await(aux::isEstablished, "aux established");

            aux.close();
            await(() -> disconnectCalls.get() == 1, "onDisconnect fired by close()");
            assertEof(c);
            Thread.sleep(300L); // handler finally runs now; it must not re-fire
            assertEquals(1, disconnectCalls.get(), "onDisconnect must fire exactly once");

            aux.close(); // idempotent second close: still no extra notification
            Thread.sleep(100L);
            assertEquals(1, disconnectCalls.get());
        } finally {
            c.close();
            aux.close();
        }
    }

    @Test
    void productionWeakSecretIsRejectedAtStartup() throws Exception {
        Path weak = dir.resolve("weak.secret");
        Files.writeString(weak, "dev", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> new InternalGatewayServer(
                weak, true, DEPLOYMENT, 0, null, null), "literal dev secret must fail closed in production");

        Path shortFile = dir.resolve("short.secret");
        Files.writeString(shortFile, "only8chr", StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> new InternalGatewayServer(
                shortFile, true, DEPLOYMENT, 0, null, null), "8-char secret must fail closed in production");

        Path missing = dir.resolve("missing.secret");
        assertThrows(IllegalStateException.class, () -> new InternalGatewayServer(
                missing, true, DEPLOYMENT, 0, null, null), "missing secret must fail closed in production");
    }

    @Test
    void developmentMissingSecretIsAutoGeneratedAsHex() throws Exception {
        Path generated = dir.resolve("nested/generated.secret");
        InternalGatewayServer devServer = new InternalGatewayServer(
                generated, false, DEPLOYMENT, 0, null, null);
        try {
            String content = Files.readString(generated, StandardCharsets.UTF_8).trim();
            assertEquals(64, content.length());
            assertTrue(content.chars().allMatch(c -> (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')));
            assertTrue(InternalGatewayServer.isWeakProductionSecret("dev"));
            assertFalse(InternalGatewayServer.isWeakProductionSecret(SECRET));
        } finally {
            devServer.close();
        }
    }

    // ------------------------------------------------------------ helpers

    private TestClient establishClient() throws Exception {
        TestClient c = new TestClient(server.actualPort());
        MapGatewayStreamCodec.Frame paperChallenge = c.readFrame();
        c.answerPaperChallenge(paperChallenge);
        MapGatewayStreamCodec.Frame paperResponse = c.readFrame();
        assertTrue(c.verifyPaperResponse(paperResponse));
        assertEquals(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, c.readFrame().op());
        c.writeFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, "full-sync", new byte[0], new byte[0], new byte[0]);
        await(() -> server.isEstablished(), "established");
        return c;
    }

    private static void assertEof(TestClient c) throws Exception {
        c.socket.setSoTimeout(3_000);
        assertThrows(EOFException.class, c::readFrame, "server must close the connection");
    }

    private static void await(java.util.function.BooleanSupplier condition, String label) throws Exception {
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20L);
        }
        throw new AssertionError("timed out waiting for: " + label);
    }

    /** Minimal gateway-role client speaking the same bidirectional HMAC protocol. */
    static final class TestClient implements AutoCloseable {
        final Socket socket;
        final DataInputStream in;
        final DataOutputStream out;
        final MapGatewayHmacAuth auth;
        private long sequence;
        private MapGatewayHmacAuth.Challenge gatewayChallenge;

        TestClient(int port) throws IOException {
            this.socket = new Socket();
            this.socket.connect(new InetSocketAddress("127.0.0.1", port), 3_000);
            this.socket.setSoTimeout(3_000);
            this.in = new DataInputStream(socket.getInputStream());
            this.out = new DataOutputStream(socket.getOutputStream());
            this.auth = new MapGatewayHmacAuth(SECRET.getBytes(StandardCharsets.UTF_8),
                    DEPLOYMENT, MapGatewayHmacAuth.Role.GATEWAY);
        }

        MapGatewayStreamCodec.Frame readFrame() throws IOException {
            int length = in.readInt();
            if (length <= 0) {
                throw new EOFException("closed");
            }
            byte[] raw = new byte[length];
            in.readFully(raw);
            return MapGatewayStreamCodec.decode(raw);
        }

        void writeFrame(MapGatewayStreamCodec.GatewayOp op, String correlationId,
                byte[] nonce, byte[] mac, byte[] payload) throws IOException {
            MapGatewayStreamCodec.Frame frame = new MapGatewayStreamCodec.Frame(op, sequence++,
                    System.currentTimeMillis(), DEPLOYMENT, correlationId, nonce, mac, payload);
            byte[] encoded = MapGatewayStreamCodec.encode(frame);
            out.writeInt(encoded.length);
            out.write(encoded);
            out.flush();
        }

        /** Answers Paper's challenge and immediately issues our own GATEWAY challenge. */
        void answerPaperChallenge(MapGatewayStreamCodec.Frame paperChallenge) throws IOException {
            MapGatewayHmacAuth.Challenge paperRecord = new MapGatewayHmacAuth.Challenge(
                    paperChallenge.nonce(), paperChallenge.deploymentId(), paperChallenge.timestampMs(),
                    MapGatewayHmacAuth.Role.PAPER);
            byte[] gatewayNonce = MapGatewayHmacAuth.generateNonce();
            byte[] mac = auth.computeResponse(paperRecord, gatewayNonce, System.currentTimeMillis());
            writeFrame(MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE, paperChallenge.correlationId(),
                    gatewayNonce, mac, new byte[0]);
            gatewayChallenge = auth.createChallenge(System.currentTimeMillis());
            writeFrame(MapGatewayStreamCodec.GatewayOp.AUTH_CHALLENGE, "gateway-auth",
                    gatewayChallenge.nonce(), new byte[0], new byte[0]);
        }

        boolean verifyPaperResponse(MapGatewayStreamCodec.Frame paperResponse) {
            return gatewayChallenge != null && auth.verifyResponse(
                    gatewayChallenge, paperResponse.nonce(), paperResponse.mac(), System.currentTimeMillis());
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // best effort
            }
        }
    }
}
