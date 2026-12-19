package dev.fugu.companion.fabric.client.quickaction;

import dev.fugu.companion.client.quickaction.QuickActionClientState;
import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec;
import java.util.Optional;
import java.util.UUID;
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
 * Fabric transport for {@code fugu:quick_action_s2c} / {@code fugu:quick_action_c2s}
 * (B-239 ﾂｧ3-2), following the {@code HubNetworking} payload pattern. {@code OPEN_SESSION}
 * opens {@link PlayerQuickActionScreen} and {@code RESULT} is routed to it; the
 * companion-client {@link QuickActionClientState} mirrors session/TTL handling.
 * The client never sends command strings 窶・only the fixed action enum (B-239 ﾂｧ3-6).
 */
public final class QuickActionNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "quick_action_s2c");
    public static final Identifier C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "quick_action_c2s");

    private static volatile boolean registered;
    private static volatile long lastOpenRequestMs;

    private QuickActionNetworking() {}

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
                    if (data.length == 0 || data.length > QuickActionProtocolCodec.MAX_S2C_BYTES) {
                        return;
                    }
                    context.client().execute(() -> handleS2cBytes(context.client(), data));
                });
        LOG.info("Quick-action channels registered: {}, {}", S2C_CHANNEL, C2S_CHANNEL);
    }

    /** join/disconnect reset: clears session state, cooldown and any open quick-action screen. */
    public static void resetState() {
        QuickActionClientState.get().reset();
        lastOpenRequestMs = 0L;
        try {
            Minecraft client = Minecraft.getInstance();
            if (client != null
                    && client.gui != null
                    && client.gui.screen() instanceof PlayerQuickActionScreen) {
                client.gui.setScreen(null);
            }
        } catch (Throwable ignored) {
            // reset runs on lifecycle paths where a client instance may already be gone
        }
    }

    public static long lastOpenRequestMs() {
        return lastOpenRequestMs;
    }

    // ------------------------------------------------------------------ receiving

    static void handleS2cBytes(Minecraft client, byte[] bytes) {
        Optional<QuickActionProtocolCodec.S2c> decoded = QuickActionProtocolCodec.decodeS2c(bytes);
        if (decoded.isEmpty()) {
            return;
        }
        QuickActionProtocolCodec.S2c message = decoded.get();
        long nowMs = System.currentTimeMillis();
        boolean matched = QuickActionClientState.get().apply(message, nowMs);
        if (message instanceof QuickActionProtocolCodec.OpenSession session) {
            if (client != null && client.gui != null) {
                var current = client.gui.screen();
                if (current == null || current instanceof PlayerQuickActionScreen) {
                    client.gui.setScreen(
                            new PlayerQuickActionScreen(
                                    session.sessionId(),
                                    session.targetUuid(),
                                    session.targetName(),
                                    session.capabilities()));
                } else {
                    // Another screen owns focus: never steal it for the quick-action
                    // panel. Drop the local session mirror and let the server-side
                    // session expire on its TTL.
                    QuickActionClientState.get().closeIfSession(session.sessionId());
                }
            }
        } else if (message instanceof QuickActionProtocolCodec.Result result) {
            if (matched
                    && client != null
                    && client.gui != null
                    && client.gui.screen() instanceof PlayerQuickActionScreen screen
                    && screen.sessionId() == result.sessionId()) {
                screen.onResult(result.code());
            }
        }
    }

    // ------------------------------------------------------------------ sending

    public static boolean canSend() {
        try {
            return ClientPlayNetworking.canSend(C2sPayload.TYPE);
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Sends an {@code OPEN_REQUEST}; on success stamps the local cooldown clock used by
     * {@link QuickActionGuard}. Returns false without side effects when it cannot be sent.
     */
    public static boolean sendOpenRequest(int targetEntityId, UUID targetUuid) {
        if (targetUuid == null) {
            return false;
        }
        if (!sendC2s(new QuickActionProtocolCodec.OpenRequest(targetEntityId, targetUuid))) {
            return false;
        }
        lastOpenRequestMs = System.currentTimeMillis();
        return true;
    }

    public static boolean sendAction(long sessionId, int action) {
        if (!QuickActionProtocolCodec.isValidAction(action)
                || action == QuickActionProtocolCodec.ACTION_PAY) {
            return false;
        }
        return sendC2s(new QuickActionProtocolCodec.ActionRequest(sessionId, action));
    }

    private static boolean sendC2s(QuickActionProtocolCodec.C2s message) {
        try {
            byte[] data = QuickActionProtocolCodec.encodeC2s(message);
            if (data.length == 0 || data.length > QuickActionProtocolCodec.MAX_C2S_BYTES) {
                return false;
            }
            if (!ClientPlayNetworking.canSend(C2sPayload.TYPE)) {
                return false;
            }
            ClientPlayNetworking.send(new C2sPayload(data));
            return true;
        } catch (Exception ex) {
            LOG.debug("quick_action c2s send failed err={}", ex.getClass().getSimpleName());
            return false;
        }
    }

    // ------------------------------------------------------------------ payloads

    public record S2cPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<S2cPayload> TYPE =
                new CustomPacketPayload.Type<>(S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, S2cPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new S2cPayload(readBoundedRemainder(buf, QuickActionProtocolCodec.MAX_S2C_BYTES)));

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
                        buf -> new C2sPayload(readBoundedRemainder(buf, QuickActionProtocolCodec.MAX_C2S_BYTES)));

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

