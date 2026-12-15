package dev.fugu.companion.client.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.protocol.MapStateCodec;
import dev.fugu.map.core.protocol.MapTileCodec;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MapClientStateTest {
    private static final UUID SELF = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private static MapStateCodec.ActorEntry actor(UUID uuid, double x, double z) {
        return new MapStateCodec.ActorEntry(uuid, x, 64.0, z, 0f, 0f, 0);
    }

    private static MapStateCodec.PinEntry pin(String id, String name) {
        return pin(UUID.fromString(id), name);
    }

    private static MapStateCodec.PinEntry pin(UUID pinId, String name) {
        return new MapStateCodec.PinEntry(pinId, "world", 10.0, 64.0, 20.0, name, "forest_green", 100L);
    }

    private static MapStateCodec.DeathEntry death(String id, String state, long diedAtMs) {
        return new MapStateCodec.DeathEntry(
                UUID.fromString(id), "world", 1.0, 64.0, 2.0, state, diedAtMs, 1, 0, 0);
    }

    private static MapStateCodec.Frame frame(
            MapStateCodec.StateOp op, long gen, int page, int totalPages, byte[] payload) {
        return new MapStateCodec.Frame(op, gen, page, totalPages, payload);
    }

    private static MapStateCodec.Frame pinsFrame(
            long gen, int page, int totalPages, List<MapStateCodec.PinEntry> pins) {
        return frame(MapStateCodec.StateOp.PINS_PAGE, gen, page, totalPages, MapStateCodec.pinsPagePayload(pins));
    }

    @Test
    void singletonStartsEmpty() {
        assertSame(MapClientState.get(), MapClientState.get());
        MapClientState state = new MapClientState();
        assertTrue(state.actors().isEmpty());
        assertTrue(state.pins().isEmpty());
        assertTrue(state.deaths().isEmpty());
        assertTrue(state.events().isEmpty());
        assertTrue(state.party().isEmpty());
        assertTrue(state.navigation().isEmpty());
        assertTrue(state.firstActiveItemDeath().isEmpty());
        assertEquals("", state.toastMessage());
        assertEquals("ピン #1", state.nextQuickPinName());
        assertNotNull(state.tileCache());
        assertEquals(0, state.tileCache().size());
        assertEquals(-1L, state.lastStateGen(MapStateCodec.StateOp.PINS_PAGE));
    }

    @Test
    void actorDeltaReplacesSnapshotAndStaleGenerationIsIgnored() {
        MapClientState state = new MapClientState();
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.ACTOR_DELTA, 5L, 0, 0,
                MapStateCodec.actorDeltaPayload(List.of(actor(SELF, 1, 1), actor(OTHER, 2, 2))))));
        assertEquals(2, state.actors().size());
        assertEquals(5L, state.lastStateGen(MapStateCodec.StateOp.ACTOR_DELTA));

        // Stale generation (< last committed) is ignored entirely.
        assertFalse(state.applyStateFrame(frame(
                MapStateCodec.StateOp.ACTOR_DELTA, 4L, 0, 0,
                MapStateCodec.actorDeltaPayload(List.of(actor(SELF, 9, 9))))));
        assertEquals(2, state.actors().size());
        assertEquals(1.0, state.actors().get(0).x(), 1e-9);

        // Equal generation is not stale (spec ignores only stateGen < lastGen) and
        // ACTOR_DELTA carries the full projected snapshot, so it replaces wholesale.
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.ACTOR_DELTA, 5L, 0, 0,
                MapStateCodec.actorDeltaPayload(List.of(actor(OTHER, 3, 3))))));
        assertEquals(1, state.actors().size());
        assertEquals(OTHER, state.actors().get(0).uuid());

        // A later generation with an empty snapshot clears actors.
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.ACTOR_DELTA, 6L, 0, 0,
                MapStateCodec.actorDeltaPayload(List.of()))));
        assertTrue(state.actors().isEmpty());
    }

    @Test
    void generationsAreTrackedPerOp() {
        MapClientState state = new MapClientState();
        state.applyStateFrame(frame(
                MapStateCodec.StateOp.ACTOR_DELTA, 10L, 0, 0,
                MapStateCodec.actorDeltaPayload(List.of(actor(SELF, 1, 1)))));
        // A low generation on a different op is fine: gens are per-op.
        UUID partyId = UUID.randomUUID();
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.PARTY_SYNC, 1L, 0, 0,
                MapStateCodec.partySyncPayload(new MapStateCodec.PartyEntry(partyId, SELF, List.of(SELF), 1L)))));
        assertTrue(state.party().isPresent());
        assertEquals(10L, state.lastStateGen(MapStateCodec.StateOp.ACTOR_DELTA));
        assertEquals(1L, state.lastStateGen(MapStateCodec.StateOp.PARTY_SYNC));
    }

    @Test
    void pagedPinsReplaceCleanlyWhenCompleteAndUpdateSafelyWhileIncomplete() {
        MapClientState state = new MapClientState();
        MapStateCodec.PinEntry p1 = pin("00000000-0000-0000-0000-000000000011", "ピン #1");
        MapStateCodec.PinEntry p2 = pin("00000000-0000-0000-0000-000000000012", "二番目");
        assertTrue(state.applyStateFrame(pinsFrame(1L, 0, 1, List.of(p1, p2))));
        assertEquals(List.of(p1, p2), state.pins());
        assertEquals(1L, state.lastStateGen(MapStateCodec.StateOp.PINS_PAGE));

        MapStateCodec.PinEntry p3 = pin("00000000-0000-0000-0000-000000000013", "三番目");
        MapStateCodec.PinEntry p4 = pin("00000000-0000-0000-0000-000000000014", "四番目");
        // Page 0 of a 2-page sync: safe partial upsert, old pins still visible.
        assertTrue(state.applyStateFrame(pinsFrame(2L, 0, 2, List.of(p3))));
        assertEquals(List.of(p1, p2, p3), state.pins());
        assertEquals(1L, state.lastStateGen(MapStateCodec.StateOp.PINS_PAGE),
                "generation commits only when the paged sync completes");

        // Page 1 completes the sync: clean wholesale replacement in page order.
        assertTrue(state.applyStateFrame(pinsFrame(3L, 1, 2, List.of(p4))));
        assertEquals(List.of(p3, p4), state.pins());
        assertEquals(3L, state.lastStateGen(MapStateCodec.StateOp.PINS_PAGE));

        // Stale paged frame (gen below committed) is ignored.
        assertFalse(state.applyStateFrame(pinsFrame(2L, 0, 1, List.of(p1))));
        assertEquals(List.of(p3, p4), state.pins());

        // Empty single-frame sync (totalPages == 0) clears the list.
        assertTrue(state.applyStateFrame(pinsFrame(4L, 0, 0, List.of())));
        assertTrue(state.pins().isEmpty());
        assertEquals(4L, state.lastStateGen(MapStateCodec.StateOp.PINS_PAGE));
    }

    @Test
    void pagedPinsTolerateOutOfOrderPagesAndSupersedingSyncs() {
        MapClientState state = new MapClientState();
        MapStateCodec.PinEntry a = pin("00000000-0000-0000-0000-000000000021", "A");
        MapStateCodec.PinEntry b = pin("00000000-0000-0000-0000-000000000022", "B");
        // Page 1 arrives before page 0 (server gens increase per page, so 11 then 10).
        assertTrue(state.applyStateFrame(pinsFrame(11L, 1, 2, List.of(b))));
        assertTrue(state.applyStateFrame(pinsFrame(10L, 0, 2, List.of(a))));
        assertEquals(List.of(a, b), state.pins(), "completion replaces in page order");
        assertEquals(11L, state.lastStateGen(MapStateCodec.StateOp.PINS_PAGE));

        // A newer sync supersedes an incomplete staging area cleanly.
        MapStateCodec.PinEntry c = pin("00000000-0000-0000-0000-000000000023", "C");
        MapStateCodec.PinEntry d = pin("00000000-0000-0000-0000-000000000024", "D");
        MapStateCodec.PinEntry e = pin("00000000-0000-0000-0000-000000000025", "E");
        assertTrue(state.applyStateFrame(pinsFrame(20L, 0, 2, List.of(c))));
        assertTrue(state.applyStateFrame(pinsFrame(25L, 0, 2, List.of(d))));
        assertTrue(state.applyStateFrame(pinsFrame(26L, 1, 2, List.of(e))));
        assertEquals(List.of(d, e), state.pins());
    }

    @Test
    void deathsAreSortedActiveFirstNewestThenRecoveredLostEmptyLast() {
        MapClientState state = new MapClientState();
        MapStateCodec.DeathEntry droppedOld = death("00000000-0000-0000-0000-000000000031", "DROPPED_ON_GROUND", 100L);
        MapStateCodec.DeathEntry escrowNew = death("00000000-0000-0000-0000-000000000032", "ESCROW_HELD", 300L);
        MapStateCodec.DeathEntry recovered = death("00000000-0000-0000-0000-000000000033", "RECOVERED", 900L);
        MapStateCodec.DeathEntry lost = death("00000000-0000-0000-0000-000000000034", "LOST", 800L);
        MapStateCodec.DeathEntry emptyNewest = death("00000000-0000-0000-0000-000000000035", "EMPTY_DEATH", 9999L);
        MapStateCodec.DeathEntry droppedNew = death("00000000-0000-0000-0000-000000000036", "DROPPED_ON_GROUND", 400L);

        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.DEATHS_PAGE, 1L, 0, 0,
                MapStateCodec.deathsPagePayload(
                        List.of(emptyNewest, lost, droppedOld, recovered, escrowNew, droppedNew)))));

        assertEquals(
                List.of(droppedNew, escrowNew, droppedOld, recovered, lost, emptyNewest),
                state.deaths(),
                "active item deaths first (newest), then recovered/lost, EMPTY_DEATH always last");
        assertEquals(Optional.of(droppedNew), state.firstActiveItemDeath());
        assertEquals(0, MapClientState.deathTier("DROPPED_ON_GROUND"));
        assertEquals(0, MapClientState.deathTier("ESCROW_HELD"));
        assertEquals(1, MapClientState.deathTier("RECOVERED"));
        assertEquals(1, MapClientState.deathTier("LOST"));
        assertEquals(2, MapClientState.deathTier("EMPTY_DEATH"));
        assertTrue(MapClientState.isActiveItemDeath(escrowNew));
        assertFalse(MapClientState.isActiveItemDeath(emptyNewest));
    }

    @Test
    void eventsPartyAndNavSyncApplyAndClear() {
        MapClientState state = new MapClientState();
        MapStateCodec.EventEntry event =
                new MapStateCodec.EventEntry("ev1", "RAID", "イベント", "world", 1, 64, 2, 10, 0L, 1000L);
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.EVENTS_SYNC, 1L, 0, 0, MapStateCodec.eventsPayload(List.of(event)))));
        assertEquals(List.of(event), state.events());
        // Stale events sync ignored.
        assertFalse(state.applyStateFrame(frame(
                MapStateCodec.StateOp.EVENTS_SYNC, 0L, 0, 0, MapStateCodec.eventsPayload(List.of()))));
        assertEquals(1, state.events().size());

        UUID partyId = UUID.randomUUID();
        MapStateCodec.PartyEntry party =
                new MapStateCodec.PartyEntry(partyId, SELF, List.of(SELF, OTHER), 42L);
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.PARTY_SYNC, 2L, 0, 0, MapStateCodec.partySyncPayload(party))));
        assertEquals(Optional.of(party), state.party());
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.PARTY_SYNC, 3L, 0, 0, MapStateCodec.partySyncPayload(null))));
        assertTrue(state.party().isEmpty());

        MapStateCodec.NavEntry nav = new MapStateCodec.NavEntry("PIN", "world", 30.0, 64.0, 40.0, true);
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.NAV_STATE, 4L, 0, 0, MapStateCodec.navStatePayload(nav))));
        assertEquals(Optional.of(nav), state.navigation());
        // Inactive nav entry clears navigation().
        MapStateCodec.NavEntry inactive = new MapStateCodec.NavEntry("PIN", "world", 30.0, 64.0, 40.0, false);
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.NAV_STATE, 5L, 0, 0, MapStateCodec.navStatePayload(inactive))));
        assertTrue(state.navigation().isEmpty());
        // Absent nav entry also clears (already empty) and still commits the generation.
        assertTrue(state.applyStateFrame(frame(
                MapStateCodec.StateOp.NAV_STATE, 6L, 0, 0, MapStateCodec.navStatePayload(null))));
        assertEquals(6L, state.lastStateGen(MapStateCodec.StateOp.NAV_STATE));
    }

    @Test
    void navigationComputationHandlesArrivalBearingAndOtherDimension() {
        MapStateCodec.NavEntry east = new MapStateCodec.NavEntry("PIN", "world", 10.0, 64.0, 0.0, true);

        // Facing south (yaw 0, +Z): a target due east (+X) is 10m away at relative bearing -90.
        MapClientState.NavGuidance eastGuidance =
                MapClientState.NavGuidance.computeNavigation(east, "world", 0.0, 0.0, 0f);
        assertTrue(eastGuidance.active());
        assertEquals("PIN", eastGuidance.kind());
        assertEquals("world", eastGuidance.worldName());
        assertEquals(10.0, eastGuidance.targetX(), 1e-9);
        assertTrue(eastGuidance.sameDimension());
        assertEquals(10.0, eastGuidance.horizontalDistance(), 1e-9);
        assertEquals(-90.0, eastGuidance.bearingDegrees(), 1e-6);
        assertFalse(eastGuidance.arrived());

        // Target due south while facing south: straight ahead.
        MapStateCodec.NavEntry south = new MapStateCodec.NavEntry("PIN", "world", 0.0, 64.0, 10.0, true);
        MapClientState.NavGuidance southGuidance =
                MapClientState.NavGuidance.computeNavigation(south, "world", 0.0, 0.0, 0f);
        assertEquals(0.0, southGuidance.bearingDegrees(), 1e-6);

        // Target due north while facing south: behind (180).
        MapStateCodec.NavEntry north = new MapStateCodec.NavEntry("PIN", "world", 0.0, 64.0, -10.0, true);
        assertEquals(
                180.0,
                MapClientState.NavGuidance.computeNavigation(north, "world", 0.0, 0.0, 0f).bearingDegrees(),
                1e-6);

        // Arrival threshold is 6.0m horizontal, inclusive.
        assertTrue(MapClientState.NavGuidance.computeNavigation(east, "world", 4.0, 0.0, 0f).arrived());
        assertFalse(MapClientState.NavGuidance.computeNavigation(east, "world", 3.99, 0.0, 0f).arrived());
        MapStateCodec.NavEntry exactly6 = new MapStateCodec.NavEntry("PIN", "world", 6.0, 64.0, 0.0, true);
        assertTrue(MapClientState.NavGuidance.computeNavigation(exactly6, "world", 0.0, 0.0, 0f).arrived());

        // Other dimension: distance/bearing are NaN and never arrived.
        MapClientState.NavGuidance otherDim =
                MapClientState.NavGuidance.computeNavigation(east, "world_nether", 9.0, 0.0, 0f);
        assertTrue(otherDim.active());
        assertFalse(otherDim.sameDimension());
        assertTrue(Double.isNaN(otherDim.horizontalDistance()));
        assertTrue(Double.isNaN(otherDim.bearingDegrees()));
        assertFalse(otherDim.arrived());

        // Empty / null player world is never the same dimension (and must not throw).
        assertFalse(MapClientState.NavGuidance.computeNavigation(east, "", 0.0, 0.0, 0f).sameDimension());
        assertFalse(MapClientState.NavGuidance.computeNavigation(east, null, 0.0, 0.0, 0f).sameDimension());

        // Inactive / absent nav yields inactive guidance.
        MapStateCodec.NavEntry inactiveNav = new MapStateCodec.NavEntry("PIN", "world", 1, 64, 1, false);
        assertFalse(MapClientState.NavGuidance.computeNavigation(inactiveNav, "world", 0, 0, 0f).active());
        assertFalse(MapClientState.NavGuidance.computeNavigation(null, "world", 0, 0, 0f).active());
        assertFalse(MapClientState.NavGuidance.inactive().active());

        // Instance helper on the record recomputes from its own target.
        assertTrue(eastGuidance.computeNavigation("world", 5.0, 0.0, 0f).arrived());
    }

    @Test
    void stateInstanceNavigationUsesCurrentNavTarget() {
        MapClientState state = new MapClientState();
        assertFalse(state.computeNavigation("world", 0.0, 0.0, 0f).active());

        MapStateCodec.NavEntry nav = new MapStateCodec.NavEntry("DEATH", "world", 0.0, 64.0, 5.0, true);
        state.applyStateFrame(frame(
                MapStateCodec.StateOp.NAV_STATE, 1L, 0, 0, MapStateCodec.navStatePayload(nav)));
        MapClientState.NavGuidance guidance = state.computeNavigation("world", 0.0, 0.0, 0f);
        assertTrue(guidance.active());
        assertEquals("DEATH", guidance.kind());
        assertEquals(5.0, guidance.horizontalDistance(), 1e-9);
        assertTrue(guidance.arrived());
        assertEquals(
                guidance,
                MapClientState.computeNavigation(nav, "world", 0.0, 0.0, 0f));
    }

    @Test
    void tileFramesDelegateToTileCache() {
        MapClientState state = new MapClientState();
        MapTileCodec.ChunkTile tile =
                new MapTileCodec.ChunkTile(
                        3, 4, 1L, new int[] {0xFF3A7D44}, new byte[256], new byte[256], new int[0], new byte[0],
                        new byte[0]);
        assertTrue(state.applyTileFrame(new MapTileCodec.Frame(9L, List.of(tile))));
        assertEquals(1, state.tileCache().size());
        assertNotNull(state.tileCache().get(3, 4));
        assertEquals(9L, state.tileCache().worldGen());

        // Older world generation is rejected by the cache.
        assertFalse(state.applyTileFrame(new MapTileCodec.Frame(8L, List.of(tile))));
    }

    @Test
    void nextQuickPinNameAvoidsCollisions() {
        MapClientState state = new MapClientState();
        assertEquals("ピン #1", state.nextQuickPinName());

        state.applyStateFrame(pinsFrame(1L, 0, 1, List.of(
                pin("00000000-0000-0000-0000-000000000041", "ピン #1"),
                pin("00000000-0000-0000-0000-000000000042", "ピン #2"),
                pin("00000000-0000-0000-0000-000000000043", "別のピン"))));
        assertEquals("ピン #3", state.nextQuickPinName());

        // Gaps are reused (smallest unused positive N).
        state.applyStateFrame(pinsFrame(2L, 0, 1, List.of(
                pin("00000000-0000-0000-0000-000000000044", "ピン #1"),
                pin("00000000-0000-0000-0000-000000000045", "ピン #3"))));
        assertEquals("ピン #2", state.nextQuickPinName());
    }

    @Test
    void toastExpiresByTtlAndBlankClears() {
        MapClientState state = new MapClientState();
        state.pushToast("ピンを作成しました", 1_000L, 10_000L);
        assertEquals("ピンを作成しました", state.toastMessage(10_999L));
        assertEquals("", state.toastMessage(11_000L), "toast expires at now+ttl");
        assertTrue(state.findToast().isEmpty());

        state.pushToast("いま表示", 5_000L);
        assertEquals("いま表示", state.toastMessage());
        assertEquals(Optional.of("いま表示"), state.findToast());

        state.pushToast("  ", 5_000L);
        assertEquals("", state.toastMessage());
        state.pushToast(null, 5_000L);
        assertEquals("", state.toastMessage());

        state.pushToast("デフォルトTTL");
        assertEquals("デフォルトTTL", state.toastMessage());
        state.clearToast();
        assertEquals("", state.toastMessage());
    }

    @Test
    void rawFrameBytesRoundTripThroughHelpers() {
        MapClientState state = new MapClientState();
        byte[] raw = MapStateCodec.encode(frame(
                MapStateCodec.StateOp.ACTOR_DELTA, 1L, 0, 0,
                MapStateCodec.actorDeltaPayload(List.of(actor(SELF, 7, 8)))));
        assertTrue(state.applyStateFrameBytes(raw));
        assertEquals(1, state.actors().size());
        assertEquals(7.0, state.actors().get(0).x(), 1e-9);
    }

    @Test
    void resetClearsEverythingIncludingGenerationsAndTiles() {
        MapClientState state = new MapClientState();
        state.applyStateFrame(pinsFrame(10L, 0, 1,
                List.of(pin("00000000-0000-0000-0000-000000000046", "ピン #1"))));
        state.applyStateFrame(frame(
                MapStateCodec.StateOp.NAV_STATE, 10L, 0, 0,
                MapStateCodec.navStatePayload(new MapStateCodec.NavEntry("PIN", "world", 1, 64, 1, true))));
        MapTileCodec.ChunkTile tile =
                new MapTileCodec.ChunkTile(
                        0, 0, 1L, new int[] {0xFF000000}, new byte[256], new byte[256], new int[0], new byte[0],
                        new byte[0]);
        state.applyTileFrame(new MapTileCodec.Frame(1L, List.of(tile)));
        state.pushToast("消える", 5_000L);
        long revisionBefore = state.revision();

        state.reset();
        assertTrue(state.revision() > revisionBefore, "revision stays monotonic across reset");
        assertTrue(state.pins().isEmpty());
        assertTrue(state.navigation().isEmpty());
        assertTrue(state.actors().isEmpty());
        assertTrue(state.events().isEmpty());
        assertTrue(state.deaths().isEmpty());
        assertEquals("", state.toastMessage());
        assertEquals(0, state.tileCache().size());
        assertEquals(-1L, state.lastStateGen(MapStateCodec.StateOp.PINS_PAGE));
        assertNull(state.tileCache().get(0, 0));

        // Generation 0 is accepted again after reset.
        assertTrue(state.applyStateFrame(pinsFrame(0L, 0, 1,
                List.of(pin("00000000-0000-0000-0000-000000000046", "ピン #1")))));
        assertEquals(1, state.pins().size());
    }
}
