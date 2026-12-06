package dev.fugu.companion.fabric.client.jukebox;

import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Isolated plugin-channel transport for FuguJukebox ({@code fugu:jb_s2c} and {@code fugu:jb_c2s}).
 * Completely separate from CompanionNetworking and MediaPreviewNetworking (JB-14).
 */
public final class JukeboxNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-jukebox");
    public static final Identifier S2C_CHANNEL = Identifier.fromNamespaceAndPath("fugu", "jb_s2c");
    public static final Identifier C2S_CHANNEL = Identifier.fromNamespaceAndPath("fugu", "jb_c2s");
    private static volatile boolean registered;

    private JukeboxNetworking() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        PayloadTypeRegistry.clientboundPlay().register(S2cPayload.TYPE, S2cPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(C2sPayload.TYPE, C2sPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                S2cPayload.TYPE,
                (payload, context) -> {
                    byte[] data = payload.data();
                    if (data.length == 0 || data.length > JukeboxProtocol.MAX_FRAME_BYTES) {
                        return;
                    }
                    context.client().execute(() -> JukeboxClientMod.onS2cBytes(context.client(), data));
                });

        LOG.info("Jukebox channels registered: {}, {}", S2C_CHANNEL, C2S_CHANNEL);
    }

    public static void sendHello() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("clientVersion", "1");
        fields.put(
                "capabilities",
                List.of("opus", "eq10", "viz16", "vanilla_disc_eq", "world_cover", "tab_viz", "sync_listen"));
        sendEnvelope("HELLO", fields);
    }

    public static void sendInteractJukebox(String action, String world, int x, int y, int z) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("action", action);
        fields.put("world", world == null ? "" : world);
        fields.put("x", x);
        fields.put("y", y);
        fields.put("z", z);
        sendEnvelope("INTERACT_JUKEBOX", fields);
    }

    public static void sendKeyAction(String action) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("action", action);
        sendEnvelope("KEY_ACTION", fields);
    }

    public static void sendIngestUrl(String url, boolean playlist, String instanceId) {
        sendIngestUrl(url, playlist, false, instanceId);
    }

    public static void sendIngestUrl(String url, boolean playlist, boolean autoPlay, String instanceId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("url", url);
        fields.put("playlist", playlist);
        if (autoPlay) {
            fields.put("autoPlay", true);
        }
        if (instanceId != null && !instanceId.isBlank()) {
            fields.put("instanceId", instanceId);
        }
        sendEnvelope("INGEST_URL", fields);
    }

    public static void sendCatalogSearch(String requestId, String source, String query, int limit) {
        sendEnvelope(
                JukeboxProtocol.OP_CATALOG_SEARCH,
                dev.fugu.companion.fabric.jukebox.JukeboxWireHelpers.buildCatalogSearchFields(
                        requestId, source, query, limit));
    }

    public static void sendIngestSearch(
            String title, String artist, String coverUrl, String sourceKey, boolean autoPlay, String instanceId) {
        sendEnvelope(
                JukeboxProtocol.OP_INGEST_SEARCH,
                dev.fugu.companion.fabric.jukebox.JukeboxWireHelpers.buildIngestSearchFields(
                        title, artist, coverUrl, sourceKey, autoPlay, instanceId));
    }

    public static void sendPlayTrack(String instanceId, String trackId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (instanceId != null && !instanceId.isBlank()) {
            fields.put("instanceId", instanceId);
        }
        fields.put("trackId", trackId);
        sendEnvelope("PLAY_TRACK", fields);
    }

    public static void sendPlayAlbum(String instanceId, String albumId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        if (instanceId != null && !instanceId.isBlank()) {
            fields.put("instanceId", instanceId);
        }
        fields.put("albumId", albumId);
        sendEnvelope("PLAY_ALBUM", fields);
    }

    public static void sendControl(String instanceId, String action, long positionMs) {
        sendEnvelope("CONTROL", buildControlFields(instanceId, action, positionMs));
    }

    public static Map<String, Object> buildControlFields(String instanceId, String action, long positionMs) {
        return dev.fugu.companion.fabric.jukebox.JukeboxWireHelpers.buildControlFields(
                instanceId, action, positionMs);
    }

    public static void sendAlbumMutate(Map<String, Object> fields) {
        sendEnvelope("ALBUM_MUTATE", fields);
    }

    public static void sendEqUpdate(Map<String, Object> fields) {
        sendEnvelope("EQ_UPDATE", fields);
    }

    public static void sendVolumeUpdate(long seq, double ownVolume, double othersVolume) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("seq", seq);
        fields.put("ownVolume", ownVolume);
        fields.put("othersVolume", othersVolume);
        sendEnvelope("VOLUME_UPDATE", fields);
    }

    public static void sendHeadbangToggle(boolean enabled) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("enabled", enabled);
        sendEnvelope("HEADBANG_TOGGLE", fields);
    }

    public static void sendSyncListen(String hostUuid) {
        if (hostUuid == null || hostUuid.isBlank()) {
            return;
        }
        sendEnvelope(JukeboxProtocol.OP_SYNC_LISTEN, buildSyncListenFields(hostUuid));
    }

    public static Map<String, Object> buildSyncListenFields(String hostUuid) {
        return dev.fugu.companion.fabric.jukebox.JukeboxWireHelpers.buildSyncListenFields(hostUuid);
    }

    public static void sendSyncStop() {
        sendEnvelope(JukeboxProtocol.OP_SYNC_STOP, Map.of());
    }

    public static void sendSyncAllowToggle(boolean allow) {
        sendEnvelope(JukeboxProtocol.OP_SYNC_ALLOW_TOGGLE, buildSyncAllowToggleFields(allow));
    }

    public static Map<String, Object> buildSyncAllowToggleFields(boolean allow) {
        return dev.fugu.companion.fabric.jukebox.JukeboxWireHelpers.buildSyncAllowToggleFields(allow);
    }

    public static void sendCoverRefetch(String trackId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("trackId", trackId);
        sendEnvelope("COVER_REFETCH", fields);
    }

    public static void sendGrabTrack(String sessionId, String trackId, boolean autoPlay) {
        sendEnvelope("GRAB_TRACK", buildGrabTrackFields(sessionId, trackId, autoPlay));
    }

    public static Map<String, Object> buildGrabTrackFields(String sessionId, String trackId, boolean autoPlay) {
        return dev.fugu.companion.fabric.jukebox.JukeboxWireHelpers.buildGrabTrackFields(
                sessionId, trackId, autoPlay);
    }

    public static void sendRequestLibrary(int page) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("page", Math.max(0, page));
        sendEnvelope("REQUEST_LIBRARY", fields);
    }

    public static void sendRequestCoverToken(String hash) {
        if (hash == null || hash.isBlank()) {
            return;
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("hash", hash);
        sendEnvelope("REQUEST_COVER_TOKEN", fields);
    }

    public static void sendEnvelope(String op, Map<String, Object> fields) {
        try {
            if (!ClientPlayNetworking.canSend(C2sPayload.TYPE)) {
                return;
            }
            byte[] encoded = JukeboxProtocol.encodeEnvelope(op, fields);
            ClientPlayNetworking.send(new C2sPayload(encoded));
        } catch (Exception ex) {
            LOG.debug("jukebox c2s send failed op={} err={}", op, ex.getClass().getSimpleName());
        }
    }

    public record S2cPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<S2cPayload> TYPE =
                new CustomPacketPayload.Type<>(S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, S2cPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new S2cPayload(readBoundedRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record C2sPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<C2sPayload> TYPE =
                new CustomPacketPayload.Type<>(C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, C2sPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new C2sPayload(readBoundedRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readBoundedRemainder(FriendlyByteBuf buf) {
        int readable = buf.readableBytes();
        if (readable <= 0) {
            return new byte[0];
        }
        if (readable > JukeboxProtocol.MAX_FRAME_BYTES) {
            buf.skipBytes(readable);
            return new byte[0];
        }
        byte[] out = new byte[readable];
        buf.readBytes(out);
        return out;
    }
}
