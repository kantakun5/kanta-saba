package dev.fugu.companion.fabric.client.guide;

import dev.fugu.companion.client.guide.GuideProtocolCodec;
import dev.fugu.companion.client.guide.GuideSnapshot;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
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

/**
 * Fabric transport for {@code fugu:guide_s2c} ({@code FGS1} v1, S2C only, B-287 design §4.2).
 * A successfully decoded snapshot opens (or refreshes) {@link AdventureGuideScreen} on the client
 * thread; any decode failure is logged and opens nothing. There is no C2S channel.
 */
public final class GuideNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "guide_s2c");
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    private GuideNetworking() {}

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        PayloadTypeRegistry.clientboundPlay()
                .register(GuideSnapshotPayload.TYPE, GuideSnapshotPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                GuideSnapshotPayload.TYPE,
                (payload, context) -> context.client().execute(
                        () -> handleS2cBytes(context.client(), payload.data())));

        LOG.info("Guide channel registered: {}", S2C_CHANNEL);
    }

    /** Decodes one payload and opens/refreshes the guide screen. Never throws. */
    static void handleS2cBytes(Minecraft client, byte[] bytes) {
        try {
            if (bytes == null || bytes.length == 0 || bytes.length > GuideProtocolCodec.MAX_FRAME_BYTES) {
                LOG.warn("guide_s2c ignored: invalid payload size={}",
                        bytes == null ? -1 : bytes.length);
                return;
            }
            Optional<GuideSnapshot> decoded = GuideProtocolCodec.decodeSnapshot(bytes);
            if (decoded.isEmpty()) {
                LOG.warn("guide_s2c decode failed; screen not opened (size={})", bytes.length);
                return;
            }
            if (client == null || client.gui == null) {
                return;
            }
            GuideSnapshot snapshot = decoded.get();
            Screen active = client.gui.screen();
            if (active instanceof AdventureGuideScreen screen) {
                screen.applySnapshot(snapshot);
                return;
            }
            Screen parent = active;
            if (active instanceof AbstractContainerScreen<?>) {
                // A chest GUI (e.g. /guide) cannot be restored as a custom-screen parent;
                // close it properly and open the guide over the game instead.
                active.onClose();
                parent = null;
            }
            client.gui.setScreen(new AdventureGuideScreen(parent, snapshot));
        } catch (Throwable t) {
            LOG.warn("guide_s2c handling failed", t);
        }
    }

    public record GuideSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final Type<GuideSnapshotPayload> TYPE = new Type<>(S2C_CHANNEL);
        public static final StreamCodec<FriendlyByteBuf, GuideSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new GuideSnapshotPayload(
                                readBoundedRemainder(buf, GuideProtocolCodec.MAX_FRAME_BYTES)));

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
