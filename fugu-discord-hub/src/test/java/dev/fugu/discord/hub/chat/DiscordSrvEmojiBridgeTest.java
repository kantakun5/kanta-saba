package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapChatBridgeSpi;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class DiscordSrvEmojiBridgeTest {
    private static final String BLOB_ID = "123456789012345678";
    private static final String HEART_ID = "123456789012345679";

    @Test
    void deduplicatesRepeatedMessageIdAcrossAttachmentsAndRecordsOnce() {
        BidirectionalChatBridge chat = new BidirectionalChatBridge(16);
        List<String> sinkLines = new ArrayList<>();
        List<UUID> soundTargets = new ArrayList<>();
        UUID linkedPlayer = UUID.randomUUID();

        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"),
                        new EmojiCatalog(),
                        chat,
                        (source, sender, msg, ts) -> sinkLines.add(source + ":" + sender + ":" + msg),
                        Set.of("vc-1"),
                        () -> true,
                        new DiscordUsernameResolver(Logger.getLogger("test")),
                        dcId -> "dc-user-1".equals(dcId) ? Optional.of(linkedPlayer) : Optional.empty(),
                        uuid -> Set.of(),
                        uuid -> true,
                        soundTargets::add);

        // Simulates body + 3 attachments firing with the same Discord message ID.
        for (int i = 0; i < 4; i++) {
            bridge.recordDiscordToGame("msg-100", "hello <:blob:" + BLOB_ID + ">", false, "alice", "dc-user-1", "chat-1");
        }
        assertEquals(1, chat.recent().size());
        assertEquals(1, sinkLines.size());
        assertEquals(1, soundTargets.size());
        assertEquals(linkedPlayer, soundTargets.get(0));
    }

    @Test
    void recordsAndPlaysSoundEvenWhenEmojiDisabled() {
        BidirectionalChatBridge chat = new BidirectionalChatBridge(16);
        List<String> sinkLines = new ArrayList<>();
        AtomicInteger soundCount = new AtomicInteger();
        AtomicBoolean emojiEnabled = new AtomicBoolean(false);

        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"),
                        new EmojiCatalog(),
                        chat,
                        (source, sender, msg, ts) -> sinkLines.add(msg),
                        Set.of(),
                        emojiEnabled::get,
                        new DiscordUsernameResolver(Logger.getLogger("test")),
                        dcId -> Optional.empty(),
                        uuid -> Set.of(),
                        uuid -> false,
                        uuid -> {
                            soundCount.incrementAndGet();
                            assertNull(uuid);
                        });

        assertTrue(bridge.recordDiscordToGame("msg-200", "yo", false, "bob", "dc-2", "chat-1"));
        assertEquals(1, chat.recent().size());
        assertEquals(List.of("yo"), sinkLines);
        assertEquals(1, soundCount.get());
    }

    @Test
    void nonDestructiveComponentRewritePreservesClickEventsAndColors() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("blob", BLOB_ID, false),
                        new EmojiCatalog.Entry("heart", HEART_ID, false)));

        TextColor roleColor = TextColor.color(0x55AAFF);
        ClickEvent urlClick = ClickEvent.openUrl("https://example.com/path");
        Component original =
                Component.text()
                        .append(Component.text("[Discord] ", roleColor))
                        .append(Component.text("see https://example.com/path ").clickEvent(urlClick))
                        .append(Component.text("hi <:blob:" + BLOB_ID + "> <:heart:" + HEART_ID + "> \uD83D\uDE00 \u2764\uFE0F"))
                        .build();

        Component rewritten = DiscordSrvEmojiBridge.rewritePaperComponent(original, catalog);
        String plain = PlainTextComponentSerializer.plainText().serialize(rewritten);
        assertEquals("[Discord] see https://example.com/path hi :blob: :heart: :grinning: \u2764", plain);

        assertEquals(roleColor, rewritten.children().get(0).color());
        assertEquals(urlClick, rewritten.children().get(1).clickEvent());

        TextComponent blobNode = findByInsertion(rewritten, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + BLOB_ID + ":blob");
        assertNotNull(blobNode);
        assertEquals(":blob:", blobNode.content());
        assertNotNull(blobNode.hoverEvent());

        TextComponent heartNode = findByInsertion(rewritten, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + HEART_ID + ":heart");
        assertNotNull(heartNode);
        assertEquals(":heart:", heartNode.content());
    }

    @Test
    void outboundAppliesRoleGuardAndNonWebhookPrefixWithoutDoublePrefix() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry(
                                "vip", BLOB_ID, false, "vip", true, Set.of("role-vip"))));
        UUID alice = UUID.randomUUID();
        DiscordUsernameResolver usernames = new DiscordUsernameResolver(Logger.getLogger("test"));
        usernames.put(alice, "alice_dc");
        AtomicBoolean emojiEnabled = new AtomicBoolean(true);

        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"),
                        catalog,
                        new BidirectionalChatBridge(8),
                        PublicChatSink.NONE,
                        Set.of(),
                        emojiEnabled::get,
                        usernames,
                        dc -> Optional.empty(),
                        uuid -> Set.of(),
                        uuid -> false,
                        uuid -> {});

        assertEquals(
                "Steve:\u200Balice_dc: hi :\u200Bvip:",
                bridge.transformOutbound(alice, "Steve", "hi :vip:", false));
        assertEquals(
                "hi :\u200Bvip:",
                bridge.transformOutbound(alice, "Steve", "hi :vip:", true));
        assertEquals(
                "Steve: hi :\u200Bvip:",
                bridge.transformOutbound(alice, "Steve", "Steve: hi :\u200Bvip:", false));

        emojiEnabled.set(false);
        assertEquals(
                "Steve:\u200Balice_dc: hi :vip:",
                bridge.transformOutbound(alice, "Steve", "hi :vip:", false));
    }

    @Test
    void restoresPreConvertedCustomEmojiFromRawTagsAndHandlesDuplicateCollision() {
        EmojiCatalog catalog = new EmojiCatalog();
        String blobcatId = "123456789012345680";
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("blobcat", blobcatId, false),
                        new EmojiCatalog.Entry("blob", BLOB_ID, false),
                        new EmojiCatalog.Entry("blob", HEART_ID, false)));

        Map<String, ArrayDeque<DiscordSrvEmojiBridge.RawCustomTag>> rawA =
                DiscordSrvEmojiBridge.extractRawCustomTags("hi <:blobcat:" + blobcatId + ">");
        Component rewrittenA =
                DiscordSrvEmojiBridge.rewritePaperComponent(
                        Component.text("hi :blobcat:"), catalog, rawA);
        TextComponent blobcatNode =
                findByInsertion(
                        rewrittenA, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + blobcatId + ":blobcat");
        assertNotNull(blobcatNode);
        assertEquals(":blobcat:", blobcatNode.content());
        assertNotNull(blobcatNode.hoverEvent());

        Map<String, ArrayDeque<DiscordSrvEmojiBridge.RawCustomTag>> rawCollision =
                DiscordSrvEmojiBridge.extractRawCustomTags("look <:blob:" + HEART_ID + ">");
        Component rewrittenCollision =
                DiscordSrvEmojiBridge.rewritePaperComponent(
                        Component.text("look :blob:"), catalog, rawCollision);
        assertEquals(
                "look :blob_2:",
                PlainTextComponentSerializer.plainText().serialize(rewrittenCollision));
        TextComponent collisionNode =
                findByInsertion(
                        rewrittenCollision,
                        LinkedChatFormatter.EMOJI_INSERTION_PREFIX + HEART_ID + ":blob_2");
        assertNotNull(collisionNode);
        assertEquals(":blob_2:", collisionNode.content());
        assertNotNull(collisionNode.hoverEvent());
    }

    @Test
    void doesNotPromotePlainShortcodesWithoutRawCustomTag() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(List.of(new EmojiCatalog.Entry("blob", BLOB_ID, false)));

        Component plainOnly =
                DiscordSrvEmojiBridge.rewritePaperComponent(
                        Component.text("plain :blob:"),
                        catalog,
                        DiscordSrvEmojiBridge.extractRawCustomTags("plain :blob:"));
        assertNull(findByInsertionPrefix(plainOnly, LinkedChatFormatter.EMOJI_INSERTION_PREFIX));
        assertEquals("plain :blob:", PlainTextComponentSerializer.plainText().serialize(plainOnly));

        Component mixed =
                DiscordSrvEmojiBridge.rewritePaperComponent(
                        Component.text("real :blob: and plain :blob:"),
                        catalog,
                        DiscordSrvEmojiBridge.extractRawCustomTags(
                                "real <:blob:" + BLOB_ID + "> and plain :blob:"));
        assertEquals(1, countInsertionPrefix(mixed, LinkedChatFormatter.EMOJI_INSERTION_PREFIX));
        assertNotNull(
                findByInsertion(
                        mixed, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + BLOB_ID + ":blob"));
    }

    @Test
    void japaneseSentenceIsNotFragmentedIntoSingleCharNodes() {
        Component original =
                Component.text("こんにちは、今日もよろしく！カタカナ・テスト「あいうえお」");
        Component rewritten =
                DiscordSrvEmojiBridge.rewritePaperComponent(original, new EmojiCatalog());
        assertEquals(original, rewritten);
        assertTrue(rewritten.children().isEmpty());
    }

    @Test
    void snowflakeAuthorIsNormalizedToDiscordInBridgeAndChatLog() {
        BidirectionalChatBridge chat = new BidirectionalChatBridge(16);
        List<String> sinkSenders = new ArrayList<>();
        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"),
                        new EmojiCatalog(),
                        chat,
                        (source, sender, msg, ts) -> sinkSenders.add(sender),
                        Set.of());

        assertTrue(
                bridge.recordDiscordToGame(
                        "msg-sf", "hello", false, "123456789012345678", "123456789012345678", "chat"));
        assertEquals("Discord", chat.recent().get(0).sender());
        assertEquals(List.of("Discord"), sinkSenders);
    }

    @Test
    void outboundRespectsRawMessageOnlyFormatAndMarkdownGroupPrefix() {
        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"),
                        new EmojiCatalog(),
                        new BidirectionalChatBridge(8),
                        PublicChatSink.NONE,
                        Set.of());
        assertEquals(
                "Steve: Steve: テスト",
                bridge.transformOutbound(null, "Steve", "Steve: テスト", false, true));
        assertEquals(
                "**Admin** Steve » hello",
                bridge.transformOutbound(null, "Steve", "**Admin** Steve » hello", false, false));
    }

    @Test
    void outboundUsesExplicitNonCollidingTagsOnlyWhenPinned() {
        EmojiCatalog catalog = new EmojiCatalog();
        String animId = "234567890123456789";
        String vipId = "345678901234567890";
        catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("blob", BLOB_ID, false),
                        new EmojiCatalog.Entry("dance", animId, true),
                        new EmojiCatalog.Entry("vip", vipId, false, "vip", true, Set.of("r1"))));
        AtomicBoolean pinned = new AtomicBoolean(true);
        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"),
                        catalog,
                        new BidirectionalChatBridge(8),
                        PublicChatSink.NONE,
                        Set.of(),
                        () -> true,
                        new DiscordUsernameResolver(Logger.getLogger("test")),
                        dc -> Optional.empty(),
                        uuid -> Set.of(),
                        uuid -> false,
                        uuid -> {},
                        pinned::get);

        assertEquals(
                "<:e_345678:" + BLOB_ID + "> <a:e_456789:" + animId + "> :\u200Bvip:",
                bridge.transformOutbound(UUID.randomUUID(), "Steve", ":blob: :dance: :vip:", true));

        pinned.set(false);
        assertEquals(
                ":blob: :dance: :\u200Bvip:",
                bridge.transformOutbound(UUID.randomUUID(), "Steve", ":blob: :dance: :vip:", true));
    }

    @Test
    void markMessageSeenBlocksEchoAndConfirmedDiscordChatRelaysToMapWeb() {
        EmojiCatalog catalog = new EmojiCatalog();
        catalog.replace(List.of(new EmojiCatalog.Entry("blob", BLOB_ID, false)));
        BidirectionalChatBridge chat = new BidirectionalChatBridge(16);
        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"), catalog, chat, PublicChatSink.NONE, Set.of());
        List<MapChatBridgeSpi.ChatRelayEvent> relayed = new ArrayList<>();
        bridge.setMapChatNotifier(relayed::add);

        // Web-originated Discord message IDs can be pre-registered (loop prevention).
        assertTrue(bridge.markMessageSeen("msg-web-1"));
        assertFalse(bridge.markMessageSeen("msg-web-1"));
        assertFalse(
                bridge.recordDiscordToGame(
                        "msg-web-1", "[Web] Steve: hi", false, "SteveBot", "dc-1", "chat-1"));
        assertTrue(relayed.isEmpty());
        assertEquals(0, chat.recent().size());

        // Confirmed Discord chat relays with registered tags kept, unknown tags degraded.
        assertTrue(
                bridge.recordDiscordToGame(
                        "msg-fresh-1",
                        "hey <:blob:" + BLOB_ID + "> <:ghost:999999999999999999>",
                        false,
                        "alice",
                        "dc-9",
                        "chat-1"));
        assertEquals(1, relayed.size());
        MapChatBridgeSpi.ChatRelayEvent event = relayed.get(0);
        assertEquals(MapChatBridgeSpi.SOURCE_DISCORD, event.source());
        assertEquals("alice", event.senderName());
        assertNull(event.senderUuid());
        assertEquals("hey <:blob:" + BLOB_ID + "> :ghost:", event.message());
    }

    @Test
    void pendingOutboundEchoSuppressesRaceExpiresAndIsCapped() {
        BidirectionalChatBridge chat = new BidirectionalChatBridge(16);
        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"), new EmojiCatalog(), chat, PublicChatSink.NONE, Set.of());
        List<MapChatBridgeSpi.ChatRelayEvent> relayed = new ArrayList<>();
        bridge.setMapChatNotifier(relayed::add);

        // Echo arriving before the send-success callback: suppressed exactly once.
        bridge.registerPendingOutboundEcho("chat-1", "[Web] Steve: hi");
        assertFalse(
                bridge.recordDiscordToGame(
                        "echo-1", "[Web] Steve: hi", false, "FuguBot", "bot-dc", "chat-1"));
        assertTrue(relayed.isEmpty());
        assertEquals(0, bridge.pendingOutboundEchoCount());

        // The same content from a human afterwards is relayed normally.
        assertTrue(
                bridge.recordDiscordToGame(
                        "human-1", "[Web] Steve: hi", false, "alice", "dc-9", "chat-1"));
        assertEquals(1, relayed.size());

        // Cancellation (send failure path) removes the fingerprint.
        bridge.registerPendingOutboundEcho("chat-1", "cancel me");
        bridge.cancelPendingOutboundEcho("chat-1", "cancel me");
        assertEquals(0, bridge.pendingOutboundEchoCount());
        assertTrue(
                bridge.recordDiscordToGame("msg-cancel", "cancel me", false, "alice", "dc-9", "chat-1"));

        // TTL expiry: consumed after expiry counts as a miss.
        bridge.registerPendingOutboundEcho("chat-1", "ttl content");
        assertFalse(
                bridge.consumePendingOutboundEcho(
                        "chat-1", "ttl content", System.currentTimeMillis() + 16_000L));
        assertEquals(0, bridge.pendingOutboundEchoCount());

        // A different channel does not consume the fingerprint.
        bridge.registerPendingOutboundEcho("chat-1", "chan content");
        assertTrue(
                bridge.recordDiscordToGame(
                        "msg-chan", "chan content", false, "alice", "dc-9", "chat-2"));
        assertEquals(1, bridge.pendingOutboundEchoCount());
        bridge.cancelPendingOutboundEcho("chat-1", "chan content");

        // Registry is capped.
        for (int i = 0; i < 300; i++) {
            bridge.registerPendingOutboundEcho("chat-1", "bulk-" + i);
        }
        assertTrue(
                bridge.pendingOutboundEchoCount() <= 256,
                "pending=" + bridge.pendingOutboundEchoCount());
    }

    @Test
    void pendingEchoTokensKeepIdenticalBackToBackSendsIndependent() {
        BidirectionalChatBridge chat = new BidirectionalChatBridge(16);
        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"), new EmojiCatalog(), chat, PublicChatSink.NONE, Set.of());

        // Two identical sends in flight: each registration keeps its own tokened entry.
        String firstToken = bridge.registerPendingOutboundEcho("chat-1", "same body");
        String secondToken = bridge.registerPendingOutboundEcho("chat-1", "same body");
        assertNotNull(firstToken);
        assertNotNull(secondToken);
        assertFalse(firstToken.equals(secondToken));
        assertEquals(2, bridge.pendingOutboundEchoCount());

        // First send fails: clearing only its token must not drop the second send's echo.
        bridge.clearPendingOutboundEcho(firstToken);
        assertEquals(1, bridge.pendingOutboundEchoCount());
        assertFalse(
                bridge.recordDiscordToGame(
                        "echo-second", "same body", false, "FuguBot", "bot-dc", "chat-1"));
        assertEquals(0, bridge.pendingOutboundEchoCount());

        // Legacy cancel removes at most one of two identical registrations.
        bridge.registerPendingOutboundEcho("chat-1", "same body");
        bridge.registerPendingOutboundEcho("chat-1", "same body");
        bridge.cancelPendingOutboundEcho("chat-1", "same body");
        assertEquals(1, bridge.pendingOutboundEchoCount());
        bridge.cancelPendingOutboundEcho("chat-1", "same body");
        assertEquals(0, bridge.pendingOutboundEchoCount());

        // Success cleanup: ID registration + token clear leaves nothing behind, so an
        // identical human message afterwards is not suppressed.
        String successToken = bridge.registerPendingOutboundEcho("chat-1", "same body");
        assertNotNull(successToken);
        assertTrue(bridge.markMessageSeen("msg-success-1"));
        bridge.clearPendingOutboundEcho(successToken);
        assertEquals(0, bridge.pendingOutboundEchoCount());
        assertFalse(
                bridge.recordDiscordToGame(
                        "msg-success-1", "same body", false, "FuguBot", "bot-dc", "chat-1"));
        assertTrue(
                bridge.recordDiscordToGame(
                        "msg-human-2", "same body", false, "alice", "dc-9", "chat-1"));
    }

    @Test
    void webhookModeNeutralizesMentionsWithoutD068Prefix() {
        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"),
                        new EmojiCatalog(),
                        new BidirectionalChatBridge(8),
                        PublicChatSink.NONE,
                        Set.of());

        String webhook =
                bridge.transformOutbound(
                        null,
                        "Steve",
                        "B306-WEBHOOK-TEST-1 @everyone <@123456789012345678> @here <@&456>",
                        true);
        assertTrue(webhook.contains("@\u200beveryone"), webhook);
        assertTrue(webhook.contains("<@\u200b123456789012345678>"), webhook);
        assertTrue(webhook.contains("@\u200bhere"), webhook);
        assertTrue(webhook.contains("<@\u200b&456>"), webhook);
        assertFalse(webhook.contains("@everyone"), webhook);
        assertFalse(webhook.contains("<@123456789012345678>"), webhook);
        assertFalse(webhook.startsWith("Steve:"), webhook);

        // Custom emoji tags survive webhook mention neutralization.
        String withEmoji =
                bridge.transformOutbound(
                        null, "Steve", "hi <:blob:" + BLOB_ID + "> @everyone", true);
        assertTrue(withEmoji.contains("@\u200beveryone"), withEmoji);
        assertFalse(withEmoji.startsWith("Steve:"), withEmoji);
    }

    @Test
    void nonWebhookModeLeavesMentionsRawAndKeepsD068Prefix() {
        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"),
                        new EmojiCatalog(),
                        new BidirectionalChatBridge(8),
                        PublicChatSink.NONE,
                        Set.of());

        String normal =
                bridge.transformOutbound(
                        null, "Steve", "hi @everyone <@123456789012345678>", false);
        assertTrue(normal.startsWith("Steve: "), normal);
        assertTrue(normal.contains("@everyone"), normal);
        assertTrue(normal.contains("<@123456789012345678>"), normal);
        assertFalse(normal.contains("@\u200beveryone"), normal);
        assertFalse(normal.contains("<@\u200b123456789012345678>"), normal);
    }

    @Test
    void approvedSupplierConstructorKeepsWebhookTransformBehavior() {
        // New gate-aware constructor: suppliers are consulted only by the MONITOR gate,
        // while outbound transform behavior matches the legacy constructors.
        DiscordSrvEmojiBridge bridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("test"),
                        new EmojiCatalog(),
                        new BidirectionalChatBridge(8),
                        PublicChatSink.NONE,
                        Set.of(),
                        () -> true,
                        new DiscordUsernameResolver(Logger.getLogger("test")),
                        dc -> Optional.empty(),
                        uuid -> Set.of(),
                        uuid -> false,
                        uuid -> {},
                        () -> false,
                        () -> "111111111111111111",
                        () -> "222222222222222222");

        String webhook = bridge.transformOutbound(null, "Steve", "hi @here", true);
        assertTrue(webhook.contains("@\u200bhere"), webhook);
        String normal = bridge.transformOutbound(null, "Steve", "hi @here", false);
        assertTrue(normal.contains("@here"), normal);
        assertFalse(normal.contains("@\u200bhere"), normal);
    }

    private static TextComponent findByInsertion(Component root, String insertion) {
        if (root instanceof TextComponent text && insertion.equals(text.insertion())) {
            return text;
        }
        for (Component child : root.children()) {
            TextComponent found = findByInsertion(child, insertion);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static TextComponent findByInsertionPrefix(Component root, String prefix) {
        if (root instanceof TextComponent text
                && text.insertion() != null
                && text.insertion().startsWith(prefix)) {
            return text;
        }
        for (Component child : root.children()) {
            TextComponent found = findByInsertionPrefix(child, prefix);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static int countInsertionPrefix(Component root, String prefix) {
        int count = 0;
        if (root instanceof TextComponent text
                && text.insertion() != null
                && text.insertion().startsWith(prefix)) {
            count++;
        }
        for (Component child : root.children()) {
            count += countInsertionPrefix(child, prefix);
        }
        return count;
    }
}
