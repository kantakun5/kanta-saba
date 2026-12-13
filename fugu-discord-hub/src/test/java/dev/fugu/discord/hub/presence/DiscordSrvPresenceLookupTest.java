package dev.fugu.discord.hub.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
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

    /** Member exposing only {@code isTimedOut()} (preferred JDA path). */
    public static final class FakeTimedOutMember {
        private final boolean timedOut;

        FakeTimedOutMember(boolean timedOut) {
            this.timedOut = timedOut;
        }

        public boolean isTimedOut() {
            return timedOut;
        }
    }

    /** Member whose {@code isTimedOut()} returns null / a non-Boolean and has no timeout-end. */
    public static final class FakeNonBooleanTimedOutMember {
        private final Object value;

        FakeNonBooleanTimedOutMember(Object value) {
            this.value = value;
        }

        public Object isTimedOut() {
            return value;
        }
    }

    /** Member exposing only {@code getTimeOutEnd()} (fallback JDA path). */
    public static final class FakeTimeoutEndMember {
        private final Object timeOutEnd;

        FakeTimeoutEndMember(Object timeOutEnd) {
            this.timeOutEnd = timeOutEnd;
        }

        public Object getTimeOutEnd() {
            return timeOutEnd;
        }
    }

    public static final class FakeGuildTimedOut {
        private final String id;
        private final Object member;
        private final boolean loaded;

        FakeGuildTimedOut(Object member) {
            this("111111111111111111", member, true);
        }

        FakeGuildTimedOut(String id, Object member, boolean loaded) {
            this.id = id;
            this.member = member;
            this.loaded = loaded;
        }

        public String getId() {
            return id;
        }

        public boolean isLoaded() {
            return loaded;
        }

        public Object getMember(FakeUser user) {
            return member;
        }

        public Object getMemberById(String id) {
            return member;
        }
    }

    public static final class FakeJdaTimedOut {
        private final FakeUser user;
        private final List<FakeGuildTimedOut> guilds;
        private final String status;

        FakeJdaTimedOut(FakeUser user, List<FakeGuildTimedOut> guilds) {
            this(user, guilds, "CONNECTED");
        }

        FakeJdaTimedOut(FakeUser user, List<FakeGuildTimedOut> guilds, String status) {
            this.user = user;
            this.guilds = guilds;
            this.status = status;
        }

        public String getStatus() {
            return status;
        }

        public FakeUser getUserById(String id) {
            return user;
        }

        public FakeGuildTimedOut getGuildById(String id) {
            return guilds.stream().filter(g -> g.getId().equals(id)).findFirst().orElse(null);
        }
    }

    public static final class FakePluginTimedOut {
        private final FakeJdaTimedOut jda;
        private final FakeGuildTimedOut mainGuild;

        FakePluginTimedOut(FakeJdaTimedOut jda, FakeGuildTimedOut mainGuild) {
            this.jda = jda;
            this.mainGuild = mainGuild;
        }

        public FakeJdaTimedOut getJda() {
            return jda;
        }

        public FakeGuildTimedOut getMainGuild() {
            return mainGuild;
        }
    }

    public static final class FakeGuild {
        private final String id;
        private final FakeMember member;
        private final boolean loaded;

        FakeGuild(FakeMember member) {
            this("111111111111111111", member, true);
        }

        FakeGuild(String id, FakeMember member) {
            this(id, member, true);
        }

        FakeGuild(String id, FakeMember member, boolean loaded) {
            this.id = id;
            this.member = member;
            this.loaded = loaded;
        }

        public String getId() {
            return id;
        }

        public boolean isLoaded() {
            return loaded;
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
        private final String status;

        FakeJda(FakeUser user) {
            this(user, List.of(), "CONNECTED");
        }

        FakeJda(FakeUser user, List<FakeGuild> guilds) {
            this(user, guilds, "CONNECTED");
        }

        FakeJda(FakeUser user, List<FakeGuild> guilds, String status) {
            this.user = user;
            this.guilds = guilds;
            this.status = status;
        }

        public String getStatus() {
            return status;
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
        assertEquals(Optional.empty(), failing.lookupDisplayName(snowflake));
        assertEquals(Optional.empty(), failing.checkGuildMembership(snowflake, ""));
        assertEquals(Optional.empty(), failing.checkMemberTimedOut(snowflake, ""));
        assertEquals(Optional.empty(), failing.lookupMainGuildId());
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

    @Test
    void guildMembershipAndDisplayNameHandlePresentAbsentAndUnavailableFailClosed() {
        String mainId = "111111111111111111";
        String pinnedId = "222222222222222222";
        String missingGuildId = "999999999999999999";
        String userId = "606298990576664596";

        FakeGuild mainGuild = new FakeGuild(mainId, new FakeMember("ONLINE", List.of()));
        FakeGuild absentGuild = new FakeGuild(pinnedId, null);
        FakeUser user = new FakeUser("alice_dc", List.of(mainGuild));
        FakePlugin plugin =
                new FakePlugin(
                        new FakeJda(user, List.of(mainGuild, absentGuild)),
                        mainGuild,
                        new FakeAccountLinkManager(null));
        DiscordSrvPresenceLookup lookup =
                new DiscordSrvPresenceLookup(
                        Logger.getLogger("presence-test-membership"), () -> plugin);

        assertEquals(Optional.of(true), lookup.checkGuildMembership(userId, ""));
        assertEquals(Optional.of(true), lookup.checkGuildMembership(userId, mainId));
        assertEquals(Optional.of(false), lookup.checkGuildMembership(userId, pinnedId));
        assertEquals(Optional.empty(), lookup.checkGuildMembership(userId, missingGuildId));
        assertEquals(Optional.empty(), lookup.checkGuildMembership(userId, "bad-guild"));
        assertEquals(Optional.empty(), lookup.checkGuildMembership("not-a-snowflake", mainId));
        assertEquals(Optional.of("alice_dc"), lookup.lookupDisplayName(userId));
        assertEquals(Optional.of(mainId), lookup.lookupMainGuildId());

        FakePlugin noJda = new FakePlugin(null, mainGuild, new FakeAccountLinkManager(null));
        DiscordSrvPresenceLookup noJdaLookup =
                new DiscordSrvPresenceLookup(
                        Logger.getLogger("presence-test-nojda-2"), () -> noJda);
        assertEquals(Optional.empty(), noJdaLookup.checkGuildMembership(userId, ""));
        assertEquals(Optional.empty(), noJdaLookup.checkGuildMembership(userId, mainId));

        // Non-CONNECTED JDA statuses must fail-closed to Optional.empty() (UNAVAILABLE).
        for (String status :
                List.of(
                        "RECONNECT_QUEUED",
                        "WAITING_TO_RECONNECT",
                        "ATTEMPTING_TO_RECONNECT",
                        "LOADING_SUBSYSTEMS",
                        "DISCONNECTED",
                        "SHUTTING_DOWN",
                        "SHUTDOWN",
                        "FAILED_TO_LOGIN")) {
            FakePlugin notConnected =
                    new FakePlugin(
                            new FakeJda(user, List.of(mainGuild), status),
                            mainGuild,
                            new FakeAccountLinkManager(null));
            DiscordSrvPresenceLookup notConnectedLookup =
                    new DiscordSrvPresenceLookup(
                            Logger.getLogger("presence-test-status-" + status),
                            () -> notConnected);
            assertEquals(
                    Optional.empty(),
                    notConnectedLookup.checkGuildMembership(userId, mainId),
                    "Expected empty for status=" + status);
        }
        FakePlugin nullStatus =
                new FakePlugin(
                        new FakeJda(user, List.of(mainGuild), null),
                        mainGuild,
                        new FakeAccountLinkManager(null));
        assertEquals(
                Optional.empty(),
                new DiscordSrvPresenceLookup(
                                Logger.getLogger("presence-test-null-status"), () -> nullStatus)
                        .checkGuildMembership(userId, mainId));

        // Unloaded guild (guild.isLoaded() == false) must fail-closed to Optional.empty().
        FakeGuild unloadedGuild = new FakeGuild(mainId, new FakeMember("ONLINE", List.of()), false);
        FakePlugin unloadedPlugin =
                new FakePlugin(
                        new FakeJda(user, List.of(unloadedGuild), "CONNECTED"),
                        unloadedGuild,
                        new FakeAccountLinkManager(null));
        assertEquals(
                Optional.empty(),
                new DiscordSrvPresenceLookup(
                                Logger.getLogger("presence-test-unloaded"), () -> unloadedPlugin)
                        .checkGuildMembership(userId, mainId));

        // User snowflake uint64 upper bound checks.
        assertTrue(DiscordSrvPresenceLookup.isSnowflake("18446744073709551615"));
        assertFalse(DiscordSrvPresenceLookup.isSnowflake("18446744073709551616"));
        assertFalse(DiscordSrvPresenceLookup.isSnowflake("99999999999999999999"));
        assertEquals(Optional.empty(), lookup.checkGuildMembership("18446744073709551616", mainId));
        assertEquals(Optional.empty(), lookup.checkGuildMembership("99999999999999999999", mainId));
    }

    private static DiscordSrvPresenceLookup timedOutLookup(Object member) {
        FakeGuildTimedOut guild = new FakeGuildTimedOut(member);
        FakeUser user = new FakeUser("alice_dc", List.of());
        FakePluginTimedOut plugin =
                new FakePluginTimedOut(new FakeJdaTimedOut(user, List.of(guild)), guild);
        return new DiscordSrvPresenceLookup(
                Logger.getLogger("presence-test-timeout-" + UUID.randomUUID()), () -> plugin);
    }

    @Test
    void checkMemberTimedOutPrefersIsTimedOut() {
        String userId = "606298990576664596";
        assertEquals(
                Optional.of(true),
                timedOutLookup(new FakeTimedOutMember(true)).checkMemberTimedOut(userId, ""));
        assertEquals(
                Optional.of(false),
                timedOutLookup(new FakeTimedOutMember(false)).checkMemberTimedOut(userId, ""));
    }

    @Test
    void checkMemberTimedOutFallsBackToTimeoutEndComparison() {
        String userId = "606298990576664596";
        OffsetDateTime future = OffsetDateTime.now().plusHours(2);
        OffsetDateTime past = OffsetDateTime.now().minusHours(2);
        assertEquals(
                Optional.of(true),
                timedOutLookup(new FakeTimeoutEndMember(future)).checkMemberTimedOut(userId, ""));
        assertEquals(
                Optional.of(false),
                timedOutLookup(new FakeTimeoutEndMember(past)).checkMemberTimedOut(userId, ""));
        assertEquals(
                Optional.of(false),
                timedOutLookup(new FakeTimeoutEndMember(null)).checkMemberTimedOut(userId, ""));
    }

    @Test
    void checkMemberTimedOutEmptyWhenMemberHasNoTimeoutMethods() {
        // FakeMember exposes neither isTimedOut() nor getTimeOutEnd()/getTimeoutEnd():
        // that is UNAVAILABLE (empty), distinct from a null timeout-end (not timed out).
        assertEquals(
                Optional.empty(),
                timedOutLookup(new FakeMember("ONLINE", List.of()))
                        .checkMemberTimedOut("606298990576664596", ""));
    }

    @Test
    void checkMemberTimedOutEmptyWhenIsTimedOutReturnsNullOrNonBooleanWithoutTimeoutEnd() {
        String userId = "606298990576664596";
        assertEquals(
                Optional.empty(),
                timedOutLookup(new FakeNonBooleanTimedOutMember(null))
                        .checkMemberTimedOut(userId, ""));
        assertEquals(
                Optional.empty(),
                timedOutLookup(new FakeNonBooleanTimedOutMember("true"))
                        .checkMemberTimedOut(userId, ""));
    }

    @Test
    void checkMemberTimedOutFailsClosedWhenUnavailable() {
        String userId = "606298990576664596";
        String guildId = "111111111111111111";

        // Loaded guild without the member: definitely not timed out in that guild.
        assertEquals(Optional.of(false), timedOutLookup(null).checkMemberTimedOut(userId, ""));

        DiscordSrvPresenceLookup lookup = timedOutLookup(new FakeTimedOutMember(true));
        assertEquals(Optional.empty(), lookup.checkMemberTimedOut("not-a-snowflake", guildId));
        assertEquals(Optional.empty(), lookup.checkMemberTimedOut("", guildId));
        assertEquals(Optional.empty(), lookup.checkMemberTimedOut(userId, "bad-guild"));
        assertEquals(
                Optional.empty(), lookup.checkMemberTimedOut(userId, "999999999999999999"));

        // Pinned guild that cannot be resolved fails closed.
        assertEquals(Optional.of(true), lookup.checkMemberTimedOut(userId, guildId));
        assertEquals(
                Optional.of(true), lookup.checkMemberTimedOut(" " + userId + " ", " " + guildId + " "));

        // JDA not connected fails closed.
        FakeGuildTimedOut guild = new FakeGuildTimedOut(new FakeTimedOutMember(true));
        FakeUser user = new FakeUser("alice_dc", List.of());
        FakePluginTimedOut disconnected =
                new FakePluginTimedOut(
                        new FakeJdaTimedOut(user, List.of(guild), "DISCONNECTED"), guild);
        assertEquals(
                Optional.empty(),
                new DiscordSrvPresenceLookup(
                                Logger.getLogger("presence-test-timeout-offline"), () -> disconnected)
                        .checkMemberTimedOut(userId, guildId));

        // Unloaded guild fails closed.
        FakeGuildTimedOut unloaded =
                new FakeGuildTimedOut(guildId, new FakeTimedOutMember(true), false);
        FakePluginTimedOut unloadedPlugin =
                new FakePluginTimedOut(
                        new FakeJdaTimedOut(user, List.of(unloaded)), unloaded);
        assertEquals(
                Optional.empty(),
                new DiscordSrvPresenceLookup(
                                Logger.getLogger("presence-test-timeout-unloaded"),
                                () -> unloadedPlugin)
                        .checkMemberTimedOut(userId, guildId));
    }
}
