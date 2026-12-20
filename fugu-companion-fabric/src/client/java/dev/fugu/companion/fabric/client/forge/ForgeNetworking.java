package dev.fugu.companion.fabric.client.forge;

import dev.fugu.companion.client.forge.ForgeAction;
import dev.fugu.companion.client.forge.ForgeClientState;
import dev.fugu.companion.client.forge.ForgeProtocolCodec;
import dev.fugu.companion.client.forge.ForgeSnapshot;
import dev.fugu.companion.client.forge.ForgeWorldMotionPacket;
import java.util.Optional;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fabric networking for Enchant Forge ({@code fugu:forge_s2c} FFG1, {@code fugu:forge_c2s} FFA1,
 * and {@code fugu:forge_motion_s2c} FFM1).
 */
public final class ForgeNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier CHANNEL_S2C = Identifier.fromNamespaceAndPath("fugu", "forge_s2c");
    public static final Identifier CHANNEL_C2S = Identifier.fromNamespaceAndPath("fugu", "forge_c2s");
    public static final Identifier CHANNEL_MOTION_S2C =
            Identifier.fromNamespaceAndPath("fugu", "forge_motion_s2c");

    private ForgeNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(ForgeSnapshotPayload.TYPE, ForgeSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(ForgeMotionPayload.TYPE, ForgeMotionPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(ForgeActionPayload.TYPE, ForgeActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                ForgeSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            Optional<ForgeSnapshot> opt =
                                                    ForgeProtocolCodec.decodeSnapshot(payload.data());
                                            if (opt.isEmpty()) {
                                                return;
                                            }
                                            ForgeSnapshot snap = opt.get();
                                            long now = System.currentTimeMillis();
                                            ForgeClientState.get().applySnapshot(snap, now);
                                            Minecraft client = context.client();
                                            if (client == null || client.gui == null) {
                                                return;
                                            }
                                            Screen active = client.gui.screen();
                                            if (active instanceof EnchantForgeScreen screen) {
                                                screen.onSnapshotUpdated(snap);
                                            } else if (!ForgeSnapshot.PHASE_RESULT.equals(snap.phase())
                                                    && active instanceof AnvilScreen anvilScreen) {
                                                if (client.player != null
                                                        && client.player.containerMenu == anvilScreen.getMenu()) {
                                                    client.player.closeContainer();
                                                    client.gui.setScreen(new EnchantForgeScreen(snap));
                                                }
                                            } else if (!ForgeSnapshot.PHASE_RESULT.equals(snap.phase())
                                                    && active == null) {
                                                client.gui.setScreen(new EnchantForgeScreen(snap));
                                            }
                                        }));

        ClientPlayNetworking.registerGlobalReceiver(
                ForgeMotionPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            Optional<ForgeWorldMotionPacket> opt =
                                                    ForgeProtocolCodec.decodeMotion(payload.data());
                                            if (opt.isEmpty()) {
                                                return;
                                            }
                                            ForgeClientState.get()
                                                    .applyMotionPacket(opt.get(), System.currentTimeMillis());
                                        }));

        LOG.info("Forge channels: {}, {}, {}", CHANNEL_S2C, CHANNEL_C2S, CHANNEL_MOTION_S2C);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(ForgeActionPayload.TYPE);
    }

    public static boolean sendAction(ForgeAction action) {
        if (action == null || !canSend()) {
            return false;
        }
        try {
            byte[] encoded = ForgeProtocolCodec.encodeAction(action);
            ClientPlayNetworking.send(new ForgeActionPayload(encoded));
            return true;
        } catch (RuntimeException ex) {
            LOG.debug("forge_c2s send failed: {}", action, ex);
            return false;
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
        byte[] arr = new byte[readable];
        buf.readBytes(arr);
        return arr;
    }

    public record ForgeSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final Type<ForgeSnapshotPayload> TYPE = new Type<>(CHANNEL_S2C);
        public static final StreamCodec<FriendlyByteBuf, ForgeSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, val) -> buf.writeBytes(val.data),
                        buf -> new ForgeSnapshotPayload(readBoundedRemainder(buf, ForgeProtocolCodec.MAX_S2C_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ForgeMotionPayload(byte[] data) implements CustomPacketPayload {
        public static final Type<ForgeMotionPayload> TYPE = new Type<>(CHANNEL_MOTION_S2C);
        public static final StreamCodec<FriendlyByteBuf, ForgeMotionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, val) -> buf.writeBytes(val.data),
                        buf -> new ForgeMotionPayload(readBoundedRemainder(buf, ForgeProtocolCodec.MAX_MOTION_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ForgeActionPayload(byte[] data) implements CustomPacketPayload {
        public static final Type<ForgeActionPayload> TYPE = new Type<>(CHANNEL_C2S);
        public static final StreamCodec<FriendlyByteBuf, ForgeActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, val) -> buf.writeBytes(val.data),
                        buf -> new ForgeActionPayload(readBoundedRemainder(buf, ForgeProtocolCodec.MAX_C2S_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
