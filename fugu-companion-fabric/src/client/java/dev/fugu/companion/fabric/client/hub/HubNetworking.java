package dev.fugu.companion.fabric.client.hub;

import dev.fugu.companion.fabric.hub.HubProtocolClient;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Fabric 26.2 play-phase plugin channel transport for {@code fugu:hub_s2c} and {@code fugu:hub_c2s}. */
public final class HubNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-hub");
    public static final Identifier S2C_CHANNEL = Identifier.fromNamespaceAndPath("fugu", "hub_s2c");
    public static final Identifier C2S_CHANNEL = Identifier.fromNamespaceAndPath("fugu", "hub_c2s");
    private static volatile boolean registered;

    private HubNetworking() {}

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
                    if (data.length == 0 || data.length > HubProtocolClient.MAX_S2C_BYTES) {
                        return;
                    }
                    context.client().execute(() -> HubClientMod.onS2cBytes(context.client(), data));
                });

        LOG.info("Hub channels registered: {}, {}", S2C_CHANNEL, C2S_CHANNEL);
    }

    public static void sendHello() {
        sendC2s(HubProtocolClient.encodeHello(resolveModVersion()));
    }

    private static String resolveModVersion() {
        return FabricLoader.getInstance()
                .getModContainer("fugu-companion")
                .map(c -> c.getMetadata().getVersion().getFriendlyString())
                .orElse("dev");
    }

    public static boolean sendOpenRequest() {
        return sendC2s(HubProtocolClient.encodeOpenRequest());
    }

    public static void sendRefreshRequest() {
        sendC2s(HubProtocolClient.encodeRefreshRequest());
    }

    public static void sendExecute(String id) {
        if (!HubProtocolClient.isValidEntryId(id)) {
            LOG.warn("refused invalid hub entry id: {}", id);
            return;
        }
        sendC2s(HubProtocolClient.encodeExecute(id));
    }

    public static void sendInspect(String id) {
        if (!HubProtocolClient.isValidEntryId(id)) {
            LOG.warn("refused invalid hub inspect entry id: {}", id);
            return;
        }
        sendC2s(HubProtocolClient.encodeInspect(id));
    }

    public static void sendPanelAction(String id, String action) {
        sendPanelAction(id, action, "");
    }

    public static void sendPanelAction(String id, String action, String input) {
        if (!HubProtocolClient.isValidEntryId(id) || !HubProtocolClient.isValidActionId(action)) {
            LOG.warn("refused invalid hub panel action: id={}, action={}", id, action);
            return;
        }
        sendC2s(HubProtocolClient.encodePanelAction(id, action, input));
    }

    private static boolean sendC2s(byte[] data) {
        try {
            if (data == null || data.length == 0 || data.length > HubProtocolClient.MAX_C2S_BYTES) {
                return false;
            }
            if (!ClientPlayNetworking.canSend(C2sPayload.TYPE)) {
                return false;
            }
            ClientPlayNetworking.send(new C2sPayload(data));
            return true;
        } catch (Exception ex) {
            LOG.debug("hub c2s send failed err={}", ex.getClass().getSimpleName());
            return false;
        }
    }

    public record S2cPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<S2cPayload> TYPE =
                new CustomPacketPayload.Type<>(S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, S2cPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new S2cPayload(readBoundedRemainder(buf, HubProtocolClient.MAX_S2C_BYTES)));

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
                        buf -> new C2sPayload(readBoundedRemainder(buf, HubProtocolClient.MAX_C2S_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readBoundedRemainder(FriendlyByteBuf buf, int maxBytes) {
        int readable = buf.readableBytes();
        if (readable <= 0) {
            return new byte[0];
        }
        if (readable > maxBytes) {
            buf.skipBytes(readable);
            return new byte[0];
        }
        byte[] out = new byte[readable];
        buf.readBytes(out);
        return out;
    }
}
