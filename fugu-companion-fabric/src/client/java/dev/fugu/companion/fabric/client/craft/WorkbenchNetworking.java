package dev.fugu.companion.fabric.client.craft;

import dev.fugu.companion.client.craft.WorkbenchPanelState;
import dev.fugu.companion.client.craft.WorkbenchProtocolCodec;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Clientbound networking receiver for {@code fugu:craft_wb_s2c} ({@code FWB1} v1). */
public final class WorkbenchNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "craft_wb_s2c");

    private WorkbenchNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().register(S2cPayload.TYPE, S2cPayload.STREAM_CODEC);
        ClientPlayNetworking.registerGlobalReceiver(
                S2cPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            if (!WorkbenchPanelState.get().onS2cBytes(payload.data())) {
                                                LOG.debug(
                                                        "craft_wb_s2c rejected (len={})",
                                                        payload.data().length);
                                            }
                                        }));
        LOG.info("Crafting bench sync channel registered: {}", S2C_CHANNEL);
    }

    public record S2cPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<S2cPayload> TYPE =
                new CustomPacketPayload.Type<>(S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, S2cPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new S2cPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readRemainder(FriendlyByteBuf buf) {
        int readable = buf.readableBytes();
        if (readable <= 0 || readable > WorkbenchProtocolCodec.MAX_S2C_BYTES) {
            if (readable > 0) {
                buf.skipBytes(readable);
            }
            return new byte[0];
        }
        byte[] out = new byte[readable];
        buf.readBytes(out);
        return out;
    }
}
