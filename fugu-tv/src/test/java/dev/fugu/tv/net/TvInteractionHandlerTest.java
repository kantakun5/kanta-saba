package dev.fugu.tv.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.core.furniture.TvFacing;
import dev.fugu.tv.core.furniture.TvMountType;
import dev.fugu.tv.core.furniture.TvSizeType;
import dev.fugu.tv.core.protocol.TvInteractionProtocol;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.playback.TvPlaybackManager;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class TvInteractionHandlerTest {

    static final UUID OWNER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID VIEWER = UUID.fromString("22222222-2222-2222-2222-222222222222");

    // SMALL_1X1 STAND screen plane for a SOUTH TV at origin (0,64,0): z = 0.59775
    static final double PLANE_Z = 0.5d + 0.09775d;
    static final double EYE_X = 0.5d;
    static final double EYE_Y = 64.5d;

    static final class FakeView implements TvSubscriptionManager.PlayerView {
        final UUID uuid;
        boolean online = true;
        boolean dead = false;
        final Set<String> perms = new HashSet<>(Set.of("fugu.tv.use"));
        String world = "world";
        double x = EYE_X;
        double y = 64.0d;
        double z = PLANE_Z + 3.0d;

        FakeView(UUID uuid) {
            this.uuid = uuid;
        }

        @Override public UUID uuid() { return uuid; }
        @Override public String name() { return "Fake"; }
        @Override public boolean online() { return online; }
        @Override public boolean dead() { return dead; }
        @Override public boolean hasPermission(String node) { return perms.contains(node); }
        @Override public Set<String> listeningChannels() { return Set.of(); }
        @Override public String worldName() { return world; }
        @Override public double x() { return x; }
        @Override public double y() { return y; }
        @Override public double z() { return z; }
    }

    private static TvPlaybackManager.PlaybackSnapshot snapshot(String tvId, UUID owner, String world,
            int x, int y, int z, TvStateAnchorFrame.PermissionMode mode, String state) {
        return new TvPlaybackManager.PlaybackSnapshot(
                tvId, owner.toString(), "Owner", world, "00000000-0000-0000-0000-000000000001",
                x, y, z, TvFacing.SOUTH, TvSizeType.SMALL_1X1, TvMountType.STAND,
                mode, TvStateAnchorFrame.PlayState.IDLE, null,
                0L, 1_000L, 1.0d, 0L, 1L, 1L, 0L, 1L, state);
    }

    private static TvPlaybackManager.PlaybackSnapshot activeTv() {
        return snapshot("tv-1", OWNER, "world", 0, 64, 0,
                TvStateAnchorFrame.PermissionMode.QUEUE_ONLY, "ACTIVE");
    }

    private static TvInteractionHandler handler(Supplier<List<TvPlaybackManager.PlaybackSnapshot>> snapshots,
            BooleanSupplier ready, Predicate<UUID> watchAlong) {
        return new TvInteractionHandler(null, snapshots, null, ready, watchAlong);
    }

    private static TvInteractionHandler handler(List<TvPlaybackManager.PlaybackSnapshot> snapshots) {
        return handler(() -> snapshots, () -> true, uuid -> false);
    }

    /** Eye 3 blocks in front of {@code tv}'s screen centre, looking straight at it (-z for SOUTH). */
    private static TvInteractionProtocol.Response interact(TvInteractionHandler h, TvSubscriptionManager.PlayerView view) {
        return h.handle(view, EYE_X, EYE_Y, PLANE_Z + 3.0d, 0, 0, -1,
                TvInteractionProtocol.encodeInteractRequest());
    }

    private static byte[] encode(TvInteractionProtocol.Response r) {
        return r.ok() ? TvInteractionProtocol.encodeOk(r.tvIdOrEmpty())
                : TvInteractionProtocol.encodeError(r.errorCodeOrEmpty());
    }

    @Test
    void hitReturnsOkWithTvIdAndRoundTrips() {
        var h = handler(List.of(activeTv()));
        TvInteractionProtocol.Response r = interact(h, new FakeView(VIEWER));
        assertTrue(r.ok());
        assertEquals("tv-1", r.tvIdOrEmpty());
        assertEquals("", r.errorCodeOrEmpty());
        TvInteractionProtocol.Response decoded = TvInteractionProtocol.decodeResponse(encode(r));
        assertTrue(decoded.ok());
        assertEquals("tv-1", decoded.tvIdOrEmpty());
    }

    @Test
    void nearestEligibleTvWins() {
        // second SOUTH TV 2 blocks further along -z: same ray, 5 blocks away vs 3
        var near = activeTv();
        var far = snapshot("tv-2", OWNER, "world", 0, 64, -2,
                TvStateAnchorFrame.PermissionMode.EVERYONE, "ACTIVE");
        TvInteractionProtocol.Response r = interact(handler(List.of(far, near)), new FakeView(VIEWER));
        assertTrue(r.ok());
        assertEquals("tv-1", r.tvIdOrEmpty());
    }

    @Test
    void viewableFarTvBeatsUnviewableNearTv() {
        var nearPrivate = snapshot("tv-priv", OWNER, "world", 0, 64, 0,
                TvStateAnchorFrame.PermissionMode.OWNER_ONLY, "ACTIVE");
        var farPublic = snapshot("tv-pub", OWNER, "world", 0, 64, -2,
                TvStateAnchorFrame.PermissionMode.EVERYONE, "ACTIVE");
        TvInteractionProtocol.Response r = interact(handler(List.of(nearPrivate, farPublic)), new FakeView(VIEWER));
        assertTrue(r.ok());
        assertEquals("tv-pub", r.tvIdOrEmpty());
    }

    @Test
    void badPayloadIsBadRequest() {
        var h = handler(List.of(activeTv()));
        var view = new FakeView(VIEWER);
        for (byte[] raw : new byte[][] {
                null, new byte[0],
                "hello".getBytes(StandardCharsets.UTF_8),
                "interact ".getBytes(StandardCharsets.UTF_8),
                new byte[17]}) {
            TvInteractionProtocol.Response r = h.handle(view, EYE_X, EYE_Y, PLANE_Z + 3.0, 0, 0, -1, raw);
            assertFalse(r.ok());
            assertEquals(TvInteractionProtocol.ERROR_BAD_REQUEST, r.errorCodeOrEmpty());
        }
    }

    @Test
    void notReadySupplierIsNotReady() {
        var h = handler(() -> List.of(activeTv()), () -> false, uuid -> false);
        TvInteractionProtocol.Response r = interact(h, new FakeView(VIEWER));
        assertEquals(TvInteractionProtocol.ERROR_NOT_READY, r.errorCodeOrEmpty());
    }

    @Test
    void pausedGateIsNotReady() {
        DispatchGate gate = new DispatchGate("boot-1");
        gate.setMutationsPaused(true);
        var h = new TvInteractionHandler(null, () -> List.of(activeTv()), gate, () -> true, uuid -> false);
        TvInteractionProtocol.Response r = interact(h, new FakeView(VIEWER));
        assertEquals(TvInteractionProtocol.ERROR_NOT_READY, r.errorCodeOrEmpty());
    }

    @Test
    void permissionFailuresArePermissionDenied() {
        var h = handler(List.of(activeTv()));

        var noPerm = new FakeView(VIEWER);
        noPerm.perms.clear();
        assertEquals(TvInteractionProtocol.ERROR_PERMISSION_DENIED,
                interact(h, noPerm).errorCodeOrEmpty());

        var offline = new FakeView(VIEWER);
        offline.online = false;
        assertEquals(TvInteractionProtocol.ERROR_PERMISSION_DENIED,
                interact(h, offline).errorCodeOrEmpty());

        var dead = new FakeView(VIEWER);
        dead.dead = true;
        assertEquals(TvInteractionProtocol.ERROR_PERMISSION_DENIED,
                interact(h, dead).errorCodeOrEmpty());

        assertEquals(TvInteractionProtocol.ERROR_PERMISSION_DENIED,
                interact(h, new FakeView(null)).errorCodeOrEmpty());
        assertEquals(TvInteractionProtocol.ERROR_PERMISSION_DENIED,
                interact(h, null).errorCodeOrEmpty());
    }

    @Test
    void watchAlongIsPermissionDenied() {
        var h = handler(() -> List.of(activeTv()), () -> true, uuid -> true);
        assertEquals(TvInteractionProtocol.ERROR_PERMISSION_DENIED,
                interact(h, new FakeView(VIEWER)).errorCodeOrEmpty());
    }

    @Test
    void noTvCases() {
        // no snapshots at all
        assertEquals(TvInteractionProtocol.ERROR_NO_TV,
                interact(handler(List.of()), new FakeView(VIEWER)).errorCodeOrEmpty());
        // TV in another world
        var otherWorld = snapshot("tv-1", OWNER, "world_nether", 0, 64, 0,
                TvStateAnchorFrame.PermissionMode.EVERYONE, "ACTIVE");
        assertEquals(TvInteractionProtocol.ERROR_NO_TV,
                interact(handler(List.of(otherWorld)), new FakeView(VIEWER)).errorCodeOrEmpty());
        // aiming away from the only TV
        var h = handler(List.of(activeTv()));
        TvInteractionProtocol.Response away = h.handle(new FakeView(VIEWER),
                EYE_X, EYE_Y, PLANE_Z + 3.0, 0, 0, 1, TvInteractionProtocol.encodeInteractRequest());
        assertEquals(TvInteractionProtocol.ERROR_NO_TV, away.errorCodeOrEmpty());
    }

    @Test
    void aimedBeyondSixBlocksIsOutOfRange() {
        var h = handler(List.of(activeTv()));
        TvInteractionProtocol.Response r = h.handle(new FakeView(VIEWER),
                EYE_X, EYE_Y, PLANE_Z + 7.0, 0, 0, -1, TvInteractionProtocol.encodeInteractRequest());
        assertEquals(TvInteractionProtocol.ERROR_OUT_OF_RANGE, r.errorCodeOrEmpty());
    }

    @Test
    void inactiveTvHitIsTvNotActive() {
        var inactive = snapshot("tv-old", OWNER, "world", 0, 64, 0,
                TvStateAnchorFrame.PermissionMode.EVERYONE, "PICKED_UP");
        assertEquals(TvInteractionProtocol.ERROR_TV_NOT_ACTIVE,
                interact(handler(List.of(inactive)), new FakeView(VIEWER)).errorCodeOrEmpty());
    }

    @Test
    void ownerOnlyTvPermissionMatrix() {
        var priv = snapshot("tv-priv", OWNER, "world", 0, 64, 0,
                TvStateAnchorFrame.PermissionMode.OWNER_ONLY, "ACTIVE");
        var h = handler(List.of(priv));
        // stranger: denied
        assertEquals(TvInteractionProtocol.ERROR_PERMISSION_DENIED,
                interact(h, new FakeView(VIEWER)).errorCodeOrEmpty());
        // owner: ok
        TvInteractionProtocol.Response owner = interact(h, new FakeView(OWNER));
        assertTrue(owner.ok());
        assertEquals("tv-priv", owner.tvIdOrEmpty());
        // admin stranger: ok
        var admin = new FakeView(VIEWER);
        admin.perms.add("fugu.tv.admin");
        assertTrue(interact(h, admin).ok());
    }

    @Test
    void zeroDirectionFailsClosedAsBadRequest() {
        var h = handler(List.of(activeTv()));
        TvInteractionProtocol.Response r = h.handle(new FakeView(VIEWER),
                EYE_X, EYE_Y, PLANE_Z + 3.0, 0, 0, 0, TvInteractionProtocol.encodeInteractRequest());
        assertEquals(TvInteractionProtocol.ERROR_BAD_REQUEST, r.errorCodeOrEmpty());
        // the view-only entry point has no look direction for non-Bukkit views
        TvInteractionProtocol.Response viewOnly = h.handle(new FakeView(VIEWER),
                TvInteractionProtocol.encodeInteractRequest());
        assertEquals(TvInteractionProtocol.ERROR_BAD_REQUEST, viewOnly.errorCodeOrEmpty());
    }

    @Test
    void registrationTogglesOfflineAndChannelsStaySeparateFromSeven() {
        var h = handler(List.of(activeTv()));
        assertFalse(h.isRegistered());
        assertFalse(h.registerChannels()); // no Bukkit plugin bound in tests
        assertTrue(h.isRegistered());
        h.unregisterChannels();
        assertFalse(h.isRegistered());
        // the existing 7-channel contract is untouched
        assertEquals(7, TvChannelHandler.ALL_CHANNELS.size());
        assertFalse(TvChannelHandler.ALL_CHANNELS.contains(TvInteractionProtocol.C2S_CHANNEL));
        assertFalse(TvChannelHandler.ALL_CHANNELS.contains(TvInteractionProtocol.S2C_CHANNEL));
    }
}
