package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatInputBuffer;
import dev.fugu.companion.client.combat.CombatProtocolCodec;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Networking and 220ms pre-input buffering for {@code fugu:combat_state_s2c} and {@code fugu:combat_input_c2s}. */
public final class CombatNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier STATE_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "combat_state_s2c");
    public static final Identifier INPUT_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "combat_input_c2s");

    private static final CombatInputBuffer INPUT_BUFFER = new CombatInputBuffer();

    private CombatNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(CombatStatePayload.TYPE, CombatStatePayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(CombatInputPayload.TYPE, CombatInputPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                CombatStatePayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                CombatHudState.StateUpdate update =
                                                        CombatHudState.get()
                                                                .onStateBytes(payload.data());
                                                CombatMotionRuntime.get()
                                                        .onStateSnapshot(
                                                                context.client(),
                                                                update.snapshot());
                                                if (update.modeChanged()) {
                                                    CombatCameraController.onModeChanged(
                                                            context.client(),
                                                            update.previousMode(),
                                                            update.currentMode());
                                                }
                                                flushBufferedInput();
                                            } catch (Exception ex) {
                                                LOG.debug("combat state decode failed", ex);
                                            }
                                        }));

        LOG.info("Combat channels: {}, {}", STATE_CHANNEL, INPUT_CHANNEL);
    }

    public static void clearBuffer() {
        INPUT_BUFFER.clear();
    }

    public static void triggerSkill(int slot) {
        String action = "SKILL:" + slot;
        long now = System.currentTimeMillis();
        long remaining = CombatHudState.get().remainingCdMs(slot, now);
        long remainMotionMs =
                CombatMotionRuntime.get().estimateLocalRemainingMotionMs(Minecraft.getInstance());
        boolean bufferForCd =
                remaining > 0L && remaining <= CombatInputBuffer.DEFAULT_WINDOW_MS;
        boolean bufferForMotion =
                remaining <= 0L && CombatInputBuffer.shouldBufferForMotion(remainMotionMs);
        if (bufferForCd || bufferForMotion) {
            INPUT_BUFFER.buffer(action, now);
            return;
        }
        INPUT_BUFFER.clear();
        sendAction(action);
    }

    public static void triggerDodge() {
        long now = System.currentTimeMillis();
        long remaining = CombatHudState.get().dodgeRemainMs(now);
        if (remaining > 0L && remaining <= CombatInputBuffer.DEFAULT_WINDOW_MS) {
            INPUT_BUFFER.buffer("DODGE", now);
            return;
        }
        INPUT_BUFFER.clear();
        sendAction("DODGE");
    }

    public static void flushBufferedInput() {
        if (!CombatHudState.get().isCombatMode()) {
            INPUT_BUFFER.clear();
            return;
        }
        long now = System.currentTimeMillis();
        String pending = INPUT_BUFFER.peek(now).orElse(null);
        if (pending == null) {
            return;
        }
        if ("DODGE".equals(pending)) {
            if (CombatHudState.get().dodgeRemainMs(now) <= 0L) {
                INPUT_BUFFER.consume(now).ifPresent(CombatNetworking::sendAction);
            }
            return;
        }
        if (pending.startsWith("SKILL:")) {
            try {
                int slot = Integer.parseInt(pending.substring("SKILL:".length()));
                long remainingCdMs = CombatHudState.get().remainingCdMs(slot, now);
                long remainMotionMs =
                        CombatMotionRuntime.get()
                                .estimateLocalRemainingMotionMs(Minecraft.getInstance());
                if (remainingCdMs <= 0L
                        && !CombatInputBuffer.shouldBufferForMotion(remainMotionMs)) {
                    INPUT_BUFFER.consume(now).ifPresent(CombatNetworking::sendAction);
                }
            } catch (NumberFormatException ex) {
                INPUT_BUFFER.clear();
            }
            return;
        }
        INPUT_BUFFER.consume(now).ifPresent(CombatNetworking::sendAction);
    }

    public static boolean sendAction(String action) {
        if (action == null || action.isBlank()) {
            return false;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.getConnection() == null) {
            return false;
        }
        if (!ClientPlayNetworking.canSend(CombatInputPayload.TYPE)) {
            LOG.debug("combat_input_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = CombatProtocolCodec.encodeInput(action);
            ClientPlayNetworking.send(new CombatInputPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("combat_input_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public record CombatStatePayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CombatStatePayload> TYPE =
                new CustomPacketPayload.Type<>(STATE_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CombatStatePayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CombatStatePayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record CombatInputPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CombatInputPayload> TYPE =
                new CustomPacketPayload.Type<>(INPUT_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CombatInputPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CombatInputPayload(readRemainder(buf)));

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
