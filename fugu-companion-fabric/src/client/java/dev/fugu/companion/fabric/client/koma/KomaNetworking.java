package dev.fugu.companion.fabric.client.koma;

import dev.fugu.companion.client.koma.KomaAction;
import dev.fugu.companion.client.koma.KomaClientState;
import dev.fugu.companion.client.koma.KomaProtocolCodec;
import dev.fugu.companion.client.koma.KomaSnapshot;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Networking for {@code fugu:koma_s2c} ({@code FKM1} v1) and {@code fugu:koma_c2s} ({@code FKA1} v1). */
public final class KomaNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier KOMA_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "koma_s2c");
    public static final Identifier KOMA_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "koma_c2s");

    private KomaNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(KomaSnapshotPayload.TYPE, KomaSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(KomaActionPayload.TYPE, KomaActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                KomaSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                KomaSnapshot snap =
                                                        KomaClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                Screen active = client.gui.screen();
                                                if (snap.open()) {
                                                    if (active instanceof FuguKomaBattleScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null
                                                            || active instanceof AbstractContainerScreen<?>) {
                                                        client.gui.setScreen(new FuguKomaBattleScreen(null));
                                                    }
                                                } else if (active instanceof FuguKomaBattleScreen screen) {
                                                    String curEnc = screen.currentSnapshot().encounterId();
                                                    if (snap.encounterId().isEmpty() || snap.encounterId().equals(curEnc)) {
                                                        screen.markServerClosed();
                                                        client.gui.setScreen(null);
                                                    }
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("koma_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Koma channels: {}, {}", KOMA_S2C_CHANNEL, KOMA_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(KomaActionPayload.TYPE);
    }

    public static boolean sendAction(KomaAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid koma_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("koma_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = KomaProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new KomaActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("koma_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean select(String encounterId, String entryId) {
        return sendAction(KomaAction.select(encounterId, entryId));
    }

    public static boolean cancel(String encounterId) {
        return sendAction(KomaAction.cancel(encounterId));
    }

    public static boolean classic(String encounterId) {
        return sendAction(KomaAction.classic(encounterId));
    }

    public static boolean close(String encounterId) {
        return sendAction(KomaAction.close(encounterId));
    }

    public record KomaSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<KomaSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(KOMA_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, KomaSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new KomaSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record KomaActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<KomaActionPayload> TYPE =
                new CustomPacketPayload.Type<>(KOMA_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, KomaActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new KomaActionPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readRemainder(FriendlyByteBuf buf) {
        byte[] out = new byte[buf.readableBytes()];
        buf.readBytes(out);
        return out;
    }
}
