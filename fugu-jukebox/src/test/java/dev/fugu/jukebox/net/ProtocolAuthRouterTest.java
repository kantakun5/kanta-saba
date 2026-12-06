package dev.fugu.jukebox.net;

import dev.fugu.jukebox.core.model.ListeningEntry;
import dev.fugu.jukebox.core.protocol.JukeboxProtocol;
import dev.fugu.jukebox.core.protocol.StrictJson;
import dev.fugu.jukebox.net.ProtocolAuthRouter.RejectCode;
import dev.fugu.jukebox.net.ProtocolAuthRouter.RouteResult;
import dev.fugu.jukebox.service.ListeningRosterService;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ProtocolAuthRouterTest {
    @Test
    void rejectsOversizeBadUtf8DuplicateKeysCrossOwnerMutationsAndEnforcesRateLimits() {
        UUID owner = UUID.randomUUID();
        UUID intruder = UUID.randomUUID();
        UUID ownedInstance = UUID.randomUUID();
        String allowedCover = "a".repeat(64);
        String secretCover = "b".repeat(64);
        AtomicInteger dispatched = new AtomicInteger(0);

        ProtocolAuthRouter.AuthOracle oracle = new ProtocolAuthRouter.AuthOracle() {
            @Override
            public boolean canControlInstance(UUID actorUuid, boolean isAdmin, UUID instanceId) {
                return isAdmin || (owner.equals(actorUuid) && ownedInstance.equals(instanceId));
            }

            @Override
            public boolean canInteractBlock(UUID actorUuid, boolean isAdmin, String action, String worldName, int x, int y, int z) {
                if ("OPEN_UI".equals(action)) {
                    return true;
                }
                return isAdmin || owner.equals(actorUuid);
            }

            @Override
            public boolean canViewCoverHash(UUID actorUuid, String coverHash) {
                return allowedCover.equals(coverHash);
            }

            @Override
            public boolean canGrabTrack(UUID actorUuid, boolean isAdmin, String sessionId, UUID targetOwnerUuid) {
                return owner.equals(actorUuid);
            }
        };

        ProtocolAuthRouter router = new ProtocolAuthRouter(oracle, (u, admin, env) -> dispatched.incrementAndGet());

        // 1. Oversized frame (> 28672 bytes) rejected before JSON parse
        byte[] huge = new byte[JukeboxProtocol.MAX_FRAME_BYTES + 1];
        RouteResult rHuge = router.route(owner, false, huge, 1000L);
        assertFalse(rHuge.accepted());
        assertEquals(RejectCode.OVERSIZE_FRAME, rHuge.rejectCode());

        // 2. Malformed UTF-8 rejected
        byte[] badUtf8 = new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0x80};
        RouteResult rUtf8 = router.route(owner, false, badUtf8, 1000L);
        assertFalse(rUtf8.accepted());
        assertEquals(RejectCode.DECODE_ERROR, rUtf8.rejectCode());

        // 3. Duplicate JSON key rejected
        byte[] dupJson = "{\"v\":1,\"op\":\"HELLO\",\"op\":\"HELLO\"}".getBytes(StandardCharsets.UTF_8);
        RouteResult rDup = router.route(owner, false, dupJson, 1000L);
        assertFalse(rDup.accepted());
        assertEquals(RejectCode.DECODE_ERROR, rDup.rejectCode());

        // 4. Cross-owner mutation on CONTROL & INTERACT_JUKEBOX rejected
        byte[] controlFrame = JukeboxProtocol.encodeEnvelope("CONTROL", Map.of(
                "action", "STOP", "positionMs", 0, "instanceId", ownedInstance.toString()
        ));
        RouteResult rIntruder = router.route(intruder, false, controlFrame, 1000L);
        assertFalse(rIntruder.accepted());
        assertEquals(RejectCode.UNAUTHORIZED, rIntruder.rejectCode());

        // Owner succeeds
        RouteResult rOwner = router.route(owner, false, controlFrame, 1000L);
        assertTrue(rOwner.accepted());
        assertEquals(1, dispatched.get());

        // Admin override succeeds
        RouteResult rAdmin = router.route(intruder, true, controlFrame, 1000L);
        assertTrue(rAdmin.accepted());
        assertEquals(2, dispatched.get());

        // 5. REQUEST_COVER_TOKEN enforces listener visibility (JB-05)
        byte[] unseenCover = JukeboxProtocol.encodeEnvelope("REQUEST_COVER_TOKEN", Map.of("hash", secretCover));
        assertEquals(RejectCode.UNAUTHORIZED, router.route(owner, false, unseenCover, 1000L).rejectCode());
        byte[] seenCover = JukeboxProtocol.encodeEnvelope("REQUEST_COVER_TOKEN", Map.of("hash", allowedCover));
        assertTrue(router.route(owner, false, seenCover, 1000L).accepted());

        // 6. Per-op rate limit triggers (HELLO max 5 / 10s)
        byte[] helloFrame = JukeboxProtocol.encodeEnvelope("HELLO", Map.of("clientVersion", "1.0"));
        for (int i = 0; i < 5; i++) {
            assertTrue(router.route(owner, false, helloFrame, 2000L + i).accepted());
        }
        RouteResult rLimited = router.route(owner, false, helloFrame, 2010L);
        assertFalse(rLimited.accepted());
        assertEquals(RejectCode.RATE_LIMITED, rLimited.rejectCode());
    }

    @Test
    void tabRosterContainsZeroTokensOrUrlsAndResolvesPlaceholdersForNonOwnerListeners() {
        ListeningRosterService roster = new ListeningRosterService();
        UUID listener = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        ListeningEntry entry = new ListeningEntry(
                listener.toString(), "Bob", "ses_123", owner.toString(), "Alice",
                "Starlight", "Composer", "c".repeat(64), false,
                new byte[]{10, 20, 30, 40, 50, 60, 70, 80}
        );
        roster.put(listener, entry);

        Map<String, Object> payload = roster.buildTabRosterPayload();
        String json = StrictJson.stringify(payload);
        assertFalse(json.contains("Token"));
        assertFalse(json.contains("token"));
        assertFalse(json.contains("Url"));
        assertFalse(json.contains("url"));
        assertFalse(json.contains("Bearer"));
        assertFalse(json.contains("http://"));
        assertFalse(json.contains("https://"));

        // Placeholders resolve for Bob even though Alice is the one playing (Req 15)
        assertEquals("true", roster.resolvePlaceholder(listener, "listening"));
        assertEquals("Starlight", roster.resolvePlaceholder(listener, "track"));
        assertEquals("Composer", roster.resolvePlaceholder(listener, "artist"));
        assertEquals("Alice", roster.resolvePlaceholder(listener, "owner"));
        assertEquals("♪ Starlight", roster.resolvePlaceholder(listener, "tab_badge"));
        assertEquals("false", roster.resolvePlaceholder(UUID.randomUUID(), "listening"));
    }
}
