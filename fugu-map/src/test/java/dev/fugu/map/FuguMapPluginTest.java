package dev.fugu.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapEventProvider;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.protocol.MapGatewayHmacAuth;
import dev.fugu.map.core.protocol.MapGatewayStreamCodec;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import dev.fugu.map.gateway.InternalGatewayServer;
import dev.fugu.map.visibility.PlayerVisibilityTracker;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class FuguMapPluginTest {

    @Test
    void visibilityFlagBitsEncodesAuthMetadataAndPoseFlagsAndZeroesRestrictedWorld() {
        UUID uuid = UUID.randomUUID();
        int pose = MapActorDeltaCodec.FLAG_SNEAKING
                | MapActorDeltaCodec.FLAG_DASHING
                | MapActorDeltaCodec.FLAG_RIDING;
        var mapped = new PlayerVisibilityTracker.AuthoritativeActorState(
                uuid, "Alice", "world", true, 1.0, 64.0, 2.0, 45f, 10f,
                MapVisibilityEngine.VisibilitySetting.PARTY, true, true, pose);
        int flags = FuguMapPlugin.visibilityFlagBits(mapped);
        assertEquals(0x9E00 | pose, flags);
        assertTrue((flags & FuguMapPlugin.AUTH_META_V2) != 0);
        assertEquals(2, (flags >>> 8) & 0x3);
        assertTrue((flags & 0x0400) != 0, "invisible bit");
        assertTrue((flags & 0x0800) != 0, "spectator bit");
        assertTrue((flags & 0x1000) != 0, "mappedWorld bit");
        assertEquals(pose, flags & 0xFF);

        // Verify all visibility ordinals in bits 8..9.
        for (var setting : MapVisibilityEngine.VisibilitySetting.values()) {
            int expectedVis = switch (setting) {
                case PUBLIC -> 0;
                case APPROXIMATE -> 1;
                case PARTY -> 2;
                case HIDDEN -> 3;
            };
            var state = new PlayerVisibilityTracker.AuthoritativeActorState(
                    uuid, "Alice", "world", true, 0, 0, 0, 0f, 0f, setting, false, false);
            int f = FuguMapPlugin.visibilityFlagBits(state);
            assertEquals(FuguMapPlugin.AUTH_META_V2 | 0x1000 | (expectedVis << 8), f);
            assertEquals(0, f & 0xFF, "12-arg ctor defaults poseFlags to 0");
        }

        // Restricted world must strip poseFlags and mappedWorld bit even if non-zero passed.
        var restricted = new PlayerVisibilityTracker.AuthoritativeActorState(
                uuid, "Bob", "fugu_raid", false, 0, 0, 0, 0f, 0f,
                MapVisibilityEngine.VisibilitySetting.APPROXIMATE, false, false, 0xFF);
        int restrictedFlags = FuguMapPlugin.visibilityFlagBits(restricted);
        assertEquals(FuguMapPlugin.AUTH_META_V2 | (1 << 8), restrictedFlags);
        assertEquals(0, restrictedFlags & 0xFF);
        assertEquals(0, restrictedFlags & 0x1000);

        // Roundtrip through FMA2 codec preserves the 16-bit flag word.
        byte[] encoded = MapActorDeltaCodec.encode(new MapActorDeltaCodec.Frame(
                1_000L, 123L, List.of(MapActorDeltaCodec.ActorDelta.of(
                        uuid, 1f, 64f, 2f, 0f, 0f, 0f, flags, 0, 0f, 0))));
        MapActorDeltaCodec.Frame decoded = MapActorDeltaCodec.decode(encoded);
        assertEquals(flags, decoded.actors().get(0).flags());
    }

    @Test
    void fullSyncEventsSectionUsesV3FormatWithTitleAndPeriod() throws Exception {
        // Integration bug regression (slot-2): Section 4 must carry title/startsAtMs/
        // expiresAtMs (v3) in the exact order the gateway FullSyncDecoder reads them, and
        // hidden-location events must still zero their coordinates.
        var visible = new MapEventProvider.MapEventMarker(
                "evt-visible", MapEventProvider.MapEventCategory.LANDMARK_ADMIN,
                "釣り大会", "説明文", "world", 10.0, 64.0, -20.0, 7.5, 111L, 222L, true);
        var hidden = new MapEventProvider.MapEventMarker(
                "evt-hidden", MapEventProvider.MapEventCategory.BOSS_RAID,
                "ボスハント", "説明文", "world_nether", 999.0, 888.0, 777.0, 3.0, 333L, 444L, false);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(FuguMapPlugin.FULL_SYNC_FORMAT_VERSION);
        FuguMapPlugin.writeFullSyncEventsSection(dos, List.of(visible, hidden));
        dos.flush();

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()));
        assertEquals(3, in.readInt(), "FULL_SYNC format version must be 3");
        assertEquals(FuguMapPlugin.FULL_SYNC_FORMAT_VERSION, 3);
        assertEquals(2, in.readInt());

        assertEquals("evt-visible", readUtf8(in));
        assertEquals("LANDMARK_ADMIN", readUtf8(in));
        assertEquals("釣り大会", readUtf8(in), "title must survive the wire (was empty under v2)");
        assertEquals("world", readUtf8(in));
        assertEquals(1, in.readByte());
        assertEquals(10.0, in.readDouble(), 0.0d);
        assertEquals(64.0, in.readDouble(), 0.0d);
        assertEquals(-20.0, in.readDouble(), 0.0d);
        assertEquals(7.5, in.readDouble(), 0.0d);
        assertEquals(111L, in.readLong());
        assertEquals(222L, in.readLong());

        assertEquals("evt-hidden", readUtf8(in));
        assertEquals("BOSS_RAID", readUtf8(in));
        assertEquals("ボスハント", readUtf8(in));
        assertEquals("world_nether", readUtf8(in));
        assertEquals(0, in.readByte());
        assertEquals(0.0, in.readDouble(), 0.0d, "hidden coordinates must be zeroed on the wire");
        assertEquals(0.0, in.readDouble(), 0.0d);
        assertEquals(0.0, in.readDouble(), 0.0d);
        assertEquals(3.0, in.readDouble(), 0.0d);
        assertEquals(333L, in.readLong());
        assertEquals(444L, in.readLong());
        assertEquals(0, in.available(), "no trailing bytes beyond the v3 section");

        // Null/empty catalogs encode as a bare zero count.
        ByteArrayOutputStream emptyBaos = new ByteArrayOutputStream();
        DataOutputStream emptyDos = new DataOutputStream(emptyBaos);
        FuguMapPlugin.writeFullSyncEventsSection(emptyDos, null);
        FuguMapPlugin.writeFullSyncEventsSection(emptyDos, List.of());
        emptyDos.flush();
        DataInputStream emptyIn = new DataInputStream(new ByteArrayInputStream(emptyBaos.toByteArray()));
        assertEquals(0, emptyIn.readInt());
        assertEquals(0, emptyIn.readInt());
        assertEquals(0, emptyIn.available());
    }

    /** Mirrors the plugin's writeUtf8 framing (int32 byte length + UTF-8 bytes). */
    private static String readUtf8(DataInputStream in) throws IOException {
        int len = in.readInt();
        byte[] bytes = in.readNBytes(len);
        assertEquals(len, bytes.length);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    @Test
    void initialMeshScanTargetsIncludeMappedSpawnsAndPlayersOnly() {
        // Regression (Visual QA: web map terrain never rendered): gateway establishment must
        // produce spawn (r=4) + online-player (r=2) scan targets, mapped worlds only.
        List<FuguMapPlugin.WorldChunkRef> spawnChunks = List.of(
                new FuguMapPlugin.WorldChunkRef("world", 0, 0),
                new FuguMapPlugin.WorldChunkRef("fugu_raid", 9, 9),
                new FuguMapPlugin.WorldChunkRef("world_nether", -1, 2));
        List<FuguMapPlugin.WorldChunkRef> playerChunks = List.of(
                new FuguMapPlugin.WorldChunkRef("world", 3, 4),
                new FuguMapPlugin.WorldChunkRef("fugu_raid", 5, 5),
                new FuguMapPlugin.WorldChunkRef("world_the_end", 1, 1),
                new FuguMapPlugin.WorldChunkRef("world_nether", -2, -3));

        List<FuguMapPlugin.InitialScanTarget> targets = FuguMapPlugin.initialMeshScanTargets(
                List.of("world", "world_nether"), spawnChunks, playerChunks);

        assertEquals(List.of(
                new FuguMapPlugin.InitialScanTarget("world", 0, 0, 4),
                new FuguMapPlugin.InitialScanTarget("world_nether", -1, 2, 4),
                new FuguMapPlugin.InitialScanTarget("world", 3, 4, 2),
                new FuguMapPlugin.InitialScanTarget("world_nether", -2, -3, 2)), targets,
                "restricted/unmapped worlds (fugu_raid, unlisted the_end) must be rejected");
        assertEquals(4, FuguMapPlugin.INITIAL_SCAN_SPAWN_RADIUS_CHUNKS);
        assertEquals(2, FuguMapPlugin.INITIAL_SCAN_PLAYER_RADIUS_CHUNKS);
    }

    @Test
    void initialMeshScanTargetsAreNullSafeAndFailClosed() {
        assertEquals(List.of(), FuguMapPlugin.initialMeshScanTargets(null, null, null));
        assertEquals(List.of(),
                FuguMapPlugin.initialMeshScanTargets(List.of("world"), null, null));
        // No mapped allowlist -> no targets at all (fail-closed), even with valid refs.
        assertEquals(List.of(), FuguMapPlugin.initialMeshScanTargets(null,
                List.of(new FuguMapPlugin.WorldChunkRef("world", 0, 0)),
                List.of(new FuguMapPlugin.WorldChunkRef("world", 1, 1))));

        List<String> mappedWithNull = new ArrayList<>();
        mappedWithNull.add("world");
        mappedWithNull.add(null);
        List<FuguMapPlugin.WorldChunkRef> spawnsWithNull = new ArrayList<>();
        spawnsWithNull.add(null);
        spawnsWithNull.add(new FuguMapPlugin.WorldChunkRef(null, 7, 7));
        spawnsWithNull.add(new FuguMapPlugin.WorldChunkRef("world", 2, 3));
        List<FuguMapPlugin.WorldChunkRef> playersWithNull = new ArrayList<>();
        playersWithNull.add(null);
        playersWithNull.add(new FuguMapPlugin.WorldChunkRef("world", 4, 5));

        assertEquals(List.of(
                new FuguMapPlugin.InitialScanTarget("world", 2, 3, 4),
                new FuguMapPlugin.InitialScanTarget("world", 4, 5, 2)),
                FuguMapPlugin.initialMeshScanTargets(mappedWithNull, spawnsWithNull, playersWithNull),
                "null entries/names are skipped, valid refs still produce targets");
    }

    @Test
    void scheduleDebouncedFullSyncCoalescesBurstsAndRequiresEstablishedGateway() throws Exception {
        AtomicBoolean pending = new AtomicBoolean(false);
        List<Runnable> scheduled = new ArrayList<>();
        Path dir = Files.createTempDirectory("fugu-map-fullsync-test");
        Path secret = dir.resolve("map-gateway.secret");
        String secretValue = "0123456789abcdef0123456789abcdef";
        Files.writeString(secret, secretValue, StandardCharsets.UTF_8);
        byte[] expectedPayload = "SYNC-V3".getBytes(StandardCharsets.UTF_8);
        try (InternalGatewayServer server = new InternalGatewayServer(
                secret, false, "test-deploy", 0, () -> expectedPayload, null)) {
            server.start();

            // Burst before establish: coalesced to 1 task, and skipped safely when not established.
            assertTrue(FuguMapPlugin.scheduleDebouncedFullSync(pending, scheduled::add, () -> server, null));
            assertFalse(FuguMapPlugin.scheduleDebouncedFullSync(pending, scheduled::add, () -> server, null));
            assertFalse(FuguMapPlugin.scheduleDebouncedFullSync(pending, scheduled::add, () -> server, null));
            assertEquals(1, scheduled.size());
            scheduled.remove(0).run();
            assertFalse(pending.get());

            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", server.actualPort()), 3_000);
                socket.setSoTimeout(3_000);
                DataInputStream in = new DataInputStream(socket.getInputStream());
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                MapGatewayHmacAuth clientAuth = new MapGatewayHmacAuth(
                        secretValue.getBytes(StandardCharsets.UTF_8), "test-deploy", MapGatewayHmacAuth.Role.GATEWAY);

                MapGatewayStreamCodec.Frame paperChallenge = readFrame(in);
                var paperRec = new MapGatewayHmacAuth.Challenge(
                        paperChallenge.nonce(), paperChallenge.deploymentId(), paperChallenge.timestampMs(),
                        MapGatewayHmacAuth.Role.PAPER);
                byte[] gwNonce = MapGatewayHmacAuth.generateNonce();
                byte[] mac = clientAuth.computeResponse(paperRec, gwNonce, System.currentTimeMillis());
                writeFrame(out, MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE, paperChallenge.correlationId(),
                        gwNonce, mac, new byte[0], 0L);
                var gwChallenge = clientAuth.createChallenge(System.currentTimeMillis());
                writeFrame(out, MapGatewayStreamCodec.GatewayOp.AUTH_CHALLENGE, "gw-auth",
                        gwChallenge.nonce(), new byte[0], new byte[0], 1L);
                assertEquals(MapGatewayStreamCodec.GatewayOp.AUTH_RESPONSE, readFrame(in).op());
                assertEquals(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, readFrame(in).op());
                writeFrame(out, MapGatewayStreamCodec.GatewayOp.FULL_SYNC_ACK, "full-sync",
                        new byte[0], new byte[0], new byte[0], 2L);
                long deadline = System.currentTimeMillis() + 3_000L;
                while (!server.isEstablished() && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20L);
                }
                assertTrue(server.isEstablished());

                assertTrue(FuguMapPlugin.scheduleDebouncedFullSync(pending, scheduled::add, () -> server, null));
                assertFalse(FuguMapPlugin.scheduleDebouncedFullSync(pending, scheduled::add, () -> server, null));
                assertEquals(1, scheduled.size());
                scheduled.remove(0).run();
                assertFalse(pending.get());

                MapGatewayStreamCodec.Frame resync = readFrame(in);
                assertEquals(MapGatewayStreamCodec.GatewayOp.FULL_SYNC, resync.op());
                assertArrayEquals(expectedPayload, resync.payload());
            }
        }
    }

    private static MapGatewayStreamCodec.Frame readFrame(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len <= 0) {
            throw new EOFException("closed");
        }
        byte[] raw = new byte[len];
        in.readFully(raw);
        return MapGatewayStreamCodec.decode(raw);
    }

    private static void writeFrame(DataOutputStream out, MapGatewayStreamCodec.GatewayOp op,
            String correlationId, byte[] nonce, byte[] mac, byte[] payload, long seq) throws IOException {
        byte[] encoded = MapGatewayStreamCodec.encode(new MapGatewayStreamCodec.Frame(
                op, seq, System.currentTimeMillis(), "test-deploy", correlationId, nonce, mac, payload));
        out.writeInt(encoded.length);
        out.write(encoded);
        out.flush();
    }
}
