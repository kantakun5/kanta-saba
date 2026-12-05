package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatRuneTreeState;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec;
import dev.fugu.companion.client.combat.CombatTreeProtocolCodec.TreeSnapshot;
import java.util.Locale;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Networking for {@code fugu:combat_tree_s2c} (FCT1) and {@code fugu:combat_tree_c2s} (FCR1). */
public final class CombatTreeNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier TREE_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "combat_tree_s2c");
    public static final Identifier TREE_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "combat_tree_c2s");

    private CombatTreeNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(CombatTreeSnapshotPayload.TYPE, CombatTreeSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(CombatTreeActionPayload.TYPE, CombatTreeActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                CombatTreeSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                TreeSnapshot snap =
                                                        CombatRuneTreeState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    if (client.gui.screen()
                                                            instanceof CombatRuneTreeScreen treeScreen) {
                                                        treeScreen.onSnapshotUpdated(snap);
                                                    } else {
                                                        client.gui.setScreen(
                                                                new CombatRuneTreeScreen(
                                                                        client.gui.screen()));
                                                    }
                                                } else if (client.gui.screen()
                                                        instanceof CombatRuneTreeScreen treeScreen) {
                                                    treeScreen.onSnapshotUpdated(snap);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("combat_tree_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info("Combat tree channels: {}, {}", TREE_S2C_CHANNEL, TREE_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(CombatTreeActionPayload.TYPE);
    }

    public static boolean openTree(String view) {
        return sendAction("OPEN:" + normalizeView(view));
    }

    public static boolean switchView(String view) {
        return sendAction("VIEW:" + normalizeView(view));
    }

    public static boolean unlockNode(String nodeId) {
        if (nodeId == null || nodeId.isBlank()) {
            return false;
        }
        return sendAction("UNLOCK:" + nodeId.trim());
    }

    public static boolean toggleNode(String nodeId) {
        if (nodeId == null || nodeId.isBlank()) {
            return false;
        }
        return sendAction("TOGGLE:" + nodeId.trim());
    }

    public static boolean respecPool(String poolOrJob) {
        if (poolOrJob == null || poolOrJob.isBlank()) {
            return false;
        }
        String trimmed = poolOrJob.trim();
        String action;
        if (trimmed.startsWith("RESPEC:")) {
            action = trimmed;
        } else if ("combat".equalsIgnoreCase(trimmed)) {
            action = "RESPEC:combat";
        } else if ("life".equalsIgnoreCase(trimmed)) {
            action = "RESPEC:life";
        } else if (trimmed.toLowerCase(Locale.ROOT).startsWith("job:")) {
            action = "RESPEC:" + trimmed.toLowerCase(Locale.ROOT);
        } else {
            action = "RESPEC:job:" + trimmed.toLowerCase(Locale.ROOT);
        }
        return sendAction(action);
    }

    public static boolean sendAction(String action) {
        if (!CombatTreeProtocolCodec.isValidAction(action)) {
            LOG.debug("Rejecting invalid combat_tree_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("combat_tree_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = CombatTreeProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new CombatTreeActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("combat_tree_c2s send failed: {}", action, ex);
            return false;
        }
    }

    private static String normalizeView(String view) {
        if (view == null || view.isBlank()) {
            return "combat";
        }
        return view.trim().toLowerCase(Locale.ROOT);
    }

    public record CombatTreeSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CombatTreeSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(TREE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CombatTreeSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CombatTreeSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record CombatTreeActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CombatTreeActionPayload> TYPE =
                new CustomPacketPayload.Type<>(TREE_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CombatTreeActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CombatTreeActionPayload(readRemainder(buf)));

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
