package dev.fugu.discord.hub.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class EventLogConfigAndMessageTest {

    private static final String VALID_CHANNEL = "123456789012345678";

    @Test
    void blankConfigIsDisabledAndNeverSuppressesDiscordSrv() {
        YamlConfiguration yaml = new YamlConfiguration();
        EventLogConfig cfg = EventLogConfig.fromSection(yaml);
        assertFalse(cfg.configured());
        assertFalse(cfg.validSnowflake());
        assertFalse(cfg.active());
        assertTrue(cfg.malformedWarning().isEmpty());
        for (EventLogMessage.EventKind kind : EventLogMessage.EventKind.values()) {
            assertFalse(cfg.enabled(kind));
            assertFalse(cfg.shouldSuppressDiscordSrv(kind));
        }
    }

    @Test
    void validConfigHonorsAllEventFlagsAndTrimsWhitespace() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set(EventLogConfig.KEY_CHANNEL_ID, "  " + VALID_CHANNEL + "  ");
        yaml.set(EventLogConfig.KEY_JOIN, true);
        yaml.set(EventLogConfig.KEY_FIRST_JOIN, false);
        yaml.set(EventLogConfig.KEY_LEAVE, true);
        yaml.set(EventLogConfig.KEY_DEATH, false);
        yaml.set(EventLogConfig.KEY_ACHIEVEMENT, true);
        yaml.set(EventLogConfig.KEY_SERVER_LIFECYCLE, false);

        EventLogConfig cfg = EventLogConfig.fromSection(yaml);
        assertEquals(VALID_CHANNEL, cfg.channelId());
        assertTrue(cfg.configured());
        assertTrue(cfg.validSnowflake());
        assertTrue(cfg.active());
        assertTrue(cfg.malformedWarning().isEmpty());
        assertTrue(cfg.enabled(EventLogMessage.EventKind.JOIN));
        assertFalse(cfg.enabled(EventLogMessage.EventKind.FIRST_JOIN));
        assertTrue(cfg.enabled(EventLogMessage.EventKind.LEAVE));
        assertFalse(cfg.enabled(EventLogMessage.EventKind.DEATH));
        assertTrue(cfg.enabled(EventLogMessage.EventKind.ACHIEVEMENT));
        assertFalse(cfg.enabled(EventLogMessage.EventKind.SERVER_STARTUP));
        assertFalse(cfg.enabled(EventLogMessage.EventKind.SERVER_SHUTDOWN));
        assertFalse(cfg.shouldSuppressDiscordSrv(EventLogMessage.EventKind.DEATH));
        assertTrue(cfg.shouldSuppressDiscordSrv(EventLogMessage.EventKind.ACHIEVEMENT));
        assertFalse(cfg.toString().contains(VALID_CHANNEL));
    }

    @Test
    void malformedSnowflakeFailsClosedAndNeverLeaksRawIdInWarning() {
        String[] badIds = {
            "not-a-snowflake",
            "1234567890123456",
            "99999999999999999999",
            "12345678901234567a",
            "1234567890123 45678"
        };
        for (String bad : badIds) {
            EventLogConfig cfg = new EventLogConfig(bad, true, true, true, true, true, true);
            assertTrue(cfg.configured(), bad);
            assertFalse(cfg.validSnowflake(), bad);
            assertFalse(cfg.active(), bad);
            assertFalse(cfg.enabled(EventLogMessage.EventKind.JOIN), bad);
            // Fail-closed: still suppresses DiscordSRV default chat channel posts
            assertTrue(cfg.shouldSuppressDiscordSrv(EventLogMessage.EventKind.ACHIEVEMENT), bad);
            assertTrue(cfg.shouldSuppressDiscordSrv(EventLogMessage.EventKind.DEATH), bad);
            assertTrue(cfg.malformedWarning().isPresent(), bad);
            assertFalse(cfg.malformedWarning().get().contains(bad.strip()), bad);
        }
    }

    @Test
    void perKindChannelsResolveExplicitOverrideElseBaseAndBlankUsesBase() {
        String joinChannel = "123456789012345679";
        String deathChannel = "123456789012345680";
        EventLogConfig cfg =
                new EventLogConfig(
                        VALID_CHANNEL, true, true, true, true, true, true,
                        joinChannel, deathChannel, "", "");
        assertEquals(
                java.util.Optional.of(joinChannel),
                cfg.channelFor(EventLogMessage.EventKind.JOIN));
        assertEquals(
                java.util.Optional.of(joinChannel),
                cfg.channelFor(EventLogMessage.EventKind.FIRST_JOIN));
        assertEquals(
                java.util.Optional.of(joinChannel),
                cfg.channelFor(EventLogMessage.EventKind.LEAVE));
        assertEquals(
                java.util.Optional.of(deathChannel),
                cfg.channelFor(EventLogMessage.EventKind.DEATH));
        // Blank per-kind falls back to the valid base channel only.
        assertEquals(
                java.util.Optional.of(VALID_CHANNEL),
                cfg.channelFor(EventLogMessage.EventKind.ACHIEVEMENT));
        assertEquals(
                java.util.Optional.of(VALID_CHANNEL),
                cfg.channelFor(EventLogMessage.EventKind.SERVER_SHUTDOWN));
        assertTrue(cfg.enabled(EventLogMessage.EventKind.DEATH));
        assertTrue(cfg.malformedWarning().isEmpty());
    }

    @Test
    void malformedExplicitPerKindFailsClosedWithoutBaseFallback() {
        EventLogConfig cfg =
                new EventLogConfig(
                        VALID_CHANNEL, true, true, true, true, true, true,
                        "bad-join-channel", "", "", "");
        assertTrue(cfg.channelFor(EventLogMessage.EventKind.JOIN).isEmpty());
        assertTrue(cfg.channelFor(EventLogMessage.EventKind.FIRST_JOIN).isEmpty());
        assertFalse(cfg.enabled(EventLogMessage.EventKind.JOIN));
        assertTrue(cfg.malformedFor(EventLogMessage.EventKind.JOIN));
        // Fail-closed: DiscordSRV default posts stay suppressed for the join group.
        assertTrue(cfg.shouldSuppressDiscordSrv(EventLogMessage.EventKind.JOIN));
        assertTrue(cfg.shouldSuppressDiscordSrv(EventLogMessage.EventKind.LEAVE));
        // Other kinds still resolve to the base channel.
        assertEquals(
                java.util.Optional.of(VALID_CHANNEL),
                cfg.channelFor(EventLogMessage.EventKind.DEATH));
        assertTrue(cfg.malformedWarning().isPresent());
        assertTrue(
                cfg.malformedWarning().get().contains(EventLogConfig.KEY_CHANNEL_JOIN_ID));
        assertFalse(cfg.malformedWarning().get().contains("bad-join-channel"));
        assertFalse(cfg.toString().contains("bad-join-channel"));
    }

    @Test
    void validPerKindChannelActivatesGroupWhenBaseBlankOrMalformed() {
        String lifecycleChannel = "123456789012345681";
        EventLogConfig blankBase =
                new EventLogConfig("", true, true, true, true, true, true, "", "", "", lifecycleChannel);
        assertTrue(blankBase.configured());
        assertTrue(blankBase.active());
        assertTrue(blankBase.enabled(EventLogMessage.EventKind.SERVER_STARTUP));
        assertTrue(blankBase.channelFor(EventLogMessage.EventKind.JOIN).isEmpty());
        assertFalse(blankBase.enabled(EventLogMessage.EventKind.JOIN));

        EventLogConfig malformedBase =
                new EventLogConfig(
                        "bad-base", true, true, true, true, true, true, "", "", "", lifecycleChannel);
        // Unified semantics: validSnowflake tracks any resolvable kind group, base validity is
        // available separately via baseValidSnowflake().
        assertTrue(malformedBase.validSnowflake());
        assertFalse(malformedBase.baseValidSnowflake());
        assertTrue(malformedBase.active());
        assertTrue(malformedBase.enabled(EventLogMessage.EventKind.SERVER_SHUTDOWN));
        // Join group has only the malformed base: fail closed but still suppress DiscordSRV posts.
        assertTrue(malformedBase.channelFor(EventLogMessage.EventKind.JOIN).isEmpty());
        assertTrue(malformedBase.shouldSuppressDiscordSrv(EventLogMessage.EventKind.JOIN));
        assertTrue(malformedBase.malformedFor(EventLogMessage.EventKind.JOIN));
        assertFalse(malformedBase.malformedFor(EventLogMessage.EventKind.SERVER_STARTUP));
    }

    @Test
    void legacyConstructorHasBlankPerKindChannelsAndMatchesCanonicalShape() {
        EventLogConfig legacy = new EventLogConfig(VALID_CHANNEL, true, false, true, false, true, false);
        assertEquals("", legacy.joinChannelId());
        assertEquals("", legacy.deathChannelId());
        assertEquals("", legacy.achievementChannelId());
        assertEquals("", legacy.lifecycleChannelId());
        assertEquals(
                java.util.Optional.of(VALID_CHANNEL),
                legacy.channelFor(EventLogMessage.EventKind.JOIN));
        assertTrue(legacy.configuredFor(EventLogMessage.EventKind.DEATH));
    }

    @Test
    void fromSectionReadsPerKindChannelIdsAndTrimsThem() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set(EventLogConfig.KEY_CHANNEL_ID, VALID_CHANNEL);
        yaml.set(EventLogConfig.KEY_CHANNEL_JOIN_ID, "  123456789012345679  ");
        yaml.set(EventLogConfig.KEY_CHANNEL_DEATH_ID, "");
        yaml.set(EventLogConfig.KEY_CHANNEL_ACHIEVEMENT_ID, "123456789012345680");
        yaml.set(EventLogConfig.KEY_CHANNEL_LIFECYCLE_ID, "123456789012345681");
        EventLogConfig cfg = EventLogConfig.fromSection(yaml);
        assertEquals("123456789012345679", cfg.joinChannelId());
        assertEquals("", cfg.deathChannelId());
        assertEquals("123456789012345680", cfg.achievementChannelId());
        assertEquals("123456789012345681", cfg.lifecycleChannelId());
        assertFalse(cfg.toString().contains("123456789012345679"));
    }

    @Test
    void messageFactoriesFormatExpectedColorsAndJapaneseCopy() {
        EventLogMessage first =
                EventLogMessage.firstJoin("fugubot1", "https://example.com/avatar.png");
        assertTrue(first.embed());
        assertEquals(EventLogMessage.COLOR_FIRST_JOIN, first.colorRgb());
        assertEquals("fugubot1 さんが初参加しました", first.authorName());
        assertEquals("https://example.com/avatar.png", first.authorIconUrl());

        EventLogMessage join = EventLogMessage.join("fugubot1", null);
        assertEquals(EventLogMessage.COLOR_JOIN, join.colorRgb());
        assertEquals("fugubot1 さんが参加しました", join.authorName());
        assertNull(join.authorIconUrl());

        EventLogMessage leave = EventLogMessage.leave("fugubot1", "http://example.com/a.png");
        assertEquals(EventLogMessage.COLOR_LEAVE, leave.colorRgb());
        assertEquals("fugubot1 さんが退出しました", leave.authorName());

        EventLogMessage adv = EventLogMessage.achievement("fugubot1", "石器時代", null);
        assertEquals(EventLogMessage.COLOR_ACHIEVEMENT, adv.colorRgb());
        assertEquals("fugubot1 さんが進捗「石器時代」を達成しました", adv.authorName());

        EventLogMessage advBlank = EventLogMessage.achievement("fugubot1", "   ", null);
        assertEquals("fugubot1 さんが進捗を達成しました", advBlank.authorName());

        EventLogMessage death = EventLogMessage.death("\u00A7cfugubot1 は高い所から落ちた", null);
        assertNotNull(death);
        assertEquals(EventLogMessage.COLOR_DEATH, death.colorRgb());
        assertEquals("fugubot1 は高い所から落ちた", death.authorName());
        assertNull(EventLogMessage.death("   \n\t ", null));

        EventLogMessage up = EventLogMessage.serverStartup();
        assertFalse(up.embed());
        assertEquals(":white_check_mark: **サーバーが起動しました**", up.plainContent());

        EventLogMessage down = EventLogMessage.serverShutdown();
        assertFalse(down.embed());
        assertEquals(":octagonal_sign: **サーバーが停止しました**", down.plainContent());
    }

    @Test
    void sanitizeTextStripsControlsAndClampsWithoutSplittingSurrogatePairs() {
        String dirty = "\u00A7aHello\r\n\tWorld\u0000  Test";
        assertEquals("Hello World Test", EventLogMessage.sanitizeText(dirty, 64));

        // 254 'a' chars + 2-char surrogate emoji (😀) + trailing 'z' -> total 257 UTF-16 chars
        String withSurrogate = "a".repeat(254) + "\uD83D\uDE00" + "z";
        String clamped = EventLogMessage.sanitizeText(withSurrogate, 256);
        assertTrue(clamped.length() <= 256);
        assertTrue(clamped.endsWith("\u2026"));
        assertFalse(Character.isHighSurrogate(clamped.charAt(clamped.length() - 2)));
    }

    @Test
    void sanitizeAvatarUrlAcceptsOnlyCleanHttpAndHttpsUrls() {
        assertEquals(
                "https://cravatar.eu/helmavatar/uuid/128.png",
                EventLogMessage.sanitizeAvatarUrl("  https://cravatar.eu/helmavatar/uuid/128.png  "));
        assertEquals("http://127.0.0.1/a.png", EventLogMessage.sanitizeAvatarUrl("http://127.0.0.1/a.png"));
        assertNull(EventLogMessage.sanitizeAvatarUrl(null));
        assertNull(EventLogMessage.sanitizeAvatarUrl(""));
        assertNull(EventLogMessage.sanitizeAvatarUrl("https://"));
        assertNull(EventLogMessage.sanitizeAvatarUrl("http://"));
        assertNull(EventLogMessage.sanitizeAvatarUrl("https:///"));
        assertNull(EventLogMessage.sanitizeAvatarUrl("javascript:alert(1)"));
        assertNull(EventLogMessage.sanitizeAvatarUrl("file:///etc/passwd"));
        assertNull(EventLogMessage.sanitizeAvatarUrl("https://example.com/a b.png"));
        assertNull(EventLogMessage.sanitizeAvatarUrl("https://example.com/a\nb.png"));
        assertNull(EventLogMessage.sanitizeAvatarUrl("https://example.com/" + "a".repeat(2005)));
    }
}
