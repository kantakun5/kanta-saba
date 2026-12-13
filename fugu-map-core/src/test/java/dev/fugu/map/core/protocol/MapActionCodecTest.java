package dev.fugu.map.core.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.protocol.MapActionCodec.Action;
import dev.fugu.map.core.protocol.MapActionCodec.ActionType;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MapActionCodecTest {
    private static final UUID ACTOR = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID TARGET = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
    private static final UUID PIN = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");

    private static Action base(ActionType type) {
        return switch (type) {
            case CREATE_PERSONAL_PIN, UPDATE_PERSONAL_PIN ->
                new Action(type, ACTOR, Optional.empty(), Optional.of(PIN), "world", 1, 64, 3, "拠点", "forest_green", -1, 0, 0);
            case DELETE_PERSONAL_PIN ->
                new Action(type, ACTOR, Optional.empty(), Optional.of(PIN), "world", 0, 0, 0, "", "", -1, 0, 0);
            case CREATE_PARTY_PIN ->
                new Action(type, ACTOR, Optional.empty(), Optional.of(PIN), "world", 1, 64, 3, "集合", "crimson_red", -1, 0, 0);
            case DELETE_PARTY_PIN ->
                new Action(type, ACTOR, Optional.empty(), Optional.of(PIN), "", 0, 0, 0, "", "", -1, 0, 0);
            case PARTY_INVITE, PARTY_KICK, PARTY_TRANSFER_LEADER ->
                new Action(type, ACTOR, Optional.of(TARGET), Optional.empty(), "", 0, 0, 0, "", "", -1, 0, 0);
            case NAV_START ->
                new Action(type, ACTOR, Optional.empty(), Optional.empty(), "world", 10, 64, -5, "", "", -1, 0, 0);
            case SET_VISIBILITY ->
                new Action(type, ACTOR, Optional.empty(), Optional.empty(), "", 0, 0, 0, "", "", 2, 0, 0);
            case CONFIRM_DEATH ->
                new Action(type, ACTOR, Optional.empty(), Optional.empty(), "world", 1, 2, 3, "", "", -1, 0, 0);
            case REQUEST_TILES ->
                new Action(type, ACTOR, Optional.empty(), Optional.empty(), "world", 0, 0, 0, "", "", -1, 5, -9);
            default ->
                new Action(type, ACTOR, Optional.empty(), Optional.empty(), "", 0, 0, 0, "", "", -1, 0, 0);
        };
    }

    @Test
    void roundTripEveryActionType() {
        for (ActionType type : ActionType.values()) {
            Action action = base(type);
            assertEquals(action, MapActionCodec.decode(MapActionCodec.encode(action)), type.name());
        }
        assertEquals(16, ActionType.values().length);
    }

    @Test
    void optionalTargetUuidSlotsRoundTrip() {
        // P2-10 regression: PARTY_ACCEPT inviter filter, NAV_START target and
        // CONFIRM_DEATH deathId are optional target-UUID slot carriers.
        Action accept = new Action(ActionType.PARTY_ACCEPT, ACTOR, Optional.of(TARGET), Optional.empty(),
                "", 0, 0, 0, "", "", -1, 0, 0);
        assertEquals(accept, MapActionCodec.decode(MapActionCodec.encode(accept)));
        assertEquals(Optional.of(TARGET), accept.inviterFilter());
        assertFalse(ActionType.PARTY_ACCEPT.requiresTargetUuid());
        assertTrue(ActionType.PARTY_ACCEPT.allowsTargetUuid());

        Action nav = new Action(ActionType.NAV_START, ACTOR, Optional.of(TARGET), Optional.empty(),
                "world", 10, 64, -5, "", "", -1, 0, 0);
        assertEquals(nav, MapActionCodec.decode(MapActionCodec.encode(nav)));
        assertEquals(Optional.of(TARGET), nav.navTargetUuid());
        assertTrue(ActionType.NAV_START.allowsTargetUuid());
        assertFalse(ActionType.NAV_START.requiresTargetUuid());

        UUID deathId = UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");
        Action confirm = new Action(ActionType.CONFIRM_DEATH, ACTOR, Optional.of(deathId), Optional.empty(),
                "world", 1, 2, 3, "", "", -1, 0, 0);
        assertEquals(confirm, MapActionCodec.decode(MapActionCodec.encode(confirm)));
        assertEquals(Optional.of(deathId), confirm.deathId());
        assertTrue(ActionType.CONFIRM_DEATH.allowsTargetUuid());
        assertFalse(ActionType.CONFIRM_DEATH.requiresTargetUuid());

        // Absent optional carriers remain valid for all three types.
        for (ActionType t : new ActionType[] { ActionType.PARTY_ACCEPT, ActionType.NAV_START,
                ActionType.CONFIRM_DEATH }) {
            Action bare = new Action(t, ACTOR, Optional.empty(), Optional.empty(),
                    t == ActionType.PARTY_ACCEPT ? "" : "world", 0, 0, 0, "", "", -1, 0, 0);
            assertEquals(bare, MapActionCodec.decode(MapActionCodec.encode(bare)), t.name());
        }

        // Disallowed slots stay rejected.
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.PARTY_LEAVE, ACTOR,
                Optional.of(TARGET), Optional.empty(), "", 0, 0, 0, "", "", -1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.PARTY_ACCEPT, ACTOR,
                Optional.empty(), Optional.of(PIN), "", 0, 0, 0, "", "", -1, 0, 0));
        assertFalse(ActionType.PARTY_LEAVE.allowsTargetUuid());
        assertTrue(ActionType.PARTY_INVITE.requiresTargetUuid());
        assertTrue(ActionType.PARTY_INVITE.allowsTargetUuid());
        assertTrue(ActionType.CREATE_PERSONAL_PIN.allowsPinId());
        assertFalse(ActionType.PARTY_ACCEPT.allowsPinId());
    }

    @Test
    void pinValidation() {
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.CREATE_PERSONAL_PIN, ACTOR,
                Optional.empty(), Optional.of(PIN), "world", 0, 0, 0, "ok", "unknown_dye", -1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.CREATE_PERSONAL_PIN, ACTOR,
                Optional.empty(), Optional.of(PIN), "world", 0, 0, 0, "x".repeat(33), "forest_green", -1, 0, 0));
        // exactly 32 chars is valid
        new Action(ActionType.CREATE_PERSONAL_PIN, ACTOR, Optional.empty(), Optional.of(PIN), "world", 0, 0, 0,
                "x".repeat(32), "forest_green", -1, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.CREATE_PERSONAL_PIN, ACTOR,
                Optional.empty(), Optional.empty(), "world", 0, 0, 0, "ok", "forest_green", -1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.PARTY_LEAVE, ACTOR,
                Optional.empty(), Optional.of(PIN), "", 0, 0, 0, "", "", -1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.PARTY_INVITE, ACTOR,
                Optional.empty(), Optional.empty(), "", 0, 0, 0, "", "", -1, 0, 0));
        // non-pin dye, when present, must still be a valid preset
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.PARTY_LEAVE, ACTOR,
                Optional.empty(), Optional.empty(), "", 0, 0, 0, "", "neon", -1, 0, 0));
    }

    @Test
    void visibilityOrdinalValidation() {
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.SET_VISIBILITY, ACTOR,
                Optional.empty(), Optional.empty(), "", 0, 0, 0, "", "", -1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.SET_VISIBILITY, ACTOR,
                Optional.empty(), Optional.empty(), "", 0, 0, 0, "", "", 4, 0, 0));
        for (int i = 0; i <= 3; i++) {
            final int ord = i;
            Action a = new Action(ActionType.SET_VISIBILITY, ACTOR, Optional.empty(), Optional.empty(), "",
                    0, 0, 0, "", "", ord, 0, 0);
            assertEquals(a, MapActionCodec.decode(MapActionCodec.encode(a)));
        }
    }

    @Test
    void finiteValidation() {
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.NAV_START, ACTOR,
                Optional.empty(), Optional.empty(), "w", Double.POSITIVE_INFINITY, 0, 0, "", "", -1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Action(ActionType.NAV_START, ACTOR,
                Optional.empty(), Optional.empty(), "w", 0, Double.NaN, 0, "", "", -1, 0, 0));
    }

    @Test
    void strictDecodeRejections() {
        byte[] good = MapActionCodec.encode(base(ActionType.PARTY_LEAVE));
        byte[] badMagic = good.clone();
        badMagic[0] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> MapActionCodec.decode(badMagic));
        byte[] badVersion = good.clone();
        badVersion[4] = 0;
        assertThrows(IllegalArgumentException.class, () -> MapActionCodec.decode(badVersion));
        byte[] badCode = good.clone();
        badCode[5] = 99;
        assertThrows(IllegalArgumentException.class, () -> MapActionCodec.decode(badCode));
        byte[] badFlags = good.clone();
        badFlags[4 + 1 + 1 + 16] = (byte) 0xFF;
        assertThrows(IllegalArgumentException.class, () -> MapActionCodec.decode(badFlags));
        assertThrows(IllegalArgumentException.class,
                () -> MapActionCodec.decode(Arrays.copyOf(good, good.length + 1)));
        assertThrows(IllegalArgumentException.class,
                () -> MapActionCodec.decode(Arrays.copyOf(good, good.length - 2)));
        byte[] oversize = Arrays.copyOf(good, MapProtocolConstants.MAX_FMW1_BYTES + 1);
        assertThrows(IllegalArgumentException.class, () -> MapActionCodec.decode(oversize));
    }

    @Test
    void invalidUtf8WorldRejected() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeInt(MapProtocolConstants.MAGIC_FMW1);
        dos.writeByte(1);
        dos.writeByte(ActionType.PARTY_LEAVE.code());
        dos.writeLong(ACTOR.getMostSignificantBits());
        dos.writeLong(ACTOR.getLeastSignificantBits());
        dos.writeByte(0);
        dos.writeInt(1);
        dos.writeByte(0xC3); // lone lead byte: invalid UTF-8 sequence
        dos.writeDouble(0);
        dos.writeDouble(0);
        dos.writeDouble(0);
        dos.writeInt(0);
        dos.writeInt(0);
        dos.writeInt(-1);
        dos.writeInt(0);
        dos.writeInt(0);
        dos.flush();
        assertThrows(IllegalArgumentException.class, () -> MapActionCodec.decode(baos.toByteArray()));
    }
}
