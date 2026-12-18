package dev.fugu.blocks.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.blocks.PlacedBlockSnapshot;
import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.model.SubscriberSyncState;
import dev.fugu.blocks.sync.ChunkKey;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.sync.ChunkSubscriberSession;
import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockStudioActionsV2;
import dev.fugu.contracts.blocks.ChunkSyncAckExpectation;
import dev.fugu.contracts.blocks.BlockWireChannel;
import dev.fugu.contracts.blocks.BlockWireMessages;
import dev.fugu.contracts.blocks.BlockWireMessagesV2;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * BlocksWireRouter (design 5.2/5.4): pre-hello rejection, orthogonal
 * client_hello/server_hello negotiation, strict decoder selection (V2 trio
 * vs legacy wire, legacy vs extended resync schemas), chunk_sync_ack
 * point-1 wiring, public-trio separation, and FBM1 token_grant projection
 * binding (matching grants sent, drifted projections refused).
 */
class BlocksWireRouterTest {

    private static final String UUID = "123e4567-e89b-42d3-a456-426614174000";
    private static final String WORLD_KEY = "minecraft:overworld";
    private static final String WORLD_UUID = "223e4567-e89b-42d3-a456-426614174000";
    private static final String SHA = "a".repeat(64);
    private static final ChunkKey KEY = new ChunkKey(WORLD_KEY, 0, 0);
    private static final Set<BlockCapability> ALL = EnumSet.allOf(BlockCapability.class);

    private record Sent(String uuid, BlockWireChannel channel, byte[] frame) {}

    private static final class RecordingSink implements BlocksWireRouter.OutboundSink {
        final List<Sent> sent = new ArrayList<>();
        final List<String> chats = new ArrayList<>();

        @Override
        public void send(String playerUuid, BlockWireChannel channel, byte[] frame) {
            sent.add(new Sent(playerUuid, channel, frame));
        }

        @Override
        public void chat(String playerUuid, String message) {
            chats.add(message);
        }

        List<Sent> on(BlockWireChannel channel) {
            return sent.stream().filter(s -> s.channel() == channel).toList();
        }
    }

    private static final class FakeStudioPort implements BlocksWireRouter.StudioActionPort {
        final List<BlockStudioActionsV2.Action> v2 = new ArrayList<>();
        final List<BlockWireMessages.StudioActionMessage> legacy = new ArrayList<>();

        @Override
        public void handleV2(String playerUuid, BlockStudioActionsV2.Action action) {
            v2.add(action);
        }

        @Override
        public void handleLegacy(String playerUuid, BlockWireMessages.StudioActionMessage action) {
            legacy.add(action);
        }
    }

    private static final class FakeEligibility implements BlockTextureTokenService.TokenEligibilityPort {
        final ArrayDeque<Optional<BlockTextureTokenService.WorldSnapshot>> worldQueue = new ArrayDeque<>();
        final ArrayDeque<Optional<BlockTextureTokenService.DraftSnapshot>> draftQueue = new ArrayDeque<>();

        @Override
        public Optional<BlockTextureTokenService.WorldSnapshot> worldSnapshot(String playerUuid, String sha256) {
            var next = worldQueue.pollFirst();
            return next == null ? Optional.empty() : next;
        }

        @Override
        public Optional<BlockTextureTokenService.DraftSnapshot> draftSnapshot(
                String playerUuid, String draftId, String sha256) {
            var next = draftQueue.pollFirst();
            return next == null ? Optional.empty() : next;
        }
    }

    private RecordingSink sink;
    private FakeStudioPort studio;
    private ChunkSyncManager chunkSync;
    private FakeEligibility eligibility;
    private BlocksWireRouter router;
    private final AtomicLong nowMs = new AtomicLong(1_000L);

    @BeforeEach
    void setUp() {
        sink = new RecordingSink();
        studio = new FakeStudioPort();
        chunkSync = new ChunkSyncManager();
        chunkSync.registerSharedChunk(KEY, 5L, 10L, 3L,
                List.of(placed(1, 64, 1, "def1")));
        eligibility = new FakeEligibility();
        var tokenService = new BlockTextureTokenService(
                "test-secret", "dep-test", eligibility, () -> 1_000L);
        var dispatcher = new BlocksTokenGrantDispatcher(tokenService, sink);
        router = new BlocksWireRouter(ALL, chunkSync, sink, studio, dispatcher, nowMs::get);
    }

    private static PlacedBlockSnapshot placed(int x, int y, int z, String defId) {
        return new PlacedBlockSnapshot(WORLD_UUID, WORLD_KEY,
                Math.floorDiv(x, 16), Math.floorDiv(z, 16), 5L, x, y, z, defId, 1L,
                "minecraft:stone", 0);
    }

    private long hello(Set<BlockCapability> caps) {
        long epoch = router.openConnection(UUID);
        byte[] frame = BlockStudioActionsV2.encode(
                new BlockStudioActionsV2.ClientHelloAction("req-hello", caps));
        var result = router.handleFrame(UUID, frame);
        assertEquals(BlocksWireRouter.Kind.SERVER_HELLO_SENT, result.kind());
        return epoch;
    }

    private static byte[] legacyFrame(String action, String requestId) {
        return BlockWireMessages.encodeStudioAction(new BlockWireMessages.StudioActionMessage(
                action, requestId, null, 0L, null, null, null, null, null, null, null, null, 0));
    }

    @Test
    void nonHelloFrameRejectedBeforeNegotiation() {
        router.openConnection(UUID);
        var result = router.handleFrame(UUID, legacyFrame("list_public", "r1"));
        assertEquals(BlocksWireRouter.Kind.REJECTED_NOT_HELLO, result.kind());
        assertTrue(sink.sent.isEmpty(), "no studio frame may be sent before negotiation");
        assertEquals(1, sink.chats.size(), "chat notice only (studio_error requires v1_studio_v2)");
        assertTrue(studio.legacy.isEmpty() && studio.v2.isEmpty());
    }

    @Test
    void helloNegotiatesOrthogonalCapsAndTokenAbsentFromMatrix() {
        long epoch = hello(EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2));
        assertEquals(1L, epoch);
        var hellos = sink.on(BlockWireChannel.STUDIO_S2C);
        assertEquals(1, hellos.size());
        var message = BlockWireMessagesV2.decodeServerHello(hellos.get(0).frame());
        assertEquals(epoch, message.connectionEpoch());
        assertEquals(Set.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2),
                message.negotiatedCaps());

        // token_grant was never negotiated: refresh is a capability rejection, no FBM1 frame.
        byte[] refresh = BlockStudioActionsV2.encode(new BlockStudioActionsV2.RequestTokenRefreshAction(
                "r-tok", "world", SHA, "tokref-1", null));
        var rejected = router.handleFrame(UUID, refresh);
        assertEquals(BlocksWireRouter.Kind.REJECTED_CAPABILITY, rejected.kind());
        assertTrue(sink.on(BlockWireChannel.META_S2C).isEmpty());
    }

    @Test
    void tokenGrantSentOnProjectionMatchAndRefusedOnDrift() {
        hello(ALL);
        var snapshot = new BlockTextureTokenService.WorldSnapshot(
                7L, 1L, 0L, false,
                Set.of(BlockTextureTokenService.Ground.CREATOR), 999_999_999L);
        eligibility.worldQueue.add(Optional.of(snapshot));
        eligibility.worldQueue.add(Optional.of(snapshot));
        byte[] refresh = BlockStudioActionsV2.encode(new BlockStudioActionsV2.RequestTokenRefreshAction(
                "r-tok", "world", SHA, "tokref-1", null));
        var ok = router.handleFrame(UUID, refresh);
        assertEquals(BlocksWireRouter.Kind.TOKEN_DISPATCHED, ok.kind());
        var grants = sink.on(BlockWireChannel.META_S2C);
        assertEquals(1, grants.size());
        var decoded = BlockWireMessagesV2.decodeTokenGrant(grants.get(0).frame(), ALL);
        assertEquals(1, decoded.grants().size());
        assertEquals("world", decoded.grants().get(0).scope());
        assertEquals(SHA, decoded.grants().get(0).sha256());
        assertFalse(decoded.grants().get(0).token().isBlank());

        // Projection drift between evaluation and the pre-sign re-check: refused, nothing sent.
        sink.sent.clear();
        var drifted = new BlockTextureTokenService.WorldSnapshot(
                8L, 1L, 0L, false,
                Set.of(BlockTextureTokenService.Ground.CREATOR), 999_999_999L);
        eligibility.worldQueue.add(Optional.of(snapshot));
        eligibility.worldQueue.add(Optional.of(drifted));
        var refused = router.handleFrame(UUID, refresh);
        assertEquals(BlocksWireRouter.Kind.REJECTED_DOMAIN, refused.kind());
        assertTrue(sink.on(BlockWireChannel.META_S2C).isEmpty());
    }

    @Test
    void legacyResyncSchemaOnlyOnNonSplitConnection() {
        long epoch = hello(EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2));
        var session = chunkSync.subscribe(epoch, 11L, UUID, KEY,
                EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2));
        // Establish the sent seq first: a same-generation seq ahead of lastSentSeq suspends.
        chunkSync.sendFullImage(session.key(), 1_000L);
        sink.sent.clear();
        byte[] legacy = BlockStudioActionsV2.encode(new BlockStudioActionsV2.LegacyRequestChunkResyncAction(
                "r-resync", WORLD_KEY, 0, 0, 5L, 0L));
        var result = router.handleFrame(UUID, legacy);
        assertEquals(BlocksWireRouter.Kind.RESYNC_HANDLED, result.kind());
        assertTrue(result.detail().contains("FULL_IMAGE_LEGACY"), result.detail());
        var chunks = sink.on(BlockWireChannel.CHUNK_S2C);
        assertEquals(1, chunks.size());
        var snapshot = BlockWireMessages.decodeChunkSnapshot(chunks.get(0).frame());
        assertTrue(snapshot.fullReset());
        assertEquals(5L, snapshot.chunkGen());

        // Extended schema keys on the same connection: strict-schema rejection, no guessing.
        sink.sent.clear();
        byte[] extended = BlockStudioActionsV2.encode(new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                "r-resync2", WORLD_KEY, 0, 0, 5L, 11L, true, null, null, null));
        var rejected = router.handleFrame(UUID, extended);
        assertEquals(BlocksWireRouter.Kind.REJECTED_MALFORMED, rejected.kind());
        assertTrue(sink.on(BlockWireChannel.CHUNK_S2C).isEmpty());
    }

    @Test
    void extendedResyncAndAckPoint1OnSplitConnection() {
        long epoch = hello(ALL);
        var caps = EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_CHUNK_SPLIT);
        ChunkSubscriberSession session = chunkSync.subscribe(epoch, 11L, UUID, KEY, caps);
        var frames = chunkSync.sendFullImage(session.key(), 1_000L);
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, session.state());
        assertEquals(0L, frames.get(0).seq());

        // Legacy single-seq schema on a split connection: strict rejection.
        byte[] legacy = BlockStudioActionsV2.encode(new BlockStudioActionsV2.LegacyRequestChunkResyncAction(
                "r-legacy", WORLD_KEY, 0, 0, 5L, 0L));
        assertEquals(BlocksWireRouter.Kind.REJECTED_MALFORMED,
                router.handleFrame(UUID, legacy).kind());

        // Wrong-seq ACK: rejected, still awaiting (never silently ACTIVE).
        byte[] wrongAck = BlockStudioActionsV2.encode(new BlockStudioActionsV2.ChunkSyncAckAction(
                "r-ack-bad", WORLD_KEY, 0, 0, 11L, 5L, 9L, 10L));
        assertEquals(BlocksWireRouter.Kind.CHUNK_ACK_REJECTED,
                router.handleFrame(UUID, wrongAck).kind());
        assertEquals(SubscriberSyncState.AWAITING_RECOVERY_ACK, session.state());

        // Exact point-1 tuple activates the subscriber through the router.
        byte[] ack = BlockStudioActionsV2.encode(new BlockStudioActionsV2.ChunkSyncAckAction(
                "r-ack", WORLD_KEY, 0, 0, 11L, 5L, 0L, 10L));
        assertEquals(BlocksWireRouter.Kind.CHUNK_ACK_ACCEPTED,
                router.handleFrame(UUID, ack).kind());
        assertEquals(SubscriberSyncState.ACTIVE, session.state());
    }

    @Test
    void extendedResyncOnSplitConnectionSendsSnapshotParts() {
        long epoch = hello(ALL);
        var caps = EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_CHUNK_SPLIT);
        chunkSync.subscribe(epoch, 11L, UUID, KEY, caps);
        byte[] extended = BlockStudioActionsV2.encode(new BlockStudioActionsV2.ExtendedRequestChunkResyncAction(
                "r-ext", WORLD_KEY, 0, 0, 5L, 11L, true, 3L, null, null));
        var result = router.handleFrame(UUID, extended);
        assertEquals(BlocksWireRouter.Kind.RESYNC_HANDLED, result.kind());
        var chunks = sink.on(BlockWireChannel.CHUNK_S2C);
        assertFalse(chunks.isEmpty());
        var part = BlockWireMessagesV2.decodeChunkSnapshotPart(chunks.get(0).frame(), ALL);
        assertEquals(11L, part.subscriptionEpoch());
        assertEquals(1, part.totalParts());
        assertTrue(part.fullReset());
    }

    @Test
    void publicTrioRoutedAsThreeDistinctActions() {
        hello(EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2));
        byte[] publish = BlockStudioActionsV2.encode(new BlockStudioActionsV2.PublishBlockAction(
                "r-pub", "def1", 3L, 10_000L));
        byte[] unpublish = BlockStudioActionsV2.encode(new BlockStudioActionsV2.UnpublishBlockAction(
                "r-unpub", "def1", 4L));
        byte[] setPrice = BlockStudioActionsV2.encode(new BlockStudioActionsV2.SetPublicPriceAction(
                "r-price", "def1", 5L, 20_000L, dev.fugu.contracts.blocks.BlockVisibility.PUBLIC));
        assertEquals(BlocksWireRouter.Kind.DISPATCHED_V2, router.handleFrame(UUID, publish).kind());
        assertEquals(BlocksWireRouter.Kind.DISPATCHED_V2, router.handleFrame(UUID, unpublish).kind());
        assertEquals(BlocksWireRouter.Kind.DISPATCHED_V2, router.handleFrame(UUID, setPrice).kind());
        assertEquals(3, studio.v2.size());
        assertTrue(studio.v2.get(0) instanceof BlockStudioActionsV2.PublishBlockAction);
        assertTrue(studio.v2.get(1) instanceof BlockStudioActionsV2.UnpublishBlockAction);
        assertTrue(studio.v2.get(2) instanceof BlockStudioActionsV2.SetPublicPriceAction);
        assertEquals(10_000L, ((BlockStudioActionsV2.PublishBlockAction) studio.v2.get(0)).priceMinor());
    }

    @Test
    void generationTrioUsesDecoderSelectedByNegotiation() {
        // Legacy-only connection: old wire decoder handles generate.
        hello(EnumSet.of(BlockCapability.V1_BASE));
        byte[] legacyGenerate = BlockWireMessages.encodeStudioAction(
                new BlockWireMessages.StudioActionMessage(
                        "generate", "r-gen-legacy", "draft-1", 0L, null,
                        null, null, null, null, "a stone cube", null, null, 0));
        assertEquals(BlocksWireRouter.Kind.DISPATCHED_LEGACY,
                router.handleFrame(UUID, legacyGenerate).kind());
        assertEquals(1, studio.legacy.size());

        // Studio-v2 connection: V2 generate schema; the legacy frame shape is rejected strictly.
        String other = "123e4567-e89b-42d3-a456-426614174001";
        router.openConnection(other);
        router.handleFrame(other, BlockStudioActionsV2.encode(new BlockStudioActionsV2.ClientHelloAction(
                "h2", EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2))));
        byte[] v2Generate = BlockStudioActionsV2.encode(new BlockStudioActionsV2.GenerateV2Action(
                "r-gen-v2", "draft-1", 0L, 0L, "a stone cube"));
        assertEquals(BlocksWireRouter.Kind.DISPATCHED_V2, router.handleFrame(other, v2Generate).kind());
        assertEquals(BlocksWireRouter.Kind.REJECTED_MALFORMED,
                router.handleFrame(other, legacyGenerate).kind());
        assertTrue(studio.v2.stream().anyMatch(a -> a instanceof BlockStudioActionsV2.GenerateV2Action));
    }

    @Test
    void malformedFrameNeverThrowsAndErrorsSurfaceByNegotiation() {
        hello(EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2));
        var result = router.handleFrame(UUID, new byte[] {1, 2, 3});
        assertEquals(BlocksWireRouter.Kind.REJECTED_MALFORMED, result.kind());
        var errors = sink.on(BlockWireChannel.STUDIO_S2C).stream()
                .filter(s -> {
                    try {
                        BlockWireMessagesV2.decodeStudioError(s.frame(),
                                EnumSet.of(BlockCapability.V1_STUDIO_V2));
                        return true;
                    } catch (RuntimeException ex) {
                        return false;
                    }
                })
                .toList();
        assertEquals(1, errors.size(), "studio connection receives exactly one studio_error");
    }

    @Test
    void reHelloInvalidatesExistingChunkSubscriptions() {
        long epoch = hello(ALL);
        var caps = EnumSet.of(BlockCapability.V1_BASE, BlockCapability.V1_CHUNK_SPLIT);
        ChunkSubscriberSession session = chunkSync.subscribe(epoch, 11L, UUID, KEY, caps);
        chunkSync.sendFullImage(session.key(), 1_000L);
        assertTrue(session.isActiveSubscription());
        assertTrue(chunkSync.session(session.key()).isPresent());

        // Capability re-hello (downgrade to legacy) on the same connection:
        // the split subscription assembled under stale caps must be gone.
        byte[] rehello = BlockStudioActionsV2.encode(new BlockStudioActionsV2.ClientHelloAction(
                "req-rehello", EnumSet.of(BlockCapability.V1_BASE)));
        var result = router.handleFrame(UUID, rehello);
        assertEquals(BlocksWireRouter.Kind.SERVER_HELLO_SENT, result.kind());
        assertEquals(Set.of(BlockCapability.V1_BASE), result.negotiatedCaps());
        assertFalse(session.isActiveSubscription(),
                "re-hello must invalidate the stale-capability subscription");
        assertTrue(chunkSync.session(session.key()).isEmpty());
        assertTrue(chunkSync.sessionsForViewer(UUID).isEmpty());

        // A late ACK for the invalidated subscription is rejected, never accepted.
        var ack = chunkSync.onChunkSyncAck(session.key(),
                new ChunkSyncAckExpectation.ChunkSyncAckValues(11L, 5L, 0L, 10L));
        assertFalse(ack.accepted());
    }

    /**
     * N-5: the writer lane re-hellos (alternating cap sets) while a main-thread
     * reader repeatedly takes the negotiation snapshot. Every observed pair
     * must be internally consistent — helloComplete only with one whole cap
     * set, never torn (hello true beside empty/stale caps or vice versa) —
     * and both sets must become visible to the reader thread.
     */
    @Test
    void negotiationSnapshotNeverTornAcrossWriterReHello() throws Exception {
        var baseOnly = Set.of(BlockCapability.V1_BASE);
        var studioSet = Set.of(BlockCapability.V1_BASE, BlockCapability.V1_STUDIO_V2);
        assertEquals(new BlocksWireRouter.NegotiationSnapshot(false, Set.of()),
                router.negotiationSnapshot(UUID), "unknown connection starts unnegotiated");
        hello(baseOnly);

        List<byte[]> frames = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            var caps = i % 2 == 0 ? baseOnly : studioSet;
            frames.add(BlockStudioActionsV2.encode(
                    new BlockStudioActionsV2.ClientHelloAction("rw-" + i, caps)));
        }
        var writerDone = new AtomicBoolean(false);
        var writerFailure = new AtomicReference<Throwable>();
        var seenCaps = ConcurrentHashMap.newKeySet();
        var violation = new AtomicReference<String>();
        Thread writer = new Thread(() -> {
            try {
                for (byte[] frame : frames) {
                    router.handleFrame(UUID, frame);
                }
            } catch (Throwable ex) {
                writerFailure.set(ex);
            } finally {
                writerDone.set(true);
            }
        }, "wire-writer");
        writer.start();

        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while (!(writerDone.get() && seenCaps.size() == 2)
                && System.nanoTime() < deadline && violation.get() == null) {
            var snapshot = router.negotiationSnapshot(UUID);
            if (snapshot.helloComplete()) {
                seenCaps.add(snapshot.negotiatedCaps());
                if (!snapshot.negotiatedCaps().equals(baseOnly)
                        && !snapshot.negotiatedCaps().equals(studioSet)) {
                    violation.compareAndSet(null, "torn/stale caps beside helloComplete: " + snapshot);
                }
            } else if (!snapshot.negotiatedCaps().isEmpty()) {
                violation.compareAndSet(null, "caps visible before helloComplete: " + snapshot);
            }
            Thread.yield();
        }
        writer.join(10_000L);
        assertFalse(writer.isAlive(), "writer lane must finish");
        assertEquals(null, writerFailure.get(), "writer frame handling must not throw");
        assertEquals(null, violation.get(), "no torn negotiation snapshot may be observed");
        assertEquals(Set.of(baseOnly, studioSet), seenCaps,
                "reader thread must observe both negotiated sets (visibility)");

        // Quiescent pair reads agree, and the final frame (odd index) wins.
        var settled = router.negotiationSnapshot(UUID);
        assertTrue(settled.helloComplete());
        assertEquals(studioSet, settled.negotiatedCaps());
        assertTrue(router.helloComplete(UUID));
        assertEquals(studioSet, router.negotiatedCaps(UUID));
    }
}
