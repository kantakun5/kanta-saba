package dev.fugu.map.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.chat.FakeMapChatBridgePort;
import dev.fugu.map.chat.MapChatBridgePort;
import dev.fugu.map.chat.WebChatSendOutcome;
import dev.fugu.map.whisper.UnifiedWhisperService;
import dev.fugu.map.whisper.WebViewerRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PaperGatewayRpcTest {

    private record McDelivery(UUID uuid, String text) {
    }

    private final WebViewerRegistry viewers = new WebViewerRegistry();
    private final Map<String, UnifiedWhisperService.McUser> byName = new HashMap<>();
    private final Map<UUID, UnifiedWhisperService.McUser> byUuid = new HashMap<>();
    private final List<McDelivery> mcDeliveries = new ArrayList<>();
    private final List<String> webDeliveries = new ArrayList<>();

    private UnifiedWhisperService.McUser alice;
    private UnifiedWhisperService.McUser bob;

    @BeforeEach
    void setUp() {
        viewers.clear();
        byName.clear();
        byUuid.clear();
        mcDeliveries.clear();
        webDeliveries.clear();
        alice = addOnline("Alice");
        bob = addOnline("Bob");
    }

    private UnifiedWhisperService.McUser addOnline(String name) {
        UnifiedWhisperService.McUser user = new UnifiedWhisperService.McUser(UUID.randomUUID(), name);
        byName.put(name.toLowerCase(java.util.Locale.ROOT), user);
        byUuid.put(user.uuid(), user);
        return user;
    }

    private UnifiedWhisperService whisperService(java.util.function.Predicate<UUID> banChecker,
            java.util.function.Predicate<UUID> muteChecker) {
        return new UnifiedWhisperService(
                new UnifiedWhisperService.McPlayerDirectory() {
                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByName(String name) {
                        return name == null ? Optional.empty()
                                : Optional.ofNullable(byName.get(name.toLowerCase(java.util.Locale.ROOT)));
                    }

                    @Override
                    public Optional<UnifiedWhisperService.McUser> findOnlineByUuid(UUID uuid) {
                        return uuid == null ? Optional.empty() : Optional.ofNullable(byUuid.get(uuid));
                    }
                },
                (uuid, message) -> mcDeliveries.add(new McDelivery(uuid,
                        PlainTextComponentSerializer.plainText().serialize(message))),
                (uuid, from, message) -> {
                    webDeliveries.add(from + "->" + uuid + ":" + message);
                    return true;
                },
                viewers,
                banChecker,
                muteChecker);
    }

    private PaperGatewayRpc rpcWith(UnifiedWhisperService service, PaperGatewayRpc.WebChatHandler handler,
            java.util.function.Supplier<MapChatBridgePort> spiSupplier) {
        return new PaperGatewayRpc(() -> null, () -> null, service, viewers, null,
                System::currentTimeMillis, null, null, PaperGatewayRpc.DIRECT_CALLER, null,
                handler, spiSupplier);
    }

    // ------------------------------------------------------------- chat.fromWeb

    @Test
    void chatFromWebPrefersDetailedHandlerAndReturnsRenderedMessage() {
        UUID sender = UUID.randomUUID();
        List<String> seen = new ArrayList<>();
        PaperGatewayRpc rpc = rpcWith(null, (uuid, name, message, now) -> {
            seen.add(uuid + "|" + name + "|" + message + "|" + now);
            return WebChatSendOutcome.ok("rendered:" + message);
        }, () -> null);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_FROM_WEB, Map.of(
                "senderUuid", sender.toString(), "senderName", "Alice", "message", "hi web"));
        assertEquals("true", out.get("ok"));
        assertEquals("", out.get("error"));
        assertEquals("rendered:hi web", out.get("renderedMessage"));
        assertEquals(1, seen.size());
        assertTrue(seen.get(0).startsWith(sender + "|Alice|hi web|"), seen.get(0));
    }

    @Test
    void chatFromWebHandlerRejectionPassesErrorCodeThrough() {
        PaperGatewayRpc rpc = rpcWith(null,
                (uuid, name, message, now) -> WebChatSendOutcome.rejected("rate_limited"),
                () -> null);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_FROM_WEB, Map.of(
                "senderName", "Alice", "message", "spam"));
        assertEquals("false", out.get("ok"));
        assertEquals("rate_limited", out.get("error"));
        assertEquals("", out.get("renderedMessage"));
    }

    @Test
    void chatFromWebWithoutHandlerOrBroadcasterIsChatUnavailable() {
        PaperGatewayRpc rpc = new PaperGatewayRpc(() -> null, () -> null, null, viewers);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_FROM_WEB, Map.of(
                "senderName", "Alice", "message", "hi"));
        assertEquals("false", out.get("ok"));
        assertEquals("chat_unavailable", out.get("error"));
        assertEquals("", out.get("renderedMessage"));
    }

    @Test
    void chatFromWebFallsBackToLegacyBroadcasterWhenNoDetailedHandler() {
        List<String> sent = new ArrayList<>();
        PaperGatewayRpc rpc = new PaperGatewayRpc(() -> null, () -> null, null, viewers,
                (name, message, now) -> {
                    sent.add(name + ":" + message);
                    return true;
                },
                System::currentTimeMillis);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_FROM_WEB, Map.of(
                "senderName", "Alice", "message", "legacy hi"));
        assertEquals("true", out.get("ok"));
        assertEquals(List.of("Alice:legacy hi"), sent);
        assertEquals("legacy hi", out.get("renderedMessage"));
    }

    @Test
    void chatFromWebHandlerTakesPriorityOverLegacyBroadcaster() {
        List<String> legacyCalls = new ArrayList<>();
        PaperGatewayRpc rpc = new PaperGatewayRpc(() -> null, () -> null, null, viewers,
                (name, message, now) -> {
                    legacyCalls.add(message);
                    return true;
                },
                System::currentTimeMillis, null, null, PaperGatewayRpc.DIRECT_CALLER, null,
                (uuid, name, message, now) -> WebChatSendOutcome.ok("detailed"),
                () -> null);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_FROM_WEB, Map.of(
                "senderName", "Alice", "message", "hi"));
        assertEquals("detailed", out.get("renderedMessage"));
        assertTrue(legacyCalls.isEmpty(), "legacy broadcaster must not run when a handler is set");
    }

    // ------------------------------------------------------------- chat.emojis

    private static List<GatewayPayloadCodec.EmojiEntry> sampleEmojis() {
        return List.of(
                new GatewayPayloadCodec.EmojiEntry("12345678901234567", "smile", "smile", false),
                new GatewayPayloadCodec.EmojiEntry("123456789012345678", "wave", "handwave", true),
                new GatewayPayloadCodec.EmojiEntry("123456789012345679", "cat", "cat", false));
    }

    @Test
    void chatEmojisWithoutSpiFailsClosedWithEmptyCatalog() {
        PaperGatewayRpc rpc = rpcWith(null, null, () -> null);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_EMOJIS,
                Map.of("viewerUuid", UUID.randomUUID().toString()));
        assertEquals("true", out.get("ok"));
        assertEquals("", out.get("version"));
        assertEquals("0", out.get("all.chunkCount"));
        assertEquals("0", out.get("usable.chunkCount"));
        assertFalse(out.containsKey("all.chunk.0"));
    }

    @Test
    void chatEmojisReturnsAllAndUsableChunksFromSpi() {
        UUID viewer = UUID.randomUUID();
        FakeMapChatBridgePort spi = new FakeMapChatBridgePort("cat-v7", sampleEmojis());
        spi.usableByUuid = Map.of(viewer, List.of(sampleEmojis().get(0), sampleEmojis().get(2)));
        PaperGatewayRpc rpc = rpcWith(null, null, () -> spi);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_EMOJIS,
                Map.of("viewerUuid", viewer.toString()));
        assertEquals("true", out.get("ok"));
        assertEquals("cat-v7", out.get("version"));
        assertEquals("1", out.get("all.chunkCount"));
        assertTrue(out.get("all.chunk.0").contains("12345678901234567:smile:smile:0"));
        assertTrue(out.get("all.chunk.0").contains("123456789012345678:wave:handwave:1"));
        assertEquals("1", out.get("usable.chunkCount"));
        assertTrue(out.get("usable.chunk.0").contains(":cat:cat:0"));
        assertFalse(out.get("usable.chunk.0").contains("wave"), "unusable emoji must not leak into usable");
    }

    @Test
    void chatEmojisWithoutViewerUuidNeverConsultsUsableSnapshot() {
        // E-P1-04: empty/omitted viewerUuid -> usable is an explicit zero WITHOUT calling
        // snapshotUsableEmojisFor (no null-viewer semantics leak into the bridge).
        FakeMapChatBridgePort spi = new FakeMapChatBridgePort("vNull", sampleEmojis());
        spi.usableForNull = sampleEmojis();
        PaperGatewayRpc rpc = rpcWith(null, null, () -> spi);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_EMOJIS, Map.of());
        assertEquals("vNull", out.get("version"));
        assertEquals("1", out.get("all.chunkCount"));
        assertEquals("0", out.get("usable.chunkCount"));
        assertFalse(out.containsKey("usable.chunk.0"));
        assertEquals(0, spi.usableCalls, "usable snapshot must not be consulted without a viewer");
    }

    @Test
    void chatEmojisWithMalformedViewerUuidNeverConsultsUsableSnapshot() {
        FakeMapChatBridgePort spi = new FakeMapChatBridgePort("vBad", sampleEmojis());
        spi.usableForNull = sampleEmojis();
        PaperGatewayRpc rpc = rpcWith(null, null, () -> spi);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_EMOJIS,
                Map.of("viewerUuid", "not-a-uuid"));
        assertEquals("true", out.get("ok"));
        assertEquals("1", out.get("all.chunkCount"), "all catalog is still returned");
        assertEquals("0", out.get("usable.chunkCount"));
        assertEquals(0, spi.usableCalls, "unparseable viewer must not reach the usable snapshot");
    }

    @Test
    void chatEmojisWithHugeCatalogStaysWithinRpcFrameBudget() {
        // E-P1-04: >11 chunks of emojis in BOTH sets must still encode inside the FMG1 budget —
        // the 10+10 chunk cap makes rpc_response_too_large structurally impossible.
        UUID viewer = UUID.randomUUID();
        List<GatewayPayloadCodec.EmojiEntry> huge = new ArrayList<>();
        for (int i = 0; i < 4_000; i++) {
            String id = String.format("%017d", 1_000_000_000_000_000L + i);
            String name = "emoji" + i;
            huge.add(new GatewayPayloadCodec.EmojiEntry(id, name, name, i % 2 == 0));
        }
        FakeMapChatBridgePort spi = new FakeMapChatBridgePort("huge-v1", huge);
        spi.usableByUuid = Map.of(viewer, huge);
        PaperGatewayRpc rpc = rpcWith(null, null, () -> spi);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_CHAT_EMOJIS,
                Map.of("viewerUuid", viewer.toString()));
        assertEquals("true", out.get("ok"));
        assertEquals("10", out.get("all.chunkCount"), "all set capped at 10 chunks");
        assertEquals("10", out.get("usable.chunkCount"), "usable set capped at 10 chunks");

        byte[] encoded = InternalGatewayServer.encodeRpcResponsePayload(out);
        Map<String, String> decoded = GatewayPayloadCodec.decodeFields(encoded);
        assertEquals("true", decoded.get("ok"));
        assertFalse("rpc_response_too_large".equals(decoded.get("error")),
                "capped response must never shrink to rpc_response_too_large");
        assertTrue(encoded.length <= 261_632,
                "encoded response within MAX_FMG1_BYTES-512 budget: " + encoded.length);
        for (String prefix : List.of("all", "usable")) {
            int count = Integer.parseInt(decoded.get(prefix + ".chunkCount"));
            assertTrue(count <= PaperGatewayRpc.MAX_EMOJI_CHUNKS_PER_SET);
            for (int i = 0; i < count; i++) {
                assertTrue(decoded.get(prefix + ".chunk." + i)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        <= GatewayPayloadCodec.MAX_EMOJI_CATALOG_CHUNK_BYTES);
            }
        }
        assertEquals(1, spi.usableCalls);
        assertEquals(viewer, spi.lastViewerUuid);
    }

    // ------------------------------------------------------------- whisper.replyFromWeb

    @Test
    void whisperReplyFromWebDeliversToRecentInterlocutorWithoutSenderEcho() {
        UnifiedWhisperService service = whisperService(null, null);
        // Seed: Bob (MC) whispers Alice, so Alice's most-recent interlocutor is Bob.
        assertTrue(service.whisper(bob.uuid(), "Bob", "Alice", "hi alice", 1_000L).delivered());
        mcDeliveries.clear();
        PaperGatewayRpc rpc = rpcWith(service, null, () -> null);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_WHISPER_REPLY_FROM_WEB, Map.of(
                "senderUuid", alice.uuid().toString(), "senderName", "Alice", "message", "hi bob from web"));
        assertEquals("true", out.get("ok"), out.toString());
        assertEquals("DELIVERED", out.get("status"));
        assertEquals("Bob", out.get("targetName"));
        assertTrue(out.get("deliveredMc") != null && out.get("deliveredMc").equals("true"));
        // Target received the message; the web sender gets no MC echo.
        assertEquals(1, mcDeliveries.size());
        assertEquals(bob.uuid(), mcDeliveries.get(0).uuid());
        assertTrue(mcDeliveries.get(0).text().contains("Alice: hi bob from web"));
        // And Bob can /r back to Alice (bidirectional memory preserved).
        assertTrue(service.reply(bob.uuid(), "Bob", "thanks", 2_000L).delivered());
    }

    @Test
    void whisperReplyFromWebWithoutRecentConversationReportsNoRecent() {
        UnifiedWhisperService service = whisperService(null, null);
        PaperGatewayRpc rpc = rpcWith(service, null, () -> null);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_WHISPER_REPLY_FROM_WEB, Map.of(
                "senderUuid", alice.uuid().toString(), "senderName", "Alice", "message", "anyone?"));
        assertEquals("false", out.get("ok"));
        assertEquals("NO_RECENT_CONVERSATION", out.get("status"));
    }

    @Test
    void whisperReplyFromWebMutedSenderIsRejectedAsSenderMuted() {
        UUID mutedUuid = UUID.randomUUID();
        UnifiedWhisperService service = whisperService(null, uuid -> mutedUuid.equals(uuid));
        viewers.register(mutedUuid, "Muted");
        // Seed a conversation by having Alice whisper the muted web viewer first.
        assertTrue(service.whisper(alice.uuid(), "Alice", "Muted", "hi", 1_000L).delivered());
        PaperGatewayRpc rpc = rpcWith(service, null, () -> null);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_WHISPER_REPLY_FROM_WEB, Map.of(
                "senderUuid", mutedUuid.toString(), "senderName", "Muted", "message", "let me talk"));
        assertEquals("false", out.get("ok"));
        assertEquals("SENDER_MUTED", out.get("status"));
        assertTrue(mcDeliveries.stream().noneMatch(d -> d.text().contains("let me talk")));
    }

    @Test
    void whisperReplyFromWebBannedSenderIsRejectedAsSenderBanned() {
        UUID bannedUuid = UUID.randomUUID();
        UnifiedWhisperService service = whisperService(uuid -> bannedUuid.equals(uuid), null);
        viewers.register(bannedUuid, "Banned");
        assertTrue(service.whisper(alice.uuid(), "Alice", "Banned", "hi", 1_000L).delivered());
        PaperGatewayRpc rpc = rpcWith(service, null, () -> null);
        Map<String, String> out = rpc.dispatch(PaperGatewayRpc.METHOD_WHISPER_REPLY_FROM_WEB, Map.of(
                "senderUuid", bannedUuid.toString(), "senderName", "Banned", "message", "spam"));
        assertEquals("false", out.get("ok"));
        assertEquals("SENDER_BANNED", out.get("status"));
    }

    @Test
    void whisperReplyFromWebUsesWhisperFromWebResponseFormat() {
        UnifiedWhisperService service = whisperService(null, null);
        service.whisper(alice.uuid(), "Alice", "Bob", "seed", 1_000L);
        PaperGatewayRpc rpc = rpcWith(service, null, () -> null);
        Map<String, String> reply = rpc.dispatch(PaperGatewayRpc.METHOD_WHISPER_REPLY_FROM_WEB, Map.of(
                "senderUuid", bob.uuid().toString(), "senderName", "Bob", "message", "reply-formatted"));
        Map<String, String> direct = rpc.dispatch(PaperGatewayRpc.METHOD_WHISPER_FROM_WEB, Map.of(
                "senderUuid", bob.uuid().toString(), "senderName", "Bob",
                "targetName", "Alice", "message", "direct"));
        assertEquals(direct.keySet(), reply.keySet(), "replyFromWeb shares the whisper.fromWeb format");
        for (String key : List.of("ok", "status", "deliveredMc", "deliveredWeb", "webOnlyNotice", "targetName", "error")) {
            assertTrue(reply.containsKey(key), key);
        }
    }
}
