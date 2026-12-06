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
    void messageFactoriesFormatExpectedColorsAndJapaneseCopy() {
        EventLogMessage first =
                EventLogMessage.firstJoin("fugubot1", "https://example.com/avatar.png");
        assertTrue(first.embed());
        assertEquals(EventLogMessage.COLOR_FIRST_JOIN, first.colorRgb());
        assertEquals("fugubot1 さんがサーバーに初参加です", first.authorName());
        assertEquals("https://example.com/avatar.png", first.authorIconUrl());

        EventLogMessage join = EventLogMessage.join("fugubot1", null);
        assertEquals(EventLogMessage.COLOR_JOIN, join.colorRgb());
        assertEquals("fugubot1 さんがサーバーに参加しました", join.authorName());
        assertNull(join.authorIconUrl());

        EventLogMessage leave = EventLogMessage.leave("fugubot1", "http://example.com/a.png");
        assertEquals(EventLogMessage.COLOR_LEAVE, leave.colorRgb());
        assertEquals("fugubot1 さんがサーバーから退出しました", leave.authorName());

        EventLogMessage adv = EventLogMessage.achievement("fugubot1", "石器時代", null);
        assertEquals(EventLogMessage.COLOR_ACHIEVEMENT, adv.colorRgb());
        assertEquals("fugubot1 は進捗「石器時代」を達成した！", adv.authorName());

        EventLogMessage advBlank = EventLogMessage.achievement("fugubot1", "   ", null);
        assertEquals("fugubot1 は進捗を達成した！", advBlank.authorName());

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
