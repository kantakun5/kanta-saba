package dev.fugu.map.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.party.PartyService;
import dev.fugu.map.FuguMapPlugin;
import dev.fugu.map.core.protocol.MapActionCodec;
import dev.fugu.map.core.protocol.MapStateCodec;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import dev.fugu.map.visibility.PlayerVisibilityTracker;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MapCompanionBridgeTest {

    private record Sent(UUID uuid, String channel, byte[] payload) {
    }

    private static final class FakeSink implements MapCompanionBridge.MessageSink {
        final List<Sent> sent = new ArrayList<>();
        final java.util.Set<UUID> online = new java.util.HashSet<>();
        boolean usePermission = true;
        boolean coordsPermission = true;

        @Override
        public void send(UUID playerUuid, String channel, byte[] payload) {
            sent.add(new Sent(playerUuid, channel, payload));
        }

        @Override
        public boolean canReceive(UUID playerUuid) {
            return online.contains(playerUuid);
        }

        @Override
        public boolean hasUsePermission(UUID playerUuid) {
            return usePermission;
        }

        @Override
        public boolean hasCoordsVisibilityPermission(UUID playerUuid) {
            return coordsPermission;
        }

        @Override
        public Collection<UUID> onlinePlayers() {
            return List.copyOf(online);
        }
    }

    private static final class FakeVisibility implements MapCompanionBridge.VisibilityPort {
        List<MapCompanionBridge.ProjectedActor> snapshot = new ArrayList<>();
        final List<MapCompanionBridge.BridgeNav> navigations = new ArrayList<>();
        final List<UUID> stopped = new ArrayList<>();
        final List<String> visibilitySets = new ArrayList<>();
        Optional<MapCompanionBridge.BridgeNav> current = Optional.empty();
        String currentWorld = "world";
        boolean canNavigate = true;
        final java.util.Map<UUID, String> worlds = new java.util.HashMap<>();

        @Override
        public List<MapCompanionBridge.ProjectedActor> snapshotVisiblePlayersFor(UUID viewerUuid) {
            return snapshot;
        }

        @Override
        public void startNavigation(UUID viewerUuid, MapCompanionBridge.BridgeNav target) {
            navigations.add(target);
        }

        @Override
        public void stopNavigation(UUID viewerUuid) {
            stopped.add(viewerUuid);
        }

        @Override
        public Optional<MapCompanionBridge.BridgeNav> currentNavigation(UUID viewerUuid) {
            return current;
        }

        @Override
        public void setVisibility(UUID playerUuid, int ordinal) {
            visibilitySets.add(playerUuid + ":" + ordinal);
        }

        @Override
        public String currentWorldName(UUID playerUuid) {
            return worlds.getOrDefault(playerUuid, currentWorld);
        }

        @Override
        public boolean canNavigateTo(UUID viewerUuid, UUID targetUuid) {
            return canNavigate;
        }
    }

    private static final class FakePins implements MapCompanionBridge.PinPort {
        int createCount;
        String lastWorld;
        String lastName;
        String lastDye;
        List<MapCompanionBridge.BridgePin> personal = new ArrayList<>();
        MapCompanionBridge.OpResult nextResult = MapCompanionBridge.OpResult.ok("ok", UUID.randomUUID());

        @Override
        public MapCompanionBridge.OpResult createPersonalPin(UUID owner, String world, double x, double y, double z,
                String name, String icon, String dyeColorId, long nowMs) {
            createCount++;
            lastWorld = world;
            lastName = name;
            lastDye = dyeColorId;
            return nextResult;
        }

        @Override
        public MapCompanionBridge.OpResult updatePersonalPin(UUID owner, UUID pinId, String name, String icon,
                String dyeColorId, long nowMs) {
            return nextResult;
        }

        @Override
        public MapCompanionBridge.OpResult deletePersonalPin(UUID owner, UUID pinId) {
            return nextResult;
        }

        @Override
        public List<MapCompanionBridge.BridgePin> listPersonalPins(UUID owner) {
            return personal;
        }

        @Override
        public MapCompanionBridge.OpResult placePartyPin(UUID actor, String world, double x, double y, double z,
                String label, String dyeColorId, long nowMs) {
            return nextResult;
        }

        @Override
        public MapCompanionBridge.OpResult removePartyPin(UUID actor, UUID pinId) {
            return nextResult;
        }
    }

    private static final class FakeParty implements MapCompanionBridge.PartyPort {
        Optional<MapCompanionBridge.PartyView> party = Optional.empty();
        int inviteCount;
        UUID lastInvited;

        @Override
        public Optional<MapCompanionBridge.PartyView> findPartyByMember(UUID playerUuid) {
            return party;
        }

        @Override
        public PartyService.PartyActionResult invite(UUID inviter, UUID target, long nowMs) {
            inviteCount++;
            lastInvited = target;
            return PartyService.PartyActionResult.ok("ok");
        }

        @Override
        public PartyService.PartyActionResult accept(UUID target, Optional<UUID> inviterFilter, long nowMs) {
            return PartyService.PartyActionResult.ok("ok");
        }

        @Override
        public PartyService.PartyActionResult leave(UUID member) {
            return PartyService.PartyActionResult.ok("ok");
        }

        @Override
        public PartyService.PartyActionResult kick(UUID leader, UUID target) {
            return PartyService.PartyActionResult.ok("ok");
        }

        @Override
        public PartyService.PartyActionResult transferLeader(UUID leader, UUID newLeader) {
            return PartyService.PartyActionResult.ok("ok");
        }

        @Override
        public PartyService.PartyActionResult disband(UUID leader) {
            return PartyService.PartyActionResult.ok("ok");
        }
    }

    private static final class FakeDeaths implements MapCompanionBridge.DeathPort {
        final List<UUID> confirmed = new ArrayList<>();
        List<MapCompanionBridge.BridgeDeath> deaths = new ArrayList<>();

        @Override
        public boolean markManuallyRecovered(UUID playerUuid, UUID deathId) {
            confirmed.add(deathId);
            return true;
        }

        @Override
        public List<MapCompanionBridge.BridgeDeath> listDeaths(UUID playerUuid) {
            return deaths;
        }
    }

    private final FakeSink sink = new FakeSink();
    private final FakeVisibility visibility = new FakeVisibility();
    private final FakePins pins = new FakePins();
    private final FakeParty party = new FakeParty();
    private final FakeDeaths deaths = new FakeDeaths();
    private final byte[] tilePayload = "FMT1-FAKE-TILE".getBytes(StandardCharsets.UTF_8);

    private MapCompanionBridge bridge;
    private UUID alice;
    private UUID bob;

    @BeforeEach
    void setUp() {
        alice = UUID.randomUUID();
        bob = UUID.randomUUID();
        sink.online.add(alice);
        sink.online.add(bob);
        bridge = new MapCompanionBridge(null, sink, () -> null, visibility, pins, party, deaths,
                (world, chunkX, chunkZ) -> Optional.of(tilePayload),
                now -> List.of(
                        new MapCompanionBridge.BridgeEvent("ev-visible", "FISHING", "Visible", "world",
                                1, 2, 3, 4, 0, 10_000, true),
                        new MapCompanionBridge.BridgeEvent("ev-hidden", "FISHING", "Hidden", "world",
                                9, 9, 9, 4, 0, 10_000, false)));
    }

    private static MapCompanionBridge.ProjectedActor actor(UUID uuid, double x, double y, double z,
            MapVisibilityEngine.ProjectedActorView view) {
        return new MapCompanionBridge.ProjectedActor(uuid, "P-" + uuid.toString().substring(0, 4),
                "world", x, y, z, 10f, 0f, 10f, 0, view);
    }

    private byte[] actionBytes(MapActionCodec.ActionType type, UUID actorUuid, Optional<UUID> target,
            Optional<UUID> pin, String world, double x, double y, double z, String name, String dye,
            int visibilityOrdinal, int chunkX, int chunkZ) {
        return MapActionCodec.encode(new MapActionCodec.Action(type, actorUuid, target, pin,
                world, x, y, z, name, dye, visibilityOrdinal, chunkX, chunkZ));
    }

    @Test
    void actorDeltaSendsOnlyProjectedVisibleActors() {
        visibility.snapshot = List.of(
                actor(bob, 1, 64, 2, MapVisibilityEngine.ProjectedActorView.fullDetail()),
                actor(UUID.randomUUID(), 5, 64, 6, MapVisibilityEngine.ProjectedActorView.approximateCircle()),
                actor(UUID.randomUUID(), 7, 64, 8, MapVisibilityEngine.ProjectedActorView.hidden()),
                actor(UUID.randomUUID(), 9, 64, 10, MapVisibilityEngine.ProjectedActorView.restrictedBadgeOnly()),
                actor(UUID.randomUUID(), 11, Double.NaN, 12, MapVisibilityEngine.ProjectedActorView.fullDetail()));
        assertTrue(bridge.sendActorDelta(alice, 1_000L));
        assertEquals(1, sink.sent.size());
        MapStateCodec.Frame frame = MapStateCodec.decode(sink.sent.get(0).payload());
        assertEquals(MapStateCodec.StateOp.ACTOR_DELTA, frame.op());
        List<MapStateCodec.ActorEntry> entries = MapStateCodec.parseActorDeltaPayload(frame.payload());
        assertEquals(2, entries.size(), "hidden/restricted/NaN actors contribute zero bytes");
        assertEquals(bob, entries.get(0).uuid());
    }

    @Test
    void actorDeltaThrottlesTo5HzAndSendsOnlyOnChangePlus1HzKeepalive() {
        visibility.snapshot = List.of(actor(bob, 1, 64, 2, MapVisibilityEngine.ProjectedActorView.fullDetail()));
        assertTrue(bridge.sendActorDelta(alice, 1_000L));
        assertFalse(bridge.sendActorDelta(alice, 1_100L), "5Hz throttle");
        assertFalse(bridge.sendActorDelta(alice, 1_300L), "unchanged state suppressed");
        visibility.snapshot = List.of(actor(bob, 2, 64, 2, MapVisibilityEngine.ProjectedActorView.fullDetail()));
        assertTrue(bridge.sendActorDelta(alice, 1_300L), "changed state sent at >=200ms");
        assertFalse(bridge.sendActorDelta(alice, 1_500L), "unchanged again");
        assertTrue(bridge.sendActorDelta(alice, 2_300L), "1Hz keepalive even when unchanged");
    }

    @Test
    void createPersonalPinDelegatesAfterRevalidation() {
        byte[] raw = actionBytes(MapActionCodec.ActionType.CREATE_PERSONAL_PIN, alice,
                Optional.empty(), Optional.of(UUID.randomUUID()), "world", 1, 2, 3, "Home", "crimson_red", -1, 0, 0);
        MapCompanionBridge.ActionResult result = bridge.handleAction(alice, raw, 5_000L);
        assertTrue(result.accepted(), result.code());
        assertEquals(1, pins.createCount);
        assertEquals("world", pins.lastWorld);
        assertEquals("Home", pins.lastName);
        assertEquals("crimson_red", pins.lastDye);
    }

    @Test
    void spoofedActorUuidIsRejectedWithoutDelegation() {
        byte[] raw = actionBytes(MapActionCodec.ActionType.CREATE_PERSONAL_PIN, bob,
                Optional.empty(), Optional.of(UUID.randomUUID()), "world", 1, 2, 3, "Fake", "forest_green", -1, 0, 0);
        MapCompanionBridge.ActionResult result = bridge.handleAction(alice, raw, 5_000L);
        assertFalse(result.accepted());
        assertEquals("actor_mismatch", result.code());
        assertEquals(0, pins.createCount);
    }

    @Test
    void tamperedDyeColorIsRejected() {
        MapActionCodec.Action action = new MapActionCodec.Action(MapActionCodec.ActionType.CREATE_PERSONAL_PIN,
                alice, Optional.empty(), Optional.of(UUID.randomUUID()), "world", 1, 2, 3, "Home", "forest_green", -1, 0, 0);
        String tampered = new String(MapActionCodec.encode(action), StandardCharsets.ISO_8859_1)
                .replace("forest_green", "neon_pink123");
        MapCompanionBridge.ActionResult result = bridge.handleAction(
                alice, tampered.getBytes(StandardCharsets.ISO_8859_1), 5_000L);
        assertFalse(result.accepted(), "unknown dye must be rejected");
        assertEquals(0, pins.createCount);
    }

    @Test
    void tileRequestsAreRateLimitedToTenPerSecond() {
        for (int i = 0; i < 10; i++) {
            byte[] raw = actionBytes(MapActionCodec.ActionType.REQUEST_TILES, alice, Optional.empty(),
                    Optional.empty(), "world", 0, 0, 0, "", "", -1, 3, 4);
            assertTrue(bridge.handleAction(alice, raw, 10_000L + i).accepted(), "tile request " + i);
        }
        assertEquals(10, sink.sent.stream()
                .filter(s -> s.channel().equals(MapCompanionBridge.CHANNEL_TILE_S2C)).count());
        byte[] eleventh = actionBytes(MapActionCodec.ActionType.REQUEST_TILES, alice, Optional.empty(),
                Optional.empty(), "world", 0, 0, 0, "", "", -1, 3, 4);
        MapCompanionBridge.ActionResult limited = bridge.handleAction(alice, eleventh, 10_010L);
        assertFalse(limited.accepted());
        assertEquals("tile_rate_limited", limited.code());
        assertTrue(bridge.handleAction(alice, eleventh, 12_000L).accepted(), "window slides after 1s");
    }

    @Test
    void visibilityPartyNavigationAndDeathActionsDelegate() {
        byte[] vis = actionBytes(MapActionCodec.ActionType.SET_VISIBILITY, alice, Optional.empty(),
                Optional.empty(), "", 0, 0, 0, "", "", 2, 0, 0);
        assertTrue(bridge.handleAction(alice, vis, 1_000L).accepted());
        assertEquals(List.of(alice + ":2"), visibility.visibilitySets);

        byte[] invite = actionBytes(MapActionCodec.ActionType.PARTY_INVITE, alice, Optional.of(bob),
                Optional.empty(), "", 0, 0, 0, "", "", -1, 0, 0);
        assertTrue(bridge.handleAction(alice, invite, 1_000L).accepted());
        assertEquals(1, party.inviteCount);
        assertEquals(bob, party.lastInvited);

        byte[] nav = actionBytes(MapActionCodec.ActionType.NAV_START, alice, Optional.of(bob),
                Optional.empty(), "world", 5, 64, 6, "Bob", "", -1, 0, 0);
        assertTrue(bridge.handleAction(alice, nav, 1_000L).accepted());
        assertEquals(1, visibility.navigations.size());
        assertEquals("player", visibility.navigations.get(0).kind());
        assertTrue(visibility.navigations.get(0).sameDimension());

        UUID deathId = UUID.randomUUID();
        byte[] confirm = actionBytes(MapActionCodec.ActionType.CONFIRM_DEATH, alice, Optional.of(deathId),
                Optional.empty(), "world", 0, 0, 0, "", "", -1, 0, 0);
        assertTrue(bridge.handleAction(alice, confirm, 1_000L).accepted());
        assertEquals(List.of(deathId), deaths.confirmed);
    }

    @Test
    void pinsPagePaginatesAndEventsFilterHiddenLocations() {
        for (int i = 0; i < 20; i++) {
            pins.personal.add(new MapCompanionBridge.BridgePin(UUID.randomUUID(), "world",
                    i, 64, i, "Pin " + i, "forest_green", 1_000L + i));
        }
        bridge.sendPinsPage(alice);
        List<Sent> pinFrames = sink.sent.stream()
                .filter(s -> MapStateCodec.decode(s.payload()).op() == MapStateCodec.StateOp.PINS_PAGE).toList();
        assertEquals(2, pinFrames.size());
        MapStateCodec.Frame first = MapStateCodec.decode(pinFrames.get(0).payload());
        MapStateCodec.Frame second = MapStateCodec.decode(pinFrames.get(1).payload());
        assertEquals(0, first.page());
        assertEquals(2, first.totalPages());
        assertEquals(16, MapStateCodec.parsePinsPagePayload(first.payload()).size());
        assertEquals(4, MapStateCodec.parsePinsPagePayload(second.payload()).size());

        sink.sent.clear();
        bridge.sendEventsSync(alice, 1_000L);
        assertEquals(1, sink.sent.size());
        List<MapStateCodec.EventEntry> events = MapStateCodec.parseEventsPayload(
                MapStateCodec.decode(sink.sent.get(0).payload()).payload());
        assertEquals(1, events.size());
        assertEquals("ev-visible", events.get(0).eventId());
    }

    @Test
    void partySyncSendsOnlyOnChange() {
        party.party = Optional.of(new MapCompanionBridge.PartyView(
                UUID.randomUUID(), alice, List.of(alice, bob), 100L));
        assertTrue(bridge.sendPartySync(alice));
        assertFalse(bridge.sendPartySync(alice));
        party.party = Optional.empty();
        assertTrue(bridge.sendPartySync(alice), "party disappearance must sync once");
        assertFalse(bridge.sendPartySync(alice));
    }

    @Test
    void approximateActorWithNaNYIsSentZeroedWithApproximateFlag() {
        UUID approx = UUID.randomUUID();
        visibility.snapshot = List.of(actor(approx, 5, Double.NaN, 6,
                MapVisibilityEngine.ProjectedActorView.approximateCircle()));
        assertTrue(bridge.sendActorDelta(alice, 1_000L));
        MapStateCodec.Frame frame = MapStateCodec.decode(sink.sent.get(0).payload());
        List<MapStateCodec.ActorEntry> entries = MapStateCodec.parseActorDeltaPayload(frame.payload());
        assertEquals(1, entries.size());
        MapStateCodec.ActorEntry entry = entries.get(0);
        assertEquals(approx, entry.uuid());
        assertEquals(0.0d, entry.y());
        assertEquals(0f, entry.yaw());
        assertEquals(0f, entry.pitch());
        assertTrue((entry.flags() & MapStateCodec.ACTOR_FLAG_APPROXIMATE) != 0,
                "APPROXIMATE flag must be set: " + entry.flags());
        assertEquals(5.0d, entry.x());
        assertEquals(6.0d, entry.z());
    }

    @Test
    void broadcastTilePayloadOnlyReachesSameMappedWorldPlayers() {
        visibility.worlds.put(alice, "world");
        visibility.worlds.put(bob, "world_nether");
        bridge.broadcastTilePayload("world", tilePayload);
        assertEquals(1, sink.sent.size());
        assertEquals(alice, sink.sent.get(0).uuid());
        sink.sent.clear();
        bridge.broadcastTilePayload("fugu_raid", tilePayload);
        assertTrue(sink.sent.isEmpty(), "restricted world tiles must never broadcast");
    }

    @Test
    void tileRequestForRestrictedWorldIsRejected() {
        byte[] raw = actionBytes(MapActionCodec.ActionType.REQUEST_TILES, alice, Optional.empty(),
                Optional.empty(), "fugu_raid", 0, 0, 0, "", "", -1, 3, 4);
        MapCompanionBridge.ActionResult result = bridge.handleAction(alice, raw, 10_000L);
        assertFalse(result.accepted());
        assertEquals("unmapped_world", result.code());
        assertTrue(sink.sent.isEmpty());
    }

    @Test
    void navStartToNonNavigablePlayerIsRejected() {
        visibility.canNavigate = false;
        byte[] raw = actionBytes(MapActionCodec.ActionType.NAV_START, alice, Optional.of(bob),
                Optional.empty(), "world", 5, 64, 6, "Bob", "", -1, 0, 0);
        MapCompanionBridge.ActionResult result = bridge.handleAction(alice, raw, 1_000L);
        assertFalse(result.accepted());
        assertEquals("navigation_not_allowed", result.code());
        assertTrue(visibility.navigations.isEmpty());
    }

    @Test
    void missingUsePermissionIsRejectedWithoutDelegation() {
        sink.usePermission = false;
        byte[] raw = actionBytes(MapActionCodec.ActionType.CREATE_PERSONAL_PIN, alice,
                Optional.empty(), Optional.of(UUID.randomUUID()), "world", 1, 2, 3, "Home", "forest_green", -1, 0, 0);
        MapCompanionBridge.ActionResult result = bridge.handleAction(alice, raw, 5_000L);
        assertFalse(result.accepted());
        assertEquals("missing_permission", result.code());
        assertEquals(0, pins.createCount);
    }

    private static PlayerVisibilityTracker.ProjectedPlayerState projectedState(
            UUID uuid, int trackerFlags, MapVisibilityEngine.ProjectedActorView view) {
        return new PlayerVisibilityTracker.ProjectedPlayerState(uuid, "P", "world",
                0, 64, 0, 0f, 0f, 0f, trackerFlags, view);
    }

    @Test
    void companionFlagsNeverLeakTrackerInvisibleOrSpectatorBits() {
        UUID self = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        // Invisible self: tracker bit 1 must NOT become ACTOR_FLAG_APPROXIMATE (also bit 1).
        assertEquals(MapStateCodec.ACTOR_FLAG_SELF, FuguMapPlugin.toCompanionActorFlags(self,
                projectedState(self, PlayerVisibilityTracker.FLAG_INVISIBLE,
                        MapVisibilityEngine.ProjectedActorView.fullDetail())));
        // Spectator self: tracker bit 2 must NOT become ACTOR_FLAG_IN_PARTY (also bit 2).
        assertEquals(MapStateCodec.ACTOR_FLAG_SELF, FuguMapPlugin.toCompanionActorFlags(self,
                projectedState(self, PlayerVisibilityTracker.FLAG_SPECTATOR,
                        MapVisibilityEngine.ProjectedActorView.fullDetail())));
        // Plain self.
        assertEquals(MapStateCodec.ACTOR_FLAG_SELF, FuguMapPlugin.toCompanionActorFlags(self,
                projectedState(self, 0, MapVisibilityEngine.ProjectedActorView.fullDetail())));
        // Party member (other viewer).
        assertEquals(MapStateCodec.ACTOR_FLAG_IN_PARTY, FuguMapPlugin.toCompanionActorFlags(self,
                projectedState(other, PlayerVisibilityTracker.FLAG_SAME_PARTY,
                        MapVisibilityEngine.ProjectedActorView.fullDetail())));
        // Approximate other.
        assertEquals(MapStateCodec.ACTOR_FLAG_APPROXIMATE, FuguMapPlugin.toCompanionActorFlags(self,
                projectedState(other, 0, MapVisibilityEngine.ProjectedActorView.approximateCircle())));
        // Public other: no bits.
        assertEquals(0, FuguMapPlugin.toCompanionActorFlags(self,
                projectedState(other, 0, MapVisibilityEngine.ProjectedActorView.fullDetail())));
        // Invisible party member: only IN_PARTY, no leaked invisibility bit.
        assertEquals(MapStateCodec.ACTOR_FLAG_IN_PARTY, FuguMapPlugin.toCompanionActorFlags(self,
                projectedState(other,
                        PlayerVisibilityTracker.FLAG_SAME_PARTY | PlayerVisibilityTracker.FLAG_INVISIBLE,
                        MapVisibilityEngine.ProjectedActorView.fullDetail())));
    }

    @Test
    void bridgeMasksNonCompanionFlagBitsOnTheWire() {
        UUID rawBits = UUID.randomUUID();
        UUID companionBits = UUID.randomUUID();
        visibility.snapshot = List.of(
                new MapCompanionBridge.ProjectedActor(rawBits, "Raw", "world", 1, 64, 2,
                        0f, 0f, 0f, MapStateCodec.ACTOR_FLAG_APPROXIMATE | 0b11000,
                        MapVisibilityEngine.ProjectedActorView.fullDetail()),
                new MapCompanionBridge.ProjectedActor(companionBits, "Comp", "world", 3, 64, 4,
                        0f, 0f, 0f, MapStateCodec.ACTOR_FLAG_SELF | MapStateCodec.ACTOR_FLAG_IN_PARTY,
                        MapVisibilityEngine.ProjectedActorView.fullDetail()));
        assertTrue(bridge.sendActorDelta(alice, 1_000L));
        List<MapStateCodec.ActorEntry> entries = MapStateCodec.parseActorDeltaPayload(
                MapStateCodec.decode(sink.sent.get(0).payload()).payload());
        assertEquals(2, entries.size());
        assertEquals(0, entries.get(0).flags(),
                "non-SELF/IN_PARTY bits (incl. a stray APPROXIMATE on a full-detail actor) must be masked out");
        assertEquals(MapStateCodec.ACTOR_FLAG_SELF | MapStateCodec.ACTOR_FLAG_IN_PARTY, entries.get(1).flags());
    }

    @Test
    void coordsVisibilityPermissionConstantAndGate() {
        assertEquals("fugu.coords.visibility", FuguMapPlugin.COORDS_VISIBILITY_PERMISSION);
        sink.coordsPermission = false;
        byte[] raw = actionBytes(MapActionCodec.ActionType.SET_VISIBILITY, alice, Optional.empty(),
                Optional.empty(), "", 0, 0, 0, "", "", 2, 0, 0);
        MapCompanionBridge.ActionResult result = bridge.handleAction(alice, raw, 1_000L);
        assertFalse(result.accepted());
        assertEquals("missing_visibility_permission", result.code());
        assertTrue(visibility.visibilitySets.isEmpty());
    }

    @Test
    void partyPinCreateAndDeleteResyncAllOnlinePartyMembers() {
        UUID partyId = UUID.randomUUID();
        party.party = Optional.of(new MapCompanionBridge.PartyView(partyId, alice, List.of(alice, bob), 100L));
        byte[] create = actionBytes(MapActionCodec.ActionType.CREATE_PARTY_PIN, alice, Optional.empty(),
                Optional.of(UUID.randomUUID()), "world", 1, 64, 2, "Spot", "forest_green", -1, 0, 0);
        assertTrue(bridge.handleAction(alice, create, 1_000L).accepted());
        long pinsToAlice = sink.sent.stream().filter(s -> s.uuid().equals(alice)
                && MapStateCodec.decode(s.payload()).op() == MapStateCodec.StateOp.PINS_PAGE).count();
        long pinsToBob = sink.sent.stream().filter(s -> s.uuid().equals(bob)
                && MapStateCodec.decode(s.payload()).op() == MapStateCodec.StateOp.PINS_PAGE).count();
        assertEquals(1, pinsToAlice);
        assertEquals(1, pinsToBob, "party pin create must resync every online member, not only the actor");

        sink.sent.clear();
        byte[] delete = actionBytes(MapActionCodec.ActionType.DELETE_PARTY_PIN, alice, Optional.empty(),
                Optional.of(UUID.randomUUID()), "", 0, 0, 0, "", "", -1, 0, 0);
        assertTrue(bridge.handleAction(alice, delete, 1_100L).accepted());
        long deletePinsToBob = sink.sent.stream().filter(s -> s.uuid().equals(bob)
                && MapStateCodec.decode(s.payload()).op() == MapStateCodec.StateOp.PINS_PAGE).count();
        assertEquals(1, deletePinsToBob, "party pin delete must resync every online member");
    }

    @Test
    void partyActionResyncsPartySyncToOtherMembers() {
        UUID partyId = UUID.randomUUID();
        party.party = Optional.of(new MapCompanionBridge.PartyView(partyId, alice, List.of(alice, bob), 100L));
        byte[] accept = actionBytes(MapActionCodec.ActionType.PARTY_ACCEPT, alice, Optional.empty(),
                Optional.empty(), "", 0, 0, 0, "", "", -1, 0, 0);
        assertTrue(bridge.handleAction(alice, accept, 1_000L).accepted());
        long syncToBob = sink.sent.stream().filter(s -> s.uuid().equals(bob)
                && MapStateCodec.decode(s.payload()).op() == MapStateCodec.StateOp.PARTY_SYNC).count();
        assertEquals(1, syncToBob, "party mutation must push PARTY_SYNC to other members immediately");
    }

    @Test
    void malformedActionBytesAreRejected() {
        assertEquals("malformed", bridge.handleAction(alice, new byte[] {1, 2, 3}, 1_000L).code());
        assertEquals(0, pins.createCount);
    }
}
