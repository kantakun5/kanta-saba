package dev.fugu.companion.fabric.client.tv;

import dev.fugu.tv.core.protocol.TvInteractionProtocol;
import dev.fugu.tv.core.protocol.TvProtocolConstants;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fabric play-phase payload registration and send helpers for Fugu TV (B-280).
 *
 * <p>Clientbound: {@code fugu:tv_state_s2c} (FTV1 state anchor),
 * {@code fugu:tv_action_s2c} (FTC1 action result) and
 * {@code fugu:tv_interact_s2c} (operation response). Registering the two
 * {@code tv_state_s2c} / {@code tv_action_s2c} payload types is what puts them
 * into the client's initial listening-channel set, satisfying the server-side
 * {@code TvSubscriptionManager.isV2Capable} gate.
 *
 * <p>Serverbound: {@code fugu:tv_action_c2s} (FTC1 actions) and
 * {@code fugu:tv_interact_c2s} (right-click interact request).
 */
public final class TvClientNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier STATE_S2C_CHANNEL =
            Identifier.parse(TvProtocolConstants.STATE_CHANNEL);
    public static final Identifier ACTION_RESULT_S2C_CHANNEL =
            Identifier.parse(TvProtocolConstants.ACTION_S2C_CHANNEL);
    public static final Identifier INTERACT_S2C_CHANNEL =
            Identifier.parse(TvInteractionProtocol.S2C_CHANNEL);
    public static final Identifier ACTION_C2S_CHANNEL =
            Identifier.parse(TvProtocolConstants.ACTION_CHANNEL);
    public static final Identifier INTERACT_C2S_CHANNEL =
            Identifier.parse(TvInteractionProtocol.C2S_CHANNEL);

    private static boolean registered;

    private TvClientNetworking() {}

    public static void register() {
        synchronized (TvClientNetworking.class) {
            if (registered) {
                return;
            }
            registered = true;
        }
        PayloadTypeRegistry.clientboundPlay()
                .register(StatePayload.TYPE, StatePayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(ActionResultPayload.TYPE, ActionResultPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(InteractResponsePayload.TYPE, InteractResponsePayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(ActionPayload.TYPE, ActionPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(InteractRequestPayload.TYPE, InteractRequestPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                StatePayload.TYPE,
                (payload, context) ->
                        context.client().execute(() -> TvClientRuntime.onStateFrame(payload.data())));
        ClientPlayNetworking.registerGlobalReceiver(
                ActionResultPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(() -> TvClientRuntime.onActionResult(payload.data())));
        ClientPlayNetworking.registerGlobalReceiver(
                InteractResponsePayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(() -> TvClientRuntime.onInteractResponse(payload.data())));
        LOG.info(
                "TV channels: state={}, actionResult={}, interactS2c={}, actionC2s={}, interactC2s={}",
                STATE_S2C_CHANNEL,
                ACTION_RESULT_S2C_CHANNEL,
                INTERACT_S2C_CHANNEL,
                ACTION_C2S_CHANNEL,
                INTERACT_C2S_CHANNEL);
    }

    /** Sends the right-click interact request ({@code fugu:tv_interact_c2s}). */
    public static boolean sendInteract() {
        if (!ClientPlayNetworking.canSend(InteractRequestPayload.TYPE)) {
            LOG.debug("tv_interact_c2s not sendable yet; dropping interact request");
            return false;
        }
        try {
            byte[] encoded = TvInteractionProtocol.encodeInteractRequest();
            if (encoded == null || encoded.length == 0) {
                LOG.debug("tv_interact_c2s encode produced no bytes; dropping interact request");
                return false;
            }
            ClientPlayNetworking.send(new InteractRequestPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("tv_interact_c2s send failed: {}", ex.getMessage());
            return false;
        }
    }

    /** Sends an encoded FTC1 client action ({@code fugu:tv_action_c2s}). */
    public static boolean sendAction(byte[] data) {
        if (data == null || data.length == 0) {
            LOG.debug("tv_action_c2s send dropped: empty payload");
            return false;
        }
        if (!ClientPlayNetworking.canSend(ActionPayload.TYPE)) {
            LOG.debug("tv_action_c2s not sendable yet; dropping action ({} bytes)", data.length);
            return false;
        }
        try {
            ClientPlayNetworking.send(new ActionPayload(data));
            return true;
        } catch (Exception ex) {
            LOG.debug("tv_action_c2s send failed: {}", ex.getMessage());
            return false;
        }
    }

    private static byte[] readRemainder(FriendlyByteBuf buf) {
        byte[] out = new byte[buf.readableBytes()];
        buf.readBytes(out);
        return out;
    }

    public record StatePayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<StatePayload> TYPE =
                new CustomPacketPayload.Type<>(STATE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, StatePayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new StatePayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ActionResultPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ActionResultPayload> TYPE =
                new CustomPacketPayload.Type<>(ACTION_RESULT_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, ActionResultPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new ActionResultPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record InteractResponsePayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<InteractResponsePayload> TYPE =
                new CustomPacketPayload.Type<>(INTERACT_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, InteractResponsePayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new InteractResponsePayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ActionPayload> TYPE =
                new CustomPacketPayload.Type<>(ACTION_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, ActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new ActionPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record InteractRequestPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<InteractRequestPayload> TYPE =
                new CustomPacketPayload.Type<>(INTERACT_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, InteractRequestPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new InteractRequestPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
