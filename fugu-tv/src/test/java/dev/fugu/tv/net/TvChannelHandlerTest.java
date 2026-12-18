package dev.fugu.tv.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.catalog.TvCatalogService;
import dev.fugu.tv.core.protocol.TvClockPingFrame;
import dev.fugu.tv.core.protocol.TvProtocolCodec;
import dev.fugu.tv.core.protocol.TvProtocolConstants;
import dev.fugu.tv.core.protocol.TvSubscriptionAction;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.db.TvDbWriter;
import dev.fugu.tv.playback.TvActorSessionRegistry;
import dev.fugu.tv.playback.TvPlaybackManager;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvChannelHandlerTest {

    @TempDir
    Path temp;

    static final UUID OWNER = UUID.fromString("11111111-1111-1111-1111-111111111111");

    record Sent(UUID player, String channel, byte[] payload) {}

    static final class FakeView implements TvSubscriptionManager.PlayerView {
        @Override public UUID uuid() { return OWNER; }
        @Override public String name() { return "Owner"; }
        @Override public boolean online() { return true; }
        @Override public boolean dead() { return false; }
        @Override public boolean hasPermission(String node) { return true; }
        @Override public Set<String> listeningChannels() { return new java.util.HashSet<>(TvChannelHandler.S2C_CHANNELS); }
        @Override public String worldName() { return "world"; }
        @Override public double x() { return 2; }
        @Override public double y() { return 64; }
        @Override public double z() { return 2; }
    }

    @Test
    void sevenChannelsRegisteredAndUnregisteredDropEverything() throws Exception {
        assertEquals(7, TvChannelHandler.ALL_CHANNELS.size());
        assertEquals(5, TvChannelHandler.S2C_CHANNELS.size());
        assertEquals(2, TvChannelHandler.C2S_CHANNELS.size());
        assertTrue(TvChannelHandler.ALL_CHANNELS.containsAll(List.of(
                "fugu:tv_state_s2c", "fugu:tv_queue_s2c", "fugu:tv_home_s2c", "fugu:tv_clock_s2c",
                "fugu:tv_action_s2c", "fugu:tv_clock_c2s", "fugu:tv_action_c2s")));

        TvDatabase db = TvDatabase.openRw(temp.resolve("handler.db"), false);
        TvDbWriter writer = new TvDbWriter();
        try {
            insertTv(db, "tv-1");
            var playback = new TvPlaybackManager(db, writer);
            playback.refreshCacheFromDb();
            var registry = new TvActorSessionRegistry();
            registry.setInvalidationSink(playback);
            List<Sent> sent = new ArrayList<>();
            var subs = new TvSubscriptionManager(playback, registry, new TvCatalogService(),
                    (player, channel, payload) -> sent.add(new Sent(player, channel, payload.clone())));
            var view = new FakeView();
            subs.onJoin(view);
            var handler = new TvChannelHandler(subs);
            byte[] subscribe = TvProtocolCodec.encodeClientAction(
                    new TvSubscriptionAction.Subscribe("tv-1", "sub-1", 0L, false));

            // Unregistered: zero sends.
            assertFalse(handler.isRegistered());
            handler.handleMessage(view, TvProtocolConstants.ACTION_CHANNEL, subscribe);
            assertEquals(0, sent.size());

            // Registered (offline mode): subscribe flows to a correlated FTV1.
            assertFalse(handler.registerChannels()); // no live plugin bound
            assertTrue(handler.isRegistered());
            handler.handleMessage(view, TvProtocolConstants.ACTION_CHANNEL, subscribe);
            assertEquals(1, sent.size());
            assertEquals(TvProtocolConstants.STATE_CHANNEL, sent.get(0).channel());

            // Direction/channel mismatch: an S2C channel carrying C2S bytes is dropped.
            sent.clear();
            handler.handleMessage(view, TvProtocolConstants.STATE_CHANNEL, subscribe);
            assertEquals(0, sent.size());
            handler.handleMessage(view, TvProtocolConstants.CLOCK_S2C_CHANNEL,
                    TvProtocolCodec.encodeClockPing(TvClockPingFrame.ping("p-1", 1L, 1L, 9L)));
            assertEquals(0, sent.size());

            // Unregister: drops again.
            handler.unregisterChannels();
            assertFalse(handler.isRegistered());
            handler.handleMessage(view, TvProtocolConstants.ACTION_CHANNEL, subscribe);
            assertEquals(0, sent.size());
        } finally {
            db.close();
            writer.close();
        }
    }

    private void insertTv(TvDatabase db, String tvId) throws Exception {
        String opId = "place-" + tvId;
        db.execute("INSERT INTO tv_furniture_ops(op_id,tv_id,op_type,origin_channel,process_boot_id,"
                + "fence_seq,actor_type,actor_id,actor_uuid,owner_uuid,placement_token,item_fingerprint,"
                + "protection_auth_digest,before_marker_state,before_marker_value,consume_seq,save_nonce,"
                + "consume_evidence_json,cas_delivery_reservations,delivery_attempt_state,size_type,mount_type,"
                + "world,world_uuid,installation_generation,x,y,z,facing,state,confirmed_terminal_state,"
                + "row_version,created_at_ms,updated_at_ms) VALUES('" + opId + "','" + tvId
                + "','PLACE','GENERAL_ORDER','boot-old',1,'PLAYER','Owner','" + OWNER + "','" + OWNER
                + "','ptok-" + tvId + "','fp','dg','KNOWN_MATCH','m',77,'n1','{}',0,'NONE','SMALL_1X1','STAND',"
                + "'world','00000000-0000-0000-0000-000000000001',1,0,64,0,'SOUTH','COMPLETED','COMPLETED',1,1000,1000)");
        db.execute("INSERT INTO tv_installations(tv_id,source_place_op_id,placement_token,origin_channel,"
                + "size_type,mount_type,owner_uuid,owner_name,world,world_uuid,installation_generation,state,"
                + "row_version,x,y,z,facing,permission_mode,play_state,created_at_ms,updated_at_ms) VALUES"
                + "('" + tvId + "','" + opId + "','ptok-" + tvId + "','GENERAL_ORDER','SMALL_1X1','STAND','"
                + OWNER + "','Owner','world','00000000-0000-0000-0000-000000000001',1,'ACTIVE',1,0,64,0,'SOUTH',"
                + "'QUEUE_ONLY','IDLE',1000,1000)");
    }
}
