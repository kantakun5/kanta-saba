package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapChatBridgeSpi;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class DiscordHubMapChatBridgeTest {
    private static final String PUB_ID = "123456789012345678";
    private static final String VIP_ID = "123456789012345679";
    private static final String OFF_ID = "123456789012345680";
    private static final String UNKNOWN_ID = "999999999999999999";
    private static final String DC_ID = "606298990576664596";

    private static final class Fixture {
        final EmojiCatalog catalog = new EmojiCatalog();
        final Map<UUID, Set<String>> rolesByUuid = new HashMap<>();
        final Set<UUID> linkedUuids = new HashSet<>();
        final Set<UUID> bannedUuids = new HashSet<>();
        final Map<UUID, String> discordIds = new HashMap<>();
        final AtomicReference<Optional<Boolean>> timedOut =
                new AtomicReference<>(Optional.empty());
        final Set<UUID> mutedUuids = new HashSet<>();
        final Set<String> mutedDiscordIds = new HashSet<>();
        final List<Component> broadcasts = Collections.synchronizedList(new ArrayList<>());
        final List<String> discordContents = Collections.synchronizedList(new ArrayList<>());
        final List<String> seenIds = Collections.synchronizedList(new ArrayList<>());
        final List<UUID> soundTargets = Collections.synchronizedList(new ArrayList<>());
        final List<String> sinkLines = Collections.synchronizedList(new ArrayList<>());
        final List<MapChatBridgeSpi.ChatRelayEvent> relayEvents =
                Collections.synchronizedList(new ArrayList<>());
        volatile String discordMessageId;
        DiscordHubMapChatBridge bridge;

        Fixture() {
            catalog.replace(
                    List.of(
                            new EmojiCatalog.Entry("pub", PUB_ID, false),
                            new EmojiCatalog.Entry(
                                    "vip", VIP_ID, false, "vip", true, Set.of("role-vip")),
                            new EmojiCatalog.Entry(
                                    "off", OFF_ID, false, "off", false, Set.of())));
        }

        DiscordHubMapChatBridge build() {
            bridge =
                    new DiscordHubMapChatBridge(
                            catalog,
                            uuid -> rolesByUuid.getOrDefault(uuid, Set.of()),
                            linkedUuids::contains,
                            bannedUuids::contains,
                            uuid -> Optional.ofNullable(discordIds.get(uuid)),
                            (discordId, guildId) -> timedOut.get(),
                            () -> "",
                            () -> Set.copyOf(mutedUuids),
                            () -> Set.copyOf(mutedDiscordIds),
                            Logger.getLogger("map-chat-bridge-test"));
            bridge.setMcBroadcaster(broadcasts::add);
            bridge.setDiscordMainChannelSender(
                    (content, onSentMessageId) -> {
                        discordContents.add(content);
                        if (onSentMessageId != null && discordMessageId != null) {
                            onSentMessageId.accept(discordMessageId);
                        }
                        return true;
                    });
            bridge.setSeenMessageSink(seenIds::add);
            bridge.setChatSoundNotifier(soundTargets::add);
            bridge.setPublicChatSink(
                    (source, sender, message, epochMillis) ->
                            sinkLines.add(source + "|" + sender + "|" + message + "|" + epochMillis));
            bridge.addChatRelayListener(relayEvents::add);
            return bridge;
        }
    }

    @Test
    void sanitizeStripsDecorationsControlsAndTruncatesTo256() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        MapChatBridgeSpi.WebChatSendResult first =
                bridge.sendFromWeb(
                        UUID.randomUUID(),
                        "Steve",
                        "§a§x§1§2§3§4§5§6Hello&n World\r\nNext\tTab&xKeep\u0007End",
                        1000L);
        assertTrue(first.accepted());
        assertEquals("Hello World Next Tab&xKeepEnd", first.renderedMessage());

        MapChatBridgeSpi.WebChatSendResult truncated =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", "a".repeat(300), 1000L);
        assertTrue(truncated.accepted());
        assertEquals(256, truncated.renderedMessage().length());
        assertEquals("a".repeat(256), truncated.renderedMessage());

        MapChatBridgeSpi.WebChatSendResult codesOnly =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", "§a&l§x§1§2§3§4§5§6", 1000L);
        assertFalse(codesOnly.accepted());
        assertEquals("empty_message", codesOnly.errorCode());
    }

    @Test
    void emptyMessageAndNullSenderRejected() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        MapChatBridgeSpi.WebChatSendResult empty =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", " §a \n ", 1000L);
        assertFalse(empty.accepted());
        assertEquals("empty_message", empty.errorCode());
        assertEquals("", empty.renderedMessage());

        MapChatBridgeSpi.WebChatSendResult nullMessage =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", null, 1000L);
        assertEquals("empty_message", nullMessage.errorCode());

        MapChatBridgeSpi.WebChatSendResult nullSender =
                bridge.sendFromWeb(null, "Steve", "hello", 1000L);
        assertFalse(nullSender.accepted());
        assertEquals("sender_muted", nullSender.errorCode());

        assertTrue(fixture.broadcasts.isEmpty());
        assertTrue(fixture.discordContents.isEmpty());
        assertTrue(fixture.relayEvents.isEmpty());
    }

    @Test
    void senderNameSanitizedTruncatedAndFallsBackToQuestionMark() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        bridge.sendFromWeb(
                UUID.randomUUID(), "§c" + "N".repeat(40), "hi", 1000L);
        assertEquals(
                "[Web] " + "N".repeat(32) + ": hi",
                plain(fixture.broadcasts.get(fixture.broadcasts.size() - 1)));
        assertEquals(
                "N".repeat(32),
                fixture.relayEvents.get(fixture.relayEvents.size() - 1).senderName());

        bridge.sendFromWeb(UUID.randomUUID(), null, "hi", 1000L);
        assertEquals(
                "?", fixture.relayEvents.get(fixture.relayEvents.size() - 1).senderName());

        bridge.sendFromWeb(UUID.randomUUID(), "§a&l", "hi", 1000L);
        assertEquals(
                "?", fixture.relayEvents.get(fixture.relayEvents.size() - 1).senderName());

        // A raw Discord snowflake must never be broadcast as a display name.
        bridge.sendFromWeb(UUID.randomUUID(), DC_ID, "hi", 1000L);
        assertEquals(
                "?", fixture.relayEvents.get(fixture.relayEvents.size() - 1).senderName());
        assertTrue(
                plain(fixture.broadcasts.get(fixture.broadcasts.size() - 1))
                        .startsWith("[Web] ?: hi"));
    }

    @Test
    void bannedSenderRejectedAndDoesNotConsumeTokens() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        UUID uuid = UUID.randomUUID();
        fixture.bannedUuids.add(uuid);

        for (int i = 0; i < 5; i++) {
            MapChatBridgeSpi.WebChatSendResult result =
                    bridge.sendFromWeb(uuid, "Steve", "hi " + i, 1000L);
            assertFalse(result.accepted());
            assertEquals("sender_banned", result.errorCode());
        }
        assertTrue(bridge.isMutedForChat(uuid));
        assertTrue(fixture.broadcasts.isEmpty());

        fixture.bannedUuids.remove(uuid);
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "one", 1000L).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "two", 1000L).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "three", 1000L).accepted());
        assertEquals(
                "rate_limited", bridge.sendFromWeb(uuid, "Steve", "four", 1000L).errorCode());
    }

    @Test
    void discordTimeoutAndConfigMutesRejected() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        UUID uuid = UUID.randomUUID();
        fixture.discordIds.put(uuid, DC_ID);

        fixture.timedOut.set(Optional.of(true));
        MapChatBridgeSpi.WebChatSendResult timedOut =
                bridge.sendFromWeb(uuid, "Steve", "hi", 1000L);
        assertFalse(timedOut.accepted());
        assertEquals("sender_muted", timedOut.errorCode());
        assertTrue(bridge.isMutedForChat(uuid));

        fixture.timedOut.set(Optional.of(false));
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "hi again", 1000L).accepted());

        fixture.timedOut.set(Optional.empty());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "hi third", 1000L).accepted());
        assertFalse(bridge.isMutedForChat(uuid));

        UUID configMutedUuid = UUID.randomUUID();
        fixture.mutedUuids.add(configMutedUuid);
        assertEquals(
                "sender_muted",
                bridge.sendFromWeb(configMutedUuid, "Alex", "hi", 1000L).errorCode());
        assertTrue(bridge.isMutedForChat(configMutedUuid));

        UUID configMutedDiscord = UUID.randomUUID();
        fixture.discordIds.put(configMutedDiscord, DC_ID);
        fixture.mutedDiscordIds.add(DC_ID);
        assertEquals(
                "sender_muted",
                bridge.sendFromWeb(configMutedDiscord, "Alex", "hi", 1000L).errorCode());
        assertTrue(bridge.isMutedForChat(configMutedDiscord));
        assertFalse(bridge.isMutedForChat(UUID.randomUUID()));
    }

    @Test
    void rateLimitBurstThreeAndRefillFivePerTenSeconds() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        UUID uuid = UUID.randomUUID();
        long t0 = 10_000L;

        assertTrue(bridge.sendFromWeb(uuid, "Steve", "m1", t0).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "m2", t0).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "m3", t0).accepted());
        assertEquals(
                "rate_limited", bridge.sendFromWeb(uuid, "Steve", "m4", t0).errorCode());
        assertEquals(
                "rate_limited",
                bridge.sendFromWeb(uuid, "Steve", "m5", t0 + 1999L).errorCode());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "m6", t0 + 2000L).accepted());
        assertEquals(
                "rate_limited",
                bridge.sendFromWeb(uuid, "Steve", "m7", t0 + 2000L).errorCode());

        long t1 = t0 + 12_000L;
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "n1", t1).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "n2", t1).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "n3", t1).accepted());
        assertEquals(
                "rate_limited", bridge.sendFromWeb(uuid, "Steve", "n4", t1).errorCode());
    }

    @Test
    void tokenBucketsBoundedAtTenThousandWithIdleEviction() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        for (int i = 0; i <= 10_000; i++) {
            MapChatBridgeSpi.WebChatSendResult result =
                    bridge.sendFromWeb(new UUID(0L, i), "U" + i, "hi", 0L);
            assertTrue(result.accepted(), "send " + i + " rejected: " + result.errorCode());
        }
        assertTrue(
                bridge.trackedTokenBucketCount() <= 10_000,
                "buckets=" + bridge.trackedTokenBucketCount());

        MapChatBridgeSpi.WebChatSendResult later =
                bridge.sendFromWeb(new UUID(0L, 999_999L), "Late", "hi", 600_000L);
        assertTrue(later.accepted());
        assertEquals(1, bridge.trackedTokenBucketCount());
    }

    @Test
    void emojiCanUseEnforcedForTagsShortcodesMcAndDiscord() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        String message =
                "hi <:pub:"
                        + PUB_ID
                        + "> <:vip:"
                        + VIP_ID
                        + "> <:off:"
                        + OFF_ID
                        + "> <:ghost:"
                        + UNKNOWN_ID
                        + "> :pub: :vip: :off: :unknown:";
        MapChatBridgeSpi.WebChatSendResult result =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", message, 1000L);
        assertTrue(result.accepted());
        assertEquals(
                "hi <:pub:"
                        + PUB_ID
                        + "> :vip: :off: :ghost: <:pub:"
                        + PUB_ID
                        + "> :vip: :off: :unknown:",
                result.renderedMessage());

        Component broadcast = fixture.broadcasts.get(0);
        assertEquals(
                "[Web] Steve: hi :pub: :vip: :off: :ghost: :pub: :vip: :off: :unknown:",
                plain(broadcast));
        assertEquals(
                2,
                countInsertionPrefix(broadcast, LinkedChatFormatter.EMOJI_INSERTION_PREFIX));
        assertNotNull(
                findByInsertion(
                        broadcast, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + PUB_ID + ":pub"));
        assertNull(
                findByInsertion(
                        broadcast, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + VIP_ID + ":vip"));
        assertNull(
                findByInsertion(
                        broadcast, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + OFF_ID + ":off"));

        assertEquals(
                "[Web] Steve: hi <:pub:"
                        + PUB_ID
                        + "> :\u200Bvip: :\u200Boff: :\u200Bghost: <:pub:"
                        + PUB_ID
                        + "> :\u200Bvip: :\u200Boff: :unknown:",
                fixture.discordContents.get(0));
    }

    @Test
    void vipSenderMayUseRoleRestrictedEmoji() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        UUID vipUser = UUID.randomUUID();
        fixture.rolesByUuid.put(vipUser, Set.of("role-vip"));
        fixture.linkedUuids.add(vipUser);

        String message =
                "hi <:pub:"
                        + PUB_ID
                        + "> <:vip:"
                        + VIP_ID
                        + "> <:off:"
                        + OFF_ID
                        + "> <:ghost:"
                        + UNKNOWN_ID
                        + "> :pub: :vip: :off: :unknown:";
        MapChatBridgeSpi.WebChatSendResult result =
                bridge.sendFromWeb(vipUser, "Alex", message, 1000L);
        assertTrue(result.accepted());
        assertEquals(
                "hi <:pub:"
                        + PUB_ID
                        + "> <:vip:"
                        + VIP_ID
                        + "> :off: :ghost: <:pub:"
                        + PUB_ID
                        + "> <:vip:"
                        + VIP_ID
                        + "> :off: :unknown:",
                result.renderedMessage());
        assertNotNull(
                findByInsertion(
                        fixture.broadcasts.get(0),
                        LinkedChatFormatter.EMOJI_INSERTION_PREFIX + VIP_ID + ":vip"));
        assertTrue(fixture.discordContents.get(0).contains("<:vip:" + VIP_ID + ">"));
        assertFalse(fixture.discordContents.get(0).contains(":\u200Bvip:"));
    }

    @Test
    void discordLineNeutralizesMentionsAndMarkdown() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        String message =
                "@everyone hi @here <@123456789012345678> <@&111111111111111111>"
                        + " <#222222222222222222> **bold** `code` __under__ ~~strike~~"
                        + " ||spoil|| > quote _it_ a\\b";
        MapChatBridgeSpi.WebChatSendResult result =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", message, 1000L);
        assertTrue(result.accepted());
        // "&1" inside the role-mention shape is a legacy color code and is stripped first.
        assertEquals(message.replace("@&1", "@"), result.renderedMessage());

        String discord = fixture.discordContents.get(0);
        assertEquals(
                (
                                "[Web] Steve: @\u200Beveryone hi @\u200Bhere <\u200B@123456789012345678\\>"
                                        + " <\u200B@&111111111111111111\\> <\u200B#222222222222222222\\>"
                                        + " \\*\\*bold\\*\\* \\`code\\` \\_\\_under\\_\\_ \\~\\~strike\\~\\~"
                                        + " \\|\\|spoil\\|\\| \\> quote \\_it\\_ a\\\\b")
                        .replace("@&1", "@"),
                discord);
        assertFalse(discord.contains("@everyone"));
        assertFalse(discord.contains("@here"));
        assertFalse(discord.contains("<@123456789012345678>"));
        assertFalse(discord.contains("**bold**"));

        bridge.sendFromWeb(UUID.randomUUID(), "St**eve", "hi", 2000L);
        assertTrue(fixture.discordContents.get(1).startsWith("[Web] St\\*\\*eve: hi"));
        assertTrue(plain(fixture.broadcasts.get(1)).startsWith("[Web] St**eve: hi"));
    }

    @Test
    void webSendRegistersDiscordIdSoEmojiBridgeDeduplicatesEcho() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        BidirectionalChatBridge chat = new BidirectionalChatBridge(16);
        DiscordSrvEmojiBridge emojiBridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("map-chat-loop-test"),
                        fixture.catalog,
                        chat,
                        PublicChatSink.NONE,
                        Set.of());
        List<MapChatBridgeSpi.ChatRelayEvent> forwarded =
                Collections.synchronizedList(new ArrayList<>());
        emojiBridge.setMapChatNotifier(
                event -> {
                    bridge.publishChatRelay(event);
                    forwarded.add(event);
                });
        bridge.setSeenMessageSink(emojiBridge::markMessageSeen);
        fixture.discordMessageId = "999999999999999888";

        MapChatBridgeSpi.WebChatSendResult result =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", "hello web", 1000L);
        assertTrue(result.accepted());
        assertEquals(List.of("[Web] Steve: hello web"), List.copyOf(fixture.discordContents));

        // The bot echo of our own web message is deduplicated before any web relay.
        assertFalse(
                emojiBridge.recordDiscordToGame(
                        "999999999999999888",
                        "[Web] Steve: hello web",
                        false,
                        "SteveBot",
                        "111111111111111111",
                        "chat-1"));
        assertTrue(forwarded.isEmpty());
        assertTrue(
                fixture.relayEvents.stream()
                        .noneMatch(e -> MapChatBridgeSpi.SOURCE_DISCORD.equals(e.source())));

        // A fresh Discord message still relays to web with registered tags kept.
        assertTrue(
                emojiBridge.recordDiscordToGame(
                        "msg-fresh",
                        "hey <:pub:" + PUB_ID + "> <:ghost:" + UNKNOWN_ID + ">",
                        false,
                        "alice",
                        "dc-9",
                        "chat-1"));
        assertEquals(1, forwarded.size());
        assertEquals(MapChatBridgeSpi.SOURCE_DISCORD, forwarded.get(0).source());
        assertEquals("hey <:pub:" + PUB_ID + "> :ghost:", forwarded.get(0).message());

        // Bot messages never relay (existing bridge exclusion).
        assertFalse(
                emojiBridge.recordDiscordToGame(
                        "msg-bot", "beep", true, "botty", "dc-bot", "chat-1"));
        assertEquals(1, forwarded.size());
    }

    @Test
    void mcToWebRelayAppliesCanUseAndNeutralizesMentions() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        UUID steve = UUID.randomUUID();

        bridge.notifyMinecraftChat(
                steve,
                "Steve",
                "hi :pub: :vip: @everyone <@123456789012345678> <:vip:" + VIP_ID + ">",
                5000L);
        assertEquals(1, fixture.relayEvents.size());
        MapChatBridgeSpi.ChatRelayEvent event = fixture.relayEvents.get(0);
        assertEquals(MapChatBridgeSpi.SOURCE_MC, event.source());
        assertEquals(steve, event.senderUuid());
        assertEquals("Steve", event.senderName());
        assertEquals(
                "hi <:pub:" + PUB_ID + "> :vip: @\u200Beveryone <\u200B@123456789012345678> :vip:",
                event.message());
        assertEquals(5000L, event.timestampMs());

        UUID vipUser = UUID.randomUUID();
        fixture.rolesByUuid.put(vipUser, Set.of("role-vip"));
        fixture.linkedUuids.add(vipUser);
        bridge.notifyMinecraftChat(vipUser, "Alex", "hi :vip:", 5001L);
        assertEquals(
                "hi <:vip:" + VIP_ID + ">",
                fixture.relayEvents.get(fixture.relayEvents.size() - 1).message());

        int before = fixture.relayEvents.size();
        bridge.notifyMinecraftChat(steve, "Steve", "  \n ", 5002L);
        bridge.notifyMinecraftChat(steve, "Steve", null, 5003L);
        assertEquals(before, fixture.relayEvents.size());
    }

    @Test
    void discordToWebRelayKeepsRegisteredTagsAndDegradesUnknown() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        bridge.notifyDiscordChat(
                null,
                "alice_dc",
                "hey <:pub:" + PUB_ID + "> <a:vip:" + VIP_ID + "> <:ghost:" + UNKNOWN_ID + "> :pub:",
                6000L);
        MapChatBridgeSpi.ChatRelayEvent event = fixture.relayEvents.get(0);
        assertEquals(MapChatBridgeSpi.SOURCE_DISCORD, event.source());
        assertNull(event.senderUuid());
        assertEquals("alice_dc", event.senderName());
        // Tags are canonicalized from the catalog entry (vip is not animated, so no "a:" prefix).
        assertEquals(
                "hey <:pub:" + PUB_ID + "> <:vip:" + VIP_ID + "> :ghost: :pub:",
                event.message());

        bridge.notifyDiscordChat(null, "bob", "a\u0007b\nc", 6001L);
        String controlsStripped =
                fixture.relayEvents.get(fixture.relayEvents.size() - 1).message();
        assertEquals("ab c", controlsStripped);
        assertTrue(controlsStripped.chars().noneMatch(Character::isISOControl));
    }

    @Test
    void snapshotsFilterByAvailabilityAndUsabilityAndCatalogNotifyFires() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        List<MapChatBridgeSpi.EmojiMeta> all = bridge.snapshotAllEmojis();
        assertEquals(List.of(PUB_ID, VIP_ID), all.stream().map(MapChatBridgeSpi.EmojiMeta::id).toList());
        assertEquals("pub", all.get(0).name());
        assertEquals("pub", all.get(0).alias());
        assertFalse(all.get(0).animated());

        UUID stranger = UUID.randomUUID();
        assertEquals(
                List.of(PUB_ID),
                bridge.snapshotUsableEmojisFor(stranger).stream()
                        .map(MapChatBridgeSpi.EmojiMeta::id)
                        .toList());
        assertEquals(
                List.of(PUB_ID),
                bridge.snapshotUsableEmojisFor(null).stream()
                        .map(MapChatBridgeSpi.EmojiMeta::id)
                        .toList());

        UUID vipUser = UUID.randomUUID();
        fixture.rolesByUuid.put(vipUser, Set.of("role-vip"));
        fixture.linkedUuids.add(vipUser);
        assertEquals(
                List.of(PUB_ID, VIP_ID),
                bridge.snapshotUsableEmojisFor(vipUser).stream()
                        .map(MapChatBridgeSpi.EmojiMeta::id)
                        .toList());
        assertEquals(fixture.catalog.catalogVersion(), bridge.emojiCatalogVersion());
        assertFalse(bridge.emojiCatalogVersion().isEmpty());

        List<String> versions = Collections.synchronizedList(new ArrayList<>());
        List<Integer> sizes = Collections.synchronizedList(new ArrayList<>());
        bridge.addEmojiCatalogListener(
                (version, entries) -> {
                    throw new RuntimeException("listener boom");
                });
        bridge.addEmojiCatalogListener(
                (version, entries) -> {
                    versions.add(version);
                    sizes.add(entries.size());
                });
        fixture.catalog.replace(List.of(new EmojiCatalog.Entry("pub", PUB_ID, false)));
        bridge.notifyEmojiCatalogUpdated();
        assertEquals(List.of(bridge.emojiCatalogVersion()), List.copyOf(versions));
        assertEquals(List.of(1), List.copyOf(sizes));
    }

    @Test
    void listenerExceptionIsolationAndRemoval() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        bridge.addChatRelayListener(
                event -> {
                    throw new RuntimeException("boom");
                });
        AtomicInteger extraCalls = new AtomicInteger();
        MapChatBridgeSpi.ChatRelayListener extra = event -> extraCalls.incrementAndGet();
        bridge.addChatRelayListener(extra);

        MapChatBridgeSpi.WebChatSendResult first =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", "hi", 1000L);
        assertTrue(first.accepted());
        assertEquals(1, extraCalls.get());
        assertEquals(1, fixture.relayEvents.size());

        bridge.removeChatRelayListener(extra);
        bridge.removeChatRelayListener(null);
        bridge.addChatRelayListener(null);
        bridge.addEmojiCatalogListener(null);
        bridge.removeEmojiCatalogListener(null);
        assertTrue(bridge.sendFromWeb(UUID.randomUUID(), "Steve", "hi again", 1000L).accepted());
        assertEquals(1, extraCalls.get());
    }

    @Test
    void mcComponentShapeSoundSinkAndDiscordLine() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        UUID uuid = UUID.randomUUID();

        MapChatBridgeSpi.WebChatSendResult result =
                bridge.sendFromWeb(uuid, "Steve", "hi", 4242L);
        assertTrue(result.accepted());
        assertEquals("hi", result.renderedMessage());

        assertEquals(1, fixture.broadcasts.size());
        Component broadcast = fixture.broadcasts.get(0);
        assertEquals("[Web] Steve: hi", plain(broadcast));
        TextComponent prefix = (TextComponent) broadcast.children().get(0);
        assertEquals("[Web] ", prefix.content());
        assertEquals(NamedTextColor.GOLD, prefix.color());
        TextComponent sender = (TextComponent) broadcast.children().get(1);
        assertEquals("Steve", sender.content());

        assertEquals(List.of(uuid), List.copyOf(fixture.soundTargets));
        assertEquals(List.of("web|Steve|hi|4242"), List.copyOf(fixture.sinkLines));
        assertEquals(List.of("[Web] Steve: hi"), List.copyOf(fixture.discordContents));
        MapChatBridgeSpi.ChatRelayEvent event = fixture.relayEvents.get(0);
        assertEquals(MapChatBridgeSpi.SOURCE_WEB, event.source());
        assertEquals(uuid, event.senderUuid());
        assertEquals(4242L, event.timestampMs());
    }

    @Test
    void concurrentDistinctSendersAllAcceptedAndSameSenderBurstCapped() throws Exception {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        int threads = 8;
        int perThread = 25;
        AtomicInteger accepted = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int threadIndex = t;
            futures.add(
                    pool.submit(
                            () -> {
                                start.await();
                                for (int j = 0; j < perThread; j++) {
                                    UUID uuid =
                                            new UUID(
                                                    0L,
                                                    (long) threadIndex * 1000L + j + 1L);
                                    MapChatBridgeSpi.WebChatSendResult result =
                                            bridge.sendFromWeb(uuid, "Steve", "hello", 10_000L);
                                    if (result.accepted()) {
                                        accepted.incrementAndGet();
                                    }
                                }
                                return null;
                            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(threads * perThread, accepted.get());
        assertEquals(threads * perThread, fixture.broadcasts.size());
        assertEquals(threads * perThread, fixture.discordContents.size());
        assertEquals(threads * perThread, fixture.relayEvents.size());

        // Eight threads hammering one sender at one instant still only pass the burst of three.
        Fixture burstFixture = new Fixture();
        DiscordHubMapChatBridge burstBridge = burstFixture.build();
        UUID shared = UUID.randomUUID();
        AtomicInteger burstAccepted = new AtomicInteger();
        ExecutorService burstPool = Executors.newFixedThreadPool(threads);
        CountDownLatch burstStart = new CountDownLatch(1);
        List<Future<?>> burstFutures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            burstFutures.add(
                    burstPool.submit(
                            () -> {
                                burstStart.await();
                                for (int j = 0; j < 10; j++) {
                                    if (burstBridge
                                            .sendFromWeb(shared, "Steve", "spam", 20_000L)
                                            .accepted()) {
                                        burstAccepted.incrementAndGet();
                                    }
                                }
                                return null;
                            }));
        }
        burstStart.countDown();
        for (Future<?> future : burstFutures) {
            future.get(30, TimeUnit.SECONDS);
        }
        burstPool.shutdown();
        assertTrue(burstPool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(3, burstAccepted.get());
    }

    @Test
    void tokenBucketRefillResetsWhenFullSoIdleBurstCannotExceedCap() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        UUID uuid = UUID.randomUUID();
        long t0 = 10_000L;
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "a1", t0).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "a2", t0).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "a3", t0).accepted());

        // Idle 10_999ms: refill would be 5, capped at burst 3, and lastRefill resets to now.
        long t1 = t0 + 10_999L;
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "b1", t1).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "b2", t1).accepted());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "b3", t1).accepted());
        assertEquals(
                "rate_limited", bridge.sendFromWeb(uuid, "Steve", "b4", t1 + 1000L).errorCode());
        // t1+1001 would have gained a token under the old carry-over accounting; must not.
        assertEquals(
                "rate_limited", bridge.sendFromWeb(uuid, "Steve", "b5", t1 + 1001L).errorCode());
        assertTrue(bridge.sendFromWeb(uuid, "Steve", "b6", t1 + 2000L).accepted());
    }

    @Test
    void tokenBucketPruneIsSafeUnderConcurrencyAtCapacity() throws Exception {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        for (int i = 0; i < 10_000; i++) {
            assertTrue(bridge.sendFromWeb(new UUID(0L, i), "U" + i, "hi", 0L).accepted());
        }
        assertEquals(10_000, bridge.trackedTokenBucketCount());

        int threads = 8;
        int perThread = 250;
        AtomicInteger accepted = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int threadIndex = t;
            futures.add(
                    pool.submit(
                            () -> {
                                start.await();
                                for (int j = 0; j < perThread; j++) {
                                    UUID uuid =
                                            new UUID(
                                                    1L,
                                                    (long) threadIndex * 1000L + j + 1L);
                                    if (bridge.sendFromWeb(uuid, "Steve", "hi", 0L).accepted()) {
                                        accepted.incrementAndGet();
                                    }
                                }
                                return null;
                            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(60, TimeUnit.SECONDS);
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        assertEquals(threads * perThread, accepted.get());
        assertTrue(
                bridge.trackedTokenBucketCount() <= 10_000,
                "buckets=" + bridge.trackedTokenBucketCount());
    }

    @Test
    void mutedSupplierFailureFailsClosed() {
        EmojiCatalog catalog = new EmojiCatalog();
        UUID uuid = UUID.randomUUID();
        DiscordHubMapChatBridge bridge =
                new DiscordHubMapChatBridge(
                        catalog,
                        ignored -> Set.of(),
                        ignored -> false,
                        ignored -> false,
                        ignored -> Optional.empty(),
                        (discordId, guildId) -> Optional.empty(),
                        () -> "",
                        () -> {
                            throw new IllegalStateException("config gone");
                        },
                        () -> Set.of(),
                        Logger.getLogger("map-chat-fail-closed-test"));
        assertTrue(bridge.isMutedForChat(uuid));
        assertTrue(bridge.isMutedExcludingBan(uuid));
        MapChatBridgeSpi.WebChatSendResult result =
                bridge.sendFromWeb(uuid, "Steve", "hi", 1000L);
        assertFalse(result.accepted());
        assertEquals("sender_muted", result.errorCode());
    }

    @Test
    void sendFromWebChecksBanExactlyOnceAndExcludingBanIgnoresBan() {
        AtomicInteger banCalls = new AtomicInteger();
        UUID uuid = UUID.randomUUID();
        DiscordHubMapChatBridge bridge =
                new DiscordHubMapChatBridge(
                        new EmojiCatalog(),
                        ignored -> Set.of(),
                        ignored -> false,
                        candidate -> {
                            banCalls.incrementAndGet();
                            return false;
                        },
                        ignored -> Optional.empty(),
                        (discordId, guildId) -> Optional.empty(),
                        () -> "",
                        () -> Set.of(),
                        () -> Set.of(),
                        Logger.getLogger("map-chat-ban-count-test"));
        bridge.setMcBroadcaster(component -> {});
        MapChatBridgeSpi.WebChatSendResult result =
                bridge.sendFromWeb(uuid, "Steve", "hi", 1000L);
        assertTrue(result.accepted());
        assertEquals(1, banCalls.get());
        assertFalse(bridge.isMutedExcludingBan(uuid));

        UUID bannedUuid = UUID.randomUUID();
        DiscordHubMapChatBridge bannedBridge =
                new DiscordHubMapChatBridge(
                        new EmojiCatalog(),
                        ignored -> Set.of(),
                        ignored -> false,
                        candidate -> candidate.equals(bannedUuid),
                        ignored -> Optional.empty(),
                        (discordId, guildId) -> Optional.empty(),
                        () -> "",
                        () -> Set.of(),
                        () -> Set.of(),
                        Logger.getLogger("map-chat-ban-excluding-test"));
        assertTrue(bannedBridge.isMutedForChat(bannedUuid));
        assertFalse(bannedBridge.isMutedExcludingBan(bannedUuid));
    }

    @Test
    void clearAllListenersStopsRelayAndCatalogNotifications() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        AtomicInteger catalogCalls = new AtomicInteger();
        bridge.addEmojiCatalogListener((version, entries) -> catalogCalls.incrementAndGet());

        bridge.clearAllListeners();
        int relayBefore = fixture.relayEvents.size();
        assertTrue(bridge.sendFromWeb(UUID.randomUUID(), "Steve", "hi", 1000L).accepted());
        assertEquals(relayBefore, fixture.relayEvents.size());
        bridge.notifyEmojiCatalogUpdated();
        assertEquals(0, catalogCalls.get());
    }

    @Test
    void canonicalTagUsesCatalogAnimatedFlagOnly() {
        String danceId = "123456789012345681";
        Fixture fixture = new Fixture();
        fixture.catalog.replace(
                List.of(
                        new EmojiCatalog.Entry("pub", PUB_ID, false),
                        new EmojiCatalog.Entry("dance", danceId, true)));
        DiscordHubMapChatBridge bridge = fixture.build();

        // Client-supplied "a:" on a static emoji is normalized away.
        MapChatBridgeSpi.WebChatSendResult staticResult =
                bridge.sendFromWeb(
                        UUID.randomUUID(), "Steve", "hi <a:pub:" + PUB_ID + ">", 1000L);
        assertEquals("hi <:pub:" + PUB_ID + ">", staticResult.renderedMessage());

        // A genuinely animated emoji gains "a:" from the catalog even without the hint.
        MapChatBridgeSpi.WebChatSendResult animatedResult =
                bridge.sendFromWeb(
                        UUID.randomUUID(), "Steve", "hi <:dance:" + danceId + ">", 1000L);
        assertEquals("hi <a:dance:" + danceId + ">", animatedResult.renderedMessage());
    }

    @Test
    void ampCodeRemovalIsIterativeAndDegradedDiscordNamesEscapeMarkdown() {
        Fixture fixture = new Fixture();
        String vipUnderscoreId = "123456789012345682";
        fixture.catalog.replace(
                List.of(
                        new EmojiCatalog.Entry(
                                "my_vip", vipUnderscoreId, false, "my_vip", true, Set.of("role-vip")),
                        new EmojiCatalog.Entry("pub", PUB_ID, false)));
        DiscordHubMapChatBridge bridge = fixture.build();

        MapChatBridgeSpi.WebChatSendResult layered =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", "&&2ahello", 1000L);
        assertTrue(layered.accepted());
        assertEquals("hello", layered.renderedMessage());

        MapChatBridgeSpi.WebChatSendResult result =
                bridge.sendFromWeb(
                        UUID.randomUUID(),
                        "Steve",
                        "hi :my_vip: <:my_vip:" + vipUnderscoreId + "> :hello_world:",
                        1000L);
        assertTrue(result.accepted());
        assertEquals(
                "hi :my_vip: :my_vip: :hello_world:", result.renderedMessage());
        String discord = fixture.discordContents.get(fixture.discordContents.size() - 1);
        assertEquals(
                "[Web] Steve: hi :\u200Bmy\\_vip: :\u200Bmy\\_vip: :hello\\_world:", discord);
    }

    @Test
    void mentionsAfterWordCharactersAreNeutralized() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        UUID uuid = UUID.randomUUID();
        bridge.notifyMinecraftChat(uuid, "Steve", "a@everyone 1@here", 7000L);
        assertEquals(1, fixture.relayEvents.size());
        assertEquals(
                "a@\u200Beveryone 1@\u200Bhere",
                fixture.relayEvents.get(0).message());
    }

    @Test
    void discordToWebMessageMasksSnowflakesCanonicalizesAndTruncates() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();

        bridge.notifyDiscordChat(
                null,
                "alice_dc",
                "hey <@123456789012345678> <@!123456789012345678> <@&111111111111111111>"
                        + " <#222222222222222222> <:wrongname:"
                        + PUB_ID
                        + "> <a:pub:"
                        + PUB_ID
                        + "> <:off:"
                        + OFF_ID
                        + ">",
                8000L);
        assertEquals(
                "hey @user @user @role #channel <:pub:"
                        + PUB_ID
                        + "> <:pub:"
                        + PUB_ID
                        + "> :off:",
                fixture.relayEvents.get(fixture.relayEvents.size() - 1).message());

        bridge.notifyDiscordChat(null, "bob", "x".repeat(600), 8001L);
        String truncated = fixture.relayEvents.get(fixture.relayEvents.size() - 1).message();
        assertEquals(512, truncated.codePointCount(0, truncated.length()));

        bridge.notifyDiscordChat(null, "bob", "あ".repeat(600), 8002L);
        String truncatedMultibyte =
                fixture.relayEvents.get(fixture.relayEvents.size() - 1).message();
        assertEquals(
                512, truncatedMultibyte.codePointCount(0, truncatedMultibyte.length()));
    }

    @Test
    void outboundEchoArrivingBeforeSentCallbackIsSuppressed() {
        Fixture fixture = new Fixture();
        DiscordHubMapChatBridge bridge = fixture.build();
        BidirectionalChatBridge chat = new BidirectionalChatBridge(16);
        DiscordSrvEmojiBridge emojiBridge =
                new DiscordSrvEmojiBridge(
                        Logger.getLogger("map-chat-race-test"),
                        fixture.catalog,
                        chat,
                        PublicChatSink.NONE,
                        Set.of());
        List<MapChatBridgeSpi.ChatRelayEvent> forwarded =
                Collections.synchronizedList(new ArrayList<>());
        emojiBridge.setMapChatNotifier(forwarded::add);
        bridge.setSeenMessageSink(emojiBridge::markMessageSeen);
        AtomicBoolean echoRecorded = new AtomicBoolean(true);
        bridge.setDiscordMainChannelSender(
                (content, onSentMessageId) -> {
                    // Production JDA sender contract: fingerprint first, echo may race ahead,
                    // success callback (message ID registration) runs last.
                    emojiBridge.registerPendingOutboundEcho("chat-1", content);
                    echoRecorded.set(
                            emojiBridge.recordDiscordToGame(
                                    "echo-race-1", content, false, "FuguBot", "bot-dc", "chat-1"));
                    onSentMessageId.accept("echo-race-1");
                    return true;
                });

        MapChatBridgeSpi.WebChatSendResult result =
                bridge.sendFromWeb(UUID.randomUUID(), "Steve", "hello race", 1000L);
        assertTrue(result.accepted());
        assertFalse(echoRecorded.get());
        assertTrue(forwarded.isEmpty());
        assertTrue(
                fixture.relayEvents.stream()
                        .noneMatch(e -> MapChatBridgeSpi.SOURCE_DISCORD.equals(e.source())));
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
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
