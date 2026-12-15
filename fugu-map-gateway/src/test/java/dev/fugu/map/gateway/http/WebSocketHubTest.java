package dev.fugu.map.gateway.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.fugu.map.core.protocol.MapActorDeltaCodec;
import dev.fugu.map.gateway.auth.DiscordOAuthService;
import dev.fugu.map.gateway.auth.SessionStore;
import dev.fugu.map.gateway.paper.GatewayWorldState;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WebSocketHubTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final UUID USER_1 = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private final AtomicLong clockMs = new AtomicLong(1_000_000L);
    private final AtomicReference<List<GatewayWorldState.ChatHistoryEntry>> chatHistory =
            new AtomicReference<>(List.of());

    private WebSocketHub hub;

    @BeforeEach
    void setUp() {
        chatHistory.set(List.of(
                new GatewayWorldState.ChatHistoryEntry("MC", "Alice", "earlier hi", 111L),
                new GatewayWorldState.ChatHistoryEntry("DISCORD", "Bob", "later hi", 222L)));

        WebSocketHub.SessionBackend sessionBackend = new WebSocketHub.SessionBackend() {
            @Override
            public Optional<SessionStore.WebSession> findValidSession(String sessionId, long nowMs) {
                if (!"sid-1".equals(sessionId)) {
                    return Optional.empty();
                }
                return Optional.of(new SessionStore.WebSession(
                        "sid-1", "d1", USER_1, "User1", "User1#0",
                        nowMs, nowMs + 86_400_000L, nowMs, false));
            }

            @Override
            public Optional<SessionStore.WebSession> markVerified(String sessionId, long verifiedAtMs) {
                return findValidSession(sessionId, verifiedAtMs);
            }

            @Override
            public boolean revokeSession(String sessionId) {
                return true;
            }

            @Override
            public List<SessionStore.WebSession> findSessionsNeedingReverify(long nowMs, long intervalMs) {
                return List.of();
            }
        };

        WebSocketHub.WorldStateBackend worldStateBackend = new WebSocketHub.WorldStateBackend() {
            @Override
            public byte[] encodeProjectedFma2ForViewer(UUID viewer, String world, long nowMs) {
                return MapActorDeltaCodec.encode(new MapActorDeltaCodec.Frame(nowMs, 0L, List.of()));
            }

            @Override
            public boolean canViewerUsePov(UUID viewer, UUID target) {
                return false;
            }

            @Override
            public boolean canViewerSeeMotion(UUID viewer, UUID actor) {
                return false;
            }

            @Override
            public List<?> projectActorsForViewer(UUID viewer, long nowMs) {
                return List.of();
            }

            @Override
            public List<?> snapshotParties() {
                return List.of();
            }

            @Override
            public List<?> snapshotEvents() {
                return List.of();
            }

            @Override
            public List<GatewayWorldState.JukeboxEntry> projectJukeboxForViewer(UUID viewer) {
                return List.of();
            }

            @Override
            public Map<String, Long> snapshotChunkRevisions() {
                return Map.of();
            }

            @Override
            public List<GatewayWorldState.ChatHistoryEntry> snapshotChatHistory() {
                return chatHistory.get();
            }
        };

        WebSocketHub.PaperBackend paperBackend = new WebSocketHub.PaperBackend() {
            @Override
            public boolean isEstablished() {
                return true;
            }

            @Override
            public DiscordOAuthService.MemberCheckResult verifyByDiscordId(String discordUserId) {
                return new DiscordOAuthService.MemberCheckResult(true, true, "LINKED", USER_1, "User1", null, "");
            }

            @Override
            public void notifyWebViewerJoin(UUID mcUuid, String mcName) {
            }

            @Override
            public void notifyWebViewerLeave(UUID mcUuid) {
            }

            @Override
            public void syncWebViewers(Map<UUID, String> viewers) {
            }
        };

        hub = new WebSocketHub(
                new WebSocketHub.Settings(3, 5, 12, 4, 300_000L, 86_400_000L, 604_800_000L),
                sessionBackend,
                worldStateBackend,
                (world, cx, cz, radius) -> List.of(),
                paperBackend,
                clockMs::get);
    }

    @AfterEach
    void tearDown() {
        if (hub != null) {
            hub.close();
        }
    }

    @Test
    void broadcastChatEmojiCatalogRecentChatsAndConnectedViewers() throws Exception {
        assertTrue(hub.snapshotConnectedViewers().isEmpty());
        hub.broadcastChat("MC", "Nobody", "no-op", 1L);
        hub.broadcastEmojiCatalog("unused");

        SessionStore.WebSession session = new SessionStore.WebSession(
                "sid-1", "d1", USER_1, "User1", "User1#0",
                clockMs.get(), clockMs.get() + 86_400_000L, clockMs.get(), false);
        WebSocketHub.SlotReservation reservation = hub.tryReserveSlot(USER_1).orElseThrow();

        Thread serveThread = null;
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             Socket client = new Socket("127.0.0.1", ss.getLocalPort());
             Socket serverSide = ss.accept()) {
            client.setSoTimeout(3_000);
            serveThread = Thread.ofVirtual().start(() -> {
                try {
                    hub.serveConnection(reservation, session, serverSide,
                            serverSide.getInputStream(), serverSide.getOutputStream());
                } catch (IOException ignored) {
                    // Client socket closed at test end.
                }
            });
            InputStream in = client.getInputStream();

            JsonNode hello = MAPPER.readTree(readText(in));
            assertEquals("hello", hello.get("type").asText());

            JsonNode state = MAPPER.readTree(readText(in));
            assertEquals("state", state.get("type").asText());
            assertEquals(2, state.get("recentChats").size());
            assertEquals("Alice", state.get("recentChats").get(0).get("senderName").asText());
            assertEquals("DISCORD", state.get("recentChats").get(1).get("source").asText());
            assertEquals(222L, state.get("recentChats").get(1).get("timestampMs").asLong());

            List<WebSocketHub.ConnectedViewer> viewers = hub.snapshotConnectedViewers();
            assertEquals(1, viewers.size());
            assertEquals(USER_1, viewers.get(0).mcUuid());
            assertEquals("User1", viewers.get(0).mcName());

            hub.broadcastChat("DISCORD", "Carol", "live hi <:wave_hi:123456789012345678>", 333L);
            JsonNode chat = MAPPER.readTree(readText(in));
            assertEquals("chat", chat.get("type").asText());
            assertEquals("DISCORD", chat.get("source").asText());
            assertEquals("Carol", chat.get("senderName").asText());
            assertEquals("live hi <:wave_hi:123456789012345678>", chat.get("message").asText());
            assertEquals(333L, chat.get("timestampMs").asLong());

            hub.broadcastEmojiCatalog("catalog-v7");
            JsonNode catalog = MAPPER.readTree(readText(in));
            assertEquals("emoji_catalog", catalog.get("type").asText());
            assertEquals("catalog-v7", catalog.get("version").asText());
        }
        if (serveThread != null) {
            serveThread.join(2_000L);
        }
    }

    private static String readText(InputStream in) throws IOException {
        WebSocketFrame.Message msg = WebSocketFrame.readMessage(
                in, false, WebSocketFrame.MAX_SERVER_PAYLOAD_BYTES, null);
        assertTrue(msg.isText(), "expected text frame, opcode=" + msg.opcode());
        return msg.text();
    }
}
