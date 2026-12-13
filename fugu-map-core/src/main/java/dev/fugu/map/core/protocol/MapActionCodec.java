package dev.fugu.map.core.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * FMW1 v1 action codec (Companion -&gt; Paper, {@code fugu:map_action_c2s}).
 * Layout: magic(4) version(1) type(1) actorUuid(16) flags(1: hasTarget/hasPin)
 * [targetUuid] [pinId] worldName x y z name dyeColorId visibilityOrdinal chunkX chunkZ.
 * Flag bits: 0x01 target present, 0x02 pin present. Unknown flag bits are rejected.
 * visibilityOrdinal: -1 = absent, otherwise 0=PUBLIC,1=APPROXIMATE,2=PARTY,3=HIDDEN
 * (matching {@code MapVisibilityEngine.VisibilitySetting} declaration order).
 */
public final class MapActionCodec {
    private MapActionCodec() {
    }

    public enum ActionType {
        CREATE_PERSONAL_PIN(1),
        UPDATE_PERSONAL_PIN(2),
        DELETE_PERSONAL_PIN(3),
        CREATE_PARTY_PIN(4),
        DELETE_PARTY_PIN(5),
        PARTY_INVITE(6),
        PARTY_ACCEPT(7),
        PARTY_LEAVE(8),
        PARTY_KICK(9),
        PARTY_TRANSFER_LEADER(10),
        PARTY_DISBAND(11),
        NAV_START(12),
        NAV_CANCEL(13),
        SET_VISIBILITY(14),
        CONFIRM_DEATH(15),
        REQUEST_TILES(16);

        private final int code;

        ActionType(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }

        public boolean requiresPinId() {
            return switch (this) {
                case CREATE_PERSONAL_PIN, UPDATE_PERSONAL_PIN, DELETE_PERSONAL_PIN, CREATE_PARTY_PIN,
                        DELETE_PARTY_PIN -> true;
                default -> false;
            };
        }

        public boolean requiresTargetUuid() {
            return switch (this) {
                case PARTY_INVITE, PARTY_KICK, PARTY_TRANSFER_LEADER -> true;
                default -> false;
            };
        }

        /**
         * Whether the optional target-UUID slot may be carried at all. Beyond the required
         * cases, PARTY_ACCEPT may carry an optional inviter-filter UUID, NAV_START an optional
         * navigation-target UUID, and CONFIRM_DEATH the death-record UUID (see Action.deathId()).
         */
        public boolean allowsTargetUuid() {
            return switch (this) {
                case PARTY_INVITE, PARTY_KICK, PARTY_TRANSFER_LEADER, PARTY_ACCEPT, NAV_START,
                        CONFIRM_DEATH -> true;
                default -> false;
            };
        }

        public boolean allowsPinId() {
            return requiresPinId();
        }

        public boolean requiresCoordinates() {
            return switch (this) {
                case CREATE_PERSONAL_PIN, UPDATE_PERSONAL_PIN, CREATE_PARTY_PIN, NAV_START, CONFIRM_DEATH -> true;
                default -> false;
            };
        }

        public boolean requiresDyeColor() {
            return switch (this) {
                case CREATE_PERSONAL_PIN, UPDATE_PERSONAL_PIN, CREATE_PARTY_PIN -> true;
                default -> false;
            };
        }

        public static ActionType fromCode(int code) {
            for (ActionType t : values()) {
                if (t.code == code) {
                    return t;
                }
            }
            throw new IllegalArgumentException("Unknown FMW1 action code: " + code);
        }
    }

    public record Action(ActionType type, UUID actorUuid, Optional<UUID> targetUuid, Optional<UUID> pinId,
            String worldName, double x, double y, double z, String name, String dyeColorId,
            int visibilityOrdinal, int chunkX, int chunkZ) {
        public Action {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(actorUuid, "actorUuid");
            Objects.requireNonNull(targetUuid, "targetUuid");
            Objects.requireNonNull(pinId, "pinId");
            Objects.requireNonNull(worldName, "worldName");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(dyeColorId, "dyeColorId");
            MapProtocolConstants.requireFinite(x, "action x");
            MapProtocolConstants.requireFinite(y, "action y");
            MapProtocolConstants.requireFinite(z, "action z");
            validate(type, targetUuid, pinId, worldName, name, dyeColorId, visibilityOrdinal);
        }

        public static Action of(ActionType type, UUID actorUuid) {
            return new Action(type, actorUuid, Optional.empty(), Optional.empty(), "", 0, 0, 0, "", "", -1, 0, 0);
        }

        /** Inviter filter carried by PARTY_ACCEPT (empty when absent or not applicable). */
        public Optional<UUID> inviterFilter() {
            return type == ActionType.PARTY_ACCEPT ? targetUuid : Optional.empty();
        }

        /** Navigation target carried by NAV_START (empty when absent or not applicable). */
        public Optional<UUID> navTargetUuid() {
            return type == ActionType.NAV_START ? targetUuid : Optional.empty();
        }

        /** Death-record id carried by CONFIRM_DEATH in the target-UUID slot. */
        public Optional<UUID> deathId() {
            return type == ActionType.CONFIRM_DEATH ? targetUuid : Optional.empty();
        }
    }

    // Parameters are validated directly: inside a record compact constructor the
    // accessors still return defaults, so validation must not go through `this`.
    private static void validate(ActionType type, Optional<UUID> targetUuid, Optional<UUID> pinId,
            String worldName, String name, String dyeColorId, int visibilityOrdinal) {
        if (type.requiresTargetUuid() && targetUuid.isEmpty()) {
            throw new IllegalArgumentException(type + " requires targetUuid");
        }
        if (!type.allowsTargetUuid() && targetUuid.isPresent()) {
            throw new IllegalArgumentException(type + " must not carry targetUuid");
        }
        if (type.requiresPinId() && pinId.isEmpty()) {
            throw new IllegalArgumentException(type + " requires pinId");
        }
        if (!type.allowsPinId() && pinId.isPresent()) {
            throw new IllegalArgumentException(type + " must not carry pinId");
        }
        if (type.requiresDyeColor()) {
            MapDyeColor.fromId(dyeColorId);
            MapProtocolConstants.checkStringLength(name, MapProtocolConstants.MAX_PIN_NAME_CHARS, "pin name");
        } else if (!dyeColorId.isEmpty()) {
            MapDyeColor.fromId(dyeColorId);
        }
        if (type == ActionType.SET_VISIBILITY) {
            if (visibilityOrdinal < 0 || visibilityOrdinal > 3) {
                throw new IllegalArgumentException("SET_VISIBILITY requires visibilityOrdinal 0..3: "
                        + visibilityOrdinal);
            }
        } else if (visibilityOrdinal != -1 && (visibilityOrdinal < 0 || visibilityOrdinal > 3)) {
            throw new IllegalArgumentException("visibilityOrdinal out of range -1..3: " + visibilityOrdinal);
        }
        MapProtocolConstants.checkStringLength(worldName, 128, "worldName");
        MapProtocolConstants.checkStringLength(name, 256, "name");
        MapProtocolConstants.checkStringLength(dyeColorId, 64, "dyeColorId");
    }

    private static final int MAX_STRING_BYTES = 512;

    public static byte[] encode(Action action) {
        Objects.requireNonNull(action, "action");
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeInt(MapProtocolConstants.MAGIC_FMW1);
            dos.writeByte(MapProtocolConstants.VERSION_1);
            dos.writeByte(action.type().code());
            MapProtocolConstants.writeUuid(dos, action.actorUuid());
            int flags = 0;
            if (action.targetUuid().isPresent()) {
                flags |= 0x01;
            }
            if (action.pinId().isPresent()) {
                flags |= 0x02;
            }
            dos.writeByte(flags);
            action.targetUuid().ifPresent(u -> {
                try {
                    MapProtocolConstants.writeUuid(dos, u);
                } catch (IOException e) {
                    throw new IllegalArgumentException("FMW1 encode failed", e);
                }
            });
            action.pinId().ifPresent(u -> {
                try {
                    MapProtocolConstants.writeUuid(dos, u);
                } catch (IOException e) {
                    throw new IllegalArgumentException("FMW1 encode failed", e);
                }
            });
            MapProtocolConstants.writeString(dos, action.worldName(), MAX_STRING_BYTES, 128, "worldName");
            dos.writeDouble(action.x());
            dos.writeDouble(action.y());
            dos.writeDouble(action.z());
            int nameMax = action.type().requiresDyeColor() ? MapProtocolConstants.MAX_PIN_NAME_CHARS : 256;
            MapProtocolConstants.writeString(dos, action.name(), MAX_STRING_BYTES, nameMax, "name");
            MapProtocolConstants.writeString(dos, action.dyeColorId(), MAX_STRING_BYTES, 64, "dyeColorId");
            dos.writeInt(action.visibilityOrdinal());
            dos.writeInt(action.chunkX());
            dos.writeInt(action.chunkZ());
            dos.flush();
            byte[] out = baos.toByteArray();
            MapProtocolConstants.requireFrameWithinLimit(out, MapProtocolConstants.MAX_FMW1_BYTES, "FMW1");
            return out;
        } catch (IOException e) {
            throw new IllegalArgumentException("FMW1 encode failed", e);
        }
    }

    public static Action decode(byte[] raw) {
        ByteBuffer buf = MapProtocolConstants.wrapChecked(raw, MapProtocolConstants.MAGIC_FMW1,
                MapProtocolConstants.MAX_FMW1_BYTES, "FMW1");
        MapProtocolConstants.requireRemaining(buf, 1 + 16 + 1, "FMW1 header");
        int code = buf.get() & 0xFF;
        ActionType type = ActionType.fromCode(code);
        UUID actor = MapProtocolConstants.readUuid(buf, "FMW1 actorUuid");
        int flags = buf.get() & 0xFF;
        if ((flags & ~0x03) != 0) {
            throw new IllegalArgumentException("FMW1 unknown flag bits: " + flags);
        }
        Optional<UUID> target = (flags & 0x01) != 0
                ? Optional.of(MapProtocolConstants.readUuid(buf, "FMW1 targetUuid"))
                : Optional.empty();
        Optional<UUID> pin = (flags & 0x02) != 0
                ? Optional.of(MapProtocolConstants.readUuid(buf, "FMW1 pinId"))
                : Optional.empty();
        String world = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "FMW1 worldName");
        double x = MapProtocolConstants.readFiniteDouble(buf, "action x");
        double y = MapProtocolConstants.readFiniteDouble(buf, "action y");
        double z = MapProtocolConstants.readFiniteDouble(buf, "action z");
        String name = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "FMW1 name");
        String dye = MapProtocolConstants.readString(buf, MAX_STRING_BYTES, "FMW1 dyeColorId");
        int vis = MapProtocolConstants.readInt(buf, "FMW1 visibilityOrdinal");
        int chunkX = MapProtocolConstants.readInt(buf, "FMW1 chunkX");
        int chunkZ = MapProtocolConstants.readInt(buf, "FMW1 chunkZ");
        MapProtocolConstants.requireExhausted(buf, "FMW1 frame");
        // Record constructor re-runs full semantic validation (dye, pin name length, required fields).
        return new Action(type, actor, target, pin, world, x, y, z, name, dye, vis, chunkX, chunkZ);
    }
}
