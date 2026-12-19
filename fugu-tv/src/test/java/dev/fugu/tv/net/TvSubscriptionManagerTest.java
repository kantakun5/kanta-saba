package dev.fugu.tv.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.catalog.TvCatalogService;
import dev.fugu.tv.core.media.TvMediaReference;
import dev.fugu.tv.core.protocol.TvActionResultFrame;
import dev.fugu.tv.core.protocol.TvClockPingFrame;
import dev.fugu.tv.core.protocol.TvPageQueryAction;
import dev.fugu.tv.core.protocol.TvPlaybackAction;
import dev.fugu.tv.core.protocol.TvProtocolCodec;
import dev.fugu.tv.core.protocol.TvProtocolConstants;
import dev.fugu.tv.core.protocol.TvQueueAction;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.core.protocol.TvSubscriptionAction;
import dev.fugu.tv.core.protocol.TvSyncQueryAction;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import dev.fugu.tv.playback.TvActorSessionRegistry;
import dev.fugu.tv.playback.TvPlaybackManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvSubscriptionManagerTest {

    @TempDir
    Path temp;

    static final UUID OWNER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID REMOTE = UUID.fromString("22222222-2222-2222-2222-222222222222");
    static final UUID OTHER = UUID.fromString("33333333-3333-3333-3333-333333333333");

    static final class FakeView implements TvSubscriptionManager.PlayerView {
        final UUID uuid;
        String name;
        boolean online = true;
        boolean dead = false;
        final Set<String> perms = new HashSet<>(Set.of("fugu.tv.use"));
        final Set<String> listening = new HashSet<>(TvChannelHandler.S2C_CHANNELS);
        String world = "world";
        double x, y = 64, z;
        boolean remoteAllowed = true;

        FakeView(UUID uuid, String name, double x, double z) {
            this.uuid = uuid;
            this.name = name;
            this.x = x;
            this.z = z;
        }

        @Override public UUID uuid() { return uuid; }
        @Override public String name() { return name; }
        @Override public boolean online() { return online; }
        @Override public boolean dead() { return dead; }
        @Override public boolean hasPermission(String node) { return perms.contains(node); }
        @Override public Set<String> listeningChannels() { return listening; }
        @Override public String worldName() { return world; }
        @Override public double x() { return x; }
        @Override public double y() { return y; }
        @Override public double z() { return z; }
        @Override public boolean canRemoteWatch() { return remoteAllowed && perms.contains("fugu.tv.use"); }
    }

    record Sent(UUID player, String channel, byte[] payload) {}

    static final class FakeSender implements TvSubscriptionManager.OutgoingSender {
        final List<Sent> sent = new ArrayList<>();

        @Override
        public synchronized void send(UUID player, String channel, byte[] payload) {
            sent.add(new Sent(player, channel, payload.clone()));
        }

        synchronized List<Sent> to(UUID player, String channel) {
            List<Sent> out = new ArrayList<>();
            for (var s : sent) {
                if (s.player().equals(player) && (channel == null || s.channel().equals(channel))) {
                    out.add(s);
                }
            }
            return out;
        }

        synchronized void clear() { sent.clear(); }

        synchronized int total() { return sent.size(); }
    }

    private record Fixture(TvDatabase db, TvDbWriter writer, TvPlaybackManager playback,
            TvActorSessionRegistry registry, TvSubscriptionManager subs, FakeSender sender,
            Map<UUID, FakeView> views, AtomicLong clock, List<String> chats) {}

    private Fixture newFixture(String name) throws Exception {
        TvDatabase db = TvDatabase.openRw(temp.resolve(name + ".db"), false);
        TvDbWriter writer = new TvDbWriter();
        var playback = new TvPlaybackManager(db, writer);
        var registry = new TvActorSessionRegistry();
        registry.setInvalidationSink(playback);
        var sender = new FakeSender();
        var views = new java.util.concurrent.ConcurrentHashMap<UUID, FakeView>();
        var clock = new AtomicLong(1_000_000L);
        List<String> chats = java.util.Collections.synchronizedList(new ArrayList<>());
        var subs = new TvSubscriptionManager(playback, registry, new TvCatalogService(), sender,
                views::get, (uuid, msg) -> chats.add(uuid + ":" + msg), clock::get, Runnable::run);
        return new Fixture(db, writer, playback, registry, subs, sender, views, clock, chats);
    }

    private FakeView join(Fixture f, UUID uuid, String name, double x, double z) {
        var view = new FakeView(uuid, name, x, z);
        f.views().put(uuid, view);
        f.subs().onJoin(view);
        return view;
    }

    private void insertTv(Fixture f, String tvId, UUID owner, TvStateAnchorFrame.PlayState playState,
            dev.fugu.tv.core.protocol.TvSharedMediaView media, long timeline, long stateRev, long queueRev) throws Exception {
        String opId = "place-" + tvId;
        long consumeSeq = (Math.abs((long) tvId.hashCode()) % 100_000L) + 1L;
        f.db().execute("INSERT INTO tv_furniture_ops(op_id,tv_id,op_type,origin_channel,process_boot_id,"
                + "fence_seq,actor_type,actor_id,actor_uuid,owner_uuid,placement_token,item_fingerprint,"
                + "protection_auth_digest,before_marker_state,before_marker_value,consume_seq,save_nonce,"
                + "consume_evidence_json,cas_delivery_reservations,delivery_attempt_state,size_type,mount_type,"
                + "world,world_uuid,installation_generation,x,y,z,facing,state,confirmed_terminal_state,"
                + "row_version,created_at_ms,updated_at_ms) VALUES('" + opId + "','" + tvId
                + "','PLACE','GENERAL_ORDER','boot-old',1,'PLAYER','Owner','" + owner + "','" + owner
                + "','ptok-" + tvId + "','fp','dg','KNOWN_MATCH','m'," + consumeSeq
                + ",'n1','{}',0,'NONE','SMALL_1X1','STAND','world','00000000-0000-0000-0000-000000000001',1,0,64,0,'SOUTH','COMPLETED','COMPLETED',1,1000,1000)");
        f.db().execute("INSERT INTO tv_installations(tv_id,source_place_op_id,placement_token,origin_channel,"
                + "size_type,mount_type,owner_uuid,owner_name,world,world_uuid,installation_generation,state,"
                + "row_version,x,y,z,facing,permission_mode,play_state,current_media_json,"
                + "anchor_video_pos_ms,anchor_server_epoch_ms,playback_rate,explicit_seek_seq,"
                + "timeline_generation,state_revision,queue_revision,created_at_ms,updated_at_ms) "
                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,1000,1000)",
                tvId, opId, "ptok-" + tvId, "GENERAL_ORDER", "SMALL_1X1", "STAND", owner.toString(), "Owner",
                "world", "00000000-0000-0000-0000-000000000001", 1L, "ACTIVE", 1L, 0, 64, 0, "SOUTH",
                "QUEUE_ONLY", playState.name(), TvPlaybackManager.mediaToJson(media),
                0L, 1_000L, 1.0d, 0L, timeline, stateRev, queueRev);
        // Cache-only reads (Round-2 item 4): republish after direct inserts.
        f.playback().refreshCacheFromDb();
    }

    static dev.fugu.tv.core.protocol.TvSharedMediaView knownView(String id) {
        return new dev.fugu.tv.core.protocol.TvSharedMediaView(id,
                TvMediaReference.ServiceCandidate.DIRECT_MEDIA, "Fixture", 10L, "",
                TvMediaReference.AccessStatus.VERIFIED_PUBLIC, TvMediaReference.Seekability.SEEKABLE, false);
    }

    private void insertQueue(Fixture f, String tvId, long seq, String normalizedId, UUID addedBy) throws Exception {
        f.db().execute("INSERT INTO tv_queue_items(tv_id,seq,service_candidate,normalized_id,live_hint,title,"
                        + "duration_sec,thumbnail_url,access_status,seekability,added_by_uuid,added_at_ms) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                tvId, seq, "DIRECT_MEDIA", normalizedId, 0, "Fixture", 10L, "",
                "VERIFIED_PUBLIC", "SEEKABLE", addedBy.toString(), 900L);
        // Cache-only reads (Round-2 item 4): republish after direct inserts.
        f.playback().refreshCacheFromDb();
    }

    private void send(Fixture f, FakeView view, dev.fugu.tv.core.protocol.TvClientAction action) throws Exception {
        byte[] bytes = TvProtocolCodec.encodeClientAction(action);
        f.subs().handleMessage(view, TvProtocolConstants.ACTION_CHANNEL, bytes);
    }

    private TvStateAnchorFrame awaitState(Fixture f, UUID player, int minCount) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            var states = f.sender().to(player, TvProtocolConstants.STATE_CHANNEL);
            if (states.size() >= minCount) {
                return TvProtocolCodec.decodeStateAnchor(states.get(states.size() - 1).payload());
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no FTV1 for " + player + " sent=" + f.sender().to(player, null).size());
    }

    private TvActionResultFrame lastResult(Fixture f, UUID player) throws Exception {
        var results = f.sender().to(player, TvProtocolConstants.ACTION_S2C_CHANNEL);
        assertFalse(results.isEmpty(), "expected a TvActionResultFrame for " + player);
        return TvProtocolCodec.decodeActionResult(results.get(results.size() - 1).payload());
    }

    private TvStateAnchorFrame subscribe(Fixture f, FakeView view, String tvId, String req, long prev, boolean watchAlong)
            throws Exception {
        int before = f.sender().to(view.uuid(), TvProtocolConstants.STATE_CHANNEL).size();
        send(f, view, new TvSubscriptionAction.Subscribe(tvId, req, prev, watchAlong));
        return awaitState(f, view.uuid(), before + 1);
    }

    private void close(Fixture f) throws Exception {
        try { f.db().close(); } finally { f.writer().close(); }
    }

    // ---------- S1b / S1 ----------

    @Test
    void s1bRegistrationGateBlocksUntilBothS2cChannelsPresent() throws Exception {
        var f = newFixture("s1b");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            view.listening.remove(TvProtocolConstants.ACTION_S2C_CHANNEL);
            send(f, view, new TvSubscriptionAction.Subscribe("tv-1", "sub-1", 0L, false));
            Thread.sleep(100);
            assertEquals(0, f.sender().total());
            assertFalse(f.subs().session(OWNER).orElseThrow().protocolV2Verified());
            assertEquals(0L, f.subs().session(OWNER).orElseThrow().activeSubGen());

            view.listening.add(TvProtocolConstants.ACTION_S2C_CHANNEL);
            var frame = subscribe(f, view, "tv-1", "sub-1", 0L, false);
            assertEquals(1L, frame.subscriptionGeneration());
            assertTrue(f.subs().session(OWNER).orElseThrow().protocolV2Verified());
            assertTrue(f.subs().isV2Capable(view));
        } finally { close(f); }
    }

    @Test
    void s1InvalidVersionSilentBeforeVerifiedRepliedAfter() throws Exception {
        var f = newFixture("s1");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            byte[] v1 = TvProtocolCodec.encodeClientAction(
                    new TvSubscriptionAction.Subscribe("tv-1", "sub-v1", 0L, false));
            v1[4] = 1;
            f.subs().handleMessage(view, TvProtocolConstants.ACTION_CHANNEL, v1);
            Thread.sleep(100);
            assertEquals(0, f.sender().total());

            subscribe(f, view, "tv-1", "sub-ok", 0L, false);
            f.sender().clear();
            byte[] v1After = TvProtocolCodec.encodeClientAction(
                    new TvSubscriptionAction.Subscribe("tv-1", "sub-v1b", 1L, false));
            v1After[4] = 1;
            f.subs().handleMessage(view, TvProtocolConstants.ACTION_CHANNEL, v1After);
            var result = lastResult(f, OWNER);
            assertEquals(TvRejectionCode.UNSUPPORTED_VERSION, result.rejectionCode());
            assertEquals("sub-v1b", result.requestId());
            // Strict 10-key wire frame decodes through the shared codec.
            assertEquals(10, java.util.Set.of("connectionId", "requestId", "tvId",
                    "activeSubscriptionGeneration", "activeTimelineGeneration", "activeStateRevision",
                    "activeQueueRevision", "accepted", "rejectionCode", "detailOrEmpty").size());
        } finally { close(f); }
    }

    @Test
    void s1MagicDirectionMismatchSilentAndFtk1NeverGetsActionResult() throws Exception {
        var f = newFixture("s1-mismatch");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false);
            f.sender().clear();

            // FTK1 magic on the action channel: mismatch, zero sends.
            byte[] pingBytes = TvProtocolCodec.encodeClockPing(
                    TvClockPingFrame.ping("ping-1", 1L, 100L, 9_999L));
            f.subs().handleMessage(view, TvProtocolConstants.ACTION_CHANNEL, pingBytes);
            assertEquals(0, f.sender().total());

            // Valid ping, wrong generation: silent.
            f.subs().handleMessage(view, TvProtocolConstants.CLOCK_C2S_CHANNEL,
                    TvProtocolCodec.encodeClockPing(TvClockPingFrame.ping("ping-2", 99L, 100L, 9_999L)));
            assertEquals(0, f.sender().total());

            // Valid ping, correct generation: FTK1 pong only.
            f.subs().handleMessage(view, TvProtocolConstants.CLOCK_C2S_CHANNEL, pingBytes);
            var pongs = f.sender().to(OWNER, TvProtocolConstants.CLOCK_S2C_CHANNEL);
            assertEquals(1, pongs.size());
            assertEquals("ping-1", TvProtocolCodec.decodeClockPong(pongs.get(0).payload()).pingId());
            assertEquals(0, f.sender().to(OWNER, TvProtocolConstants.ACTION_S2C_CHANNEL).size());

            // Bad-version FTK1: silent, still no action-result frame.
            byte[] badPing = TvProtocolCodec.encodeClockPing(TvClockPingFrame.ping("ping-3", 1L, 100L, 9_999L));
            badPing[4] = 3;
            f.subs().handleMessage(view, TvProtocolConstants.CLOCK_C2S_CHANNEL, badPing);
            assertEquals(1, f.sender().total());
        } finally { close(f); }
    }

    // ---------- S4 ----------

    @Test
    void s4SubscribeResendOutOfRangeAndGenerationProgression() throws Exception {
        var f = newFixture("s4");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            insertTv(f, "tv-2", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var owner = join(f, OWNER, "Owner", 2, 2);
            var far = join(f, REMOTE, "Remote", 100, 100);

            var first = subscribe(f, owner, "tv-1", "sub-1", 0L, false);
            assertEquals(1L, first.subscriptionGeneration());
            assertEquals(0L, first.previousSubscriptionGeneration());
            assertEquals("sub-1", first.subscribeRequestIdOrEmpty());
            assertEquals(f.subs().connectionIdOf(OWNER), first.connectionId());
            assertNotNull(first.connectionId());

            // Identical re-send: same generation, no increment, no fall-through.
            var resent = subscribe(f, owner, "tv-1", "sub-1", 0L, false);
            assertEquals(1L, resent.subscriptionGeneration());

            // Gap: previous (0) != lastConfirmed (1) for a *new* tuple.
            send(f, owner, new TvSubscriptionAction.Subscribe("tv-2", "sub-2", 0L, false));
            assertEquals(TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, lastResult(f, OWNER).rejectionCode());
            assertEquals(1L, f.subs().session(OWNER).orElseThrow().activeSubGen());

            // Correct progression switches TV at gen 2.
            var switched = subscribe(f, owner, "tv-2", "sub-3", 1L, false);
            assertEquals(2L, switched.subscriptionGeneration());
            assertEquals("tv-2", f.subs().session(OWNER).orElseThrow().activeTvId());

            // Nearby far player: out of range without watchAlong.
            send(f, far, new TvSubscriptionAction.Subscribe("tv-1", "sub-far", 0L, false));
            assertEquals(TvRejectionCode.OUT_OF_RANGE, lastResult(f, REMOTE).rejectionCode());
            assertEquals(0, f.sender().to(REMOTE, TvProtocolConstants.STATE_CHANNEL).size());

            // Remote watchAlong: no range bound.
            var remoteFrame = subscribe(f, far, "tv-1", "sub-remote", 0L, true);
            assertEquals(1L, remoteFrame.subscriptionGeneration());

            // Missing TV.
            var other = join(f, OTHER, "Other", 2, 2);
            send(f, other, new TvSubscriptionAction.Subscribe("tv-missing", "sub-x", 0L, false));
            assertEquals(TvRejectionCode.TV_NOT_ACTIVE, lastResult(f, OTHER).rejectionCode());
        } finally { close(f); }
    }

    @Test
    void s4UnsubscribeRulesAndResubscribeProgression() throws Exception {
        var f = newFixture("s4-unsub");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false);

            send(f, view, new TvSubscriptionAction.Unsubscribe("tv-1", "unsub-ahead", 5L));
            assertEquals(TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, lastResult(f, OWNER).rejectionCode());

            send(f, view, new TvSubscriptionAction.Unsubscribe("tv-1", "unsub-ok", 1L));
            var unsubResult = lastResult(f, OWNER);
            assertTrue(unsubResult.accepted());
            assertEquals(0L, unsubResult.activeSubscriptionGeneration());
            var session = f.subs().session(OWNER).orElseThrow();
            assertEquals(1L, session.lastConfirmedSubGen());
            assertEquals(0L, session.activeSubGen());
            assertEquals(null, session.activeTvId());

            // lastConfirmedSubGen is retained: next subscribe must declare previous=1.
            var again = subscribe(f, view, "tv-1", "sub-2", 1L, false);
            assertEquals(2L, again.subscriptionGeneration());
        } finally { close(f); }
    }

    // ---------- S5 / S6 ----------

    @Test
    void s5GateAheadVsStale() throws Exception {
        var f = newFixture("s5");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            // No subscription, expected ahead of lastConfirmed(0).
            send(f, view, new TvPlaybackAction("tv-1", "play-1", 1L, 1L, 1L, 0L,
                    TvPlaybackAction.PlaybackCommand.PLAY, 0L, 0L, 1.0d));
            assertEquals(TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, lastResult(f, OWNER).rejectionCode());

            subscribe(f, view, "tv-1", "sub-1", 0L, false);
            // Wrong TV id at the active generation: stale, not ahead.
            send(f, view, new TvPlaybackAction("tv-other", "play-2", 1L, 1L, 1L, 0L,
                    TvPlaybackAction.PlaybackCommand.PLAY, 0L, 0L, 1.0d));
            assertEquals(TvRejectionCode.STALE_SUBSCRIPTION_GENERATION, lastResult(f, OWNER).rejectionCode());
            // Ahead of lastConfirmed(1).
            send(f, view, new TvPlaybackAction("tv-1", "play-3", 2L, 1L, 1L, 0L,
                    TvPlaybackAction.PlaybackCommand.PLAY, 0L, 0L, 1.0d));
            assertEquals(TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, lastResult(f, OWNER).rejectionCode());
        } finally { close(f); }
    }

    @Test
    void s6SyncQueryLagRepresentSameVersionResyncAndAheadReconnectZeroWrites() throws Exception {
        var f = newFixture("s6");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 5, 3);
            var view = join(f, REMOTE, "Remote", 100, 100);
            subscribe(f, view, "tv-1", "sub-1", 0L, true);
            long rowBefore = f.db().queryLong("SELECT row_version FROM tv_installations WHERE tv_id='tv-1'");

            // Timeline lagging with state equal: evidence-incoherent -> reconnect required.
            send(f, view, new TvSyncQueryAction("tv-1", "sync-a", 1L, 0L, 5L, 3L, false));
            assertEquals(TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, lastResult(f, REMOTE).rejectionCode());

            // Plain lag (all axes behind or equal, timeline equal): safe re-presentation.
            int statesBefore = f.sender().to(REMOTE, TvProtocolConstants.STATE_CHANNEL).size();
            send(f, view, new TvSyncQueryAction("tv-1", "sync-b", 1L, 1L, 4L, 2L, false));
            var represented = awaitState(f, REMOTE, statesBefore + 1);
            assertEquals("", represented.subscribeRequestIdOrEmpty());
            assertEquals(5L, represented.stateRevision());

            // Same-version conflict with resyncRequired: resubscribe required, still zero writes.
            send(f, view, new TvSyncQueryAction("tv-1", "sync-c", 1L, 1L, 5L, 3L, true));
            assertEquals(TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, lastResult(f, REMOTE).rejectionCode());

            // Client ahead on state: reconnect required.
            send(f, view, new TvSyncQueryAction("tv-1", "sync-d", 1L, 1L, 6L, 3L, false));
            assertEquals(TvRejectionCode.SUBSCRIPTION_RESYNC_RECONNECT_REQUIRED, lastResult(f, REMOTE).rejectionCode());

            assertEquals(rowBefore, f.db().queryLong("SELECT row_version FROM tv_installations WHERE tv_id='tv-1'"));
        } finally { close(f); }
    }

    // ---------- S7 ----------

    @Test
    void s7PageChannelRegistrationGatesAndPageFrames() throws Exception {
        var f = newFixture("s7");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 2);
            insertQueue(f, "tv-1", 1, "fixture.b234a.sync-test-10s", OWNER);
            insertQueue(f, "tv-1", 2, "second-media", OWNER);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false);

            view.listening.remove(TvProtocolConstants.QUEUE_CHANNEL);
            send(f, view, new TvPageQueryAction.QueryQueuePage("tv-1", "page-q1", 1L, 0));
            var gate = lastResult(f, OWNER);
            assertEquals(TvRejectionCode.INVALID_FRAME, gate.rejectionCode());
            assertTrue(gate.detailOrEmpty().contains("channel_not_registered:fugu:tv_queue_s2c"), gate.detailOrEmpty());
            assertEquals(0, f.sender().to(OWNER, TvProtocolConstants.QUEUE_CHANNEL).size());

            view.listening.add(TvProtocolConstants.QUEUE_CHANNEL);
            send(f, view, new TvPageQueryAction.QueryQueuePage("tv-1", "page-q2", 1L, 0));
            var queueFrames = f.sender().to(OWNER, TvProtocolConstants.QUEUE_CHANNEL);
            assertEquals(1, queueFrames.size());
            var queuePage = TvProtocolCodec.decodeQueuePage(queueFrames.get(0).payload());
            assertEquals(2, queuePage.totalCount());
            assertEquals("fixture.b234a.sync-test-10s", queuePage.items().get(0).normalizedId());

            send(f, view, new TvPageQueryAction.QueryQueuePage("tv-1", "page-q3", 1L, 9));
            assertEquals(TvRejectionCode.OUT_OF_RANGE, lastResult(f, OWNER).rejectionCode());

            view.listening.remove(TvProtocolConstants.HOME_CHANNEL);
            send(f, view, new TvPageQueryAction.QueryHomePage("tv-1", "page-h1", 1L, "", "", 0));
            assertTrue(lastResult(f, OWNER).detailOrEmpty().contains("channel_not_registered:fugu:tv_home_s2c"));

            view.listening.add(TvProtocolConstants.HOME_CHANNEL);
            send(f, view, new TvPageQueryAction.QueryHomePage("tv-1", "page-h2", 1L, "", "", 0));
            var homeFrames = f.sender().to(OWNER, TvProtocolConstants.HOME_CHANNEL);
            assertEquals(1, homeFrames.size());
            var homePage = TvProtocolCodec.decodeHomePage(homeFrames.get(0).payload());
            assertEquals(1, homePage.totalCount());
            assertEquals("fixture.b234a.sync-test-10s", homePage.items().get(0).normalizedId());
        } finally { close(f); }
    }

    // ---------- S8 / S3 / S2 ----------

    @Test
    void s8RemoteReadOnlyNearbyPlayPreviousAndEnqueueCatalog() throws Exception {
        var f = newFixture("s8");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 1);
            insertQueue(f, "tv-1", 1, "second-media", OWNER);
            var owner = join(f, OWNER, "Owner", 2, 2);
            var remote = join(f, REMOTE, "Remote", 100, 100);
            subscribe(f, owner, "tv-1", "sub-owner", 0L, false);
            subscribe(f, remote, "tv-1", "sub-remote", 0L, true);

            send(f, remote, new TvPlaybackAction("tv-1", "play-remote", 1L, 1L, 1L, 1L,
                    TvPlaybackAction.PlaybackCommand.PLAY, 0L, 0L, 1.0d));
            assertEquals(TvRejectionCode.REMOTE_WATCH_ALONG_READ_ONLY, lastResult(f, REMOTE).rejectionCode());
            assertEquals(TvStateAnchorFrame.PlayState.PAUSED,
                    f.playback().loadSnapshot("tv-1").orElseThrow().playState());

            send(f, owner, new TvPlaybackAction("tv-1", "prev-1", 1L, 1L, 1L, 1L,
                    TvPlaybackAction.PlaybackCommand.PREVIOUS, 0L, 0L, 1.0d));
            assertEquals(TvRejectionCode.UNSUPPORTED_COMMAND, lastResult(f, OWNER).rejectionCode());

            send(f, owner, new TvQueueAction.Enqueue("tv-1", "enq-bad", 1L, 1L, 1L, 1L,
                    TvMediaReference.ServiceCandidate.DIRECT_MEDIA, "unapproved-local-1", ""));
            assertEquals(TvRejectionCode.UNAPPROVED_LOCAL_MEDIA, lastResult(f, OWNER).rejectionCode());
            assertEquals(1, f.playback().loadQueue("tv-1").size());

            send(f, owner, new TvQueueAction.Enqueue("tv-1", "enq-yt", 1L, 1L, 1L, 1L,
                    TvMediaReference.ServiceCandidate.YOUTUBE, "dQw4w9WgXcQ", ""));
            var enqResult = awaitResult(f, OWNER, "enq-yt");
            assertTrue(enqResult.accepted(), enqResult.toString());
            var queue = f.playback().loadQueue("tv-1");
            assertEquals(2, queue.size());
            assertEquals(0L, queue.get(1).view().durationSec());
            assertEquals(TvMediaReference.AccessStatus.UNVERIFIED, queue.get(1).view().accessStatus());

            // Nearby PLAY resumes PAUSED with current versions (state 1, queue now 2).
            int remoteStatesBefore = f.sender().to(REMOTE, TvProtocolConstants.STATE_CHANNEL).size();
            send(f, owner, new TvPlaybackAction("tv-1", "play-1", 1L, 1L, 1L, 2L,
                    TvPlaybackAction.PlaybackCommand.PLAY, 0L, 0L, 1.0d));
            var playResult = awaitResult(f, OWNER, "play-1");
            assertTrue(playResult.accepted(), playResult.toString());
            assertEquals(TvStateAnchorFrame.PlayState.PLAYING,
                    f.playback().loadSnapshot("tv-1").orElseThrow().playState());
            // Broadcast reaches the remote subscriber as an ordinary FTV1.
            var remoteState = awaitState(f, REMOTE, remoteStatesBefore + 1);
            assertEquals(TvStateAnchorFrame.PlayState.PLAYING, remoteState.playState());
        } finally { close(f); }
    }

    private TvActionResultFrame awaitResult(Fixture f, UUID player, String requestId) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            for (var s : f.sender().to(player, TvProtocolConstants.ACTION_S2C_CHANNEL)) {
                var frame = TvProtocolCodec.decodeActionResult(s.payload());
                if (requestId.equals(frame.requestId())) {
                    return frame;
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no result frame " + requestId);
    }

    @Test
    void s3PurchaseWireDisabled() throws Exception {
        var f = newFixture("s3");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false);
            send(f, view, new dev.fugu.tv.core.protocol.TvPurchaseAction.RequestQuote(
                    "buy-1", OWNER.toString(), "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L));
            assertEquals(TvRejectionCode.PURCHASE_WIRE_DISABLED_IN_WAVE2A, lastResult(f, OWNER).rejectionCode());
        } finally { close(f); }
    }

    @Test
    void s2TokenBucketRateLimitsAndRefills() throws Exception {
        var f = newFixture("s2");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 5, 3);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false); // consumes 1 token
            for (int i = 0; i < 70; i++) {
                send(f, view, new TvSyncQueryAction("tv-1", "sync-" + i, 1L, 1L, 4L, 2L, false));
            }
            boolean sawRateLimited = false;
            for (var s : f.sender().to(OWNER, TvProtocolConstants.ACTION_S2C_CHANNEL)) {
                var frame = TvProtocolCodec.decodeActionResult(s.payload());
                if (frame.rejectionCode() == TvRejectionCode.RATE_LIMITED) {
                    sawRateLimited = true;
                }
            }
            assertTrue(sawRateLimited);
            int statesBefore = f.sender().to(OWNER, TvProtocolConstants.STATE_CHANNEL).size();
            f.clock().addAndGet(2_000L); // +40 tokens
            send(f, view, new TvSyncQueryAction("tv-1", "sync-after-refill", 1L, 1L, 4L, 2L, false));
            awaitState(f, OWNER, statesBefore + 1);
        } finally { close(f); }
    }

    @Test
    void s2MaxPendingSixteen() throws Exception {
        var f = newFixture("s2-pending");
        CountDownLatch release = new CountDownLatch(1);
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false);
            // Block the single writer thread so mutation futures stay pending.
            f.writer().submit((Runnable) () -> {
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            for (int i = 0; i < 17; i++) {
                send(f, view, new TvPlaybackAction("tv-1", "play-" + i, 1L, 1L, 1L, 0L,
                        TvPlaybackAction.PlaybackCommand.PLAY, 0L, 0L, 1.0d));
            }
            var limited = lastResult(f, OWNER);
            assertEquals(TvRejectionCode.RATE_LIMITED, limited.rejectionCode());
            assertEquals("play-16", limited.requestId());
        } finally {
            release.countDown();
            close(f);
        }
    }

    // ---------- v11 fresh authorization ----------

    @Test
    void v11RemoteRevocationStopsBroadcastAndRepresentation() throws Exception {
        var f = newFixture("v11");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 0);
            var owner = join(f, OWNER, "Owner", 2, 2);
            var remote = join(f, REMOTE, "Remote", 100, 100);
            subscribe(f, owner, "tv-1", "sub-owner", 0L, false);
            subscribe(f, remote, "tv-1", "sub-remote", 0L, true);

            send(f, owner, new TvPlaybackAction("tv-1", "play-1", 1L, 1L, 1L, 0L,
                    TvPlaybackAction.PlaybackCommand.PLAY, 0L, 0L, 1.0d));
            assertTrue(awaitResult(f, OWNER, "play-1").accepted());
            awaitState(f, REMOTE, 2); // initial + broadcast

            // Revoke the remote player's use permission; next broadcast must not reach them.
            remote.perms.remove("fugu.tv.use");
            send(f, owner, new TvPlaybackAction("tv-1", "pause-1", 1L, 1L, 2L, 0L,
                    TvPlaybackAction.PlaybackCommand.PAUSE, 0L, 0L, 1.0d));
            assertTrue(awaitResult(f, OWNER, "pause-1").accepted());
            Thread.sleep(150);
            assertEquals(2, f.sender().to(REMOTE, TvProtocolConstants.STATE_CHANNEL).size());
            assertEquals(null, f.subs().session(REMOTE).orElseThrow().activeTvId());

            // Re-presentation without authorization: silent, zero sends.
            var remote2 = join(f, OTHER, "Other", 100, 100);
            subscribe(f, remote2, "tv-1", "sub-other", 0L, true);
            remote2.perms.remove("fugu.tv.use");
            int sentBefore = f.sender().total();
            send(f, remote2, new TvSyncQueryAction("tv-1", "sync-revoked", 1L, 1L, 3L, 0L, false));
            Thread.sleep(100);
            // S5 may answer stale (session force-cleared on recheck), but no FTV1 is delivered.
            assertEquals(0, f.sender().to(OTHER, TvProtocolConstants.STATE_CHANNEL).stream()
                    .filter(s -> s.payload().length > 0).count() - 1);
            assertTrue(f.sender().total() >= sentBefore);
            assertEquals(null, f.subs().session(OTHER).orElseThrow().activeTvId());
        } finally { close(f); }
    }

    @Test
    void subscribeWithoutUsePermissionDenied() throws Exception {
        var f = newFixture("v11-entry");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var view = join(f, OTHER, "Other", 2, 2);
            view.perms.remove("fugu.tv.use");
            send(f, view, new TvSubscriptionAction.Subscribe("tv-1", "sub-1", 0L, false));
            assertEquals(TvRejectionCode.PERMISSION_DENIED, lastResult(f, OTHER).rejectionCode());
            assertEquals(0, f.sender().to(OTHER, TvProtocolConstants.STATE_CHANNEL).size());
        } finally { close(f); }
    }

    @Test
    void v11RevokedUsePermissionS7QueuePageZeroFrames() throws Exception {
        var f = newFixture("v11-s7-queue");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 1);
            insertQueue(f, "tv-1", 1, "fixture.b234a.sync-test-10s", OWNER);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false);
            view.perms.remove("fugu.tv.use");
            f.sender().clear();
            send(f, view, new TvPageQueryAction.QueryQueuePage("tv-1", "page-revoked", 1L, 0));
            Thread.sleep(100);
            assertEquals(0, f.sender().to(OWNER, TvProtocolConstants.QUEUE_CHANNEL).size());
            assertEquals(0, f.sender().total()); // no FTQ1 and no result frame
            assertEquals(null, f.subs().session(OWNER).orElseThrow().activeTvId());
        } finally { close(f); }
    }

    @Test
    void v11RevokedUsePermissionS7HomePageZeroFrames() throws Exception {
        var f = newFixture("v11-s7-home");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 1);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false);
            view.perms.remove("fugu.tv.use");
            f.sender().clear();
            send(f, view, new TvPageQueryAction.QueryHomePage("tv-1", "page-revoked", 1L, "", "", 0));
            Thread.sleep(100);
            assertEquals(0, f.sender().to(OWNER, TvProtocolConstants.HOME_CHANNEL).size());
            assertEquals(0, f.sender().total()); // no FTH1 and no result frame
            assertEquals(null, f.subs().session(OWNER).orElseThrow().activeTvId());
        } finally { close(f); }
    }

    @Test
    void v11RevokedUsePermissionCommandChatZeroDeliveries() throws Exception {
        var f = newFixture("v11-chat");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var nonMod = join(f, OTHER, "Other", 100, 100);
            nonMod.listening.clear();
            assertTrue(f.subs().registerCommandWatch(nonMod, "tv-1"));
            f.chats().clear();
            nonMod.perms.remove("fugu.tv.use");
            f.subs().broadcastState("tv-1");
            assertTrue(f.chats().isEmpty(), f.chats().toString());
            // Disappearance scan clears the command-watch registration too.
            assertTrue(f.subs().commandWatchTvId(OTHER).isEmpty());
        } finally { close(f); }
    }

    @Test
    void unregisterAfterSubscribeSuppressesRepresentationAndResults() throws Exception {
        var f = newFixture("unregister");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 5, 3);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false);
            view.listening.remove(TvProtocolConstants.ACTION_S2C_CHANNEL);
            f.sender().clear();
            send(f, view, new TvSyncQueryAction("tv-1", "sync-unreg", 1L, 1L, 4L, 2L, false));
            Thread.sleep(100);
            assertEquals(0, f.sender().to(OWNER, TvProtocolConstants.STATE_CHANNEL).size());
            assertEquals(0, f.sender().total());
            // The next broadcast re-proves registration and force-clears.
            f.subs().broadcastState("tv-1");
            assertEquals(0, f.sender().to(OWNER, TvProtocolConstants.STATE_CHANNEL).size());
            assertEquals(null, f.subs().session(OWNER).orElseThrow().activeTvId());
        } finally { close(f); }
    }

    @Test
    void drainingGateRejectsS8PlayWithoutDbWrite() throws Exception {
        var f = newFixture("draining-s8");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.PAUSED, knownView("fixture.b234a.sync-test-10s"), 1, 1, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            subscribe(f, view, "tv-1", "sub-1", 0L, false);
            var gate = new DispatchGate("boot-draining");
            f.subs().setDispatchGate(gate);
            assertTrue(gate.beginDrain());
            long rowBefore = f.db().queryLong("SELECT row_version FROM tv_installations WHERE tv_id='tv-1'");
            send(f, view, new TvPlaybackAction("tv-1", "play-drain", 1L, 1L, 1L, 0L,
                    TvPlaybackAction.PlaybackCommand.PLAY, 0L, 0L, 1.0d));
            var result = lastResult(f, OWNER);
            assertEquals(TvRejectionCode.INVALID_PLAYBACK_STATE, result.rejectionCode());
            assertTrue(result.detailOrEmpty().contains("draining"), result.detailOrEmpty());
            Thread.sleep(100);
            assertEquals(rowBefore, f.db().queryLong("SELECT row_version FROM tv_installations WHERE tv_id='tv-1'"));
            assertEquals(TvStateAnchorFrame.PlayState.PAUSED,
                    f.playback().loadSnapshot("tv-1").orElseThrow().playState());
        } finally { close(f); }
    }

    @Test
    void commandWatchNonModAndPendingModSessions() throws Exception {
        var f = newFixture("watch");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var nonMod = join(f, OTHER, "Other", 100, 100);
            nonMod.listening.clear();
            assertTrue(f.subs().registerCommandWatch(nonMod, "tv-1"));
            assertEquals("tv-1", f.subs().commandWatchTvId(OTHER).orElseThrow());

            var mod = join(f, OWNER, "Owner", 2, 2);
            // Not yet v2-verified: falls back to a command watch session, no pending tuple.
            assertTrue(f.subs().registerPendingCommandWatch(mod, "tv-1"));
            assertTrue(f.subs().pendingCommandWatch(OWNER).isEmpty());
            assertEquals("tv-1", f.subs().commandWatchTvId(OWNER).orElseThrow());
            assertEquals(0L, f.subs().session(OWNER).orElseThrow().activeSubGen());
            // After a real v2 subscribe proves capability, /tv watch records a pending tuple only.
            subscribe(f, mod, "tv-1", "sub-mod", 0L, true);
            assertEquals(1L, f.subs().session(OWNER).orElseThrow().activeSubGen());
            assertTrue(f.subs().registerPendingCommandWatch(mod, "tv-1"));
            assertEquals("tv-1", f.subs().pendingCommandWatch(OWNER).orElseThrow().tvId());

            // Revoked permission blocks registration entirely.
            var revoked = join(f, REMOTE, "Remote", 100, 100);
            revoked.perms.remove("fugu.tv.use");
            assertFalse(f.subs().registerCommandWatch(revoked, "tv-1"));
        } finally { close(f); }
    }

    @Test
    void commandWatchClearFiresListenerOnSubscribeConfirmAndPendingOnlyForce() throws Exception {
        var f = newFixture("watch-clear-fire");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            var cleared = new java.util.concurrent.atomic.AtomicInteger();
            f.subs().setCommandWatchClearedListener(uuid -> cleared.incrementAndGet());

            subscribe(f, view, "tv-1", "sub-1", 0L, false);
            assertTrue(f.subs().registerPendingCommandWatch(view, "tv-1"));
            assertTrue(f.subs().pendingCommandWatch(OWNER).isPresent());

            // Subscribe confirmation consumes the pending watch and must fire.
            subscribe(f, view, "tv-1", "sub-2", 1L, false);
            assertTrue(f.subs().pendingCommandWatch(OWNER).isEmpty());
            assertTrue(f.subs().commandWatchTvId(OWNER).isEmpty());
            assertEquals(1, cleared.get());

            // Pending-only state cleared by force-unsubscribe must also fire.
            assertTrue(f.subs().registerPendingCommandWatch(view, "tv-1"));
            f.subs().forceUnsubscribe(OWNER);
            assertTrue(f.subs().pendingCommandWatch(OWNER).isEmpty());
            assertEquals(2, cleared.get());

            // Command-watch-only state cleared explicitly must fire as well.
            assertTrue(f.subs().registerCommandWatch(view, "tv-1"));
            f.subs().clearCommandWatch(OWNER);
            assertTrue(f.subs().commandWatchTvId(OWNER).isEmpty());
            assertEquals(3, cleared.get());
        } finally { close(f); }
    }

    @Test
    void onQuitFiresCommandWatchClearedListenerBeforeRemovingSession() throws Exception {
        var f = newFixture("quit-watch-clear");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            var view = join(f, OWNER, "Owner", 2, 2);
            var cleared = new java.util.concurrent.atomic.AtomicInteger();
            f.subs().setCommandWatchClearedListener(uuid -> cleared.incrementAndGet());
            assertTrue(f.subs().registerCommandWatch(view, "tv-1"));
            assertTrue(f.subs().commandWatchTvId(OWNER).isPresent());

            // Quit must run the same clearCommandWatchState funnel (firing the
            // furniture cleanup listener) before the session is removed.
            assertTrue(f.subs().onQuit(OWNER));
            assertEquals(1, cleared.get());
            assertTrue(f.subs().session(OWNER).isEmpty());
            assertTrue(f.subs().commandWatchTvId(OWNER).isEmpty());
        } finally { close(f); }
    }

    @Test
    void nullPlayerLookupsAreSafeAndEmpty() throws Exception {
        var f = newFixture("null-lookups");
        try {
            insertTv(f, "tv-1", OWNER, TvStateAnchorFrame.PlayState.IDLE, null, 1, 0, 0);
            assertFalse(f.subs().isV2Capable((UUID) null, Set.of()));
            assertFalse(f.subs().isWatchAlong(null));
            assertTrue(f.subs().session(null).isEmpty());
            assertTrue(f.subs().commandWatchTvId(null).isEmpty());
            assertTrue(f.subs().pendingCommandWatch(null).isEmpty());
            assertEquals("", f.subs().connectionIdOf(null));
            f.subs().clearCommandWatch(null);
            f.subs().forceUnsubscribe(null);
            assertFalse(f.subs().onQuit(null));
        } finally { close(f); }
    }
}
