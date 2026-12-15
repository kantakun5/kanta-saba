package dev.fugu.map.gateway.paper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.mesh.GreedySectionMesher;
import dev.fugu.map.core.mesh.MapMesh3DCodec;
import dev.fugu.map.core.mesh.MeshBlockFacing;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.protocol.MapGatewayHmacAuth;
import dev.fugu.map.core.protocol.MapGatewayStreamCodec;
import dev.fugu.map.core.protocol.MapProtocolConstants;
import dev.fugu.map.gateway.auth.DiscordOAuthService;
import dev.fugu.map.gateway.proxy.MeshDiskCache;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaperStreamClientTest {
    private static final String DEPLOYMENT = "test-deploy";
    private static final byte[] SECRET = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final byte[] DAILY_SALT = "daily-salt-0123456789abcdef01234".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path tempDir;

    @Test
    void rejectsNonLoopbackHostFailClosed() {
        GatewayWorldState worldState = new GatewayWorldState();
        assertThrows(IllegalStateException.class, () -> new PaperStreamClient(
                "192.0.2.10", 8790, SECRET, DEPLOYMENT, worldState, null, null));
    }

    @Test
    void gatewayPayloadWireBoundsAndUtf8Validation() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("method", "identity.memberCheck");
        fields.put("discordId", "123456789012345678");
        byte[] encoded = GatewayPayloadWire.encodeFields(fields);
        assertEquals(fields, GatewayPayloadWire.decodeFields(encoded));

        Map<String, String> tooMany = new LinkedHashMap<>();
        for (int i = 0; i <= GatewayPayloadWire.MAX_FIELDS; i++) {
            tooMany.put("k" + i, "v");
        }
        assertThrows(IllegalArgumentException.class, () -> GatewayPayloadWire.encodeFields(tooMany));

        byte[] withTrailing = new byte[encoded.length + 1];
        System.arraycopy(encoded, 0, withTrailing, 0, encoded.length);
        assertThrows(IllegalArgumentException.class, () -> GatewayPayloadWire.decodeFields(withTrailing));

        byte[] badUtf8 = new byte[] {0, 0, 0, 1, 0, 0, 0, 1, (byte) 0xFF, 0, 0, 0, 0};
        assertThrows(IllegalArgumentException.class, () -> GatewayPayloadWire.decodeFields(badUtf8));
    }

    @Test
    void fullSyncDecoderRejectsBadVersionExcessCountAndTrailingBytes() throws Exception {
        UUID actorId = UUID.randomUUID();
        byte[] valid = buildFullSyncV2Payload(actorId, "Steve", "world", true, 12.5, 64.0, -3.5);
        FullSyncDecoder.FullSyncSnapshot snap = FullSyncDecoder.decode(valid);
        assertEquals(2, snap.formatVersion());
        assertArrayEquals(DAILY_SALT, snap.dailySalt());
        assertEquals(1, snap.actors().size());
        assertEquals("Steve", snap.actors().get(0).name());
        assertEquals(1, snap.parties().size());
        assertEquals(1, snap.jukeboxSessions().size());
        assertEquals(1, snap.events().size());
        assertEquals(7L, snap.chunkRevisions().get("world:1:-2"));

        byte[] wrongVersion = valid.clone();
        wrongVersion[3] = 1;
        assertThrows(IllegalArgumentException.class, () -> FullSyncDecoder.decode(wrongVersion));

        byte[] trailing = new byte[valid.length + 1];
        System.arraycopy(valid, 0, trailing, 0, valid.length);
        assertThrows(IllegalArgumentException.class, () -> FullSyncDecoder.decode(trailing));

        byte[] hugeActorCount = new byte[] {
                0, 0, 0, 2, 0, 0, 0, 0, 0x0F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF
        };
        assertThrows(IllegalArgumentException.class, () -> FullSyncDecoder.decode(hugeActorCount));
    }

    @Test
    void handshakeFullSyncDeltasMeshRevocationRpcAndDisconnectFailClosed() throws Exception {
        UUID actorId = UUID.randomUUID();
        UUID viewerId = UUID.randomUUID();
        GatewayWorldState worldState = new GatewayWorldState();
        MeshDiskCache meshCache = new MeshDiskCache(tempDir.resolve("meshes"));

        CountDownLatch establishedLatch = new CountDownLatch(1);
        CountDownLatch disconnectedLatch = new CountDownLatch(1);
        CountDownLatch fma2Latch = new CountDownLatch(1);
        CountDownLatch povLatch = new CountDownLatch(1);
        CountDownLatch motionLatch = new CountDownLatch(1);
        CountDownLatch whisperLatch = new CountDownLatch(2);
        CountDownLatch meshLatch = new CountDownLatch(1);
        CountDownLatch revocationLatch = new CountDownLatch(1);
        List<String> events = new CopyOnWriteArrayList<>();
        AtomicReference<byte[]> receivedMesh = new AtomicReference<>();

        PaperStreamClient.PaperEventListener listener = new PaperStreamClient.PaperEventListener() {
            @Override public void onFullSyncEstablished() {
                events.add("established");
                establishedLatch.countDown();
            }
            @Override public void onPaperDisconnected() {
                events.add("disconnected");
                disconnectedLatch.countDown();
            }
            @Override public void onActorDeltaUpdated(long frameTimeMs) {
                events.add("fma2:" + frameTimeMs);
                fma2Latch.countDown();
            }
            @Override public void onMeshDelta(String w, int cx, int sy, int cz, int rev, byte[] fm3dBytes) {
                events.add("mesh:" + w + ":" + cx + ":" + sy + ":" + cz + ":" + rev);
                receivedMesh.set(fm3dBytes);
                meshLatch.countDown();
            }
            @Override public void onPovRevoked(UUID v, UUID t, String reason) {
                events.add("pov:" + v + ":" + t + ":" + reason);
                povLatch.countDown();
            }
            @Override public void onActorMotion(UUID a, String op, String motionId, float sp, int hs, String tg) {
                events.add("motion:" + op + ":" + motionId + ":" + hs + ":" + tg);
                motionLatch.countDown();
            }
            @Override public void onWebWhisper(String fromName, UUID targetUuid, String message) {
                events.add("whisper:" + fromName + ":" + targetUuid + ":" + message);
                whisperLatch.countDown();
            }
            @Override public void onIdentityRevoked(UUID mc, String discordId, String reason, long atMs) {
                events.add("revocation:" + mc + ":" + discordId + ":" + reason + ":" + atMs);
                revocationLatch.countDown();
            }
        };

        try (MockPaperServer mock = new MockPaperServer(false, actorId)) {
            try (PaperStreamClient client = new PaperStreamClient(
                    "127.0.0.1", mock.port(), SECRET, DEPLOYMENT, worldState, meshCache, listener,
                    System::currentTimeMillis, 1_500L, 5_000L, 15_000L, 3_000L, 50L, 200L)) {
                client.start();
                assertTrue(establishedLatch.await(5, TimeUnit.SECONDS), "stream must establish");
                assertTrue(client.isEstablished());
                assertTrue(mock.ackReceived.await(2, TimeUnit.SECONDS), "Paper must receive FULL_SYNC_ACK");

                // RPC round-trip & verifyByDiscordId
                DiscordOAuthService.MemberCheckResult member =
                        client.verifyByDiscordId("123456789012345678");
                assertTrue(member.paperAvailable());
                assertTrue(member.allowed());
                assertEquals("LINKED", member.status());
                assertEquals(actorId, member.mcUuid());
                assertEquals("Steve", member.mcName());
                assertTrue(worldState.isKnownProfileUuid(actorId));

                // Viewer sync notifications
                client.notifyWebViewerJoin(viewerId, "Viewer");
                client.syncWebViewers(Map.of(viewerId, "Viewer"));
                client.notifyWebViewerLeave(viewerId);
                assertTrue(mock.viewerRpcCount.await(3, TimeUnit.SECONDS));

                // Push FMA2 DELTA_STATE
                byte[] fma2 = MapActorDeltaCodec.encode(new MapActorDeltaCodec.Frame(9_001L, 0L, List.of(
                        MapActorDeltaCodec.ActorDelta.of(actorId, 33.5f, 70.0f, -11.5f, 90f, 15f, 90f,
                                1 << 4, 0, 0f, 0))));
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "delta", fma2);
                assertTrue(fma2Latch.await(2, TimeUnit.SECONDS));

                // Push pov_revoked, motion, whisper (both DELTA_STATE and RPC_REQUEST)
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "pov", GatewayPayloadWire.encodeFields(Map.of(
                        "_kind", "pov_revoked",
                        "viewerUuid", viewerId.toString(),
                        "targetUuid", actorId.toString(),
                        "reason", "invisibility",
                        "serverTimeMs", "1000")));
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "mot", GatewayPayloadWire.encodeFields(Map.of(
                        "_kind", "motion",
                        "actorUuid", actorId.toString(),
                        "op", "HITSTOP",
                        "motionId", "slash",
                        "speed", "1.25",
                        "hitstopFrames", "4",
                        "targets", "1.000,2.000,3.000")));
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "w1", GatewayPayloadWire.encodeFields(Map.of(
                        "method", "whisper.deliver",
                        "fromName", "Alice",
                        "targetUuid", viewerId.toString(),
                        "message", "hello-delta")));
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.RPC_REQUEST, "w2", GatewayPayloadWire.encodeFields(Map.of(
                        "method", "whisper.deliver",
                        "fromName", "Bob",
                        "targetUuid", viewerId.toString(),
                        "message", "hello-rpc")));

                assertTrue(povLatch.await(2, TimeUnit.SECONDS));
                assertTrue(motionLatch.await(2, TimeUnit.SECONDS));
                assertTrue(whisperLatch.await(2, TimeUnit.SECONDS));

                // Push MESH_DELTA (FM3D)
                byte[] fm3d = MapMesh3DCodec.encode(new MapMesh3DCodec.Payload(
                        2, 4, -3, 11,
                        List.of(new GreedySectionMesher.Quad(MeshBlockFacing.UP, 1, 0, 0, 2, 2, 1, 0xFFFFFF, 3, 3, 3, 3)),
                        List.of(), List.of()));
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.MESH_DELTA, "mesh:world_nether", fm3d);
                assertTrue(meshLatch.await(2, TimeUnit.SECONDS));
                assertArrayEquals(fm3d, receivedMesh.get());
                assertArrayEquals(fm3d, meshCache.get("world_nether", 2, 4, -3).orElseThrow());

                // Push REVOCATION
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.REVOCATION, "rev", GatewayPayloadWire.encodeFields(Map.of(
                        "mcUuid", actorId.toString(),
                        "discordId", "123456789012345678",
                        "reason", "BANNED",
                        "occurredAtMs", "5555")));
                assertTrue(revocationLatch.await(2, TimeUnit.SECONDS));

                // Bare "mesh" or invalid mesh:<world> correlationId must be discarded (fail-closed)
                byte[] badMesh = MapMesh3DCodec.encode(new MapMesh3DCodec.Payload(
                        9, 4, 9, 1, List.of(), List.of(), List.of()));
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.MESH_DELTA, "mesh", badMesh);
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.MESH_DELTA, "mesh:../escape", badMesh);
                // Give a brief moment for the reader thread to process the two invalid frames
                Thread.sleep(100);
                assertTrue(meshCache.get("world", 9, 4, 9).isEmpty(), "bare 'mesh' must never write to world");
                assertEquals(1, meshCache.entryCount(), "only valid mesh:world_nether should exist");

                // jukebox_sync and jukebox_revoke delta events
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "jb1", GatewayPayloadWire.encodeFields(Map.ofEntries(
                        Map.entry("_kind", "jukebox_sync"),
                        Map.entry("sessionId", "jb-live-1"),
                        Map.entry("mode", "PLACED"),
                        Map.entry("ownerUuid", actorId.toString()),
                        Map.entry("ownerName", "Steve"),
                        Map.entry("world", "world"),
                        Map.entry("x", "5.0"),
                        Map.entry("y", "65.0"),
                        Map.entry("z", "8.0"),
                        Map.entry("maxRange", "48.0"),
                        Map.entry("title", "Live Track"),
                        Map.entry("artist", "Fugu"),
                        Map.entry("paused", "false"))));
                Thread.sleep(100);
                assertTrue(worldState.projectJukeboxForViewer(viewerId).stream()
                        .anyMatch(j -> "jb-live-1".equals(j.sessionId()) && "Live Track".equals(j.trackTitle())));

                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "jb2", GatewayPayloadWire.encodeFields(Map.of(
                        "_kind", "jukebox_revoke",
                        "sessionId", "jb-live-1",
                        "reason", "stopped")));
                Thread.sleep(100);
                assertTrue(worldState.projectJukeboxForViewer(viewerId).stream()
                        .noneMatch(j -> "jb-live-1".equals(j.sessionId())));

                // pov_revoked with reason=target_offline removes actor immediately
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "pov-off", GatewayPayloadWire.encodeFields(Map.of(
                        "_kind", "pov_revoked",
                        "viewerUuid", viewerId.toString(),
                        "targetUuid", actorId.toString(),
                        "reason", "target_offline")));
                Thread.sleep(100);
                assertTrue(worldState.projectActorsForViewer(viewerId, 1000L).isEmpty());

                // verifyByDiscordId: infra error -> paperAvailable=false; explicit denial -> paperAvailable=true
                mock.nextMemberCheckError = "main_thread_unavailable";
                var infraErr = client.verifyByDiscordId("123456789012345678");
                assertFalse(infraErr.paperAvailable());
                assertFalse(infraErr.allowed());

                mock.nextMemberCheckError = "unlinked";
                var explicitDenied = client.verifyByDiscordId("123456789012345678");
                assertTrue(explicitDenied.paperAvailable());
                assertFalse(explicitDenied.allowed());
                mock.nextMemberCheckError = null;

                // Pending RPC fails closed on disconnect
                mock.holdNextRpc = true;
                var pendingRpc = client.callRpc("slow.method", Map.of());
                assertTrue(mock.rpcHeld.await(2, TimeUnit.SECONDS));
                mock.closeActiveSocket();
                assertThrows(Exception.class, () -> pendingRpc.get(2, TimeUnit.SECONDS));
                assertTrue(disconnectedLatch.await(2, TimeUnit.SECONDS));
                assertFalse(client.isEstablished());
                assertTrue(client.callRpc("after.disconnect", Map.of()).isCompletedExceptionally());
                assertFalse(client.verifyByDiscordId("123456789012345678").paperAvailable());
            }
        }
    }

    @Test
    void liveFullSyncJukeboxSnapshotAndReconnectRestoreState() throws Exception {
        UUID actor1 = UUID.randomUUID();
        UUID actor2 = UUID.randomUUID();
        GatewayWorldState worldState = new GatewayWorldState();
        AtomicInteger establishedCount = new AtomicInteger(0);
        CountDownLatch firstEstablished = new CountDownLatch(1);
        CountDownLatch disconnectedLatch = new CountDownLatch(1);
        CountDownLatch reEstablished = new CountDownLatch(1);
        AtomicBoolean sawDisconnect = new AtomicBoolean(false);
        CountDownLatch twoFullSyncsApplied = new CountDownLatch(2);
        AtomicInteger fullSyncAppliedCount = new AtomicInteger(0);
        CountDownLatch jukeboxSynced = new CountDownLatch(1);
        CountDownLatch jukeboxRevoked = new CountDownLatch(1);

        PaperStreamClient.PaperEventListener listener = new PaperStreamClient.PaperEventListener() {
            @Override public void onFullSyncEstablished() {
                establishedCount.incrementAndGet();
                firstEstablished.countDown();
                if (sawDisconnect.get()) {
                    reEstablished.countDown();
                }
            }
            @Override public void onFullSyncApplied() {
                fullSyncAppliedCount.incrementAndGet();
                twoFullSyncsApplied.countDown();
            }
            @Override public void onPaperDisconnected() {
                sawDisconnect.set(true);
                disconnectedLatch.countDown();
            }
            @Override public void onActorDeltaUpdated(long frameTimeMs) {}
            @Override public void onMeshDelta(String w, int cx, int sy, int cz, int rev, byte[] b) {}
            @Override public void onPovRevoked(UUID v, UUID t, String r) {}
            @Override public void onActorMotion(UUID a, String op, String id, float sp, int hs, String tg) {}
            @Override public void onWebWhisper(String f, UUID t, String m) {}
            @Override public void onIdentityRevoked(UUID mc, String d, String r, long at) {}
            @Override public void onJukeboxSync(GatewayWorldState.JukeboxEntry entry) {
                if ("Snapshot Disc".equals(entry.trackTitle())) {
                    jukeboxSynced.countDown();
                }
            }
            @Override public void onJukeboxRevoke(String sessionId, String reason) {
                if ("jb-1".equals(sessionId) && "stopped".equals(reason)) {
                    jukeboxRevoked.countDown();
                }
            }
        };

        try (MockPaperServer mock = new MockPaperServer(false, actor1)) {
            mock.snapshotTitle = "Snapshot Disc";
            try (PaperStreamClient client = new PaperStreamClient(
                    "127.0.0.1", mock.port(), SECRET, DEPLOYMENT, worldState, null, listener,
                    System::currentTimeMillis, 1_000L, 5_000L, 15_000L, 3_000L, 50L, 150L)) {
                client.start();
                assertTrue(firstEstablished.await(4, TimeUnit.SECONDS));
                assertTrue(jukeboxSynced.await(4, TimeUnit.SECONDS), "async jukebox.snapshot must emit onJukeboxSync");
                assertEquals(1, establishedCount.get());
                assertEquals("Snapshot Disc", worldState.projectJukeboxForViewer(actor1).get(0).trackTitle());

                // Live steady-state FULL_SYNC replaces actors, preserves jukebox metadata, and fires only onFullSyncApplied()
                byte[] liveFullSync = buildFullSyncV2Payload(actor2, "Alex", "world", true, 20, 70, 30);
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, "live-fs", liveFullSync);
                assertTrue(twoFullSyncsApplied.await(4, TimeUnit.SECONDS));
                assertEquals(1, establishedCount.get(), "steady-state FULL_SYNC must not fire onFullSyncEstablished");
                assertTrue(fullSyncAppliedCount.get() >= 2);
                assertTrue(worldState.projectActorsForViewer(actor2, 1000L).stream()
                        .anyMatch(a -> a.playerUuid().equals(actor2)));
                assertEquals("Snapshot Disc", worldState.projectJukeboxForViewer(actor1).get(0).trackTitle());

                // Snapshot returning 0 sessions fires onJukeboxRevoke(..., "stopped")
                mock.snapshotEmpty = true;
                client.fetchJukeboxSnapshot();
                assertTrue(jukeboxRevoked.await(2, TimeUnit.SECONDS));
                mock.snapshotEmpty = false;

                // Force disconnect -> wait for onPaperDisconnected, then automatic reconnect re-establishes
                mock.closeActiveSocket();
                assertTrue(disconnectedLatch.await(4, TimeUnit.SECONDS), "onPaperDisconnected must fire on drop");
                assertTrue(reEstablished.await(5, TimeUnit.SECONDS), "client must reconnect after drop");
                assertEquals(2, establishedCount.get());
                assertTrue(client.isEstablished());
            }
        }
    }

    @Test
    void verifyByDiscordIdReturnsPaperUnavailableOnRpcTimeout() throws Exception {
        UUID actorId = UUID.randomUUID();
        GatewayWorldState worldState = new GatewayWorldState();
        CountDownLatch established = new CountDownLatch(1);
        CountDownLatch jukeboxSynced = new CountDownLatch(1);
        PaperStreamClient.PaperEventListener listener = new PaperStreamClient.PaperEventListener() {
            @Override public void onFullSyncEstablished() { established.countDown(); }
            @Override public void onPaperDisconnected() {}
            @Override public void onActorDeltaUpdated(long frameTimeMs) {}
            @Override public void onMeshDelta(String w, int cx, int sy, int cz, int rev, byte[] b) {}
            @Override public void onPovRevoked(UUID v, UUID t, String r) {}
            @Override public void onActorMotion(UUID a, String op, String id, float sp, int hs, String tg) {}
            @Override public void onWebWhisper(String f, UUID t, String m) {}
            @Override public void onIdentityRevoked(UUID mc, String d, String r, long at) {}
            @Override public void onJukeboxSync(GatewayWorldState.JukeboxEntry entry) { jukeboxSynced.countDown(); }
        };

        try (MockPaperServer mock = new MockPaperServer(false, actorId)) {
            mock.snapshotTitle = "Ready";
            try (PaperStreamClient client = new PaperStreamClient(
                    "127.0.0.1", mock.port(), SECRET, DEPLOYMENT, worldState, null, listener,
                    System::currentTimeMillis, 150L, 5_000L, 15_000L, 3_000L, 50L, 150L)) {
                client.start();
                assertTrue(established.await(4, TimeUnit.SECONDS));
                assertTrue(jukeboxSynced.await(4, TimeUnit.SECONDS));

                mock.holdNextRpc = true;
                DiscordOAuthService.MemberCheckResult res = client.verifyByDiscordId("123456789012345678");
                assertTrue(mock.rpcHeld.await(2, TimeUnit.SECONDS));
                assertFalse(res.paperAvailable());
                assertFalse(res.allowed());
                assertEquals("RPC_FAILED", res.status());
            }
        }
    }

    @Test
    void heartbeatTimeoutAutomaticallyDisconnectsAndFiresListener() throws Exception {
        UUID actorId = UUID.randomUUID();
        GatewayWorldState worldState = new GatewayWorldState();
        CountDownLatch established = new CountDownLatch(1);
        CountDownLatch disconnected = new CountDownLatch(1);
        PaperStreamClient.PaperEventListener listener = new PaperStreamClient.PaperEventListener() {
            @Override public void onFullSyncEstablished() { established.countDown(); }
            @Override public void onPaperDisconnected() { disconnected.countDown(); }
            @Override public void onActorDeltaUpdated(long frameTimeMs) {}
            @Override public void onMeshDelta(String w, int cx, int sy, int cz, int rev, byte[] b) {}
            @Override public void onPovRevoked(UUID v, UUID t, String r) {}
            @Override public void onActorMotion(UUID a, String op, String id, float sp, int hs, String tg) {}
            @Override public void onWebWhisper(String f, UUID t, String m) {}
            @Override public void onIdentityRevoked(UUID mc, String d, String r, long at) {}
        };

        try (MockPaperServer mock = new MockPaperServer(false, actorId)) {
            try (PaperStreamClient client = new PaperStreamClient(
                    "127.0.0.1", mock.port(), SECRET, DEPLOYMENT, worldState, null, listener,
                    System::currentTimeMillis, 1_000L, 100L, 250L, 3_000L, 2_000L, 2_000L)) {
                client.start();
                assertTrue(established.await(4, TimeUnit.SECONDS));
                assertTrue(disconnected.await(3, TimeUnit.SECONDS), "heartbeat timeout must disconnect");
                assertFalse(client.isEstablished());
            }
        }
    }

    @Test
    void reflectionAttackDuringHandshakeIsRejected() throws Exception {
        GatewayWorldState worldState = new GatewayWorldState();
        try (MockPaperServer mock = new MockPaperServer(true, UUID.randomUUID())) {
            try (PaperStreamClient client = new PaperStreamClient(
                    "127.0.0.1", mock.port(), SECRET, DEPLOYMENT, worldState, null, null,
                    System::currentTimeMillis, 1_000L, 5_000L, 15_000L, 1_500L, 50L, 100L)) {
                client.start();
                assertTrue(mock.reflectionAttempted.await(3, TimeUnit.SECONDS));
                assertTrue(mock.connectionClosed.await(3, TimeUnit.SECONDS));
                assertFalse(client.isEstablished());
            }
        }
    }

    @Test
    void parseEmojiChunksValidatesStrictlyAndSkipsInvalidEntries() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("chunkCount", "2");
        fields.put("chunk.0", "123456789012345678:wave_hi:wave_hi:0;bad-entry;"
                + "223456789012345678:poke:poke:2;short:na:na:1;"
                + "323456789012345678:bad-name!:alias_x:1;423456789012345678:ok_name:ok_alias:1");
        fields.put("chunk.1", "123456789012345678:dup_name:dup_alias:1;523456789012345678:second_ok:second_ok:0");
        List<GatewayWorldState.EmojiMetaEntry> parsed = PaperStreamClient.parseEmojiChunks(fields, "");
        assertEquals(3, parsed.size());
        assertEquals("123456789012345678", parsed.get(0).id());
        assertFalse(parsed.get(0).animated());
        assertEquals("423456789012345678", parsed.get(1).id());
        assertTrue(parsed.get(1).animated());
        assertEquals("second_ok", parsed.get(2).name());

        Map<String, String> prefixed = Map.of(
                "usable.chunkCount", "1",
                "usable.chunk.0", "623456789012345678:usable_ok:usable_ok:1");
        assertEquals(1, PaperStreamClient.parseEmojiChunks(prefixed, "usable.").size());
        assertTrue(PaperStreamClient.parseEmojiChunks(prefixed, "all.").isEmpty());
        assertTrue(PaperStreamClient.parseEmojiChunks(Map.of("chunkCount", "17"), "").isEmpty());
        assertTrue(PaperStreamClient.parseEmojiChunks(Map.of("chunkCount", "-1"), "").isEmpty());
        assertTrue(PaperStreamClient.parseEmojiChunks(Map.of(), "").isEmpty());
        assertTrue(PaperStreamClient.parseEmojiChunks(null, "").isEmpty());
    }

    @Test
    void chatAndEmojiCatalogDeltasAndInitialEmojiSyncAfterFullSync() throws Exception {
        UUID actorId = UUID.randomUUID();
        GatewayWorldState worldState = new GatewayWorldState();
        worldState.setStaticAllowedEmojiIds(List.of("111111111111111111"));
        CountDownLatch established = new CountDownLatch(1);
        CountDownLatch initialEmojiLatch = new CountDownLatch(1);
        CountDownLatch chatLatch = new CountDownLatch(1);
        CountDownLatch catalogV2Latch = new CountDownLatch(1);
        AtomicReference<String> chatSeen = new AtomicReference<>();
        AtomicReference<String> catalogSeenIds = new AtomicReference<>();

        PaperStreamClient.PaperEventListener listener = new PaperStreamClient.PaperEventListener() {
            @Override public void onFullSyncEstablished() { established.countDown(); }
            @Override public void onPaperDisconnected() {}
            @Override public void onActorDeltaUpdated(long frameTimeMs) {}
            @Override public void onMeshDelta(String w, int cx, int sy, int cz, int rev, byte[] b) {}
            @Override public void onPovRevoked(UUID v, UUID t, String r) {}
            @Override public void onActorMotion(UUID a, String op, String id, float sp, int hs, String tg) {}
            @Override public void onWebWhisper(String f, UUID t, String m) {}
            @Override public void onIdentityRevoked(UUID mc, String d, String r, long at) {}
            @Override public void onChatBroadcast(String source, String senderName, String message, long timestampMs) {
                chatSeen.set(source + "|" + senderName + "|" + message + "|" + timestampMs);
                chatLatch.countDown();
            }
            @Override public void onEmojiCatalogUpdated(String version,
                    List<GatewayWorldState.EmojiMetaEntry> entries) {
                catalogSeenIds.set(version + ":" + entries.stream().map(e -> e.id()).reduce("", (a, b) -> a + "," + b));
                if ("init-v1".equals(version)) {
                    initialEmojiLatch.countDown();
                }
                if ("v2".equals(version)) {
                    catalogV2Latch.countDown();
                }
            }
        };

        try (MockPaperServer mock = new MockPaperServer(false, actorId)) {
            try (PaperStreamClient client = new PaperStreamClient(
                    "127.0.0.1", mock.port(), SECRET, DEPLOYMENT, worldState, null, listener,
                    System::currentTimeMillis, 1_500L, 5_000L, 15_000L, 3_000L, 50L, 200L)) {
                client.start();
                assertTrue(established.await(5, TimeUnit.SECONDS));
                assertTrue(initialEmojiLatch.await(5, TimeUnit.SECONDS),
                        "FULL_SYNC must trigger an initial chat.emojis sync");
                assertEquals("init-v1", worldState.emojiCatalogVersion());
                assertTrue(worldState.isAllowedEmojiId("123456789012345678"));
                assertTrue(worldState.isAllowedEmojiId("111111111111111111"));

                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "chat1",
                        GatewayPayloadWire.encodeFields(Map.of(
                                "_kind", "chat",
                                "source", "DISCORD",
                                "senderName", "Alice",
                                "message", "hello <:wave_hi:123456789012345678>",
                                "timestampMs", "424242")));
                assertTrue(chatLatch.await(3, TimeUnit.SECONDS));
                assertEquals("DISCORD|Alice|hello <:wave_hi:123456789012345678>|424242", chatSeen.get());
                assertEquals(1, worldState.snapshotChatHistory().size());
                assertEquals(424242L, worldState.snapshotChatHistory().get(0).timestampMs());

                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "emojicat",
                        GatewayPayloadWire.encodeFields(Map.of(
                                "_kind", "emoji_catalog",
                                "version", "v2",
                                "chunkCount", "1",
                                "chunk.0", "223456789012345678:poke:poke:1;invalid-entry")));
                assertTrue(catalogV2Latch.await(3, TimeUnit.SECONDS));
                assertEquals("v2", worldState.emojiCatalogVersion());
                assertTrue(worldState.isAllowedEmojiId("223456789012345678"));
                assertTrue(worldState.isAllowedEmojiId("111111111111111111"), "static allowlist must survive replacement");
                assertFalse(worldState.isAllowedEmojiId("123456789012345678"));
                assertEquals(1, worldState.snapshotEmojiCatalog().size());
                assertTrue(worldState.snapshotEmojiCatalog().get(0).animated());
            }
        }
    }

    @Test
    void tryParseEmojiChunksRequiresEveryDeclaredChunkPresent() {
        Map<String, String> missingSecond = new LinkedHashMap<>();
        missingSecond.put("chunkCount", "2");
        missingSecond.put("chunk.0", "123456789012345678:wave_hi:wave_hi:0");
        assertTrue(PaperStreamClient.tryParseEmojiChunks(missingSecond, "").isEmpty());
        assertTrue(PaperStreamClient.parseEmojiChunks(missingSecond, "").isEmpty());

        Map<String, String> complete = new LinkedHashMap<>(missingSecond);
        complete.put("chunk.1", "223456789012345678:poke:poke:1");
        var parsed = PaperStreamClient.tryParseEmojiChunks(complete, "");
        assertTrue(parsed.isPresent());
        assertEquals(2, parsed.get().size());

        // A present-but-empty chunk still counts as present; count 0 is a legit empty catalog.
        Map<String, String> emptyChunk = Map.of("chunkCount", "1", "chunk.0", "");
        assertTrue(PaperStreamClient.tryParseEmojiChunks(emptyChunk, "").isPresent());
        assertTrue(PaperStreamClient.tryParseEmojiChunks(emptyChunk, "").get().isEmpty());
        assertTrue(PaperStreamClient.tryParseEmojiChunks(Map.of("chunkCount", "0"), "").isPresent());
        assertTrue(PaperStreamClient.tryParseEmojiChunks(Map.of("chunkCount", "0"), "").get().isEmpty());

        assertTrue(PaperStreamClient.tryParseEmojiChunks(Map.of("chunkCount", "17", "chunk.0", ""), "").isEmpty());
        assertTrue(PaperStreamClient.tryParseEmojiChunks(Map.of("chunkCount", "bogus"), "").isEmpty());
        assertTrue(PaperStreamClient.tryParseEmojiChunks(Map.of(), "").isEmpty());
        assertTrue(PaperStreamClient.tryParseEmojiChunks(null, "").isEmpty());
        Map<String, String> prefixedMissing = Map.of(
                "usable.chunkCount", "2",
                "usable.chunk.1", "123456789012345678:wave_hi:wave_hi:0");
        assertTrue(PaperStreamClient.tryParseEmojiChunks(prefixedMissing, "usable.").isEmpty());
    }

    @Test
    void invalidEmojiCatalogPayloadsDoNotOverwriteSyncedCatalog() throws Exception {
        UUID actorId = UUID.randomUUID();
        GatewayWorldState worldState = new GatewayWorldState();
        CountDownLatch established = new CountDownLatch(1);
        CountDownLatch initialLatch = new CountDownLatch(1);
        CountDownLatch v2Latch = new CountDownLatch(1);
        CountDownLatch emptyLatch = new CountDownLatch(1);
        PaperStreamClient.PaperEventListener listener = new PaperStreamClient.PaperEventListener() {
            @Override public void onFullSyncEstablished() { established.countDown(); }
            @Override public void onPaperDisconnected() {}
            @Override public void onActorDeltaUpdated(long frameTimeMs) {}
            @Override public void onMeshDelta(String w, int cx, int sy, int cz, int rev, byte[] b) {}
            @Override public void onPovRevoked(UUID v, UUID t, String r) {}
            @Override public void onActorMotion(UUID a, String op, String id, float sp, int hs, String tg) {}
            @Override public void onWebWhisper(String f, UUID t, String m) {}
            @Override public void onIdentityRevoked(UUID mc, String d, String r, long at) {}
            @Override public void onEmojiCatalogUpdated(String version,
                    List<GatewayWorldState.EmojiMetaEntry> entries) {
                if ("init-v1".equals(version)) {
                    initialLatch.countDown();
                } else if ("v2".equals(version)) {
                    v2Latch.countDown();
                } else if ("emptycat".equals(version)) {
                    emptyLatch.countDown();
                }
            }
        };

        try (MockPaperServer mock = new MockPaperServer(false, actorId)) {
            try (PaperStreamClient client = new PaperStreamClient(
                    "127.0.0.1", mock.port(), SECRET, DEPLOYMENT, worldState, null, listener,
                    System::currentTimeMillis, 1_500L, 5_000L, 15_000L, 3_000L, 50L, 200L)) {
                client.start();
                assertTrue(established.await(5, TimeUnit.SECONDS));
                assertTrue(initialLatch.await(5, TimeUnit.SECONDS));
                assertEquals("init-v1", worldState.emojiCatalogVersion());

                // RPC path: all.* declares 2 chunks but chunk.1 is missing -> discard, keep init-v1.
                mock.emojiInvalidAllChunks = true;
                assertTrue(client.fetchEmojiCatalogSnapshot().isEmpty());
                mock.emojiInvalidAllChunks = false;
                assertEquals("init-v1", worldState.emojiCatalogVersion());
                assertTrue(worldState.isAllowedEmojiId("123456789012345678"));

                // DELTA path: missing chunk.1 -> discard, keep init-v1.
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "badcat",
                        GatewayPayloadWire.encodeFields(Map.of(
                                "_kind", "emoji_catalog",
                                "version", "bad-v",
                                "chunkCount", "2",
                                "chunk.0", "223456789012345678:poke:poke:1")));
                Thread.sleep(200);
                assertEquals("init-v1", worldState.emojiCatalogVersion());
                assertTrue(worldState.isAllowedEmojiId("123456789012345678"));
                assertFalse(worldState.isAllowedEmojiId("223456789012345678"));

                // DELTA path: invalid chunkCount -> discard, keep init-v1.
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "badcat2",
                        GatewayPayloadWire.encodeFields(Map.of(
                                "_kind", "emoji_catalog",
                                "version", "bad-v2",
                                "chunkCount", "99",
                                "chunk.0", "223456789012345678:poke:poke:1")));
                Thread.sleep(200);
                assertEquals("init-v1", worldState.emojiCatalogVersion());

                // Valid delta replaces the catalog.
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "goodcat",
                        GatewayPayloadWire.encodeFields(Map.of(
                                "_kind", "emoji_catalog",
                                "version", "v2",
                                "chunkCount", "1",
                                "chunk.0", "223456789012345678:poke:poke:1")));
                assertTrue(v2Latch.await(3, TimeUnit.SECONDS));
                assertEquals("v2", worldState.emojiCatalogVersion());

                // A legitimate count=0 delta clears entries (present, not discarded).
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "emptycat",
                        GatewayPayloadWire.encodeFields(Map.of(
                                "_kind", "emoji_catalog",
                                "version", "emptycat",
                                "chunkCount", "0")));
                assertTrue(emptyLatch.await(3, TimeUnit.SECONDS));
                assertEquals("emptycat", worldState.emojiCatalogVersion());
                assertTrue(worldState.snapshotEmojiCatalog().isEmpty());
                assertFalse(worldState.isAllowedEmojiId("223456789012345678"));
            }
        }
    }

    @Test
    void inFlightEmojiFetchCannotRollBackNewerDeltaCatalog() throws Exception {
        UUID actorId = UUID.randomUUID();
        GatewayWorldState worldState = new GatewayWorldState();
        CountDownLatch established = new CountDownLatch(1);
        CountDownLatch initialLatch = new CountDownLatch(1);
        CountDownLatch v2Latch = new CountDownLatch(1);
        PaperStreamClient.PaperEventListener listener = new PaperStreamClient.PaperEventListener() {
            @Override public void onFullSyncEstablished() { established.countDown(); }
            @Override public void onPaperDisconnected() {}
            @Override public void onActorDeltaUpdated(long frameTimeMs) {}
            @Override public void onMeshDelta(String w, int cx, int sy, int cz, int rev, byte[] b) {}
            @Override public void onPovRevoked(UUID v, UUID t, String r) {}
            @Override public void onActorMotion(UUID a, String op, String id, float sp, int hs, String tg) {}
            @Override public void onWebWhisper(String f, UUID t, String m) {}
            @Override public void onIdentityRevoked(UUID mc, String d, String r, long at) {}
            @Override public void onEmojiCatalogUpdated(String version,
                    List<GatewayWorldState.EmojiMetaEntry> entries) {
                if ("init-v1".equals(version)) {
                    initialLatch.countDown();
                } else if ("v2".equals(version)) {
                    v2Latch.countDown();
                }
            }
        };

        try (MockPaperServer mock = new MockPaperServer(false, actorId)) {
            try (PaperStreamClient client = new PaperStreamClient(
                    "127.0.0.1", mock.port(), SECRET, DEPLOYMENT, worldState, null, listener,
                    System::currentTimeMillis, 3_000L, 5_000L, 15_000L, 3_000L, 50L, 200L)) {
                client.start();
                assertTrue(established.await(5, TimeUnit.SECONDS));
                assertTrue(initialLatch.await(5, TimeUnit.SECONDS));
                assertEquals("init-v1", worldState.emojiCatalogVersion());

                // Start a fetch whose RPC response is held by the mock, then apply a newer delta.
                mock.emojiRequestSeen = new CountDownLatch(1);
                CountDownLatch gate = new CountDownLatch(1);
                mock.emojiResponseGate = gate;
                AtomicReference<List<GatewayWorldState.EmojiMetaEntry>> fetchResult = new AtomicReference<>();
                Thread fetchThread = Thread.ofVirtual().start(
                        () -> fetchResult.set(client.fetchEmojiCatalogSnapshot()));
                assertTrue(mock.emojiRequestSeen.await(3, TimeUnit.SECONDS),
                        "held chat.emojis request must reach the mock");
                mock.sendFrame(MapGatewayStreamCodec.GatewayOp.DELTA_STATE, "v2cat",
                        GatewayPayloadWire.encodeFields(Map.of(
                                "_kind", "emoji_catalog",
                                "version", "v2",
                                "chunkCount", "1",
                                "chunk.0", "223456789012345678:poke:poke:1")));
                assertTrue(v2Latch.await(3, TimeUnit.SECONDS));
                assertEquals("v2", worldState.emojiCatalogVersion());

                // Release the stale init-v1 response; the generation check must discard it.
                gate.countDown();
                fetchThread.join(4_000L);
                assertFalse(fetchThread.isAlive());
                mock.emojiResponseGate = null;
                assertEquals("v2", worldState.emojiCatalogVersion());
                assertTrue(worldState.isAllowedEmojiId("223456789012345678"));
                assertFalse(worldState.isAllowedEmojiId("123456789012345678"));
                assertEquals(1, worldState.snapshotEmojiCatalog().size());
                assertEquals("223456789012345678", worldState.snapshotEmojiCatalog().get(0).id());
            }
        }
    }

    private static byte[] buildFullSyncV2Payload(
            UUID actorId, String actorName, String world, boolean mapped, double x, double y, double z)
            throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(2);
        writeUtf8(dos, HexFormat.of().formatHex(DAILY_SALT));
        // Section 1: 1 actor
        dos.writeInt(1);
        writeUuid(dos, actorId);
        writeUtf8(dos, actorName);
        writeUtf8(dos, world);
        dos.writeByte(mapped ? 1 : 0);
        writeUtf8(dos, "PUBLIC");
        dos.writeByte(0);
        dos.writeByte(0);
        dos.writeDouble(x);
        dos.writeDouble(y);
        dos.writeDouble(z);
        dos.writeFloat(45f);
        dos.writeFloat(-10f);
        // Section 2: 1 party
        dos.writeInt(1);
        writeUuid(dos, UUID.randomUUID());
        writeUuid(dos, actorId);
        dos.writeInt(1);
        writeUuid(dos, actorId);
        dos.writeLong(1000L);
        // Section 3: 1 jukebox
        dos.writeInt(1);
        writeUtf8(dos, "jb-1");
        writeUuid(dos, actorId);
        writeUtf8(dos, "PLACED");
        writeUtf8(dos, world);
        dos.writeDouble(1d);
        dos.writeDouble(64d);
        dos.writeDouble(2d);
        // Section 4: 1 event
        dos.writeInt(1);
        writeUtf8(dos, "ev-1");
        writeUtf8(dos, "FISHING");
        writeUtf8(dos, world);
        dos.writeByte(1);
        dos.writeDouble(10d);
        dos.writeDouble(63d);
        dos.writeDouble(20d);
        dos.writeDouble(32d);
        // Section 5: 1 chunk revision
        dos.writeInt(1);
        writeUtf8(dos, "world:1:-2");
        dos.writeLong(7L);
        dos.flush();
        return baos.toByteArray();
    }

    private static void writeUuid(DataOutputStream dos, UUID uuid) throws IOException {
        dos.writeLong(uuid.getMostSignificantBits());
        dos.writeLong(uuid.getLeastSignificantBits());
    }

    private static void writeUtf8(DataOutputStream dos, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        dos.writeInt(b.length);
        dos.write(b);
    }

    private final class MockPaperServer implements AutoCloseable {
        private final ServerSocket ss;
        private final boolean reflect;
        private final MapGatewayHmacAuth paperAuth = new MapGatewayHmacAuth(
                SECRET, DEPLOYMENT, MapGatewayHmacAuth.Role.PAPER);
        private final CountDownLatch ackReceived = new CountDownLatch(1);
        private final CountDownLatch reflectionAttempted = new CountDownLatch(1);
        private final CountDownLatch connectionClosed = new CountDownLatch(1);
        private final CountDownLatch rpcHeld = new CountDownLatch(1);
        private final CountDownLatch viewerRpcCount = new CountDownLatch(3);
        private volatile boolean holdNextRpc;
        private volatile boolean emojiInvalidAllChunks;
        private volatile CountDownLatch emojiResponseGate;
        private volatile CountDownLatch emojiRequestSeen;
        private volatile boolean snapshotEmpty;
        private volatile String nextMemberCheckError;
        private volatile String snapshotTitle = "";
        private volatile Socket clientSocket;
        private volatile DataOutputStream out;
        private final AtomicInteger seq = new AtomicInteger(0);
        private volatile boolean running = true;
        private UUID fixedActorId;

        MockPaperServer(boolean reflect, UUID actorId) throws IOException {
            this.reflect = reflect;
            this.fixedActorId = actorId;
            this.ss = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
            Thread acceptThread = new Thread(this::acceptLoop, "mock-paper-accept");
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        int port() {
            return ss.getLocalPort();
        }

        void closeActiveSocket() {
            Socket s = clientSocket;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
        }

        synchronized void sendFrame(MapGatewayStreamCodec.GatewayOp op, String corrId, byte[] payload)
                throws IOException {
            byte[] encoded = MapGatewayStreamCodec.encode(new MapGatewayStreamCodec.Frame(
                    op, seq.getAndIncrement(), System.currentTimeMillis(), DEPLOYMENT,
                    corrId, new byte[0], new byte[0], payload));
            out.writeInt(encoded.length);
            out.write(encoded);
            out.flush();
        }

        private void acceptLoop() {
            while (running && !ss.isClosed()) {
                try {
                    Socket s = ss.accept();
                    this.clientSocket = s;
                    handle(s);
                    if (reflect) {
                        break;
                    }
                } catch (IOException ignored) {
                    break;
                }
            }
        }

        private void handle(Socket s) {
            try (s) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                this.out = new DataOutputStream(s.getOutputStream());
                // Phase 1
                MapGatewayHmacAuth.Challenge pChal = paperAuth.createChallenge(System.currentTimeMillis());
                writeAuthFrame(MapGatewayStreamCodec.GatewayOp.AUTH_CHALLENGE, "paper-auth",
                        pChal.nonce(), new byte[0], pChal.timestampMs());
                MapGatewayStreamCodec.Frame gwResp = readFrame(in);
                assertTrue(paperAuth.verifyResponse(pChal, gwResp.nonce(), gwResp.mac(), System.currentTimeMillis()));

                // Phase 2
                MapGatewayStreamCodec.Frame gwChalFrame = readFrame(in);
                if (reflect) {
                    // Reflect the gateway's own challenge nonce back as AUTH_RESPONSE!
                    writeAuthFrame(MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE, gwChalFrame.correlationId(),
                            gwChalFrame.nonce(), gwResp.mac(), System.currentTimeMillis());
                    reflectionAttempted.countDown();
                    while (in.read() != -1) {
                        // Wait for client disconnect
                    }
                    connectionClosed.countDown();
                    return;
                }
                MapGatewayHmacAuth.Challenge gwChal = new MapGatewayHmacAuth.Challenge(
                        gwChalFrame.nonce(), gwChalFrame.deploymentId(), gwChalFrame.timestampMs(),
                        MapGatewayHmacAuth.Role.GATEWAY);
                byte[] pNonce = MapGatewayHmacAuth.generateNonce();
                byte[] pMac = paperAuth.computeResponse(gwChal, pNonce, System.currentTimeMillis());
                writeAuthFrame(MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE, gwChalFrame.correlationId(),
                        pNonce, pMac, System.currentTimeMillis());

                // Phase 3
                byte[] fullSync = buildFullSyncV2Payload(fixedActorId, "Steve", "world", true, 10, 64, 20);
                sendFrame(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, "full-sync", fullSync);

                while (running && !s.isClosed()) {
                    MapGatewayStreamCodec.Frame frame = readFrame(in);
                    if (frame == null) {
                        break;
                    }
                    if (frame.op() == MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK) {
                        ackReceived.countDown();
                    } else if (frame.op() == MapGatewayStreamCodec.GatewayOp.RPC_REQUEST) {
                        Map<String, String> req = GatewayPayloadWire.decodeFields(frame.payload());
                        String method = req.get("method");
                        if (holdNextRpc) {
                            rpcHeld.countDown();
                            continue;
                        }
                        if ("identity.memberCheck".equals(method)) {
                            if (nextMemberCheckError != null) {
                                sendFrame(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, frame.correlationId(),
                                        GatewayPayloadWire.encodeFields(Map.of("ok", "false", "error", nextMemberCheckError)));
                            } else {
                                sendFrame(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, frame.correlationId(),
                                        GatewayPayloadWire.encodeFields(Map.of(
                                                "ok", "true",
                                                "linked", "true",
                                                "banned", "false",
                                                "status", "LINKED",
                                                "mcUuid", fixedActorId.toString(),
                                                "mcName", "Steve",
                                                "discordName", "SteveDisc")));
                            }
                        } else if ("chat.emojis".equals(method)) {
                            CountDownLatch seen = emojiRequestSeen;
                            if (seen != null) {
                                seen.countDown();
                            }
                            CountDownLatch gate = emojiResponseGate;
                            if (gate != null) {
                                try {
                                    gate.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            Map<String, String> emojis = new LinkedHashMap<>();
                            emojis.put("ok", "true");
                            emojis.put("version", "init-v1");
                            if (emojiInvalidAllChunks) {
                                // chunkCount promises 2 chunks but chunk.1 is missing.
                                emojis.put("all.chunkCount", "2");
                                emojis.put("all.chunk.0", "123456789012345678:wave_hi:wave_hi:0");
                            } else {
                                emojis.put("all.chunkCount", "1");
                                emojis.put("all.chunk.0", "123456789012345678:wave_hi:wave_hi:0");
                            }
                            emojis.put("usable.chunkCount", "1");
                            emojis.put("usable.chunk.0", "123456789012345678:wave_hi:wave_hi:0");
                            sendFrame(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, frame.correlationId(),
                                    GatewayPayloadWire.encodeFields(emojis));
                        } else if ("jukebox.snapshot".equals(method)) {
                            if (snapshotEmpty) {
                                sendFrame(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, frame.correlationId(),
                                        GatewayPayloadWire.encodeFields(Map.of("ok", "true", "count", "0")));
                                continue;
                            }
                            Map<String, String> snap = new LinkedHashMap<>();
                            snap.put("ok", "true");
                            snap.put("count", "1");
                            snap.put("session.0.sessionId", "jb-1");
                            snap.put("session.0.mode", "PLACED");
                            snap.put("session.0.ownerUuid", fixedActorId.toString());
                            snap.put("session.0.ownerName", "Steve");
                            snap.put("session.0.world", "world");
                            snap.put("session.0.x", "1.0");
                            snap.put("session.0.y", "64.0");
                            snap.put("session.0.z", "2.0");
                            snap.put("session.0.maxRange", "32.0");
                            snap.put("session.0.title", snapshotTitle);
                            snap.put("session.0.artist", "Artist");
                            snap.put("session.0.audioHash", "");
                            snap.put("session.0.coverHash", "");
                            snap.put("session.0.positionMs", "100");
                            snap.put("session.0.durationMs", "5000");
                            snap.put("session.0.paused", "false");
                            sendFrame(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, frame.correlationId(),
                                    GatewayPayloadWire.encodeFields(snap));
                        } else if (method != null && method.startsWith("web.viewer")) {
                            viewerRpcCount.countDown();
                            sendFrame(MapGatewayStreamCodec.GatewayOp.RPC_RESPONSE, frame.correlationId(),
                                    GatewayPayloadWire.encodeFields(Map.of("ok", "true", "count", "1")));
                        }
                    }
                }
            } catch (Exception ignored) {
                connectionClosed.countDown();
            }
        }

        private void writeAuthFrame(MapGatewayStreamCodec.GatewayOp op, String corrId,
                byte[] nonce, byte[] mac, long ts) throws IOException {
            byte[] encoded = MapGatewayStreamCodec.encode(new MapGatewayStreamCodec.Frame(
                    op, seq.getAndIncrement(), ts, DEPLOYMENT, corrId, nonce, mac, new byte[0]));
            synchronized (this) {
                out.writeInt(encoded.length);
                out.write(encoded);
                out.flush();
            }
        }

        private MapGatewayStreamCodec.Frame readFrame(DataInputStream in) throws IOException {
            int len;
            try {
                len = in.readInt();
            } catch (IOException eof) {
                return null;
            }
            byte[] raw = new byte[len];
            in.readFully(raw);
            return MapGatewayStreamCodec.decode(raw);
        }

        @Override
        public void close() throws IOException {
            running = false;
            closeActiveSocket();
            ss.close();
        }
    }

}
