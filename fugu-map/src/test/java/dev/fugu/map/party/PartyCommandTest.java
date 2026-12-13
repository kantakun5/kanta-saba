package dev.fugu.map.party;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.party.PartyService;
import dev.fugu.map.db.MapDatabase;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PartyCommandTest {
    private static final long T0 = 1_700_000_200_000L;

    @TempDir
    Path tempDir;

    /**
     * Minimal {@link Player} fake: captures sendMessage calls as plain text (serializing
     * {@link Component} arguments the way a client would render their literal text), so no
     * Bukkit server is needed.
     */
    private static Player fakePlayer(UUID uuid, String name, List<String> messages) {
        return (Player) Proxy.newProxyInstance(
                PartyCommandTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId" -> {
                            return uuid;
                        }
                        case "getName" -> {
                            return name;
                        }
                        case "sendMessage" -> {
                            if (args != null) {
                                for (Object arg : args) {
                                    if (arg instanceof Component component) {
                                        messages.add(PlainTextComponentSerializer.plainText()
                                                .serialize(component));
                                    } else if (arg instanceof String text) {
                                        messages.add(text);
                                    }
                                }
                            }
                            return null;
                        }
                        case "equals" -> {
                            return proxy == args[0];
                        }
                        case "hashCode" -> {
                            return System.identityHashCode(proxy);
                        }
                        case "toString" -> {
                            return "FakePlayer[" + name + "]";
                        }
                        default -> {
                            Class<?> type = method.getReturnType();
                            if (type == boolean.class) {
                                return false;
                            }
                            if (type.isPrimitive()) {
                                return 0;
                            }
                            return null;
                        }
                    }
                });
    }

    private static String joined(List<String> messages) {
        return String.join("\n", messages);
    }

    @Test
    void helpMentionsExploratoryPartyOfEight() {
        UUID leader = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            PartyCommand command = new PartyCommand(new FuguPartyManager(db));
            List<String> messages = new ArrayList<>();
            Player player = fakePlayer(leader, "Leader", messages);
            assertTrue(command.onCommand(player, null, "party", new String[] {"help"}));
            assertTrue(joined(messages).contains("探索パーティ(最大8人)"));
            assertTrue(joined(messages).contains("/party kick"));
            assertTrue(joined(messages).contains("/party transfer"));
        }
    }

    @Test
    void createThenInfoShowsPartyKindAndMembers() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            FuguPartyManager manager = new FuguPartyManager(db);
            PartyCommand command = new PartyCommand(manager);
            List<String> leaderMessages = new ArrayList<>();
            Player leaderPlayer = fakePlayer(leader, "Leader", leaderMessages);

            assertTrue(command.onCommand(leaderPlayer, null, "party", new String[] {"create"}));
            assertTrue(joined(leaderMessages).contains("探索パーティ(最大8人)を作成しました"));
            assertTrue(manager.findPartyByMember(leader).isPresent());

            // The /party accept command judges expiry against the wall clock, so the
            // invite must be issued at the current time (60s TTL), not a fixed past time.
            assertEquals(
                    PartyService.PartyActionStatus.OK,
                    manager.invite(leader, member, System.currentTimeMillis()).status());
            List<String> memberMessages = new ArrayList<>();
            Player memberPlayer = fakePlayer(member, "Member", memberMessages);
            assertTrue(command.onCommand(memberPlayer, null, "party", new String[] {"accept"}));
            assertTrue(joined(memberMessages).contains("パーティに参加しました"));

            leaderMessages.clear();
            assertTrue(command.onCommand(leaderPlayer, null, "party", new String[] {"info"}));
            String info = joined(leaderMessages);
            assertTrue(info.contains("探索パーティ(最大8人)"));
            assertTrue(info.contains("Leader"));
            assertTrue(info.contains("Member"));
            assertTrue(info.contains("[リーダー]"));
        }
    }

    @Test
    void kickByOfflineMemberNameWorks() {
        UUID leader = UUID.randomUUID();
        UUID offline = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            FuguPartyManager manager = new FuguPartyManager(db);
            PartyCommand command = new PartyCommand(manager);
            List<String> messages = new ArrayList<>();
            Player leaderPlayer = fakePlayer(leader, "Leader", messages);
            manager.createParty(leader, "Leader");
            assertEquals(PartyService.PartyActionStatus.OK, manager.invite(leader, offline, T0).status());
            assertEquals(
                    PartyService.PartyActionStatus.OK,
                    manager.acceptInvite(offline, "OfflineMember", Optional.of(leader), T0).status());
            manager.setOnline(offline, false);

            assertTrue(command.onCommand(leaderPlayer, null, "party", new String[] {"kick", "OfflineMember"}));
            assertTrue(joined(messages).contains("メンバーをキックしました"));
            assertTrue(manager.findPartyByMember(offline).isEmpty());
        }
    }

    @Test
    void tabCompletesSubcommandsMembersAndInviters() {
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID invitee = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            FuguPartyManager manager = new FuguPartyManager(db);
            PartyCommand command = new PartyCommand(manager);
            List<String> leaderMessages = new ArrayList<>();
            Player leaderPlayer = fakePlayer(leader, "Leader", leaderMessages);
            manager.createParty(leader, "Leader");
            long now = System.currentTimeMillis();
            assertEquals(PartyService.PartyActionStatus.OK, manager.invite(leader, member, now).status());
            assertEquals(
                    PartyService.PartyActionStatus.OK,
                    manager.acceptInvite(member, "Member", Optional.of(leader), now).status());
            assertEquals(
                    PartyService.PartyActionStatus.OK,
                    manager.invite(leader, invitee, System.currentTimeMillis()).status());

            var subcommands = command.onTabComplete(leaderPlayer, null, "party", new String[] {""});
            for (String expected : List.of(
                    "create", "invite", "accept", "decline", "leave",
                    "kick", "transfer", "disband", "info", "help")) {
                assertTrue(subcommands.contains(expected), "missing completion: " + expected);
            }

            var kickCandidates = command.onTabComplete(
                    leaderPlayer, null, "party", new String[] {"kick", ""});
            assertTrue(kickCandidates.contains("Member"));
            assertFalse(kickCandidates.contains("Leader"), "sender must not complete themselves");

            List<String> inviteeMessages = new ArrayList<>();
            Player inviteePlayer = fakePlayer(invitee, "Invitee", inviteeMessages);
            var acceptCandidates = command.onTabComplete(
                    inviteePlayer, null, "party", new String[] {"accept", ""});
            assertTrue(acceptCandidates.contains("Leader"),
                    "inviter name must be completed, got: " + acceptCandidates);
        }
    }

    @Test
    void inviteNotifiesOnlineTargetWithAcceptGuidance() {
        UUID leader = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            FuguPartyManager manager = new FuguPartyManager(db);
            manager.createParty(leader, "Leader");
            List<String> targetMessages = new ArrayList<>();
            Player targetPlayer = fakePlayer(target, "Target", targetMessages);
            PartyCommand command = new PartyCommand(
                    manager, uuid -> uuid.equals(target) ? targetPlayer : null);
            List<String> leaderMessages = new ArrayList<>();
            Player leaderPlayer = fakePlayer(leader, "Leader", leaderMessages);

            assertTrue(command.onCommand(
                    leaderPlayer, null, "party", new String[] {"invite", target.toString()}));
            assertTrue(joined(targetMessages).contains("/party accept Leader"),
                    "target must receive accept guidance, got: " + joined(targetMessages));
        }
    }

    @Test
    void sectionSignInNameStaysLiteralPlainText() {
        UUID leader = UUID.randomUUID();
        String sectionName = "§aLeader";
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            FuguPartyManager manager = new FuguPartyManager(db);
            PartyCommand command = new PartyCommand(manager);
            manager.createParty(leader, sectionName);
            List<String> messages = new ArrayList<>();
            Player player = fakePlayer(leader, sectionName, messages);
            assertTrue(command.onCommand(player, null, "party", new String[] {"info"}));
            // Component.text output keeps the legacy code as literal characters instead of
            // interpreting it as a color code.
            assertTrue(joined(messages).contains(sectionName),
                    "section-sign name must stay literal, got: " + joined(messages));
        }
    }

    @Test
    void infoWithoutPartyAndUnknownSubcommandAreHandled() {
        UUID solo = UUID.randomUUID();
        try (MapDatabase db = new MapDatabase(tempDir.resolve("map.db"))) {
            PartyCommand command = new PartyCommand(new FuguPartyManager(db));
            List<String> messages = new ArrayList<>();
            Player player = fakePlayer(solo, "Solo", messages);
            assertTrue(command.onCommand(player, null, "party", new String[] {"info"}));
            assertTrue(joined(messages).contains("パーティに所属していません"));

            messages.clear();
            assertTrue(command.onCommand(player, null, "party", new String[] {"bogus"}));
            assertTrue(joined(messages).contains("不明なサブコマンド"));
            assertTrue(joined(messages).contains("探索パーティ(最大8人)"));
        }
    }
}
