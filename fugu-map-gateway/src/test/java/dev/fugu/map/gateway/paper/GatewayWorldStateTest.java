package dev.fugu.map.gateway.paper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.core.visibility.ApproximateCoordinateObfuscator;
import dev.fugu.map.core.visibility.MapVisibilityEngine;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class GatewayWorldStateTest {
    private static final byte[] SALT = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final long NOW_MS = 1_765_584_000_000L; // deterministic epoch day

    @Test
    void fullVisibilityMatrixAndDailyHmacAndProjectedFma2() {
        UUID viewer = UUID.randomUUID();
        UUID partyMemberApprox = UUID.randomUUID();
        UUID partyMemberHidden = UUID.randomUUID();
        UUID partyMemberInvis = UUID.randomUUID();
        UUID otherPublic = UUID.randomUUID();
        UUID otherApprox = UUID.randomUUID();
        UUID otherParty = UUID.randomUUID();
        UUID otherHidden = UUID.randomUUID();
        UUID otherSpec = UUID.randomUUID();
        UUID restrictedSelf = UUID.randomUUID();
        UUID restrictedParty = UUID.randomUUID();

        GatewayWorldState.PartyEntry party = new GatewayWorldState.PartyEntry(
                UUID.randomUUID(), viewer,
                List.of(viewer, partyMemberApprox, partyMemberHidden, partyMemberInvis, restrictedParty),
                1000L);

        List<GatewayWorldState.AuthoritativeActor> actors = List.of(
                new GatewayWorldState.AuthoritativeActor(
                        viewer, "Viewer", "world", true, 10, 64, 20, 45f, 10f,
                        MapVisibilityEngine.VisibilitySetting.HIDDEN, false, false),
                new GatewayWorldState.AuthoritativeActor(
                        partyMemberApprox, "PartyApprox", "world", true, 110, 70, 220, 90f, 0f,
                        MapVisibilityEngine.VisibilitySetting.APPROXIMATE, false, false),
                new GatewayWorldState.AuthoritativeActor(
                        partyMemberHidden, "PartyHidden", "world", true, 300, 65, -400, 180f, -5f,
                        MapVisibilityEngine.VisibilitySetting.HIDDEN, false, false),
                new GatewayWorldState.AuthoritativeActor(
                        partyMemberInvis, "PartyInvis", "world", true, 50, 64, 50, 0f, 0f,
                        MapVisibilityEngine.VisibilitySetting.PUBLIC, true, false),
                new GatewayWorldState.AuthoritativeActor(
                        otherPublic, "OtherPub", "world", true, -50, 68, 75, 270f, 5f,
                        MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false),
                new GatewayWorldState.AuthoritativeActor(
                        otherApprox, "OtherApprox", "world", true, 432.7, 99.5, -817.2, 135f, 20f,
                        MapVisibilityEngine.VisibilitySetting.APPROXIMATE, false, false),
                new GatewayWorldState.AuthoritativeActor(
                        otherParty, "OtherParty", "world", true, 999, 64, 999, 0f, 0f,
                        MapVisibilityEngine.VisibilitySetting.PARTY, false, false),
                new GatewayWorldState.AuthoritativeActor(
                        otherHidden, "OtherHidden", "world", true, 888, 64, 888, 0f, 0f,
                        MapVisibilityEngine.VisibilitySetting.HIDDEN, false, false),
                new GatewayWorldState.AuthoritativeActor(
                        otherSpec, "OtherSpec", "world", true, 777, 64, 777, 0f, 0f,
                        MapVisibilityEngine.VisibilitySetting.PUBLIC, false, true),
                new GatewayWorldState.AuthoritativeActor(
                        restrictedParty, "RaidMate", "fugu_raid", false, 0, 0, 0, 0f, 0f,
                        MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false));

        GatewayWorldState state = new GatewayWorldState();
        state.applyFullSync(new FullSyncDecoder.FullSyncSnapshot(
                2, SALT, actors, List.of(party), List.of(), List.of(), Map.of("world:0:0", 3L)));

        Map<UUID, GatewayWorldState.ProjectedWebActor> byId = state.projectActorsForViewer(viewer, NOW_MS)
                .stream()
                .collect(Collectors.toMap(GatewayWorldState.ProjectedWebActor::playerUuid, Function.identity()));

        // SELF (even when HIDDEN)
        GatewayWorldState.ProjectedWebActor selfView = byId.get(viewer);
        assertNotNull(selfView);
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL, selfView.displayLevel());
        assertTrue(selfView.self());
        assertTrue(selfView.allowPov());
        assertEquals(10.0, selfView.x(), 1e-6);
        assertEquals(64.0, selfView.y(), 1e-6);

        // SAME_PARTY bypasses APPROXIMATE and HIDDEN
        GatewayWorldState.ProjectedWebActor pApprox = byId.get(partyMemberApprox);
        assertNotNull(pApprox);
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL, pApprox.displayLevel());
        assertTrue(pApprox.inParty());
        assertTrue(pApprox.allowPov());
        assertEquals(110.0, pApprox.x(), 1e-6);

        GatewayWorldState.ProjectedWebActor pHidden = byId.get(partyMemberHidden);
        assertNotNull(pHidden);
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL, pHidden.displayLevel());
        assertTrue(pHidden.inParty());
        assertTrue(pHidden.allowPov());

        // Invisible / Spectator excluded even for SAME_PARTY or OTHER
        assertFalse(byId.containsKey(partyMemberInvis));
        assertFalse(byId.containsKey(otherSpec));
        // PARTY and HIDDEN excluded for OTHER
        assertFalse(byId.containsKey(otherParty));
        assertFalse(byId.containsKey(otherHidden));

        // PUBLIC x OTHER -> FULL_DETAIL
        GatewayWorldState.ProjectedWebActor oPub = byId.get(otherPublic);
        assertNotNull(oPub);
        assertEquals(MapVisibilityEngine.DisplayLevel.FULL_DETAIL, oPub.displayLevel());
        assertTrue(oPub.allowPov());
        assertTrue(oPub.allow3dModel());

        // APPROXIMATE x OTHER -> daily HMAC 100m snap, y=0, no POV/3D
        GatewayWorldState.ProjectedWebActor oApprox = byId.get(otherApprox);
        assertNotNull(oApprox);
        assertEquals(MapVisibilityEngine.DisplayLevel.APPROXIMATE_CIRCLE, oApprox.displayLevel());
        assertTrue(oApprox.approximate());
        assertFalse(oApprox.allowPov());
        assertFalse(oApprox.allow3dModel());
        assertEquals(0.0, oApprox.y(), 1e-6);
        assertEquals(0f, oApprox.yaw(), 1e-6f);
        assertEquals(0, oApprox.heldItemShortId());
        ApproximateCoordinateObfuscator expectedObf = new ApproximateCoordinateObfuscator(SALT);
        var expectedPoint = expectedObf.snap(otherApprox, "world", Math.floorDiv(NOW_MS, 86_400_000L), 432.7, -817.2);
        assertEquals(expectedPoint.snappedX(), oApprox.x(), 1e-6);
        assertEquals(expectedPoint.snappedZ(), oApprox.z(), 1e-6);

        // Restricted world -> badge only, coords zeroed, allowPov=false
        GatewayWorldState.ProjectedWebActor rParty = byId.get(restrictedParty);
        assertNotNull(rParty);
        assertEquals(MapVisibilityEngine.DisplayLevel.RESTRICTED_BADGE_ONLY, rParty.displayLevel());
        assertFalse(rParty.mappedWorld());
        assertFalse(rParty.allowPov());
        assertEquals(0.0, rParty.x(), 1e-6);
        assertEquals(0.0, rParty.y(), 1e-6);
        assertEquals(0.0, rParty.z(), 1e-6);

        // Also verify SELF in restricted world gets RESTRICTED_BADGE_ONLY
        state.applyFma2Delta(new MapActorDeltaCodec.Frame(NOW_MS + 100, 0L, List.of(
                MapActorDeltaCodec.ActorDelta.of(restrictedSelf, 99f, 99f, 99f, 45f, 10f, 45f, 0, 0, 0f, 0))));
        List<GatewayWorldState.ProjectedWebActor> selfRestrictedList = state.projectActorsForViewer(restrictedSelf, NOW_MS);
        GatewayWorldState.ProjectedWebActor selfRestricted = selfRestrictedList.stream()
                .filter(a -> a.playerUuid().equals(restrictedSelf))
                .findFirst().orElseThrow();
        assertEquals(MapVisibilityEngine.DisplayLevel.RESTRICTED_BADGE_ONLY, selfRestricted.displayLevel());
        assertFalse(selfRestricted.allowPov());
        assertEquals(0.0, selfRestricted.x(), 1e-6);

        // Encoded FMA2 checks: worldFilter & output flags bits 8/9/10
        byte[] fma2Bytes = state.encodeProjectedFma2ForViewer(viewer, "world", NOW_MS);
        MapActorDeltaCodec.Frame decoded = MapActorDeltaCodec.decode(fma2Bytes);
        Map<UUID, MapActorDeltaCodec.ActorDelta> deltaByUuid = decoded.actors().stream()
                .collect(Collectors.toMap(MapActorDeltaCodec.ActorDelta::uuid, Function.identity()));
        assertFalse(deltaByUuid.containsKey(otherHidden));
        assertFalse(deltaByUuid.containsKey(partyMemberInvis));
        assertFalse(deltaByUuid.containsKey(restrictedParty)); // filtered out by world="world"
        assertTrue((deltaByUuid.get(viewer).flags() & GatewayWorldState.WEB_FLAG_SELF) != 0);
        assertTrue((deltaByUuid.get(partyMemberHidden).flags() & GatewayWorldState.WEB_FLAG_IN_PARTY) != 0);
        assertTrue((deltaByUuid.get(otherApprox).flags() & GatewayWorldState.WEB_FLAG_APPROXIMATE) != 0);
        assertEquals(0f, deltaByUuid.get(otherApprox).y(), 1e-6f);
        assertEquals(0, deltaByUuid.get(otherApprox).motionShortId());
        assertEquals(0, deltaByUuid.get(otherApprox).heldItemShortId());
    }

    @Test
    void fma2DeltaUpdatesVisibilityAndJukeboxFiltering() {
        UUID viewer = UUID.randomUUID();
        UUID backpackOwner = UUID.randomUUID();
        UUID placedOwner = UUID.randomUUID();

        GatewayWorldState state = new GatewayWorldState();
        state.applyFullSync(new FullSyncDecoder.FullSyncSnapshot(
                2,
                SALT,
                List.of(
                        new GatewayWorldState.AuthoritativeActor(
                                viewer, "Viewer", "world", true, 0, 64, 0, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false),
                        new GatewayWorldState.AuthoritativeActor(
                                backpackOwner, "BpOwner", "world", true, 10, 64, 10, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false)),
                List.of(),
                List.of(
                        new GatewayWorldState.JukeboxEntry("jb-bp", "BACKPACK", backpackOwner, "world", 10, 64, 10),
                        new GatewayWorldState.JukeboxEntry("jb-placed", "PLACED", placedOwner, "world", 20, 64, 20),
                        new GatewayWorldState.JukeboxEntry("jb-vanilla", "VANILLA_DISC", placedOwner, "world_nether", 5, 64, 5),
                        new GatewayWorldState.JukeboxEntry("jb-raid", "PLACED", placedOwner, "fugu_raid", 1, 64, 1)),
                List.of(),
                Map.of()));

        assertTrue(state.canViewerUsePov(viewer, backpackOwner));
        assertTrue(state.canViewerSeeMotion(viewer, backpackOwner));
        assertEquals(3, state.projectJukeboxForViewer(viewer).size()); // jb-raid excluded

        // Switch backpackOwner to APPROXIMATE via FMA2 bit0=1, bit4=1 (mappedWorld)
        state.applyFma2Delta(new MapActorDeltaCodec.Frame(NOW_MS, 0L, List.of(
                MapActorDeltaCodec.ActorDelta.of(backpackOwner, 15f, 64f, 15f, 0f, 0f, 0f,
                        1 | (1 << 4), 0, 0f, 0))));
        assertFalse(state.canViewerUsePov(viewer, backpackOwner));
        assertFalse(state.canViewerSeeMotion(viewer, backpackOwner));
        List<GatewayWorldState.JukeboxEntry> jbAfter = state.projectJukeboxForViewer(viewer);
        assertEquals(2, jbAfter.size());
        assertTrue(jbAfter.stream().noneMatch(j -> j.sessionId().equals("jb-bp")));
    }

    @Test
    void restrictedWorldTransitionNeverPromotesWorldAndFma2ExcludesRestricted() {
        UUID viewer = UUID.randomUUID();
        UUID mover = UUID.randomUUID();

        GatewayWorldState state = new GatewayWorldState();
        state.applyFullSync(new FullSyncDecoder.FullSyncSnapshot(
                2,
                SALT,
                List.of(
                        new GatewayWorldState.AuthoritativeActor(
                                viewer, "Viewer", "world", true, 0, 64, 0, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false),
                        new GatewayWorldState.AuthoritativeActor(
                                mover, "Mover", "fugu_raid", false, 0, 0, 0, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false)),
                List.of(),
                List.of(
                        new GatewayWorldState.JukeboxEntry("jb-raid", "PLACED", mover, "fugu_raid", 1, 64, 1)),
                List.of(),
                Map.of()));

        // Empty or null worldFilter must return an empty FMA2 frame (never mix worlds).
        assertEquals(0, MapActorDeltaCodec.decode(state.encodeProjectedFma2ForViewer(viewer, null, NOW_MS)).actors().size());
        assertEquals(0, MapActorDeltaCodec.decode(state.encodeProjectedFma2ForViewer(viewer, "  ", NOW_MS)).actors().size());

        // Restricted actor never included in FMA2.
        assertEquals(1, MapActorDeltaCodec.decode(state.encodeProjectedFma2ForViewer(viewer, "world", NOW_MS)).actors().size());
        assertEquals(0, MapActorDeltaCodec.decode(state.encodeProjectedFma2ForViewer(viewer, "fugu_raid", NOW_MS)).actors().size());

        // Mover transitions from restricted fugu_raid (mappedWorld=false) -> mappedWorld=true via FMA2.
        int flagsV2Mapped = GatewayWorldState.AUTH_META_V2 | 0x1000 | 0x05; // mappedWorld=1, pose=0x05
        state.applyFma2Delta(new MapActorDeltaCodec.Frame(NOW_MS + 100L, 0L, List.of(
                MapActorDeltaCodec.ActorDelta.of(mover, 25f, 70f, 35f, 90f, 0f, 90f, flagsV2Mapped, 0, 0f, 0))));

        // fugu_raid must NOT be promoted to mapped world (jukebox in fugu_raid stays hidden).
        assertTrue(state.projectJukeboxForViewer(viewer).isEmpty());
        GatewayWorldState.ProjectedWebActor moverProjected = state.projectActorsForViewer(viewer, NOW_MS + 100L)
                .stream().filter(a -> a.playerUuid().equals(mover)).findFirst().orElseThrow();
        assertEquals("world", moverProjected.worldName());
        assertTrue(moverProjected.mappedWorld());
        assertEquals(0x05, moverProjected.poseFlags());

        // Transition back to restricted world clears worldName and pose.
        int flagsV2Restricted = GatewayWorldState.AUTH_META_V2 | 0x07; // mappedWorld=0, pose=0x07 (must zero)
        state.applyFma2Delta(new MapActorDeltaCodec.Frame(NOW_MS + 200L, 0L, List.of(
                MapActorDeltaCodec.ActorDelta.of(mover, 99f, 99f, 99f, 45f, 10f, 45f, flagsV2Restricted, 12, 0.5f, 9))));
        GatewayWorldState.ProjectedWebActor restrictedAgain = state.projectActorsForViewer(viewer, NOW_MS + 200L)
                .stream().filter(a -> a.playerUuid().equals(mover)).findFirst().orElseThrow();
        assertFalse(restrictedAgain.mappedWorld());
        assertEquals("", restrictedAgain.worldName());
        assertEquals(0.0, restrictedAgain.x(), 1e-6);
        assertEquals(0, restrictedAgain.poseFlags());
        assertEquals(0, MapActorDeltaCodec.decode(state.encodeProjectedFma2ForViewer(viewer, "", NOW_MS + 200L)).actors().size());
    }

    @Test
    void v2MetadataPoseFlagsApproximateStrippingPartyLeaveAndKnownProfileMerge() {
        UUID viewer = UUID.randomUUID();
        UUID approxTarget = UUID.randomUUID();
        UUID fullTarget = UUID.randomUUID();
        UUID partyId = UUID.randomUUID();

        GatewayWorldState state = new GatewayWorldState();
        // Pre-register a skinUrl for fullTarget; applyFullSync must preserve it (never wipe with null).
        String existingSkin = "https://textures.minecraft.net/texture/" + "ab".repeat(32);
        state.registerKnownProfile(fullTarget, "OldName", existingSkin);

        state.applyFullSync(new FullSyncDecoder.FullSyncSnapshot(
                2,
                SALT,
                List.of(
                        new GatewayWorldState.AuthoritativeActor(
                                viewer, "Viewer", "world", true, 0, 64, 0, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false),
                        new GatewayWorldState.AuthoritativeActor(
                                approxTarget, "Approx", "world", true, 120, 64, -80, 90f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false),
                        new GatewayWorldState.AuthoritativeActor(
                                fullTarget, "FullUser", "world", true, 10, 64, 10, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PARTY, false, false)),
                List.of(new GatewayWorldState.PartyEntry(partyId, viewer, List.of(viewer, fullTarget), 1000L)),
                List.of(),
                List.of(),
                Map.of()));

        assertTrue(state.isKnownProfileUuid(viewer));
        assertTrue(state.isKnownProfileUuid(approxTarget));
        assertEquals(existingSkin, state.skinUrlFor(fullTarget).orElseThrow());

        // V2 delta: approxTarget switches to APPROXIMATE (vis=1 in bits 8..9) with pose=0x1F; fullTarget has pose=0x0B.
        int approxV2 = GatewayWorldState.AUTH_META_V2 | 0x1000 | (1 << 8) | 0x1F;
        int fullV2 = GatewayWorldState.AUTH_META_V2 | 0x1000 | (2 << 8) | 0x0B;
        state.applyFma2Delta(new MapActorDeltaCodec.Frame(NOW_MS + 50L, 0L, List.of(
                MapActorDeltaCodec.ActorDelta.of(approxTarget, 121f, 70f, -81f, 90f, 0f, 90f, approxV2, 5, 0.5f, 3),
                MapActorDeltaCodec.ActorDelta.of(fullTarget, 11f, 65f, 12f, 45f, 5f, 45f, fullV2, 7, 0.25f, 9))));

        byte[] fma2 = state.encodeProjectedFma2ForViewer(viewer, "world", NOW_MS + 50L);
        Map<UUID, MapActorDeltaCodec.ActorDelta> byId = MapActorDeltaCodec.decode(fma2).actors().stream()
                .collect(Collectors.toMap(MapActorDeltaCodec.ActorDelta::uuid, Function.identity()));
        assertEquals(GatewayWorldState.WEB_FLAG_APPROXIMATE, byId.get(approxTarget).flags());
        assertEquals(0x0B | GatewayWorldState.WEB_FLAG_IN_PARTY, byId.get(fullTarget).flags());

        // Re-FULL_SYNC after party leave -> PARTY target is hidden from viewer.
        state.applyFullSync(new FullSyncDecoder.FullSyncSnapshot(
                2,
                SALT,
                List.of(
                        new GatewayWorldState.AuthoritativeActor(
                                viewer, "Viewer", "world", true, 0, 64, 0, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false),
                        new GatewayWorldState.AuthoritativeActor(
                                fullTarget, "FullUser", "world", true, 10, 64, 10, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PARTY, false, false)),
                List.of(),
                List.of(),
                List.of(),
                Map.of()));
        assertTrue(state.projectActorsForViewer(viewer, NOW_MS + 100L).stream()
                .noneMatch(a -> a.playerUuid().equals(fullTarget)));

        // Jukebox upsert / remove / backpack lookup + removeActor.
        var bp = new GatewayWorldState.JukeboxEntry("jb-dyn", "BACKPACK", viewer, "world", 1, 64, 1);
        state.upsertJukeboxSession(bp);
        assertEquals(1, state.listBackpackJukeboxesByOwner(viewer).size());
        assertEquals(1, state.projectJukeboxForViewer(viewer).size());
        assertTrue(state.removeJukeboxSession("jb-dyn"));
        assertTrue(state.listBackpackJukeboxesByOwner(viewer).isEmpty());

        state.removeActor(viewer);
        assertTrue(state.projectActorsForViewer(viewer, NOW_MS + 100L).isEmpty());
    }

    @Test
    void liveFullSyncPreservesJukeboxMetadataWhenIncomingIsEmptyAndSyncsAddsRemovals() {
        UUID owner1 = UUID.randomUUID();
        UUID owner2 = UUID.randomUUID();
        GatewayWorldState state = new GatewayWorldState();

        // Initial state with enriched jukebox metadata (as populated by jukebox.snapshot / jukebox_sync)
        state.applyFullSync(new FullSyncDecoder.FullSyncSnapshot(
                2,
                SALT,
                List.of(
                        new GatewayWorldState.AuthoritativeActor(
                                owner1, "Owner1", "world", true, 0, 64, 0, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false),
                        new GatewayWorldState.AuthoritativeActor(
                                owner2, "Owner2", "world", true, 5, 64, 5, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false)),
                List.of(),
                List.of(
                        new GatewayWorldState.JukeboxEntry(
                                "jb-keep", "BACKPACK", owner1, "Owner1", "world", 10, 64, 10,
                                48.0, "Cool Song", "Fugu Band", "audiohash123", "coverhash456",
                                12_345L, 90_000L, true),
                        new GatewayWorldState.JukeboxEntry(
                                "jb-gone", "PLACED", owner2, "Owner2", "world", 20, 64, 20,
                                32.0, "Old Song", "Old Artist", "audioold", "coverold",
                                5_000L, 60_000L, false)),
                List.of(),
                Map.of()));

        // Live FULL_SYNC arrives with empty metadata for jb-keep (moved coordinates & owner/mode updated),
        // removes jb-gone, and adds jb-new.
        state.applyFullSync(new FullSyncDecoder.FullSyncSnapshot(
                2,
                SALT,
                List.of(
                        new GatewayWorldState.AuthoritativeActor(
                                owner1, "Owner1", "world_nether", true, 0, 64, 0, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false),
                        new GatewayWorldState.AuthoritativeActor(
                                owner2, "Owner2", "world", true, 5, 64, 5, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false)),
                List.of(),
                List.of(
                        new GatewayWorldState.JukeboxEntry(
                                "jb-keep", "PLACED", owner2, "world_nether", 99, 70, -44),
                        new GatewayWorldState.JukeboxEntry(
                                "jb-new", "VANILLA_DISC", owner1, "world", 1, 65, 2)),
                List.of(),
                Map.of()));

        Map<String, GatewayWorldState.JukeboxEntry> projected = state.projectJukeboxForViewer(owner1).stream()
                .collect(Collectors.toMap(GatewayWorldState.JukeboxEntry::sessionId, Function.identity()));

        assertFalse(projected.containsKey("jb-gone"));
        assertTrue(projected.containsKey("jb-new"));
        GatewayWorldState.JukeboxEntry kept = projected.get("jb-keep");
        assertNotNull(kept);
        // Coordinates, world, ownerUuid, mode come from incoming FULL_SYNC
        assertEquals("PLACED", kept.mode());
        assertEquals(owner2, kept.ownerUuid());
        assertEquals("world_nether", kept.worldName());
        assertEquals(99.0, kept.x(), 1e-6);
        assertEquals(70.0, kept.y(), 1e-6);
        assertEquals(-44.0, kept.z(), 1e-6);
        // Metadata & playback state preserved from previous session
        assertEquals("Owner1", kept.ownerName());
        assertEquals(48.0, kept.maxRange(), 1e-6);
        assertEquals("Cool Song", kept.trackTitle());
        assertEquals("Fugu Band", kept.artist());
        assertEquals("audiohash123", kept.audioHash());
        assertEquals("coverhash456", kept.coverHash());
        assertEquals(12_345L, kept.positionMs());
        assertEquals(90_000L, kept.durationMs());
        assertTrue(kept.paused());
    }

    @Test
    void emojiCatalogUnionChatHistoryRingAndOnlineSnapshots() {
        GatewayWorldState state = new GatewayWorldState();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        state.applyFullSync(new FullSyncDecoder.FullSyncSnapshot(
                2,
                SALT,
                List.of(
                        new GatewayWorldState.AuthoritativeActor(
                                bob, "Bob", "world", true, 0, 64, 0, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false),
                        new GatewayWorldState.AuthoritativeActor(
                                alice, "Alice", "world", true, 0, 64, 0, 0f, 0f,
                                MapVisibilityEngine.VisibilitySetting.PUBLIC, false, false)),
                List.of(),
                List.of(),
                List.of(),
                Map.of()));
        state.registerKnownProfile(UUID.randomUUID(), "OfflineCarol", null);

        assertEquals(List.of("Alice", "Bob"), state.snapshotOnlineActors().stream()
                .map(GatewayWorldState.AuthoritativeActor::name).sorted().toList());
        assertTrue(state.snapshotKnownActorNames().contains("OfflineCarol"));
        assertTrue(state.snapshotKnownActorNames().contains("Alice"));

        // Static allowlist via the legacy setter remains allowed after catalog replacement.
        state.setAllowedEmojiIds(List.of("111111111111111111"));
        assertTrue(state.isAllowedEmojiId("111111111111111111"));
        assertFalse(state.isAllowedEmojiId("222222222222222222"));
        state.setStaticAllowedEmojiIds(List.of("111111111111111111", "333333333333333333"));
        state.setEmojiCatalog("v1", List.of(
                new GatewayWorldState.EmojiMetaEntry("222222222222222222", "wave_hi", "wave_hi", false),
                new GatewayWorldState.EmojiMetaEntry("222222222222222222", "wave_hi", "wave_hi", true)));
        assertEquals("v1", state.emojiCatalogVersion());
        assertEquals(1, state.snapshotEmojiCatalog().size());
        assertTrue(state.isAllowedEmojiId("222222222222222222"));
        assertTrue(state.isAllowedEmojiId("333333333333333333"));
        state.setEmojiCatalog("v2", List.of(
                new GatewayWorldState.EmojiMetaEntry("444444444444444444", "poke", "", true)));
        assertEquals("poke", state.snapshotEmojiCatalog().get(0).alias());
        assertFalse(state.isAllowedEmojiId("222222222222222222"));
        assertTrue(state.isAllowedEmojiId("111111111111111111"));
        assertTrue(state.snapshotAllowedEmojiIds().contains("444444444444444444"));
        assertFalse(state.isAllowedEmojiId(null));
        assertFalse(state.isAllowedEmojiId("  "));

        for (int i = 0; i < 55; i++) {
            state.appendChatHistory(i % 2 == 0 ? "MC" : "DISCORD", "Sender" + i, "msg" + i, 1_000L + i);
        }
        List<GatewayWorldState.ChatHistoryEntry> history = state.snapshotChatHistory();
        assertEquals(50, history.size());
        assertEquals("msg5", history.get(0).message());
        assertEquals("msg54", history.get(49).message());
        assertEquals("MC", history.get(49).source());
    }

    @Test
    void emojiCatalogStateIsAtomicAndSetIfEmptyOnlyFillsUninitializedCatalog() {
        GatewayWorldState state = new GatewayWorldState();
        GatewayWorldState.EmojiCatalogState empty = state.snapshotEmojiCatalogState();
        assertEquals("", empty.version());
        assertTrue(empty.entries().isEmpty());
        assertTrue(empty.syncedIds().isEmpty());

        var first = new GatewayWorldState.EmojiMetaEntry("123456789012345678", "wave_hi", "wave_hi", false);
        assertTrue(state.setEmojiCatalogIfEmpty("v1", List.of(first)));
        GatewayWorldState.EmojiCatalogState applied = state.snapshotEmojiCatalogState();
        assertEquals("v1", applied.version());
        assertEquals(List.of(first), applied.entries());
        assertEquals(java.util.Set.of("123456789012345678"), applied.syncedIds());
        assertEquals(applied.entries(), state.snapshotEmojiCatalog());
        assertEquals(applied.version(), state.emojiCatalogVersion());
        assertTrue(state.isAllowedEmojiId("123456789012345678"));

        // A later IfEmpty call must not roll back the already-applied catalog.
        assertFalse(state.setEmojiCatalogIfEmpty("stale", List.of(
                new GatewayWorldState.EmojiMetaEntry("223456789012345678", "poke", "poke", true))));
        assertEquals("v1", state.emojiCatalogVersion());
        assertEquals(List.of(first), state.snapshotEmojiCatalog());
        assertFalse(state.isAllowedEmojiId("223456789012345678"));

        // A legitimate empty catalog (non-empty version) also blocks IfEmpty backfill.
        GatewayWorldState emptyCatalogState = new GatewayWorldState();
        emptyCatalogState.setEmojiCatalog("empty", List.of());
        assertFalse(emptyCatalogState.setEmojiCatalogIfEmpty("late", List.of(first)));
        assertEquals("empty", emptyCatalogState.emojiCatalogVersion());
        assertTrue(emptyCatalogState.snapshotEmojiCatalog().isEmpty());
    }
}
