package dev.fugu.tv.cmd;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.FuguTvPlugin;
import dev.fugu.tv.catalog.TvCatalogService;
import dev.fugu.tv.config.LifecycleState;
import dev.fugu.tv.config.RecoveryClassifier;
import dev.fugu.tv.config.ShutdownWinner;
import dev.fugu.tv.config.StartupRecoveryPhase;
import dev.fugu.tv.core.protocol.TvProtocolCodec;
import dev.fugu.tv.core.protocol.TvProtocolConstants;
import dev.fugu.tv.core.protocol.TvStateAnchorFrame;
import dev.fugu.tv.core.protocol.TvSubscriptionAction;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import dev.fugu.tv.furniture.TvFurnitureManager;
import dev.fugu.tv.net.TvSubscriptionManager;
import dev.fugu.tv.playback.TvActorSessionRegistry;
import dev.fugu.tv.playback.TvPlaybackManager;
import dev.fugu.tv.purchase.TvEconomyBridge;
import dev.fugu.tv.purchase.TvVerifyExtension;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvCommandTest {

    @TempDir
    Path temp;

    static final UUID OWNER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    static final UUID OTHER = UUID.fromString("22222222-2222-2222-2222-222222222222");
    static final UUID REMOTE_UUID = UUID.fromString("33333333-3333-3333-3333-333333333333");

    static final class FakeSender implements TvCommand.TvSender {
        boolean console;
        UUID uuid;
        String name = "Tester";
        boolean op;
        Boolean adminExplicit;
        Boolean useExplicit;
        boolean online = true;
        boolean dead = false;
        String world = "world";
        double x = 2, y = 64, z = 2;
        final List<String> messages = new ArrayList<>();
        final Set<String> listening = new HashSet<>();

        static FakeSender player(UUID uuid, String name) {
            var s = new FakeSender();
            s.uuid = uuid;
            s.name = name;
            return s;
        }

        static FakeSender console() {
            var s = new FakeSender();
            s.console = true;
            s.name = "CONSOLE";
            return s;
        }

        @Override public boolean isConsole() { return console; }
        @Override public UUID uuid() { return uuid; }
        @Override public String name() { return name; }
        @Override public boolean isOp() { return op; }
        @Override public boolean hasPermission(String node) {
            if (console) {
                return true;
            }
            if ("fugu.tv.admin".equals(node)) {
                return adminExplicit != null ? adminExplicit : op;
            }
            if ("fugu.tv.use".equals(node)) {
                return useExplicit != null ? useExplicit : true;
            }
            return false;
        }
        @Override public boolean online() { return online; }
        @Override public boolean dead() { return dead; }
        @Override public String worldName() { return world; }
        @Override public double x() { return x; }
        @Override public double y() { return y; }
        @Override public double z() { return z; }
        @Override public void sendMessage(String message) {
            synchronized (messages) {
                messages.add(message);
            }
        }
        @Override public Set<String> listeningChannels() { return listening; }

        boolean saw(String substring) {
            synchronized (messages) {
                return messages.stream().anyMatch(m -> m.contains(substring));
            }
        }

        void clearMessages() {
            synchronized (messages) {
                messages.clear();
            }
        }

        String awaitMessage(String substring) throws Exception {
            long deadline = System.currentTimeMillis() + 5_000;
            while (System.currentTimeMillis() < deadline) {
                synchronized (messages) {
                    for (String m : messages) {
                        if (m.contains(substring)) {
                            return m;
                        }
                    }
                }
                Thread.sleep(10);
            }
            throw new AssertionError("missing message '" + substring + "' in " + messages);
        }
    }

    static final class FakeView implements TvSubscriptionManager.PlayerView {
        final UUID uuid;
        final Set<String> perms = new HashSet<>(Set.of("fugu.tv.use"));
        final Set<String> listening = new HashSet<>();
        String world = "world";
        double x, y = 64, z;
        boolean online = true;
        boolean dead = false;

        FakeView(UUID uuid, double x, double z) {
            this.uuid = uuid;
            this.x = x;
            this.z = z;
        }

        @Override public UUID uuid() { return uuid; }
        @Override public String name() { return "P"; }
        @Override public boolean online() { return online; }
        @Override public boolean dead() { return dead; }
        @Override public boolean hasPermission(String node) { return perms.contains(node); }
        @Override public Set<String> listeningChannels() { return listening; }
        @Override public String worldName() { return world; }
        @Override public double x() { return x; }
        @Override public double y() { return y; }
        @Override public double z() { return z; }
    }

    private record Fixture(TvDatabase db, TvDbWriter writer, TvPlaybackManager playback,
            TvActorSessionRegistry registry, TvSubscriptionManager subs, TvCommand command,
            Map<UUID, FakeView> views, AtomicBoolean prepareCalled, AtomicBoolean ready,
            AtomicBoolean accepting) {}

    private Fixture newFixture(String name) throws Exception {
        TvDatabase db = TvDatabase.openRw(temp.resolve(name + ".db"), false);
        TvDbWriter writer = new TvDbWriter();
        var playback = new TvPlaybackManager(db, writer);
        var registry = new TvActorSessionRegistry();
        registry.setInvalidationSink(playback);
        var views = new java.util.concurrent.ConcurrentHashMap<UUID, FakeView>();
        var subs = new TvSubscriptionManager(playback, registry, new TvCatalogService(),
                (p, c, b) -> {}, views::get, null, System::currentTimeMillis, Runnable::run);
        var prepareCalled = new AtomicBoolean();
        var ready = new AtomicBoolean(true);
        var accepting = new AtomicBoolean(true);
        Map<String, String> flags = new LinkedHashMap<>();
        for (String k : TvCommand.CORE_RUNTIME_FLAG_KEYS) {
            flags.put(k, "false");
        }
        flags.put("currency-id", "fugu_coin");
        flags.put("currency-scale", "2");
        TvCommand.Context ctx = new TvCommand.Context() {
            @Override public boolean readyNormal() { return ready.get(); }
            @Override public boolean readOnlyDb() { return db.isReadOnly(); }
            @Override public boolean prepareShutdown(long timeoutMs) {
                prepareCalled.set(true);
                return true;
            }
            @Override public FuguTvPlugin.AdminStatusSnapshot adminStatusSnapshot() {
                return new FuguTvPlugin.AdminStatusSnapshot("boot-1", "nonce-1", "wave2a-general", false,
                        "rw_normal", StartupRecoveryPhase.READY_NORMAL, LifecycleState.RUNNING,
                        ShutdownWinner.NONE, 0, 0, Map.of(), Map.of("charge", 0L),
                        new TvEconomyBridge.BootApiInvocations(0, 0, 0, 0), null);
            }
            @Override public TvPlaybackManager playbackManager() { return playback; }
            @Override public TvSubscriptionManager subscriptionManager() { return subs; }
            @Override public TvActorSessionRegistry actorRegistry() { return registry; }
            @Override public TvCatalogService catalogService() { return new TvCatalogService(); }
            @Override public TvFurnitureManager furnitureManager() { return null; }
            @Override public Optional<TvVerifyExtension> verifyExtension() { return Optional.empty(); }
            @Override public Map<String, String> coreRuntimeFlags() { return flags; }
            @Override public Consumer<Runnable> mainExecutor() { return Runnable::run; }
            @Override public String bootInstanceId() { return "boot-1"; }
            @Override public boolean mutationsAccepting() { return accepting.get(); }
            @Override public List<RecoveryClassifier.TableCounts> classificationCounts() {
                return List.of(new RecoveryClassifier.TableCounts(RecoveryClassifier.TABLE_ORDERS, 1, 2, 3));
            }
        };
        var command = new TvCommand(ctx);
        registry.initOnJoin(OWNER);
        registry.initOnJoin(OTHER);
        registry.initOnJoin(REMOTE_UUID);
        return new Fixture(db, writer, playback, registry, subs, command, views, prepareCalled, ready, accepting);
    }

    private void close(Fixture f) throws Exception {
        try { f.db().close(); } finally { f.writer().close(); }
    }

    private void insertTv(Fixture f, String tvId, UUID owner, String mode, String playState,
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
                mode, playState, TvPlaybackManager.mediaToJson(media),
                0L, 1_000L, 1.0d, 0L, timeline, stateRev, queueRev);
        // Cache-only reads (Round-2 item 4): republish after direct inserts.
        f.playback().refreshCacheFromDb();
    }

    static dev.fugu.tv.core.protocol.TvSharedMediaView knownView(String id) {
        return new dev.fugu.tv.core.protocol.TvSharedMediaView(id,
                dev.fugu.tv.core.media.TvMediaReference.ServiceCandidate.DIRECT_MEDIA, "Fixture", 10L, "",
                dev.fugu.tv.core.media.TvMediaReference.AccessStatus.VERIFIED_PUBLIC,
                dev.fugu.tv.core.media.TvMediaReference.Seekability.SEEKABLE, false);
    }

    // ---------- layer 1 / layer 2 quadrants ----------

    @Test
    void layer1PrepareShutdownRefusesEveryPlayerQuadrant() throws Exception {
        var f = newFixture("layer1");
        try {
            var console = FakeSender.console();
            f.command().handle(console, new String[]{"admin", "prepare-shutdown", "5000"});
            assertTrue(console.saw("accepted"));
            assertTrue(f.prepareCalled().get());

            for (boolean op : new boolean[]{true, false}) {
                for (boolean perm : new boolean[]{true, false}) {
                    f.prepareCalled().set(false);
                    var player = FakeSender.player(OTHER, "P");
                    player.op = op;
                    player.adminExplicit = perm;
                    f.command().handle(player, new String[]{"admin", "prepare-shutdown"});
                    assertTrue(player.saw("console-only"), "op=" + op + " perm=" + perm + " msgs=" + player.messages);
                    assertFalse(f.prepareCalled().get());
                }
            }
        } finally { close(f); }
    }

    @Test
    void layer2StatusFourQuadrants() throws Exception {
        var f = newFixture("layer2");
        try {
            var console = FakeSender.console();
            f.command().handle(console, new String[]{"admin", "status"});
            assertTrue(console.saw("bootInstanceId=boot-1"));
            assertTrue(console.saw("coreRuntimeConfigFlags.login-reward-enabled=false"));
            assertTrue(console.saw("persistedCasReservations="));
            // Classification ledger summary (U_old / I_classified / T_clean).
            assertTrue(console.saw("table=tv_orders uOld=1 iClassified=2 tClean=3"),
                    console.messages.toString());

            checkStatus(f, true, true, true);
            checkStatus(f, true, false, false);
            checkStatus(f, false, true, true);
            checkStatus(f, false, false, false);
        } finally { close(f); }
    }

    private void checkStatus(Fixture f, boolean op, boolean perm, boolean allowed) {
        var player = FakeSender.player(OTHER, "P");
        player.op = op;
        player.adminExplicit = perm;
        f.command().handle(player, new String[]{"admin", "status"});
        if (allowed) {
            assertTrue(player.saw("bootInstanceId=boot-1"), "op=" + op + " perm=" + perm);
        } else {
            assertTrue(player.saw("permission denied"), "op=" + op + " perm=" + perm);
            assertFalse(player.saw("bootInstanceId="));
        }
    }

    @Test
    void adminRemoveNoReturnSealedAfterLayer2() throws Exception {
        var f = newFixture("remove");
        try {
            var admin = FakeSender.player(OTHER, "P");
            admin.adminExplicit = true;
            f.command().handle(admin, new String[]{"admin", "remove", "tv-1", "--no-return"});
            assertTrue(admin.saw("--no-return is sealed"));

            var plain = FakeSender.player(OTHER, "P2");
            plain.adminExplicit = false;
            f.command().handle(plain, new String[]{"admin", "remove", "tv-1", "--no-return"});
            assertTrue(plain.saw("permission denied"));
            assertFalse(plain.saw("sealed"));
        } finally { close(f); }
    }

    @Test
    void verifyRejectedImmediatelyWithoutDelegate() throws Exception {
        var f = newFixture("verify-general");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var player = FakeSender.player(OWNER, "Owner");
            f.command().handle(player, new String[]{"verify", "quote", "fugu_tv:tv_small_1x1"});
            assertTrue(player.saw("unavailable in this JAR"));
            var console = FakeSender.console();
            f.command().handle(console, new String[]{"verify", "fund", "fugubot1", "run", "verify-run1"});
            assertTrue(console.saw("unavailable in this JAR"));
            assertEquals(0L, f.db().queryLong("SELECT COUNT(*) FROM tv_orders"));
        } finally { close(f); }
    }

    // ---------- watch ----------

    @Test
    void watchNonModCommandSessionAndGenericFailure() throws Exception {
        var f = newFixture("watch");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var view = new FakeView(OTHER, 100, 100);
            f.views().put(OTHER, view);
            f.subs().onJoin(view);
            var sender = FakeSender.player(OTHER, "Other");
            sender.x = 100;
            sender.z = 100;
            f.command().handle(sender, new String[]{"watch", "tv-1"});
            assertTrue(sender.saw("command viewing session started"));
            assertTrue(sender.saw("state=IDLE"));
            assertEquals("tv-1", f.subs().commandWatchTvId(OTHER).orElseThrow());

            var missing = FakeSender.player(OTHER, "Other");
            f.command().handle(missing, new String[]{"watch", "tv-missing"});
            assertTrue(missing.saw("tv watch: unavailable"));
            assertFalse(missing.saw("state="));

            // Unwatch stays possible after permission revocation.
            sender.useExplicit = false;
            f.command().handle(sender, new String[]{"unwatch"});
            assertTrue(sender.saw("tv unwatch: done"));
            assertTrue(f.subs().commandWatchTvId(OTHER).isEmpty());
        } finally { close(f); }
    }

    @Test
    void watchModPendingOnlyAfterV2Proof() throws Exception {
        var f = newFixture("watch-mod");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var view = new FakeView(OWNER, 2, 2);
            view.listening.addAll(dev.fugu.tv.net.TvChannelHandler.S2C_CHANNELS);
            f.views().put(OWNER, view);
            f.subs().onJoin(view);
            var sender = FakeSender.player(OWNER, "Owner");
            sender.listening.addAll(view.listening);

            f.command().handle(sender, new String[]{"watch", "tv-1"});
            assertTrue(sender.saw("command viewing session started"));
            assertEquals(0L, f.subs().session(OWNER).orElseThrow().activeSubGen());

            byte[] sub = TvProtocolCodec.encodeClientAction(
                    new TvSubscriptionAction.Subscribe("tv-1", "sub-1", 0L, true));
            f.subs().handleMessage(view, TvProtocolConstants.ACTION_CHANNEL, sub);
            assertEquals(1L, f.subs().session(OWNER).orElseThrow().activeSubGen());

            var sender2 = FakeSender.player(OWNER, "Owner");
            sender2.listening.addAll(view.listening);
            f.command().handle(sender2, new String[]{"watch", "tv-1"});
            assertTrue(sender2.saw("pending - confirm"));
            assertEquals("tv-1", f.subs().pendingCommandWatch(OWNER).orElseThrow().tvId());
        } finally { close(f); }
    }

    @Test
    void listDoesNotLeakOwnerOnlyTvToStranger() throws Exception {
        var f = newFixture("list");
        try {
            insertTv(f, "tv-1", OWNER, "OWNER_ONLY", "IDLE", null, 1, 0, 0);
            var stranger = FakeSender.player(OTHER, "Other");
            f.command().handle(stranger, new String[]{"list"});
            assertTrue(stranger.saw("tv list: none"));
            assertFalse(stranger.saw("tv-1"));

            var owner = FakeSender.player(OWNER, "Owner");
            f.command().handle(owner, new String[]{"list"});
            assertTrue(owner.saw("tv=tv-1"));
        } finally { close(f); }
    }

    // ---------- player playback commands ----------

    @Test
    void playerPlayQueueSeekRateSkipFlow() throws Exception {
        var f = newFixture("flow");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var owner = FakeSender.player(OWNER, "Owner");
            f.subs().onJoin(new FakeView(OWNER, 2, 2));

            f.command().handle(owner, new String[]{"play"});
            owner.awaitMessage("QUEUE_EMPTY_OR_BOUNDARY");

            f.command().handle(owner, new String[]{"queue", "add", "fixture.b234a.sync-test-10s"});
            owner.awaitMessage("tv queue add: accepted");
            assertEquals(1, f.playback().loadQueue("tv-1").size());

            owner.clearMessages();
            f.command().handle(owner, new String[]{"queue", "add", "youtube:dQw4w9WgXcQ"});
            owner.awaitMessage("tv queue add: accepted");
            assertEquals(2, f.playback().loadQueue("tv-1").size());

            owner.clearMessages();
            f.command().handle(owner, new String[]{"play"});
            owner.awaitMessage("tv: accepted");
            var snap = f.playback().loadSnapshot("tv-1").orElseThrow();
            assertEquals(TvStateAnchorFrame.PlayState.PLAYING, snap.playState());
            assertEquals("fixture.b234a.sync-test-10s", snap.currentMedia().normalizedId());
            assertEquals(1, f.playback().loadQueue("tv-1").size());

            owner.clearMessages();
            f.command().handle(owner, new String[]{"seek", "5000"});
            owner.awaitMessage("tv: accepted");
            snap = f.playback().loadSnapshot("tv-1").orElseThrow();
            assertEquals(5_000L, snap.anchorVideoPosMs());
            assertEquals(1L, snap.explicitSeekSeq());

            owner.clearMessages();
            f.command().handle(owner, new String[]{"rate", "1.5"});
            owner.awaitMessage("tv: accepted");
            assertEquals(1.5d, f.playback().loadSnapshot("tv-1").orElseThrow().playbackRate());

            owner.clearMessages();
            f.command().handle(owner, new String[]{"skip"});
            owner.awaitMessage("tv: accepted");
            snap = f.playback().loadSnapshot("tv-1").orElseThrow();
            assertEquals("dQw4w9WgXcQ", snap.currentMedia().normalizedId());
            assertEquals(0L, snap.currentMedia().durationSec());

            owner.clearMessages();
            f.command().handle(owner, new String[]{"seek", "1000"});
            owner.awaitMessage("INVALID_PLAYBACK_STATE");

            owner.clearMessages();
            f.command().handle(owner, new String[]{"pause"});
            owner.awaitMessage("tv: accepted");
            assertEquals(TvStateAnchorFrame.PlayState.PAUSED,
                    f.playback().loadSnapshot("tv-1").orElseThrow().playState());

            owner.clearMessages();
            f.command().handle(owner, new String[]{"resume"});
            owner.awaitMessage("tv: accepted");
            assertEquals(TvStateAnchorFrame.PlayState.PLAYING,
                    f.playback().loadSnapshot("tv-1").orElseThrow().playState());

            owner.clearMessages();
            f.command().handle(owner, new String[]{"stop"});
            owner.awaitMessage("tv: accepted");
            assertEquals(TvStateAnchorFrame.PlayState.IDLE,
                    f.playback().loadSnapshot("tv-1").orElseThrow().playState());
        } finally { close(f); }
    }

    @Test
    void modeCommandOwnerConsoleAndStranger() throws Exception {
        var f = newFixture("mode");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var owner = FakeSender.player(OWNER, "Owner");
            f.command().handle(owner, new String[]{"mode", "EVERYONE"});
            owner.awaitMessage("tv mode: accepted");
            assertEquals(TvStateAnchorFrame.PermissionMode.EVERYONE,
                    f.playback().loadSnapshot("tv-1").orElseThrow().permissionMode());

            var stranger = FakeSender.player(OTHER, "Other");
            f.command().handle(stranger, new String[]{"mode", "tv-1", "OWNER_ONLY"});
            assertTrue(stranger.saw("PERMISSION_DENIED"));
            assertEquals(TvStateAnchorFrame.PermissionMode.EVERYONE,
                    f.playback().loadSnapshot("tv-1").orElseThrow().permissionMode());

            var console = FakeSender.console();
            f.command().handle(console, new String[]{"mode", "tv-1", "QUEUE_ONLY"});
            console.awaitMessage("tv mode: accepted");
            assertEquals(TvStateAnchorFrame.PermissionMode.QUEUE_ONLY,
                    f.playback().loadSnapshot("tv-1").orElseThrow().permissionMode());
        } finally { close(f); }
    }

    @Test
    void remoteWatchAlongAndDistanceRejectPlayerCommands() throws Exception {
        var f = newFixture("remote-cmd");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "PAUSED", knownView("fixture.b234a.sync-test-10s"), 1, 1, 0);
            var remoteView = new FakeView(REMOTE_UUID, 100, 100);
            remoteView.listening.addAll(dev.fugu.tv.net.TvChannelHandler.S2C_CHANNELS);
            f.views().put(REMOTE_UUID, remoteView);
            f.subs().onJoin(remoteView);
            f.subs().handleMessage(remoteView, TvProtocolConstants.ACTION_CHANNEL,
                    TvProtocolCodec.encodeClientAction(
                            new TvSubscriptionAction.Subscribe("tv-1", "sub-r", 0L, true)));

            var remote = FakeSender.player(REMOTE_UUID, "Remote");
            remote.x = 100;
            remote.z = 100;
            f.command().handle(remote, new String[]{"pause"});
            assertTrue(remote.saw("REMOTE_WATCH_ALONG_READ_ONLY"));
            f.command().handle(remote, new String[]{"pickup", "tv-1"});
            assertTrue(remote.saw("REMOTE_WATCH_ALONG_READ_ONLY"));

            var far = FakeSender.player(OTHER, "Other");
            far.x = 100;
            far.z = 100;
            f.command().handle(far, new String[]{"pause", "tv-1"});
            assertTrue(far.saw("OUT_OF_RANGE"));
            assertEquals(TvStateAnchorFrame.PlayState.PAUSED,
                    f.playback().loadSnapshot("tv-1").orElseThrow().playState());
        } finally { close(f); }
    }

    @Test
    void notReadyRejectsPlayerMutations() throws Exception {
        var f = newFixture("not-ready");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            f.ready().set(false);
            var owner = FakeSender.player(OWNER, "Owner");
            f.command().handle(owner, new String[]{"queue", "add", "fixture.b234a.sync-test-10s"});
            assertTrue(owner.saw("not-ready"));
            assertEquals(0, f.playback().loadQueue("tv-1").size());
        } finally { close(f); }
    }

    @Test
    void revokedUsePermissionListInfoQueueListWatchDeliverNothing() throws Exception {
        var f = newFixture("revoked-reads");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var sender = FakeSender.player(OTHER, "Other");
            // Baseline (with fugu.tv.use): the QUEUE_ONLY TV is listed.
            f.command().handle(sender, new String[]{"list"});
            assertTrue(sender.saw("tv=tv-1"), sender.messages.toString());
            sender.clearMessages();
            sender.useExplicit = false;
            f.command().handle(sender, new String[]{"list"});
            assertTrue(sender.saw("permission denied"));
            assertFalse(sender.saw("tv=tv-1"));
            sender.clearMessages();
            f.command().handle(sender, new String[]{"info", "tv-1"});
            assertTrue(sender.saw("permission denied"));
            assertFalse(sender.saw("permissionMode="));
            sender.clearMessages();
            f.command().handle(sender, new String[]{"queue", "list", "tv-1"});
            assertTrue(sender.saw("permission denied"));
            assertFalse(sender.saw("tv queue list: empty"));
            sender.clearMessages();
            f.command().handle(sender, new String[]{"watch", "tv-1"});
            assertTrue(sender.saw("tv watch: unavailable"));
            assertFalse(sender.saw("state="));
            assertTrue(f.subs().commandWatchTvId(OTHER).isEmpty());
        } finally { close(f); }
    }

    @Test
    void consoleAdminRemoveReachesFurnitureEntryAndNoReturnStaysSealed() throws Exception {
        var f = newFixture("console-remove");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var console = FakeSender.console();
            // Fixture furniture manager is null: the console entry is reached
            // (unavailable) instead of the old always-refused message.
            f.command().handle(console, new String[]{"admin", "remove", "tv-1"});
            assertTrue(console.saw("tv admin remove: unavailable"), console.messages.toString());
            assertFalse(console.saw("console removal unavailable"));
            f.command().handle(console, new String[]{"admin", "remove", "tv-1", "--no-return"});
            assertTrue(console.saw("--no-return is sealed"));
        } finally { close(f); }
    }

    @Test
    void strictConsoleIdentityRejectsCommandBlockSender() {
        assertTrue(new TvCommand.BukkitSender(proxySender(ConsoleCommandSender.class)).isConsole());
        assertTrue(new TvCommand.BukkitSender(proxySender(RemoteConsoleCommandSender.class)).isConsole());
        assertFalse(new TvCommand.BukkitSender(proxySender(BlockCommandSender.class)).isConsole());
        assertFalse(new TvCommand.BukkitSender(proxySender(CommandSender.class)).isConsole());
    }

    private static CommandSender proxySender(Class<?> iface) {
        return (CommandSender) java.lang.reflect.Proxy.newProxyInstance(
                TvCommandTest.class.getClassLoader(), new Class<?>[]{iface},
                (proxy, method, args) -> {
                    if ("toString".equals(method.getName())) {
                        return "fake-" + iface.getSimpleName();
                    }
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) return false;
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    if (rt == double.class) return 0.0d;
                    if (List.class.isAssignableFrom(rt)) return List.of();
                    if (Set.class.isAssignableFrom(rt)) return Set.of();
                    return null;
                });
    }

    @Test
    void drainingRejectsPlayerMutationsWithoutDbWrite() throws Exception {
        var f = newFixture("draining-cmd");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            f.accepting().set(false);
            var owner = FakeSender.player(OWNER, "Owner");
            f.command().handle(owner, new String[]{"queue", "add", "fixture.b234a.sync-test-10s"});
            assertTrue(owner.saw("draining"), owner.messages.toString());
            assertEquals(0, f.playback().loadQueue("tv-1").size());
            var console = FakeSender.console();
            f.command().handle(console, new String[]{"mode", "tv-1", "EVERYONE"});
            assertTrue(console.saw("tv mode: rejected draining"), console.messages.toString());
            assertEquals(TvStateAnchorFrame.PermissionMode.QUEUE_ONLY,
                    f.playback().loadSnapshot("tv-1").orElseThrow().permissionMode());
        } finally { close(f); }
    }

    @Test
    void nonPlayerAndOfflineWatchPickupRefusedWithoutNpe() throws Exception {
        var f = newFixture("nonplayer");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            // Command-block-like sender: not console, uuid null.
            var blockLike = FakeSender.player(null, "Block");
            f.command().handle(blockLike, new String[]{"watch", "tv-1"});
            assertTrue(blockLike.saw("tv watch: unavailable"), blockLike.messages.toString());
            blockLike.clearMessages();
            f.command().handle(blockLike, new String[]{"pickup", "tv-1"});
            assertTrue(blockLike.saw("tv pickup: unavailable"), blockLike.messages.toString());
            assertTrue(f.subs().commandWatchTvId(OWNER).isEmpty());

            // Offline player sender.
            var offline = FakeSender.player(OTHER, "Other");
            offline.online = false;
            f.command().handle(offline, new String[]{"watch", "tv-1"});
            assertTrue(offline.saw("tv watch: unavailable"), offline.messages.toString());
            f.command().handle(offline, new String[]{"pickup", "tv-1"});
            assertTrue(offline.saw("tv pickup: unavailable"), offline.messages.toString());
        } finally { close(f); }
    }

    @Test
    void queueAddReadbackConfirmedCommitSuppressesIndividualSuccess() throws Exception {
        var f = newFixture("queue-suppress");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var owner = FakeSender.player(OWNER, "Owner");
            f.subs().onJoin(new FakeView(OWNER, 2, 2));
            // Force COMMIT_UNKNOWN -> op-log readback-confirmed commit: the lease
            // itself stays active/authorized, so only the
            // committed && suppressIndividualSuccess check can suppress the reply.
            f.playback().setAfterSecondLeaseCheckHook(() -> {
                try {
                    f.db().execute("ROLLBACK");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            f.command().handle(owner, new String[]{"queue", "add", "fixture.b234a.sync-test-10s"});
            long deadline = System.currentTimeMillis() + 5_000;
            while (System.currentTimeMillis() < deadline
                    && f.db().queryLong("SELECT COUNT(*) FROM tv_queue_items WHERE tv_id='tv-1'") == 0) {
                Thread.sleep(10);
            }
            f.playback().setAfterSecondLeaseCheckHook(null);
            Thread.sleep(200);
            assertEquals(1L, f.db().queryLong("SELECT COUNT(*) FROM tv_queue_items WHERE tv_id='tv-1'"));
            assertFalse(owner.saw("tv queue add: accepted"), owner.messages.toString());
        } finally { close(f); }
    }

    // ---------- B-275 pasted-URL play / queue add ----------

    @Test
    void queueAddPastedYouTubeUrlNormalizesIdWithoutRawUrl() throws Exception {
        var f = newFixture("queue-url");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var owner = FakeSender.player(OWNER, "Owner");
            f.subs().onJoin(new FakeView(OWNER, 2, 2));
            String url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
            f.command().handle(owner, new String[]{"queue", "add", url});
            owner.awaitMessage("tv queue add: accepted");
            var queue = f.playback().loadQueue("tv-1");
            assertEquals(1, queue.size());
            var view = queue.get(0).view();
            assertEquals("dQw4w9WgXcQ", view.normalizedId());
            assertEquals(dev.fugu.tv.core.media.TvMediaReference.ServiceCandidate.YOUTUBE,
                    view.serviceCandidate());
            assertEquals(0L, view.durationSec());
            assertFalse(view.normalizedId().contains("://"), view.normalizedId());
            assertFalse(view.title().contains(url), view.title());
            assertFalse(view.thumbnailUrlOrEmpty().contains(url), view.thumbnailUrlOrEmpty());
            assertFalse(owner.saw(url), owner.messages.toString());
        } finally { close(f); }
    }

    @Test
    void playPastedShortUrlAcceptedViaPlayExplicit() throws Exception {
        var f = newFixture("play-url");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var owner = FakeSender.player(OWNER, "Owner");
            f.subs().onJoin(new FakeView(OWNER, 2, 2));
            f.command().handle(owner, new String[]{"play", "https://youtu.be/dQw4w9WgXcQ"});
            owner.awaitMessage("tv: accepted");
            var snap = f.playback().loadSnapshot("tv-1").orElseThrow();
            assertEquals(TvStateAnchorFrame.PlayState.PLAYING, snap.playState());
            assertEquals("dQw4w9WgXcQ", snap.currentMedia().normalizedId());
            assertEquals(dev.fugu.tv.core.media.TvMediaReference.ServiceCandidate.YOUTUBE,
                    snap.currentMedia().serviceCandidate());
            assertEquals(0L, snap.currentMedia().durationSec());
            assertFalse(snap.currentMedia().liveHint());
            assertFalse(owner.saw("https://youtu.be/dQw4w9WgXcQ"), owner.messages.toString());
        } finally { close(f); }
    }

    @Test
    void playInvalidPastedUrlRejectedWithoutLease() throws Exception {
        var f = newFixture("play-url-reject");
        try {
            insertTv(f, "tv-1", OWNER, "QUEUE_ONLY", "IDLE", null, 1, 0, 0);
            var owner = FakeSender.player(OWNER, "Owner");
            f.subs().onJoin(new FakeView(OWNER, 2, 2));
            assertTrue(f.registry().activeLease(OWNER).isEmpty(),
                    "no lease may exist before the rejected play");
            f.command().handle(owner, new String[]{"play", "https://evil.example/x"});
            assertTrue(owner.saw("tv play: rejected INVALID_FRAME"), owner.messages.toString());
            assertTrue(f.registry().activeLease(OWNER).isEmpty(),
                    "rejected play must not take a lease, messages=" + owner.messages);
            var snap = f.playback().loadSnapshot("tv-1").orElseThrow();
            assertEquals(TvStateAnchorFrame.PlayState.IDLE, snap.playState());
            assertEquals(0, f.playback().loadQueue("tv-1").size());
        } finally { close(f); }
    }
}
