package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class JdaEmojiCatalogLoaderTest {
    private static final String SAKURA_GUILD_ID = "111111111111111111";
    private static final String GAME_GUILD_ID = "222222222222222222";
    private static final String UNKNOWN_GUILD_ID = "999999999999999999";

    public static final class FakeRole {
        private final String id;

        FakeRole(String id) {
            this.id = id;
        }

        public String getId() {
            return id;
        }
    }

    public static final class FakeEmote {
        private final String name;
        private final String id;
        private final boolean animated;
        private final boolean available;
        private final List<FakeRole> roles;

        FakeEmote(
                String name,
                String id,
                boolean animated,
                boolean available,
                List<FakeRole> roles) {
            this.name = name;
            this.id = id;
            this.animated = animated;
            this.available = available;
            this.roles = roles;
        }

        public String getName() {
            return name;
        }

        public String getId() {
            return id;
        }

        public boolean isAnimated() {
            return animated;
        }

        public boolean isAvailable() {
            return available;
        }

        public List<FakeRole> getRoles() {
            return roles;
        }
    }

    public static final class FakeGuild {
        private final String id;
        private final List<FakeEmote> emojis;

        FakeGuild(String id, List<FakeEmote> emojis) {
            this.id = id;
            this.emojis = emojis;
        }

        public String getId() {
            return id;
        }

        public List<FakeEmote> getEmojis() {
            return emojis;
        }
    }

    public static final class FakeJda {
        private final List<FakeGuild> guilds;
        private final boolean supportStringLookup;
        private final boolean supportLongLookup;

        FakeJda(List<FakeGuild> guilds, boolean supportStringLookup, boolean supportLongLookup) {
            this.guilds = guilds;
            this.supportStringLookup = supportStringLookup;
            this.supportLongLookup = supportLongLookup;
        }

        public FakeGuild getGuildById(String id) {
            if (!supportStringLookup) {
                return null;
            }
            return guilds.stream().filter(g -> g.getId().equals(id)).findFirst().orElse(null);
        }

        public FakeGuild getGuildById(long id) {
            if (!supportLongLookup) {
                return null;
            }
            String target = Long.toUnsignedString(id);
            return guilds.stream().filter(g -> g.getId().equals(target)).findFirst().orElse(null);
        }

        public List<FakeGuild> getGuilds() {
            return guilds;
        }
    }

    public static final class FakeJdaListOnly {
        private final List<FakeGuild> guilds;

        FakeJdaListOnly(List<FakeGuild> guilds) {
            this.guilds = guilds;
        }

        public List<FakeGuild> getGuilds() {
            return guilds;
        }
    }

    public static final class FakePlugin {
        private final FakeGuild mainGuild;
        private final Object jda;

        FakePlugin(FakeGuild mainGuild, Object jda) {
            this.mainGuild = mainGuild;
            this.jda = jda;
        }

        public FakeGuild getMainGuild() {
            return mainGuild;
        }

        public Object getJda() {
            return jda;
        }
    }

    private static FakeGuild sakuraGuild() {
        return new FakeGuild(
                SAKURA_GUILD_ID,
                List.of(
                        new FakeEmote("sakura_wave", "333333333333333333", false, true, List.of()),
                        new FakeEmote("cherry", "444444444444444444", true, true, List.of())));
    }

    private static FakeGuild gameGuild() {
        return new FakeGuild(
                GAME_GUILD_ID,
                List.of(
                        new FakeEmote(
                                "fugu_dance",
                                "555555555555555555",
                                true,
                                true,
                                List.of(new FakeRole("777777777777777777"))),
                        new FakeEmote("diamond", "666666666666666666", false, true, List.of())));
    }

    @Test
    void blankPinUsesMainGuildOnlyAndNeverFallsBackToAllGuilds() {
        FakeGuild sakura = sakuraGuild();
        FakeGuild game = gameGuild();
        FakeJda jda = new FakeJda(List.of(sakura, game), true, true);

        FakePlugin withMain = new FakePlugin(sakura, jda);
        Optional<List<EmojiCatalog.Entry>> loaded = JdaEmojiCatalogLoader.tryLoadEntries(withMain, "");
        assertTrue(loaded.isPresent());
        assertEquals(
                Set.of("sakura_wave", "cherry"),
                loaded.get().stream().map(EmojiCatalog.Entry::name).collect(java.util.stream.Collectors.toSet()));

        // When mainGuild is null and unpinned, must return Optional.empty() (never scan jda.getGuilds()).
        FakePlugin withoutMain = new FakePlugin(null, jda);
        assertEquals(Optional.empty(), JdaEmojiCatalogLoader.tryLoadEntries(withoutMain, "  "));
    }

    @Test
    void pinnedGuildLoadsOnlyThatGuildAcrossLookupPaths() {
        FakeGuild sakura = sakuraGuild();
        FakeGuild game = gameGuild();

        // Via getGuildById(String)
        FakePlugin stringLookup =
                new FakePlugin(sakura, new FakeJda(List.of(sakura, game), true, false));
        Optional<List<EmojiCatalog.Entry>> gameEntries =
                JdaEmojiCatalogLoader.tryLoadEntries(stringLookup, " " + GAME_GUILD_ID + " ");
        assertTrue(gameEntries.isPresent());
        assertEquals(
                Set.of("fugu_dance", "diamond"),
                gameEntries.get().stream().map(EmojiCatalog.Entry::name).collect(java.util.stream.Collectors.toSet()));
        assertTrue(
                gameEntries.get().stream()
                        .noneMatch(e -> "sakura_wave".equals(e.name()) || "cherry".equals(e.name())));
        EmojiCatalog.Entry dance =
                gameEntries.get().stream()
                        .filter(e -> "fugu_dance".equals(e.name()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(Set.of("777777777777777777"), dance.allowedRoleIds());

        // Via getGuildById(long)
        FakePlugin longLookup =
                new FakePlugin(sakura, new FakeJda(List.of(sakura, game), false, true));
        Optional<List<EmojiCatalog.Entry>> longEntries =
                JdaEmojiCatalogLoader.tryLoadEntries(longLookup, GAME_GUILD_ID);
        assertTrue(longEntries.isPresent());
        assertEquals(2, longEntries.get().size());

        // Via getGuilds() scan when getGuildById is absent
        FakePlugin listScanLookup =
                new FakePlugin(sakura, new FakeJdaListOnly(List.of(sakura, game)));
        Optional<List<EmojiCatalog.Entry>> scanEntries =
                JdaEmojiCatalogLoader.tryLoadEntries(listScanLookup, GAME_GUILD_ID);
        assertTrue(scanEntries.isPresent());
        assertEquals(
                Set.of("fugu_dance", "diamond"),
                scanEntries.get().stream().map(EmojiCatalog.Entry::name).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void unknownOrInvalidPinnedGuildIsFailClosedEmpty() {
        FakeGuild sakura = sakuraGuild();
        FakeGuild game = gameGuild();
        FakePlugin plugin = new FakePlugin(sakura, new FakeJda(List.of(sakura, game), true, true));

        assertEquals(Optional.of(List.of()), JdaEmojiCatalogLoader.tryLoadEntries(plugin, UNKNOWN_GUILD_ID));
        assertEquals(Optional.of(List.of()), JdaEmojiCatalogLoader.tryLoadEntries(plugin, "not-a-snowflake"));
        assertEquals(Optional.of(List.of()), JdaEmojiCatalogLoader.tryLoadEntries(plugin, "12345"));
        assertEquals(Optional.of(List.of()), JdaEmojiCatalogLoader.tryLoadEntries(plugin, "123456789012345678901"));
    }

    @Test
    void nullJdaWithPinnedGuildReturnsEmptyOptionalForRetry() {
        FakePlugin jdaNull = new FakePlugin(sakuraGuild(), null);
        assertEquals(Optional.empty(), JdaEmojiCatalogLoader.tryLoadEntries(jdaNull, GAME_GUILD_ID));
        assertEquals(Optional.empty(), JdaEmojiCatalogLoader.tryLoadEntries(null, GAME_GUILD_ID));
    }

    public static final class StrictSnowflakeJda {
        public FakeGuild getGuildById(String id) {
            Long.parseUnsignedLong(id);
            return null;
        }
    }

    @Test
    void unsigned64BitOverflow20DigitIdIsFailClosedEmpty() {
        assertTrue(JdaEmojiCatalogLoader.isValidGuildSnowflake("18446744073709551615"));
        assertFalse(JdaEmojiCatalogLoader.isValidGuildSnowflake("18446744073709551616"));
        assertFalse(JdaEmojiCatalogLoader.isValidGuildSnowflake("99999999999999999999"));

        FakePlugin strictPlugin = new FakePlugin(sakuraGuild(), new StrictSnowflakeJda());
        assertEquals(
                Optional.of(List.of()),
                JdaEmojiCatalogLoader.tryLoadEntries(strictPlugin, "99999999999999999999"));
        assertEquals(
                Optional.of(List.of()),
                JdaEmojiCatalogLoader.tryLoadEntries(strictPlugin, "18446744073709551616"));
    }
}
