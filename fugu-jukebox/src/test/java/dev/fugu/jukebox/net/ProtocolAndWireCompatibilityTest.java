package dev.fugu.jukebox.net;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.DefaultEqProfiles;
import dev.fugu.jukebox.core.model.PlayerEqState;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.net.ProtocolAuthRouter.RejectCode;
import dev.fugu.jukebox.net.ProtocolAuthRouter.RouteResult;
import dev.fugu.jukebox.store.LibraryStore;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Covers JB-30 (router GRAB_TRACK auth), JB-31 (Netty-thread pending & flood guard),
 * JB-32 (strict typed validation on ALL 15 C2S ops + dispatcher IllegalArgumentException catch),
 * JB-36 (production HTTPS enforcement), and Cross-Module Wire Compatibility with fugu-companion-fabric.
 */
class ProtocolAndWireCompatibilityTest {

    private static ProtocolAuthRouter.AuthOracle permissiveOracle() {
        return new ProtocolAuthRouter.AuthOracle() {
            @Override public boolean canControlInstance(UUID actorUuid, boolean isAdmin, UUID instanceId) { return true; }
            @Override public boolean canInteractBlock(UUID actorUuid, boolean isAdmin, String action, String worldName, int x, int y, int z) { return true; }
            @Override public boolean canViewCoverHash(UUID actorUuid, String coverHash) { return true; }
            @Override public boolean canGrabTrack(UUID actorUuid, boolean isAdmin, String sessionId, UUID targetOwnerUuid) { return true; }
        };
    }

    @Test
    void rejectsMalformedOrMissingArgsOnAll15OpsAndCatchesDispatcherIllegalArgument_JB32() {
        UUID actor = UUID.randomUUID();
        ProtocolAuthRouter router = new ProtocolAuthRouter(permissiveOracle(), (u, admin, env) -> {});
        long t = 10_000L;

        // 1. HELLO with non-string clientVersion
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("HELLO", Map.of("clientVersion", 123)), t++).rejectCode());
        // 2. INTERACT_JUKEBOX missing world / bad action
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("INTERACT_JUKEBOX", Map.of("action", "BAD", "world", "minecraft:overworld", "x", 0, "y", 64, "z", 0)), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("INTERACT_JUKEBOX", Map.of("action", "OPEN_UI", "x", 0, "y", 64, "z", 0)), t++).rejectCode());
        // 3. KEY_ACTION missing or unknown action
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("KEY_ACTION", Map.of()), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("KEY_ACTION", Map.of("action", "EXPLODE")), t++).rejectCode());
        // 4. INGEST_URL missing url / bad playlist type
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("INGEST_URL", Map.of()), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("INGEST_URL", Map.of("url", "https://youtu.be/abc", "playlist", "yes")), t++).rejectCode());
        // 5. PLAY_TRACK missing trackId
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("PLAY_TRACK", Map.of()), t++).rejectCode());
        // 6. PLAY_ALBUM missing albumId / negative startIndex
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("PLAY_ALBUM", Map.of()), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("PLAY_ALBUM", Map.of("albumId", "alb_1", "startIndex", -1)), t++).rejectCode());
        // 7. CONTROL missing action / SEEK without positionMs or seekMs
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("CONTROL", Map.of()), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("CONTROL", Map.of("action", "SEEK")), t++).rejectCode());
        // 8. ALBUM_MUTATE missing action / missing required fields
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("ALBUM_MUTATE", Map.of()), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("ALBUM_MUTATE", Map.of("action", "REORDER", "albumId", "alb_1")), t++).rejectCode());
        // 9. EQ_UPDATE missing action / bad bandIndex / missing bypass flag
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of()), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of("action", "EDIT_OWN_BAND", "bandIndex", 99)), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of("action", "SET_BYPASS")), t++).rejectCode());
        // 10. VOLUME_UPDATE missing ownVolume / negative seq
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("VOLUME_UPDATE", Map.of("seq", 1)), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("VOLUME_UPDATE", Map.of("seq", -1, "ownVolume", 0.5, "othersVolume", 0.5)), t++).rejectCode());
        // 11. HEADBANG_TOGGLE missing enabled
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("HEADBANG_TOGGLE", Map.of()), t++).rejectCode());
        // 12. COVER_REFETCH missing trackId
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("COVER_REFETCH", Map.of()), t++).rejectCode());
        // 13. GRAB_TRACK invalid ownerUuid / non-boolean playNow
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("GRAB_TRACK", Map.of("ownerUuid", "not-a-uuid")), t++).rejectCode());
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("GRAB_TRACK", Map.of("playNow", "true")), t++).rejectCode());
        // 14. REQUEST_LIBRARY negative page
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("REQUEST_LIBRARY", Map.of("page", -2)), t++).rejectCode());
        // 15. REQUEST_COVER_TOKEN invalid hash
        assertEquals(RejectCode.INVALID_ARGS, router.route(actor, false, JukeboxProtocol.encodeEnvelope("REQUEST_COVER_TOKEN", Map.of("hash", "short")), t++).rejectCode());

        // Dispatcher IllegalArgumentException MUST be caught and returned as RejectCode.INVALID_ARGS
        ProtocolAuthRouter throwingRouter = new ProtocolAuthRouter(permissiveOracle(), (u, admin, env) -> {
            throw new IllegalArgumentException("simulated_dispatch_validation_error");
        });
        RouteResult res = throwingRouter.route(actor, false, JukeboxProtocol.encodeEnvelope("PLAY_TRACK", Map.of("trackId", "trk_1")), 99_000L);
        assertFalse(res.accepted());
        assertEquals(RejectCode.INVALID_ARGS, res.rejectCode());
        assertEquals("simulated_dispatch_validation_error", res.detail());
    }

    @Test
    void routerDeniesRemoteGrabTrackViaAuthOracle_JB30() {
        UUID nearUser = UUID.randomUUID();
        UUID farUser = UUID.randomUUID();
        ProtocolAuthRouter.AuthOracle oracle = new ProtocolAuthRouter.AuthOracle() {
            @Override public boolean canControlInstance(UUID actorUuid, boolean isAdmin, UUID instanceId) { return true; }
            @Override public boolean canInteractBlock(UUID actorUuid, boolean isAdmin, String action, String worldName, int x, int y, int z) { return true; }
            @Override public boolean canViewCoverHash(UUID actorUuid, String coverHash) { return true; }
            @Override public boolean canGrabTrack(UUID actorUuid, boolean isAdmin, String sessionId, UUID targetOwnerUuid) {
                return nearUser.equals(actorUuid);
            }
        };
        ProtocolAuthRouter router = new ProtocolAuthRouter(oracle, (u, admin, env) -> {});
        byte[] grabFrame = JukeboxProtocol.encodeEnvelope("GRAB_TRACK", Map.of("sessionId", "ses_remote", "playNow", true));

        assertEquals(RejectCode.UNAUTHORIZED, router.route(farUser, false, grabFrame, 1000L).rejectCode());
        assertTrue(router.route(nearUser, false, grabFrame, 1000L).accepted());
    }

    @Test
    void inboundNettyGuardCapsPendingAt16AndRateLimitsFloods_JB31() {
        JukeboxChannelHandler.InboundNettyGuard guard = new JukeboxChannelHandler.InboundNettyGuard(16, 20.0, 5.0);
        UUID flooder = UUID.randomUUID();
        long now = 1_000L;
        for (int i = 0; i < 16; i++) {
            assertTrue(guard.tryAcquire(flooder, now), "acquire " + i);
        }
        assertEquals(16, guard.pendingCount(flooder));
        // 17th concurrent pending packet MUST be dropped before clone/runTask!
        assertFalse(guard.tryAcquire(flooder, now));
        // Releasing pending allows up to burst cap (20 total tokens), then token bucket blocks flood
        for (int i = 0; i < 16; i++) {
            guard.releasePending(flooder);
        }
        assertEquals(0, guard.pendingCount(flooder));
        for (int i = 0; i < 4; i++) {
            assertTrue(guard.tryAcquire(flooder, now));
            guard.releasePending(flooder);
        }
        assertFalse(guard.tryAcquire(flooder, now)); // 20 burst exhausted
        // After 1 second (5 tokens refilled), allowed again
        assertTrue(guard.tryAcquire(flooder, now + 1000L));
    }

    @Test
    void configEnforcesHttpsForProductionRemoteAndIsolatesLoopback_JB36(@TempDir Path tempDir) {
        Path media = tempDir.resolve("media");
        // Production + default allowInsecureRemoteHttp=false: plain http:// remote fails closed to ""!
        JukeboxConfig prodPlainHttp = new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe", "opus", 192, false,
                1800, 50, 2, 16, 3, 180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "http://media.example.com:8787", "http://127.0.0.1:8787",
                "prod-secret-0123456789", true, false, false,
                "deploy-prod", media, "127.0.0.1", 28765, "",
                900L, 600L, 48.0, true, 24.0, 32, 64, true
        );
        assertEquals("", prodPlainHttp.resolveMediaBaseUrlForClient(false, 0));
        assertEquals("http://127.0.0.1:8787", prodPlainHttp.resolveMediaBaseUrlForClient(true, 0));

        // Production + blank gatewayBaseUrl: MUST fail closed to "" (NEVER return 127.0.0.1 to remote!)
        JukeboxConfig prodBlank = new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe", "opus", 192, false,
                1800, 50, 2, 16, 3, 180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "", "http://127.0.0.1:8787",
                "prod-secret-0123456789", true, false, false,
                "deploy-prod", media, "127.0.0.1", 28765, "",
                900L, 600L, 48.0, true, 24.0, 32, 64, true
        );
        assertEquals("", prodBlank.resolveMediaBaseUrlForClient(false, 0));
        assertEquals("http://127.0.0.1:8787", prodBlank.resolveMediaBaseUrlForClient(true, 0));

        // Production + valid https:// remote origin: succeeds for remote, loopback still gets loopback
        JukeboxConfig prodHttps = new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe", "opus", 192, false,
                1800, 50, 2, 16, 3, 180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com/", "http://127.0.0.1:8787",
                "prod-secret-0123456789", true, false, false,
                "deploy-prod", media, "127.0.0.1", 28765, "",
                900L, 600L, 48.0, true, 24.0, 32, 64, true
        );
        assertEquals("https://media.example.com", prodHttps.resolveMediaBaseUrlForClient(false, 0));
        assertEquals("http://127.0.0.1:8787", prodHttps.resolveMediaBaseUrlForClient(true, 0));

        // Legacy transition flag allowInsecureRemoteHttp=true allows non-loopback http://, still refuses 127.0.0.1 for remote
        JukeboxConfig prodLegacyHttp = new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe", "opus", 192, false,
                1800, 50, 2, 16, 3, 180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "http://203.0.113.10:8787", "http://127.0.0.1:8787",
                "prod-secret-0123456789", true, false, true,
                "deploy-prod", media, "127.0.0.1", 28765, "",
                900L, 600L, 48.0, true, 24.0, 32, 64, true
        );
        assertEquals("http://203.0.113.10:8787", prodLegacyHttp.resolveMediaBaseUrlForClient(false, 0));

        JukeboxConfig prodLoopbackInBase = new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe", "opus", 192, false,
                1800, 50, 2, 16, 3, 180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "http://127.0.0.1:8787", "http://127.0.0.1:8787",
                "prod-secret-0123456789", true, false, true,
                "deploy-prod", media, "127.0.0.1", 28765, "",
                900L, 600L, 48.0, true, 24.0, 32, 64, true
        );
        assertEquals("", prodLoopbackInBase.resolveMediaBaseUrlForClient(false, 0));

        // Standalone mode: remote without public URL gets "" (NEVER 127.0.0.1); loopback gets 127.0.0.1:<port>
        JukeboxConfig standalone = new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe", "opus", 192, false,
                1800, 50, 2, 16, 3, 180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.STANDALONE, "", "http://127.0.0.1:8787",
                "prod-secret-0123456789", true, false, false,
                "deploy-prod", media, "127.0.0.1", 28765, "",
                900L, 600L, 48.0, true, 24.0, 32, 64, true
        );
        assertEquals("", standalone.resolveMediaBaseUrlForClient(false, 28765));
        assertEquals("http://127.0.0.1:28765", standalone.resolveMediaBaseUrlForClient(true, 28765));
    }

    @Test
    void crossModuleWireCompatibilityWithRealFabricClientEnvelopes(@TempDir Path tempDir) throws Exception {
        UUID owner = UUID.randomUUID();
        UUID nonOwner = UUID.randomUUID();
        LibraryStore store = new LibraryStore(tempDir.resolve("data"), tempDir.resolve("media"), true);
        store.load();
        store.addTrack(owner, new TrackMeta("trk_a", "a".repeat(64), "", "Song A", "Art", 100_000L, "yt:a", "opus", "", 1000L));
        store.addTrack(owner, new TrackMeta("trk_b", "b".repeat(64), "", "Song B", "Art", 100_000L, "yt:b", "opus", "", 1001L));

        List<JukeboxProtocol.Envelope> received = new ArrayList<>();
        ProtocolAuthRouter.AuthOracle oracle = new ProtocolAuthRouter.AuthOracle() {
            @Override public boolean canControlInstance(UUID actorUuid, boolean isAdmin, UUID instanceId) { return owner.equals(actorUuid); }
            @Override public boolean canInteractBlock(UUID actorUuid, boolean isAdmin, String action, String worldName, int x, int y, int z) {
                if ("OPEN_UI".equals(action)) return true; // Any player in range may open read-only/Others-EQ/Grab UI
                return isAdmin || owner.equals(actorUuid);
            }
            @Override public boolean canViewCoverHash(UUID actorUuid, String coverHash) { return true; }
            @Override public boolean canGrabTrack(UUID actorUuid, boolean isAdmin, String sessionId, UUID targetOwnerUuid) { return true; }
        };
        ProtocolAuthRouter router = new ProtocolAuthRouter(oracle, (u, admin, env) -> received.add(env));
        long t = 50_000L;

        // 1. ALBUM_MUTATE using real Fabric client format ("action" instead of "op")
        byte[] createAlbFrame = JukeboxProtocol.encodeEnvelope("ALBUM_MUTATE", Map.of("action", "CREATE", "name", "Chill Mix"));
        assertTrue(router.route(owner, false, createAlbFrame, t++).accepted());
        JukeboxProtocol.Envelope envCreate = received.get(received.size() - 1);
        assertEquals("ALBUM_MUTATE", envCreate.op());
        JukeboxChannelHandler.applyAlbumMutate(store, owner, "CREATE", "", "Chill Mix", "", envCreate.payload());
        Album alb = store.listAlbums(owner).get(0);
        assertEquals("Chill Mix", alb.name());

        byte[] addTrackFrame = JukeboxProtocol.encodeEnvelope("ALBUM_MUTATE", Map.of("action", "ADD_TRACK", "albumId", alb.albumId(), "trackId", "trk_a"));
        assertTrue(router.route(owner, false, addTrackFrame, t++).accepted());
        JukeboxChannelHandler.applyAlbumMutate(store, owner, "ADD_TRACK", alb.albumId(), "", "trk_a", received.get(received.size() - 1).payload());
        JukeboxChannelHandler.applyAlbumMutate(store, owner, "ADD_TRACK", alb.albumId(), "", "trk_b", Map.of());
        byte[] reorderFrame = JukeboxProtocol.encodeEnvelope("ALBUM_MUTATE", Map.of("action", "REORDER", "albumId", alb.albumId(), "fromIndex", 0, "toIndex", 1));
        assertTrue(router.route(owner, false, reorderFrame, t++).accepted());
        JukeboxChannelHandler.applyAlbumMutate(store, owner, "REORDER", alb.albumId(), "", "", received.get(received.size() - 1).payload());
        assertEquals(List.of("trk_b", "trk_a"), store.getAlbum(owner, alb.albumId()).orElseThrow().trackIds());

        // 2. EQ_UPDATE using real Fabric client payloads (action aliases + client optimistic profileId + bypassEmitterEq)
        PlayerEqState eq = PlayerEqState.initial();

        byte[] createEqFrame = JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of(
                "action", "CREATE_PROFILE",
                "profileId", "custom_deadbeef",
                "name", "My Preset",
                "baseProfileId", DefaultEqProfiles.FLAT.id()
        ));
        assertTrue(router.route(owner, false, createEqFrame, t++).accepted());
        eq = JukeboxChannelHandler.applyEqUpdatePayload(eq, received.get(received.size() - 1).payload());
        assertEquals("custom_deadbeef", eq.activeProfileId());
        assertTrue(eq.customProfiles().containsKey("custom_deadbeef"));

        byte[] dupEqFrame = JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of(
                "action", "DUPLICATE_PROFILE",
                "profileId", "custom_cafebabe",
                "sourceId", DefaultEqProfiles.BASS_BOOST.id()
        ));
        assertTrue(router.route(owner, false, dupEqFrame, t++).accepted());
        eq = JukeboxChannelHandler.applyEqUpdatePayload(eq, received.get(received.size() - 1).payload());
        assertEquals("custom_cafebabe", eq.activeProfileId());
        assertTrue(eq.customProfiles().containsKey("custom_cafebabe"));

        byte[] renameEqFrame = JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of(
                "action", "RENAME_PROFILE", "profileId", "custom_cafebabe", "name", "Bass Custom"
        ));
        assertTrue(router.route(owner, false, renameEqFrame, t++).accepted());
        eq = JukeboxChannelHandler.applyEqUpdatePayload(eq, received.get(received.size() - 1).payload());
        assertEquals("Bass Custom", eq.customProfiles().get("custom_cafebabe").name());

        byte[] editBandFrame = JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of(
                "action", "EDIT_OWN_BAND", "bandIndex", 2, "gainDb", 4.5, "q", 1.4, "filterType", "PEAKING"
        ));
        assertTrue(router.route(owner, false, editBandFrame, t++).accepted());
        eq = JukeboxChannelHandler.applyEqUpdatePayload(eq, received.get(received.size() - 1).payload());
        assertEquals(4.5, eq.activeOwnProfile().bands().get(2).gainDb(), 1e-6);

        byte[] bypassClientFrame = JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of(
                "action", "SET_BYPASS_EMITTER", "bypassEmitterEq", true
        ));
        assertTrue(router.route(owner, false, bypassClientFrame, t++).accepted());
        eq = JukeboxChannelHandler.applyEqUpdatePayload(eq, received.get(received.size() - 1).payload());
        assertTrue(eq.bypassEmitterEq());

        byte[] bypassLegacyFrame = JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of(
                "action", "SET_BYPASS", "bypass", false
        ));
        assertTrue(router.route(owner, false, bypassLegacyFrame, t++).accepted());
        eq = JukeboxChannelHandler.applyEqUpdatePayload(eq, received.get(received.size() - 1).payload());
        assertFalse(eq.bypassEmitterEq());

        byte[] delEqFrame = JukeboxProtocol.encodeEnvelope("EQ_UPDATE", Map.of(
                "action", "DELETE_PROFILE", "profileId", "custom_deadbeef"
        ));
        assertTrue(router.route(owner, false, delEqFrame, t++).accepted());
        eq = JukeboxChannelHandler.applyEqUpdatePayload(eq, received.get(received.size() - 1).payload());
        assertFalse(eq.customProfiles().containsKey("custom_deadbeef"));

        // Unsafe or built-in colliding client profileId is replaced safely by server
        String safeFromCollision = JukeboxChannelHandler.resolveSafeCustomProfileId(eq, "flat");
        assertNotEquals("flat", safeFromCollision);
        String safeFromTraversal = JukeboxChannelHandler.resolveSafeCustomProfileId(eq, "../evil");
        assertTrue(safeFromTraversal.startsWith("custom_"));

        // 3. INTERACT_JUKEBOX with "minecraft:overworld" + OPEN_UI allowed for non-owner vs TOGGLE_BACKPACK denied
        byte[] openUiFrame = JukeboxProtocol.encodeEnvelope("INTERACT_JUKEBOX", Map.of(
                "action", "OPEN_UI", "world", "minecraft:overworld", "x", 10, "y", 64, "z", -5
        ));
        assertTrue(router.route(nonOwner, false, openUiFrame, t++).accepted());

        byte[] toggleBpInteract = JukeboxProtocol.encodeEnvelope("INTERACT_JUKEBOX", Map.of(
                "action", "TOGGLE_BACKPACK", "world", "minecraft:overworld", "x", 10, "y", 64, "z", -5
        ));
        assertEquals(RejectCode.UNAUTHORIZED, router.route(nonOwner, false, toggleBpInteract, t++).rejectCode());
        assertTrue(router.route(owner, false, toggleBpInteract, t++).accepted());

        // World resolution matches both "minecraft:overworld" and "world"
        World overworld = (World) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{World.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getName" -> "world";
                    case "getKey" -> NamespacedKey.minecraft("overworld");
                    default -> null;
                }
        );
        assertTrue(JukeboxChannelHandler.worldMatchesRef(overworld, "minecraft:overworld"));
        assertTrue(JukeboxChannelHandler.worldMatchesRef(overworld, "world"));
        assertFalse(JukeboxChannelHandler.worldMatchesRef(overworld, "minecraft:the_nether"));

        // 4. CONTROL with TOGGLE_BACKPACK and SEEK using both seekMs & positionMs
        byte[] controlToggleBp = JukeboxProtocol.encodeEnvelope("CONTROL", Map.of("action", "TOGGLE_BACKPACK"));
        assertTrue(router.route(owner, false, controlToggleBp, t++).accepted());

        byte[] seekClient = JukeboxProtocol.encodeEnvelope("CONTROL", Map.of("action", "SEEK", "seekMs", 42_000L));
        assertTrue(router.route(owner, false, seekClient, t++).accepted());
        assertEquals(42_000L, JukeboxChannelHandler.parseControlPositionMs(received.get(received.size() - 1).payload()));

        byte[] seekServer = JukeboxProtocol.encodeEnvelope("CONTROL", Map.of("action", "SEEK", "positionMs", 15_000L));
        assertTrue(router.route(owner, false, seekServer, t++).accepted());
        assertEquals(15_000L, JukeboxChannelHandler.parseControlPositionMs(received.get(received.size() - 1).payload()));

        // 5. GRAB_TRACK accepting both playNow (Fabric client) and autoPlay
        byte[] grabPlayNow = JukeboxProtocol.encodeEnvelope("GRAB_TRACK", Map.of("sessionId", "ses_1", "trackId", "trk_a", "playNow", true));
        assertTrue(router.route(owner, false, grabPlayNow, t++).accepted());
        assertTrue(JukeboxChannelHandler.parseGrabAutoPlay(received.get(received.size() - 1).payload()));

        byte[] grabAutoPlay = JukeboxProtocol.encodeEnvelope("GRAB_TRACK", Map.of("sessionId", "ses_1", "autoPlay", true));
        assertTrue(router.route(owner, false, grabAutoPlay, t++).accepted());
        assertTrue(JukeboxChannelHandler.parseGrabAutoPlay(received.get(received.size() - 1).payload()));

        byte[] grabOnly = JukeboxProtocol.encodeEnvelope("GRAB_TRACK", Map.of("sessionId", "ses_1", "playNow", false));
        assertTrue(router.route(owner, false, grabOnly, t++).accepted());
        assertFalse(JukeboxChannelHandler.parseGrabAutoPlay(received.get(received.size() - 1).payload()));
    }
}
