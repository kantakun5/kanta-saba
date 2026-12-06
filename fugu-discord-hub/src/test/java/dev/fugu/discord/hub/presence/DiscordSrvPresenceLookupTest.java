package dev.fugu.discord.hub.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class DiscordSrvPresenceLookupTest {
    public static final class FakeRole {
        private final String id;

        FakeRole(String id) {
            this.id = id;
        }

        public String getId() {
            return id;
        }
    }

    public static final class FakeMember {
        private final String status;
        private final List<FakeRole> roles;

        FakeMember(String status, List<FakeRole> roles) {
            this.status = status;
            this.roles = roles;
        }

        public String getOnlineStatus() {
            return status;
        }

        public List<FakeRole> getRoles() {
            return roles;
        }
    }

    public static final class FakeGuild {
        private final String id;
        private final FakeMember member;

        FakeGuild(FakeMember member) {
            this("111111111111111111", member);
        }

        FakeGuild(String id, FakeMember member) {
            this.id = id;
            this.member = member;
        }

        public String getId() {
            return id;
        }

        public FakeMember getMember(FakeUser user) {
            return member;
        }

        public FakeMember getMemberById(String id) {
            return member;
        }
    }

    public static final class FakeUser {
        private final String name;
        private final List<FakeGuild> mutualGuilds;

        FakeUser(String name, List<FakeGuild> mutualGuilds) {
            this.name = name;
            this.mutualGuilds = mutualGuilds;
        }

        public String getName() {
            return name;
        }

        public List<FakeGuild> getMutualGuilds() {
            return mutualGuilds;
        }
    }

    public static final class FakeJda {
        private final FakeUser user;
        private final List<FakeGuild> guilds;

        FakeJda(FakeUser user) {
            this(user, List.of());
        }

        FakeJda(FakeUser user, List<FakeGuild> guilds) {
            this.user = user;
            this.guilds = guilds;
        }

        public FakeUser getUserById(String id) {
            return user;
        }

        public FakeGuild getGuildById(String id) {
            return guilds.stream().filter(g -> g.getId().equals(id)).findFirst().orElse(null);
        }

        public List<FakeGuild> getGuilds() {
            return guilds;
        }
    }

    public static final class FakeAccountLinkManager {
        private final UUID uuid;

        FakeAccountLinkManager(UUID uuid) {
            this.uuid = uuid;
        }

        public UUID getUuid(String discordId) {
            return uuid;
        }
    }

    public static final class FakePlugin {
        private final FakeJda jda;
        private final FakeGuild mainGuild;
        private final FakeAccountLinkManager alm;

        FakePlugin(FakeJda jda, FakeGuild mainGuild, FakeAccountLinkManager alm) {
            this.jda = jda;
            this.mainGuild = mainGuild;
            this.alm = alm;
        }

        public FakeJda getJda() {
            return jda;
        }

        public FakeGuild getMainGuild() {
            return mainGuild;
        }

        public FakeAccountLinkManager getAccountLinkManager() {
            return alm;
        }
    }

    @Test
    void prefersMainGuildAndFallsBackToMutualGuilds() {
        FakeGuild mainGuild = new FakeGuild(new FakeMember("DO_NOT_DISTURB", List.of()));
        FakeGuild mutualGuild = new FakeGuild(new FakeMember("ONLINE", List.of()));
        FakeUser user = new FakeUser("alice_dc", List.of(mutualGuild));
        FakePlugin withMain =
                new FakePlugin(new FakeJda(user), mainGuild, new FakeAccountLinkManager(null));
        DiscordSrvPresenceLookup preferred =
                new DiscordSrvPresenceLookup(Logger.getLogger("presence-test-1"), () -> withMain);
        assertEquals(
                Optional.of(PresenceBridge.DiscordPresence.DND),
                preferred.lookup("606298990576664596"));

        FakePlugin withoutMain =
                new FakePlugin(new FakeJda(user), null, new FakeAccountLinkManager(null));
        DiscordSrvPresenceLookup fallback =
                new DiscordSrvPresenceLookup(
                        Logger.getLogger("presence-test-2"), () -> withoutMain);
        assertEquals(
                Optional.of(PresenceBridge.DiscordPresence.ONLINE),
                fallback.lookup("606298990576664596"));
    }

    @Test
    void lookupHelpersReturnSafeValuesAndRejectSnowflakeUsernames() {
        UUID expectedUuid = UUID.randomUUID();
        FakeGuild mainGuild =
                new FakeGuild(
                        new FakeMember(
                                "ONLINE", List.of(new FakeRole("111"), new FakeRole("222"))));
        FakeUser normalUser = new FakeUser("alice_friend", List.of());
        FakePlugin plugin =
                new FakePlugin(
                        new FakeJda(normalUser),
                        mainGuild,
                        new FakeAccountLinkManager(expectedUuid));
        DiscordSrvPresenceLookup lookup =
                new DiscordSrvPresenceLookup(Logger.getLogger("presence-test-3"), () -> plugin);

        assertEquals(Optional.of("alice_friend"), lookup.lookupUsername("606298990576664596"));
        assertEquals(Set.of("111", "222"), lookup.lookupMemberRoleIds("606298990576664596"));
        assertEquals(Optional.of(expectedUuid), lookup.lookupMinecraftUuid("606298990576664596"));

        FakePlugin snowflakeUsernamePlugin =
                new FakePlugin(
                        new FakeJda(new FakeUser("606298990576664596", List.of())),
                        mainGuild,
                        new FakeAccountLinkManager(null));
        DiscordSrvPresenceLookup rejectSnowflake =
                new DiscordSrvPresenceLookup(
                        Logger.getLogger("presence-test-4"), () -> snowflakeUsernamePlugin);
        assertEquals(Optional.empty(), rejectSnowflake.lookupUsername("606298990576664596"));
        assertEquals(Optional.empty(), rejectSnowflake.lookupUsername("   "));
        assertEquals(Optional.empty(), rejectSnowflake.lookupMinecraftUuid(""));
        assertEquals(Set.of(), rejectSnowflake.lookupMemberRoleIds(null));
    }

    @Test
    void exceptionsReturnEmptyWithoutLoggingSnowflakes() {
        List<String> logs = new ArrayList<>();
        Logger logger = Logger.getLogger("presence-test-err-" + UUID.randomUUID());
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        logger.addHandler(
                new Handler() {
                    @Override
                    public void publish(LogRecord record) {
                        logs.add(record.getMessage());
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                });
        String snowflake = "606298990576664596";
        DiscordSrvPresenceLookup failing =
                new DiscordSrvPresenceLookup(
                        logger,
                        () -> {
                            throw new RuntimeException("boom for " + snowflake);
                        });
        assertEquals(Optional.empty(), failing.lookup(snowflake));
        assertEquals(Optional.empty(), failing.lookupUsername(snowflake));
        assertEquals(Set.of(), failing.lookupMemberRoleIds(snowflake));
        assertEquals(Optional.empty(), failing.lookupMinecraftUuid(snowflake));
        assertFalse(logs.isEmpty());
        assertTrue(logs.stream().noneMatch(line -> line.contains(snowflake)));
    }

    @Test
    void roleLookupAlignsToPinnedGuildAndFailsClosed() {
        String sakuraId = "111111111111111111";
        String gameId = "222222222222222222";
        String missingId = "999999999999999999";
        String userId = "606298990576664596";

        FakeGuild mainGuild =
                new FakeGuild(sakuraId, new FakeMember("ONLINE", List.of(new FakeRole("100"))));
        FakeGuild gameGuild =
                new FakeGuild(
                        gameId,
                        new FakeMember(
                                "ONLINE", List.of(new FakeRole("200"), new FakeRole("201"))));
        FakeUser user = new FakeUser("alice_dc", List.of(mainGuild, gameGuild));
        FakePlugin plugin =
                new FakePlugin(
                        new FakeJda(user, List.of(mainGuild, gameGuild)),
                        mainGuild,
                        new FakeAccountLinkManager(null));
        DiscordSrvPresenceLookup lookup =
                new DiscordSrvPresenceLookup(Logger.getLogger("presence-test-pin"), () -> plugin);

        assertEquals(Set.of("100"), lookup.lookupMemberRoleIds(userId, ""));
        assertEquals(Set.of("200", "201"), lookup.lookupMemberRoleIds(userId, " " + gameId + " "));
        assertEquals(Set.of(), lookup.lookupMemberRoleIds(userId, missingId));
        assertEquals(Set.of(), lookup.lookupMemberRoleIds(userId, "invalid-guild"));

        assertFalse(DiscordSrvPresenceLookup.isValidGuildSnowflake("99999999999999999999"));
        assertFalse(DiscordSrvPresenceLookup.isValidGuildSnowflake("18446744073709551616"));
        assertTrue(DiscordSrvPresenceLookup.isValidGuildSnowflake("18446744073709551615"));
        assertEquals(Set.of(), lookup.lookupMemberRoleIds(userId, "99999999999999999999"));
        assertEquals(Set.of(), lookup.lookupMemberRoleIds(userId, "18446744073709551616"));

        FakePlugin noJda =
                new FakePlugin(null, mainGuild, new FakeAccountLinkManager(null));
        DiscordSrvPresenceLookup noJdaLookup =
                new DiscordSrvPresenceLookup(Logger.getLogger("presence-test-nojda"), () -> noJda);
        assertEquals(Set.of(), noJdaLookup.lookupMemberRoleIds(userId, gameId));
    }
}
