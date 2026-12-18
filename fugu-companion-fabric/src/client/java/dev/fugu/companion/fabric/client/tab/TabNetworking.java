package dev.fugu.companion.fabric.client.tab;

import dev.fugu.companion.client.tab.TabWireParse;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dedicated Companion custom payload networking for B-215 TAB detail / trade / pay.
 *
 * <ul>
 *   <li>S2C {@code fugu:tab_s2c} (Clientbound Play, max 16,384B UTF-8)
 *   <li>C2S {@code fugu:tab_c2s} (Serverbound Play, max 512B UTF-8)
 * </ul>
 */
public final class TabNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "tab_s2c");
    public static final Identifier C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "tab_c2s");

    private static boolean registered;

    private TabNetworking() {}

    public static void register() {
        if (registered) {
            return;
        }
        registered = true;
        PayloadTypeRegistry.clientboundPlay().register(S2cPayload.TYPE, S2cPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(C2sPayload.TYPE, C2sPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                S2cPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            byte[] data = payload.data();
                                            if (data == null
                                                    || data.length == 0
                                                    || data.length > TabWireParse.MAX_S2C_BYTES) {
                                                return;
                                            }
                                            String line = decodeUtf8Strict(data);
                                            if (line == null) {
                                                LOG.debug(
                                                        "tab_s2c rejected invalid UTF-8 (len={})",
                                                        data.length);
                                                return;
                                            }
                                            TabOverlayController.onTabPacket(line);
                                        }));
        LOG.info("TAB channels registered: s2c={} c2s={}", S2C_CHANNEL, C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(C2sPayload.TYPE);
    }

    public static boolean sendRequest(String line) {
        if (!TabWireParse.isValidC2sLine(line)) {
            LOG.debug("tab_c2s rejected invalid request line");
            return false;
        }
        if (!canSend()) {
            LOG.debug("tab_c2s not sendable yet");
            return false;
        }
        try {
            byte[] encoded = line.getBytes(StandardCharsets.UTF_8);
            if (encoded.length == 0 || encoded.length > TabWireParse.MAX_C2S_BYTES) {
                return false;
            }
            ClientPlayNetworking.send(new C2sPayload(encoded));
            return true;
        } catch (Throwable t) {
            LOG.warn("tab_c2s send failed: {}", t.getClass().getSimpleName());
            return false;
        }
    }

    public record S2cPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<S2cPayload> TYPE =
                new CustomPacketPayload.Type<>(S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, S2cPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new S2cPayload(readRemainder(buf, TabWireParse.MAX_S2C_BYTES)));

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
                        buf -> new C2sPayload(readRemainder(buf, TabWireParse.MAX_C2S_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readRemainder(FriendlyByteBuf buf, int maxBytes) {
        int readable = buf.readableBytes();
        if (readable <= 0 || readable > maxBytes) {
            if (readable > 0) {
                buf.skipBytes(readable);
            }
            return new byte[0];
        }
        byte[] out = new byte[readable];
        buf.readBytes(out);
        return out;
    }

    private static String decodeUtf8Strict(byte[] rawBytes) {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(rawBytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }
}
