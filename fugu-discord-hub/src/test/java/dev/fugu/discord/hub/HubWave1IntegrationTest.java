package dev.fugu.discord.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.summary.LifeKind;
import dev.fugu.companion.protocol.NoticeS2C;
import dev.fugu.discord.hub.chat.ChatSoundService;
import dev.fugu.discord.hub.chat.DiscordEmojiWireCodec;
import dev.fugu.discord.hub.chat.EmojiCatalog;
import dev.fugu.discord.hub.chat.LinkedChatFormatter;
import dev.fugu.discord.hub.link.AllowlistDiscordLinkSource;
import dev.fugu.discord.hub.link.DiscordLinkGate;
import dev.fugu.discord.hub.link.RequiredLinkJoinListener;
import dev.fugu.discord.hub.summary.AbsenceTracker;
import dev.fugu.discord.hub.summary.ChatLog;
import dev.fugu.discord.hub.summary.LifeLog;
import dev.fugu.discord.hub.summary.SummarySent;
import com.destroystokyo.paper.profile.PlayerProfile;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HubWave1IntegrationTest {
    @TempDir Path temp;

    @Test
    void companionChatSoundNoticeEncodesAndDecodes() {
        byte[] encoded = FuguDiscordHubPlugin.encodeCompanionChatSoundNotice();
        NoticeS2C decoded = NoticeS2C.decode(encoded);
        assertEquals("chat_sound", decoded.noticeType());
        assertEquals("chat", decoded.message());
        assertEquals("", decoded.currencyIdOrEmpty());
        assertTrue(decoded.deltaMinor().isEmpty());
    }

    @Test
    void injectedDiscordComponentRendersEmojisAndHidesSnowflakeSender() {
        EmojiCatalog catalog = new EmojiCatalog();
        String blobId = "123456789012345678";
        FuguDiscordHubPlugin.injectEmojiIntoCatalog(catalog, "blobcat", blobId, false);

        Component rendered =
                FuguDiscordHubPlugin.formatInjectedDiscordComponent(
                        "EmojiBot", "<:" + "blobcat:" + blobId + "> :x: hello", catalog);
        String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
        assertEquals("EmojiBot: :blobcat: \u274C hello", plain);

        TextComponent emojiComp =
                findByInsertion(rendered, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + blobId + ":blobcat");
        assertNotNull(emojiComp);
        assertEquals(":blobcat:", emojiComp.content());
        assertNotNull(emojiComp.hoverEvent());

        Component snowflakeSender =
                FuguDiscordHubPlugin.formatInjectedDiscordComponent(
                        "606298990576664596", "hi :x:", catalog);
        String safePlain = PlainTextComponentSerializer.plainText().serialize(snowflakeSender);
        assertEquals("Discord: hi \u274C", safePlain);
        assertFalse(safePlain.contains("606298990576664596"));
    }

    @Test
    void injectedDiscordComponentResolvesDuplicateNameAndNormalizesSnowflakeInOnePass() {
        EmojiCatalog catalog = new EmojiCatalog();
        String id1 = "111111111111111111";
        String id2 = "222222222222222222";
        catalog.replace(
                java.util.List.of(
                        new EmojiCatalog.Entry("blob", id1, false),
                        new EmojiCatalog.Entry("blob", id2, false)));

        Component rendered =
                FuguDiscordHubPlugin.formatInjectedDiscordComponent(
                        "606298990576664596",
                        "<:blob:" + id2 + "> :x: \uD83D\uDC4D\uD83C\uDFFB",
                        catalog);
        String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
        assertEquals("Discord: :blob_2: \u274C :thumbsup:", plain);

        TextComponent emojiComp =
                findByInsertion(rendered, LinkedChatFormatter.EMOJI_INSERTION_PREFIX + id2 + ":blob_2");
        assertNotNull(emojiComp);
        assertEquals(":blob_2:", emojiComp.content());
        assertNotNull(emojiComp.hoverEvent());
    }

    @Test
    void requiredLinkJoinListenerUsesJapaneseLinkKickMessage() {
        AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
        DiscordLinkGate gate = new DiscordLinkGate(true, source);
        RequiredLinkJoinListener listener =
                new RequiredLinkJoinListener(Logger.getLogger("prelogin-test"), gate);

        UUID unlinked = UUID.randomUUID();
        AsyncPlayerPreLoginEvent denied =
                new AsyncPlayerPreLoginEvent(
                        "TestBot",
                        InetAddress.getLoopbackAddress(),
                        InetAddress.getLoopbackAddress(),
                        unlinked,
                        false,
                        profileProxy("TestBot", unlinked));
        listener.onPreLogin(denied);
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, denied.getLoginResult());
        assertEquals(
                HubTexts.LINK_KICK,
                PlainTextComponentSerializer.plainText().serialize(denied.kickMessage()));

        UUID linked = UUID.randomUUID();
        source.put(linked, "123456789012345678");
        AsyncPlayerPreLoginEvent allowed =
                new AsyncPlayerPreLoginEvent(
                        "TestBot2",
                        InetAddress.getLoopbackAddress(),
                        InetAddress.getLoopbackAddress(),
                        linked,
                        false,
                        profileProxy("TestBot2", linked));
        listener.onPreLogin(allowed);
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, allowed.getLoginResult());
    }

    private static PlayerProfile profileProxy(String name, UUID id) {
        return (PlayerProfile)
                Proxy.newProxyInstance(
                        PlayerProfile.class.getClassLoader(),
                        new Class<?>[] {PlayerProfile.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getId" -> id;
                                    case "getName" -> name;
                                    default -> null;
                                });
    }

    @Test
    void clampEmojiLimitsEnforcesSpecBounds() {
        assertEquals(1, FuguDiscordHubPlugin.clampEmojiMaxFps(0));
        assertEquals(1, FuguDiscordHubPlugin.clampEmojiMaxFps(-5));
        assertEquals(10, FuguDiscordHubPlugin.clampEmojiMaxFps(10));
        assertEquals(15, FuguDiscordHubPlugin.clampEmojiMaxFps(15));
        assertEquals(15, FuguDiscordHubPlugin.clampEmojiMaxFps(60));

        assertEquals(1, FuguDiscordHubPlugin.clampEmojiMaxFrames(0));
        assertEquals(16, FuguDiscordHubPlugin.clampEmojiMaxFrames(16));
        assertEquals(32, FuguDiscordHubPlugin.clampEmojiMaxFrames(32));
        assertEquals(32, FuguDiscordHubPlugin.clampEmojiMaxFrames(128));
    }

    @Test
    void injectEmojiValidatesUpdatesCatalogVersionAndRoundTripsWireCodec() {
        EmojiCatalog catalog = new EmojiCatalog();
        assertEquals(-1, FuguDiscordHubPlugin.injectEmojiIntoCatalog(catalog, "a", "123456789012345678", false));
        assertEquals(-1, FuguDiscordHubPlugin.injectEmojiIntoCatalog(catalog, "ok_name", "123", false));
        assertTrue(catalog.all().isEmpty());

        String initialVersion = catalog.catalogVersion();
        int count1 =
                FuguDiscordHubPlugin.injectEmojiIntoCatalog(
                        catalog, "fugutest", "123456789012345678", false);
        assertEquals(1, count1);
        String v1 = catalog.catalogVersion();
        assertNotEquals(initialVersion, v1);

        // Updating the same ID replaces in place rather than duplicating.
        int count2 =
                FuguDiscordHubPlugin.injectEmojiIntoCatalog(
                        catalog, "fugutest", "123456789012345678", true);
        assertEquals(1, count2);
        assertNotEquals(v1, catalog.catalogVersion());

        DiscordEmojiWireCodec.CatalogPayload payload =
                DiscordEmojiWireCodec.buildPayload(catalog, Set.of(), false, true, 15, 32);
        DiscordEmojiWireCodec.CatalogPayload decoded =
                DiscordEmojiWireCodec.decode(DiscordEmojiWireCodec.encode(payload));
        assertEquals(1, decoded.emojis().size());
        assertEquals("fugutest", decoded.emojis().get(0).alias());
        assertTrue(decoded.emojis().get(0).animated());
        assertTrue(decoded.animatedDefault());
        assertEquals(15, decoded.maxFps());
        assertEquals(32, decoded.maxFrames());
    }

    @Test
    void resolveDiscordUsernamePrefersConfigAndRejectsSnowflakes() {
        UUID playerId = UUID.randomUUID();
        String snowflake = "606298990576664596";
        AllowlistDiscordLinkSource source = new AllowlistDiscordLinkSource();
        source.put(playerId, snowflake);

        Map<String, String> overrides =
                Map.of(
                        "discord-usernames." + playerId, "override_name",
                        "discord-usernames." + snowflake, "by_snowflake");
        assertEquals(
                Optional.of("override_name"),
                FuguDiscordHubPlugin.resolveDiscordUsername(
                        playerId, source, overrides::get, id -> Optional.of("jda_user")));

        // Config override containing a snowflake must be ignored in favor of JDA lookup.
        Map<String, String> badOverride = Map.of("discord-usernames." + playerId, snowflake);
        assertEquals(
                Optional.of("jda_user"),
                FuguDiscordHubPlugin.resolveDiscordUsername(
                        playerId, source, badOverride::get, id -> Optional.of("jda_user")));

        // JDA returning a snowflake must also be rejected.
        assertEquals(
                Optional.empty(),
                FuguDiscordHubPlugin.resolveDiscordUsername(
                        playerId, source, k -> null, id -> Optional.of(snowflake)));
    }

    @Test
    void asyncSummaryLogsAndChatSoundPersistOnFlushAndClose() throws Exception {
        Logger logger = Logger.getLogger("wave1-integration-test");
        UUID playerId = UUID.randomUUID();
        long now = System.currentTimeMillis();

        Path chatPath = temp.resolve("chat-log.tsv");
        Path lifePath = temp.resolve("life-log.tsv");
        Path quitPath = temp.resolve("last-quit.tsv");
        Path sentPath = temp.resolve("summary-sent.tsv");
        Path soundPath = temp.resolve("chatsound-prefs.tsv");

        ChatLog chatLog = new ChatLog(chatPath, 24, 65536, logger, true);
        LifeLog lifeLog = new LifeLog(lifePath, 24, 65536, Set.of(LifeKind.ACHIEVEMENT), logger, true);
        AbsenceTracker absence = new AbsenceTracker(quitPath, logger, true);
        SummarySent sent = new SummarySent(sentPath, logger, true);
        ChatSoundService sound = new ChatSoundService(500L, soundPath, logger);

        chatLog.append("mc", "fugubot1", "hello wave1", now);
        lifeLog.record(playerId, LifeKind.ACHIEVEMENT, "diamond", now);
        absence.markQuit(playerId, now);
        sent.mark(playerId, now);
        assertFalse(sound.toggle(playerId));

        chatLog.flushSync();
        chatLog.close();
        lifeLog.flushSync();
        lifeLog.close();
        absence.flushSync();
        absence.close();
        sent.flushSync();
        sent.close();
        sound.close();

        assertTrue(Files.isRegularFile(chatPath));
        assertTrue(Files.readString(chatPath).contains("hello wave1"));
        assertTrue(Files.isRegularFile(lifePath));
        assertTrue(Files.isRegularFile(quitPath));
        assertTrue(Files.isRegularFile(sentPath));
        assertTrue(Files.isRegularFile(soundPath));

        ChatSoundService reloaded = new ChatSoundService(500L, soundPath, logger);
        reloaded.load();
        assertFalse(reloaded.isEnabled(playerId));
        reloaded.close();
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
}
