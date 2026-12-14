package dev.fugu.companion.fabric.client.map;

import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.map.core.protocol.MapActionCodec;
import dev.fugu.map.core.protocol.MapDyeColor;
import dev.fugu.map.core.protocol.MapProtocolConstants;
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
 * Client networking for Fugu Map shared play channels (B-242c): {@code fugu:map_state_s2c}
 * ({@code FMP1} v1), {@code fugu:map_tile_s2c} ({@code FMT1} v1) and {@code fugu:map_action_c2s}
 * ({@code FMW1} v1). Inbound frames are routed on the client thread into {@link MapClientState};
 * malformed packets are dropped with a debug log instead of breaking the connection.
 *
 * <p>World names sent to the server use the Paper/Bukkit world-name form ({@code world},
 * {@code world_nether}, {@code world_the_end}) derived from the client dimension id, because the
 * server bridge validates actions against its mapped-world list by that name.
 */
public final class MapNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final Identifier STATE_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "map_state_s2c");
    public static final Identifier TILE_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "map_tile_s2c");
    public static final Identifier ACTION_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "map_action_c2s");

    private static volatile boolean registered;

    private MapNetworking() {}

    public static void register() {
        synchronized (MapNetworking.class) {
            if (registered) {
                return;
            }
            registered = true;
        }
        PayloadTypeRegistry.clientboundPlay()
                .register(StateS2CPayload.TYPE, StateS2CPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(TileS2CPayload.TYPE, TileS2CPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(ActionC2SPayload.TYPE, ActionC2SPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                StateS2CPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                MapClientState.get().applyStateFrameBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("map_state_s2c decode failed", ex);
                                            }
                                        }));
        ClientPlayNetworking.registerGlobalReceiver(
                TileS2CPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                MapClientState.get().applyTileFrameBytes(payload.data());
                                            } catch (Exception ex) {
                                                LOG.debug("map_tile_s2c decode failed", ex);
                                            }
                                        }));

        LOG.info(
                "Fugu Map channels: {}, {}, {}",
                MapProtocolConstants.CHANNEL_STATE_S2C,
                MapProtocolConstants.CHANNEL_TILE_S2C,
                MapProtocolConstants.CHANNEL_ACTION_C2S);
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(ActionC2SPayload.TYPE);
    }

    /** Encodes and sends one {@code FMW1} action; {@code false} when the channel is unavailable. */
    public static boolean sendAction(MapActionCodec.Action action) {
        if (action == null) {
            return false;
        }
        if (!canSend()) {
            LOG.debug("map_action_c2s not sendable yet; dropping {}", action.type());
            return false;
        }
        try {
            byte[] encoded = MapActionCodec.encode(action);
            ClientPlayNetworking.send(new ActionC2SPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("map_action_c2s send failed: {}", action.type(), ex);
            return false;
        }
    }

    // ------------------------------------------------------------------ world helpers

    /** Raw client dimension id string, e.g. {@code minecraft:overworld}. */
    public static String dimensionId(Minecraft mc) {
        if (mc == null || mc.level == null) {
            return "";
        }
        return mc.level.dimension().identifier().toString();
    }

    /**
     * Server (Paper/Bukkit) world name for the client's current dimension:
     * {@code overworld -> world}, {@code the_nether -> world_nether},
     * {@code the_end -> world_the_end}; custom dimensions keep their path.
     */
    public static String serverWorldName(Minecraft mc) {
        if (mc == null || mc.level == null) {
            return "";
        }
        String path = mc.level.dimension().identifier().getPath();
        return switch (path) {
            case "overworld" -> "world";
            case "the_nether" -> "world_nether";
            case "the_end" -> "world_the_end";
            default -> path;
        };
    }

    /** True when {@code worldName} denotes the client's current dimension in either naming form. */
    public static boolean matchesCurrentWorld(Minecraft mc, String worldName) {
        if (worldName == null || worldName.isEmpty()) {
            return false;
        }
        if (worldName.equals(serverWorldName(mc)) || worldName.equals(dimensionId(mc))) {
            return true;
        }
        if (mc == null || mc.level == null) {
            return false;
        }
        return worldName.equals(mc.level.dimension().identifier().getPath());
    }

    /**
     * Navigation guidance for the local player, accepting both the server world name and the raw
     * client dimension id so {@code sameDimension} stays correct under either convention.
     */
    public static MapClientState.NavGuidance computeGuidance(Minecraft mc, MapClientState state) {
        if (mc == null || mc.player == null || mc.level == null || state == null) {
            return MapClientState.NavGuidance.inactive();
        }
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        float yaw = mc.player.getYRot();
        MapClientState.NavGuidance guidance = state.computeNavigation(serverWorldName(mc), px, pz, yaw);
        if (!guidance.sameDimension()) {
            String rawId = dimensionId(mc);
            MapClientState.NavGuidance byRawId = state.computeNavigation(rawId, px, pz, yaw);
            if (byRawId.sameDimension()) {
                return byRawId;
            }
            String path = mc.level.dimension().identifier().getPath();
            if (!path.equals(rawId)) {
                MapClientState.NavGuidance byPath = state.computeNavigation(path, px, pz, yaw);
                if (byPath.sameDimension()) {
                    return byPath;
                }
            }
        }
        return guidance;
    }

    // ------------------------------------------------------------------ convenience senders

    /**
     * Creates a personal pin at the player's current position named {@code ピン #N} (smallest free
     * number, {@code forest_green}) without opening any screen. Toasts on success.
     */
    public static boolean sendQuickPin(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) {
            return false;
        }
        String name = MapClientState.get().nextQuickPinName();
        boolean sent =
                sendCreatePersonalPin(
                        mc.player.getUUID(),
                        serverWorldName(mc),
                        mc.player.getX(),
                        mc.player.getY(),
                        mc.player.getZ(),
                        name,
                        MapDyeColor.FOREST_GREEN.id());
        if (sent) {
            MapClientState.get().pushToast("ピン作成: " + name);
        }
        return sent;
    }

    public static boolean sendCreatePersonalPin(
            UUID actorUuid, String worldName, double x, double y, double z, String name, String dyeColorId) {
        if (actorUuid == null) {
            return false;
        }
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.CREATE_PERSONAL_PIN,
                                actorUuid,
                                Optional.empty(),
                                Optional.of(UUID.randomUUID()),
                                safe(worldName),
                                x,
                                y,
                                z,
                                safe(name),
                                dyeOrDefault(dyeColorId),
                                -1,
                                0,
                                0));
    }

    public static boolean sendDeletePersonalPin(UUID actorUuid, UUID pinId) {
        if (actorUuid == null || pinId == null) {
            return false;
        }
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.DELETE_PERSONAL_PIN,
                                actorUuid,
                                Optional.empty(),
                                Optional.of(pinId),
                                "",
                                0,
                                0,
                                0,
                                "",
                                "",
                                -1,
                                0,
                                0));
    }

    public static boolean sendCreatePartyPin(
            UUID actorUuid, String worldName, double x, double y, double z, String name, String dyeColorId) {
        if (actorUuid == null) {
            return false;
        }
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.CREATE_PARTY_PIN,
                                actorUuid,
                                Optional.empty(),
                                Optional.of(UUID.randomUUID()),
                                safe(worldName),
                                x,
                                y,
                                z,
                                safe(name),
                                dyeOrDefault(dyeColorId),
                                -1,
                                0,
                                0));
    }

    public static boolean sendDeletePartyPin(UUID actorUuid, UUID pinId) {
        if (actorUuid == null || pinId == null) {
            return false;
        }
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.DELETE_PARTY_PIN,
                                actorUuid,
                                Optional.empty(),
                                Optional.of(pinId),
                                "",
                                0,
                                0,
                                0,
                                "",
                                "",
                                -1,
                                0,
                                0));
    }

    public static boolean sendNavStart(
            UUID actorUuid,
            String worldName,
            double x,
            double y,
            double z,
            String label,
            Optional<UUID> targetUuid) {
        if (actorUuid == null) {
            return false;
        }
        Optional<UUID> target = targetUuid == null ? Optional.empty() : targetUuid;
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.NAV_START,
                                actorUuid,
                                target,
                                Optional.empty(),
                                safe(worldName),
                                x,
                                y,
                                z,
                                safe(label),
                                "",
                                -1,
                                0,
                                0));
    }

    public static boolean sendNavCancel(UUID actorUuid) {
        if (actorUuid == null) {
            return false;
        }
        return sendSafely(() -> MapActionCodec.Action.of(MapActionCodec.ActionType.NAV_CANCEL, actorUuid));
    }

    public static boolean sendSetVisibility(UUID actorUuid, int visibilityOrdinal) {
        if (actorUuid == null) {
            return false;
        }
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.SET_VISIBILITY,
                                actorUuid,
                                Optional.empty(),
                                Optional.empty(),
                                "",
                                0,
                                0,
                                0,
                                "",
                                "",
                                visibilityOrdinal,
                                0,
                                0));
    }

    public static boolean sendPartyInvite(UUID actorUuid, UUID targetUuid) {
        if (actorUuid == null || targetUuid == null) {
            return false;
        }
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.PARTY_INVITE,
                                actorUuid,
                                Optional.of(targetUuid),
                                Optional.empty(),
                                "",
                                0,
                                0,
                                0,
                                "",
                                "",
                                -1,
                                0,
                                0));
    }

    public static boolean sendPartyAccept(UUID actorUuid, Optional<UUID> inviterUuid) {
        if (actorUuid == null) {
            return false;
        }
        Optional<UUID> inviter = inviterUuid == null ? Optional.empty() : inviterUuid;
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.PARTY_ACCEPT,
                                actorUuid,
                                inviter,
                                Optional.empty(),
                                "",
                                0,
                                0,
                                0,
                                "",
                                "",
                                -1,
                                0,
                                0));
    }

    public static boolean sendPartyLeave(UUID actorUuid) {
        if (actorUuid == null) {
            return false;
        }
        return sendSafely(() -> MapActionCodec.Action.of(MapActionCodec.ActionType.PARTY_LEAVE, actorUuid));
    }

    public static boolean sendPartyKick(UUID actorUuid, UUID targetUuid) {
        if (actorUuid == null || targetUuid == null) {
            return false;
        }
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.PARTY_KICK,
                                actorUuid,
                                Optional.of(targetUuid),
                                Optional.empty(),
                                "",
                                0,
                                0,
                                0,
                                "",
                                "",
                                -1,
                                0,
                                0));
    }

    public static boolean sendPartyTransferLeader(UUID actorUuid, UUID targetUuid) {
        if (actorUuid == null || targetUuid == null) {
            return false;
        }
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.PARTY_TRANSFER_LEADER,
                                actorUuid,
                                Optional.of(targetUuid),
                                Optional.empty(),
                                "",
                                0,
                                0,
                                0,
                                "",
                                "",
                                -1,
                                0,
                                0));
    }

    public static boolean sendPartyDisband(UUID actorUuid) {
        if (actorUuid == null) {
            return false;
        }
        return sendSafely(() -> MapActionCodec.Action.of(MapActionCodec.ActionType.PARTY_DISBAND, actorUuid));
    }

    public static boolean sendConfirmDeath(
            UUID actorUuid, UUID deathId, String worldName, double x, double y, double z) {
        if (actorUuid == null || deathId == null) {
            return false;
        }
        // The death-record id travels in the target-UUID slot (see MapActionCodec.Action.deathId()).
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.CONFIRM_DEATH,
                                actorUuid,
                                Optional.of(deathId),
                                Optional.empty(),
                                safe(worldName),
                                x,
                                y,
                                z,
                                "",
                                "",
                                -1,
                                0,
                                0));
    }

    public static boolean sendRequestTiles(UUID actorUuid, String worldName, int chunkX, int chunkZ) {
        if (actorUuid == null) {
            return false;
        }
        return sendSafely(
                () ->
                        new MapActionCodec.Action(
                                MapActionCodec.ActionType.REQUEST_TILES,
                                actorUuid,
                                Optional.empty(),
                                Optional.empty(),
                                safe(worldName),
                                0,
                                0,
                                0,
                                "",
                                "",
                                -1,
                                chunkX,
                                chunkZ));
    }

    private interface ActionFactory {
        MapActionCodec.Action create();
    }

    private static boolean sendSafely(ActionFactory factory) {
        try {
            return sendAction(factory.create());
        } catch (RuntimeException ex) {
            // Codec validation rejects invalid fields (unknown dye, over-long names, ...).
            LOG.debug("map_action_c2s rejected locally: {}", ex.getMessage());
            return false;
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String dyeOrDefault(String dyeColorId) {
        return MapDyeColor.fromIdOrDefault(dyeColorId).id();
    }

    // ------------------------------------------------------------------ payloads

    public record StateS2CPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<StateS2CPayload> TYPE =
                new CustomPacketPayload.Type<>(STATE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, StateS2CPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new StateS2CPayload(readRemainder(buf, MapProtocolConstants.MAX_FMP1_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record TileS2CPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<TileS2CPayload> TYPE =
                new CustomPacketPayload.Type<>(TILE_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, TileS2CPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new TileS2CPayload(readRemainder(buf, MapProtocolConstants.MAX_FMT1_BYTES)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record ActionC2SPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<ActionC2SPayload> TYPE =
                new CustomPacketPayload.Type<>(ACTION_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, ActionC2SPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new ActionC2SPayload(readRemainder(buf, MapProtocolConstants.MAX_FMW1_BYTES)));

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
}
