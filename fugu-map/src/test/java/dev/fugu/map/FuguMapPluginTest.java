package dev.fugu.map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.protocol.MapGatewayHmacAuth;
import dev.fugu.map.core.protocol.MapGatewayStreamCodec;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import dev.fugu.map.gateway.InternalGatewayServer;
import dev.fugu.map.visibility.PlayerVisibilityTracker;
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
    void scheduleDebouncedFullSyncCoalescesBurstsAndRequiresEstablishedGateway() throws Exception {
        AtomicBoolean pending = new AtomicBoolean(false);
        List<Runnable> scheduled = new ArrayList<>();
        Path dir = Files.createTempDirectory("fugu-map-fullsync-test");
        Path secret = dir.resolve("map-gateway.secret");
        String secretValue = "0123456789abcdef0123456789abcdef";
        Files.writeString(secret, secretValue, StandardCharsets.UTF_8);
        byte[] expectedPayload = "SYNC-V2".getBytes(StandardCharsets.UTF_8);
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
