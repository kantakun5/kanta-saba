package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.pet.PetAction;
import dev.fugu.companion.client.pet.PetBackAccessoryState;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetEmoteCodec;
import dev.fugu.companion.client.pet.PetEmoteCodec.PetEmoteAction;
import dev.fugu.companion.client.pet.PetEmoteState;
import dev.fugu.companion.client.pet.PetProtocolCodec;
import dev.fugu.companion.client.pet.PetSnapshot;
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
 * Networking for {@code fugu:pet_s2c} ({@code FPT1} v1), {@code fugu:pet_hud_s2c} ({@code FPH1} v1),
 * and {@code fugu:pet_c2s} ({@code FPA1} v1).
 */
public final class PetNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final Identifier PET_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "pet_s2c");
    public static final Identifier PET_HUD_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "pet_hud_s2c");
    public static final Identifier PET_BACK_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "pet_back_s2c");
    public static final Identifier PET_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "pet_c2s");
    public static final Identifier PET_EMOTE_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "pet_emote_s2c");
    public static final Identifier PET_EMOTE_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "pet_emote_c2s");

    private PetNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(PetSnapshotPayload.TYPE, PetSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(PetHudPayload.TYPE, PetHudPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(PetBackAccessoryPayload.TYPE, PetBackAccessoryPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay()
                .register(PetEmoteSnapshotPayload.TYPE, PetEmoteSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(PetActionPayload.TYPE, PetActionPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(PetEmoteActionPayload.TYPE, PetEmoteActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                PetSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                PetSnapshot snap =
                                                        PetClientState.get()
                                                                .onSnapshotBytes(payload.data());
                                                Minecraft client = context.client();
                                                if (snap.open()) {
                                                    Screen active = client.gui.screen();
                                                    if (active instanceof PetTerminalScreen screen) {
                                                        screen.onSnapshotUpdated(snap);
                                                    } else if (active == null) {
                                                        client.gui.setScreen(
                                                                new PetTerminalScreen(null));
                                                    } else if (active instanceof AbstractContainerScreen<?>) {
                                                        active.onClose();
                                                        client.gui.setScreen(
                                                                new PetTerminalScreen(null));
                                                    }
                                                } else if (client.gui.screen()
                                                        instanceof PetTerminalScreen) {
                                                    client.gui.setScreen(null);
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("pet_s2c decode failed", ex);
                                            }
                                        }));

        ClientPlayNetworking.registerGlobalReceiver(
                PetHudPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                PetClientState.get().onHudBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("pet_hud_s2c decode failed", ex);
                                            }
                                        }));

        ClientPlayNetworking.registerGlobalReceiver(
                PetBackAccessoryPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                PetBackAccessoryState.get()
                                                        .onSnapshotBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("pet_back_s2c decode failed", ex);
                                            }
                                        }));

        ClientPlayNetworking.registerGlobalReceiver(
                PetEmoteSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                PetEmoteState.get().onSnapshotBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("pet_emote_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info(
                "Pet channels: {}, {}, {}, {}, {}, {}",
                PET_S2C_CHANNEL,
                PET_HUD_S2C_CHANNEL,
                PET_BACK_S2C_CHANNEL,
                PET_C2S_CHANNEL,
                PET_EMOTE_S2C_CHANNEL,
                PET_EMOTE_C2S_CHANNEL);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(PetActionPayload.TYPE);
    }

    public static boolean sendAction(PetAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid pet_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("pet_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = PetProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new PetActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("pet_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean selectPet(String petId) {
        return sendAction(PetAction.selectPet(petId));
    }

    public static boolean selectPet(String petId, long generation) {
        return sendAction(PetAction.selectPet(petId, generation));
    }

    public static boolean setTab(String tab) {
        return sendAction(PetAction.setTab(tab));
    }

    public static boolean setTab(String tab, long generation) {
        return sendAction(PetAction.setTab(tab, generation));
    }

    public static boolean setBehavior(String petId, String behavior) {
        return sendAction(PetAction.setBehavior(petId, behavior));
    }

    public static boolean setBehavior(String petId, String behavior, long generation) {
        return sendAction(PetAction.setBehavior(petId, behavior, generation));
    }

    public static boolean toggleSit(String petId) {
        return sendAction(PetAction.toggleSit(petId));
    }

    public static boolean toggleSit(String petId, long generation) {
        return sendAction(PetAction.toggleSit(petId, generation));
    }

    public static boolean callPet(String petId) {
        return sendAction(PetAction.callPet(petId));
    }

    public static boolean callPet(String petId, long generation) {
        return sendAction(PetAction.callPet(petId, generation));
    }

    public static boolean carry(String petId) {
        return sendAction(PetAction.carry(petId));
    }

    public static boolean carry(String petId, long generation) {
        return sendAction(PetAction.carry(petId, generation));
    }

    public static boolean backpack(String petId) {
        return sendAction(PetAction.backpack(petId));
    }

    public static boolean backpack(String petId, long generation) {
        return sendAction(PetAction.backpack(petId, generation));
    }

    public static boolean dismount() {
        return sendAction(PetAction.dismount());
    }

    public static boolean dismount(long generation) {
        return sendAction(PetAction.dismount(generation));
    }

    public static boolean feedTreat(String petId) {
        return sendAction(PetAction.feedTreat(petId));
    }

    public static boolean feedTreat(String petId, long generation) {
        return sendAction(PetAction.feedTreat(petId, generation));
    }

    public static boolean openGear(String petId) {
        return sendAction(PetAction.openGear(petId));
    }

    public static boolean openGear(String petId, long generation) {
        return sendAction(PetAction.openGear(petId, generation));
    }

    public static boolean revivePet(String petId) {
        return sendAction(PetAction.revivePet(petId));
    }

    public static boolean revivePet(String petId, long generation) {
        return sendAction(PetAction.revivePet(petId, generation));
    }

    public static boolean reclaimSoulGear(String petId) {
        return sendAction(PetAction.reclaimSoulGear(petId));
    }

    public static boolean reclaimSoulGear(String petId, long generation) {
        return sendAction(PetAction.reclaimSoulGear(petId, generation));
    }

    public static boolean releasePet(String petId) {
        return sendAction(PetAction.releasePet(petId));
    }

    public static boolean releasePet(String petId, long generation) {
        return sendAction(PetAction.releasePet(petId, generation));
    }

    public static boolean toggleHud() {
        return sendAction(PetAction.toggleHud());
    }

    public static boolean toggleHud(long generation) {
        return sendAction(PetAction.toggleHud(generation));
    }

    public static boolean toggleHud(boolean enabled) {
        return sendAction(PetAction.toggleHud(enabled));
    }

    public static boolean toggleHud(boolean enabled, long generation) {
        return sendAction(PetAction.toggleHud(enabled, generation));
    }

    public static boolean switchClassic() {
        return sendAction(PetAction.switchClassic());
    }

    public static boolean switchClassic(long generation) {
        return sendAction(PetAction.switchClassic(generation));
    }

    public static boolean close() {
        return sendAction(PetAction.close());
    }

    public static boolean close(long generation) {
        return sendAction(PetAction.close(generation));
    }

    public static boolean awakenPet(String petId, long generation) {
        return sendAction(PetAction.awakenPet(petId, generation));
    }

    public static boolean setBuildPath(String petId, String path, long generation) {
        return sendAction(PetAction.setBuildPath(petId, path, generation));
    }

    public static boolean selectBuildNode(String petId, String node, long generation) {
        return sendAction(PetAction.selectBuildNode(petId, node, generation));
    }

    public static boolean buyAccessory(String petId, String accessory, long generation) {
        return sendAction(PetAction.buyAccessory(petId, accessory, generation));
    }

    public static boolean equipAccessory(String petId, String accessory, long generation) {
        return sendAction(PetAction.equipAccessory(petId, accessory, generation));
    }

    public static boolean unequipAccessory(String petId, String accessory, long generation) {
        return sendAction(PetAction.unequipAccessory(petId, accessory, generation));
    }

    public static boolean petPetting(String petId, long generation) {
        return sendAction(PetAction.petPetting(petId, generation));
    }

    public static boolean archivePet(String petId, long generation) {
        return sendAction(PetAction.archivePet(petId, generation));
    }

    public static boolean unarchivePet(String petId, long generation) {
        return sendAction(PetAction.unarchivePet(petId, generation));
    }

    public static boolean toggleArchivedView(long generation) {
        return sendAction(PetAction.toggleArchivedView(generation));
    }

    public static boolean canSendEmote() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(PetEmoteActionPayload.TYPE);
    }

    public static boolean sendEmoteAction(String action, String petEntityUuid, double progress) {
        PetEmoteAction act = new PetEmoteAction(action, petEntityUuid, progress);
        if (!act.isValid() || !canSendEmote()) {
            return false;
        }
        try {
            ClientPlayNetworking.send(new PetEmoteActionPayload(PetEmoteCodec.encodeActionC2S(act)));
            return true;
        } catch (Exception ex) {
            LOG.debug("pet_emote_c2s send failed", ex);
            return false;
        }
    }

    public record PetSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PetSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(PET_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, PetSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new PetSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record PetHudPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PetHudPayload> TYPE =
                new CustomPacketPayload.Type<>(PET_HUD_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, PetHudPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new PetHudPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record PetBackAccessoryPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PetBackAccessoryPayload> TYPE =
                new CustomPacketPayload.Type<>(PET_BACK_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, PetBackAccessoryPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new PetBackAccessoryPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record PetActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PetActionPayload> TYPE =
                new CustomPacketPayload.Type<>(PET_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, PetActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new PetActionPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record PetEmoteSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PetEmoteSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(PET_EMOTE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, PetEmoteSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new PetEmoteSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record PetEmoteActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<PetEmoteActionPayload> TYPE =
                new CustomPacketPayload.Type<>(PET_EMOTE_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, PetEmoteActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new PetEmoteActionPayload(readRemainder(buf)));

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
