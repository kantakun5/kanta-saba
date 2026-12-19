package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.life.companion.LifeCompanionUiService;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.mastery.LifeMasteryRepository.MasteryState;
import dev.fugu.life.mastery.LifeMasteryRepository.TrialRow;

/** B-283: /lifeadmin mastery line formatting and permission/unknown-player paths. */
class LifeAdminCommandExecutorTest {

    @TempDir
    Path tempDir;

    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID WORLD = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    @Test
    void masteryLineFormatsAllJobsInOrderWithSortedTrials() {
        List<MasteryState> rows = List.of(
                new MasteryState(6, 200_000L, 8, 1),
                new MasteryState(0, 25_000L, 1, 2));
        List<TrialRow> trials = List.of(
                new TrialRow("2026-12-07", 3, "JOB_XP", "ACTIVE", null, 1_500, 10L, null, null),
                new TrialRow("2026-12-07", 0, "BOSS_ITEM", "COMPLETED", 0, 0, 10L, 11L, null));
        assertEquals("lifeadmin mastery player=Steve uuid=" + PLAYER + " week=2026-12-07 "
                        + "MINER m=1 xp=25000 proof=2 HARVESTER_CHEF m=0 xp=0 proof=0 "
                        + "ANGLER m=0 xp=0 proof=0 BLACKSMITH m=0 xp=0 proof=0 "
                        + "ALCHEMIST m=0 xp=0 proof=0 ARCHITECT m=0 xp=0 proof=0 "
                        + "EXPLORER m=8 xp=200000 proof=1 "
                        + "trials=MINER:BOSS_ITEM:COMPLETED:0,BLACKSMITH:JOB_XP:ACTIVE:1500",
                LifeAdminCommandExecutor.formatMasteryLine("Steve", PLAYER, "2026-12-07",
                        rows, trials));
    }

    @Test
    void masteryLineWithNoTrialsUsesNone() {
        String line = LifeAdminCommandExecutor.formatMasteryLine("Steve", PLAYER,
                "2026-12-07", List.of(), List.of());
        assertTrue(line.endsWith(" trials=none"), line);
        assertTrue(line.contains("BLACKSMITH m=0 xp=0 proof=0"), line);
    }

    private static final class CapturingSender {
        final List<String> messages = new ArrayList<>();
        final CommandSender sender;

        CapturingSender(boolean permitted, String name) {
            this.sender = (CommandSender) Proxy.newProxyInstance(
                    LifeAdminCommandExecutorTest.class.getClassLoader(),
                    new Class<?>[] {CommandSender.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "hasPermission" -> permitted;
                        case "sendMessage" -> {
                            if (args != null && args.length >= 1 && args[0] instanceof String text) {
                                messages.add(text);
                            }
                            yield null;
                        }
                        case "getName" -> name;
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "toString" -> "CapturingSender(" + name + ")";
                        default -> {
                            Class<?> type = method.getReturnType();
                            if (!type.isPrimitive()) {
                                yield null;
                            }
                            yield type == boolean.class ? false : 0;
                        }
                    });
        }
    }

    @Test
    void nonAdminSenderIsRejectedBeforeDispatch() throws Exception {
        try (LifeCompanionUiService service = new LifeCompanionUiService(
                tempDir.resolve("life.db"), new LifeClock(T0), false)) {
            LifeAdminCommandExecutor executor = new LifeAdminCommandExecutor(
                    null, service, new DirectLifePluginRuntime());
            CapturingSender sender = new CapturingSender(false, "Steve");
            assertTrue(executor.onCommand(sender.sender, null, "lifeadmin",
                    new String[] {"mastery", "Steve"}));
            assertEquals(List.of("このコマンドは管理者専用です"), sender.messages);
        }
    }

    @Test
    void masteryUnknownPlayerGetsExplicitError() throws Exception {
        try (LifeCompanionUiService service = new LifeCompanionUiService(
                tempDir.resolve("life.db"), new LifeClock(T0), false)) {
            service.onPlayerSession(PLAYER, WORLD);
            LifeAdminCommandExecutor executor = new LifeAdminCommandExecutor(
                    null, service, new DirectLifePluginRuntime());
            CapturingSender sender = new CapturingSender(true, "Admin");
            assertTrue(executor.onCommand(sender.sender, null, "lifeadmin",
                    new String[] {"mastery_X"}));
            // Unknown subcommand falls back to usage (no server in unit tests).
            assertEquals(1, sender.messages.size());
            assertTrue(sender.messages.get(0).contains("/lifeadmin"), sender.messages.toString());

            CapturingSender unknown = new CapturingSender(true, "Admin");
            assertTrue(executor.onCommand(unknown.sender, null, "lifeadmin",
                    new String[] {"mastery", "Nobody"}));
            assertEquals(List.of("プレイヤーが見つかりません: Nobody"), unknown.messages);
        }
    }

    // ---- pure argument validation (patrol P2) ----

    @Test
    void boundedLongParseRejectsOutOfRangeAndNonNumeric() {
        // setmasteryxp range 0..250000
        assertEquals(0L, LifeAdminCommandExecutor.parseBoundedLong("0", 0L, 250_000L));
        assertEquals(250_000L, LifeAdminCommandExecutor.parseBoundedLong("250000", 0L, 250_000L));
        assertNull(LifeAdminCommandExecutor.parseBoundedLong("-1", 0L, 250_000L));
        assertNull(LifeAdminCommandExecutor.parseBoundedLong("250001", 0L, 250_000L));
        assertNull(LifeAdminCommandExecutor.parseBoundedLong("abc", 0L, 250_000L));
        assertNull(LifeAdminCommandExecutor.parseBoundedLong(null, 0L, 250_000L));
        // grantxp range 1..25000
        assertEquals(1L, LifeAdminCommandExecutor.parseBoundedLong("1", 1L, 25_000L));
        assertEquals(25_000L, LifeAdminCommandExecutor.parseBoundedLong("25000", 1L, 25_000L));
        assertNull(LifeAdminCommandExecutor.parseBoundedLong("0", 1L, 25_000L));
        assertNull(LifeAdminCommandExecutor.parseBoundedLong("25001", 1L, 25_000L));
        assertNull(LifeAdminCommandExecutor.parseBoundedLong("1.5", 1L, 25_000L));
        assertNull(LifeAdminCommandExecutor.parseJobKey("WIZARD"));
        assertEquals(LifeJobKey.MINER, LifeAdminCommandExecutor.parseJobKey("miner"));
    }

    @Test
    void mainJobsParseSortsAndRejectsDuplicateUnknownOversized() {
        LifeAdminCommandExecutor.MainJobsParse sorted = LifeAdminCommandExecutor.parseMainJobs(
                List.of("BLACKSMITH", "MINER"));
        assertTrue(sorted.ok());
        assertEquals(List.of(LifeJobKey.MINER, LifeJobKey.BLACKSMITH), sorted.jobs());

        LifeAdminCommandExecutor.MainJobsParse duplicate =
                LifeAdminCommandExecutor.parseMainJobs(List.of("MINER", "miner"));
        assertFalse(duplicate.ok());
        assertEquals(LifeJobKey.MINER, duplicate.duplicateJob());

        LifeAdminCommandExecutor.MainJobsParse unknown =
                LifeAdminCommandExecutor.parseMainJobs(List.of("MINER", "WIZARD"));
        assertFalse(unknown.ok());
        assertEquals("WIZARD", unknown.unknownRaw());

        assertFalse(LifeAdminCommandExecutor.parseMainJobs(
                List.of("MINER", "ANGLER", "BLACKSMITH")).ok());
        assertFalse(LifeAdminCommandExecutor.parseMainJobs(List.of()).ok());
        assertTrue(LifeAdminCommandExecutor.parseMainJobs(List.of("EXPLORER")).ok());
    }

    @Test
    void prepKindAndCountParseNormalizeAndClamp() {
        assertEquals("tool", LifeAdminCommandExecutor.normalizePrepKind("tool"));
        assertEquals("tool", LifeAdminCommandExecutor.normalizePrepKind("TOOL"));
        assertEquals("potion", LifeAdminCommandExecutor.normalizePrepKind(" Potion "));
        assertEquals("dish", LifeAdminCommandExecutor.normalizePrepKind("dish"));
        assertNull(LifeAdminCommandExecutor.normalizePrepKind("sword"));
        assertNull(LifeAdminCommandExecutor.normalizePrepKind(null));

        assertEquals(5, LifeAdminCommandExecutor.parseClampedCount("5"));
        assertEquals(1, LifeAdminCommandExecutor.parseClampedCount("0"));
        assertEquals(1, LifeAdminCommandExecutor.parseClampedCount("-3"));
        assertEquals(64, LifeAdminCommandExecutor.parseClampedCount("65"));
        assertEquals(64, LifeAdminCommandExecutor.parseClampedCount("1000"));
        assertNull(LifeAdminCommandExecutor.parseClampedCount("abc"));
        assertNull(LifeAdminCommandExecutor.parseClampedCount(null));
    }

    @Test
    void usageBranchesFireWithoutPlayerOrWithTooManyMainJobs() throws Exception {
        try (LifeCompanionUiService service = new LifeCompanionUiService(
                tempDir.resolve("life.db"), new LifeClock(T0), false)) {
            LifeAdminCommandExecutor executor = new LifeAdminCommandExecutor(
                    null, service, new DirectLifePluginRuntime());
            CapturingSender sender = new CapturingSender(true, "Admin");
            executor.onCommand(sender.sender, null, "lifeadmin", new String[] {"setmasteryxp"});
            executor.onCommand(sender.sender, null, "lifeadmin",
                    new String[] {"grantxp", "Steve"});
            executor.onCommand(sender.sender, null, "lifeadmin", new String[] {"setmain"});
            executor.onCommand(sender.sender, null, "lifeadmin",
                    new String[] {"setmain", "Steve", "MINER", "ANGLER", "BLACKSMITH"});
            executor.onCommand(sender.sender, null, "lifeadmin",
                    new String[] {"giveprep", "Steve"});
            executor.onCommand(sender.sender, null, "lifeadmin", new String[] {"resetmastery"});
            executor.onCommand(sender.sender, null, "lifeadmin", new String[] {"mastery"});
            assertEquals(List.of(
                    "使い方: /lifeadmin setmasteryxp <player> <JOB> <xp>",
                    "使い方: /lifeadmin grantxp <player> <JOB> <xp>",
                    "使い方: /lifeadmin setmain <player> <JOB> [JOB2]",
                    "使い方: /lifeadmin setmain <player> <JOB> [JOB2]",
                    "使い方: /lifeadmin giveprep <player> <tool|potion|dish> [count]",
                    "使い方: /lifeadmin resetmastery <player>",
                    "使い方: /lifeadmin mastery <player>"), sender.messages);
        }
    }

    @Test
    void onlineRequiredBranchesAndResetUnknownPlayer() throws Exception {
        try (LifeCompanionUiService service = new LifeCompanionUiService(
                tempDir.resolve("life.db"), new LifeClock(T0), false)) {
            LifeAdminCommandExecutor executor = new LifeAdminCommandExecutor(
                    null, service, new DirectLifePluginRuntime());
            // No Bukkit server in unit tests: online-target commands reject offline
            // (parse/range branches after this gate are covered by the pure helpers).
            CapturingSender sender = new CapturingSender(true, "Admin");
            executor.onCommand(sender.sender, null, "lifeadmin",
                    new String[] {"setmasteryxp", "Steve", "MINER", "100"});
            executor.onCommand(sender.sender, null, "lifeadmin",
                    new String[] {"grantxp", "Steve", "MINER", "100"});
            executor.onCommand(sender.sender, null, "lifeadmin",
                    new String[] {"setmain", "Steve", "MINER"});
            executor.onCommand(sender.sender, null, "lifeadmin",
                    new String[] {"giveprep", "Steve", "tool"});
            assertEquals(List.of(
                    "対象プレイヤーがオンラインではありません: Steve",
                    "対象プレイヤーがオンラインではありません: Steve",
                    "対象プレイヤーがオンラインではありません: Steve",
                    "対象プレイヤーがオンラインではありません: Steve"), sender.messages);

            CapturingSender resetUnknown = new CapturingSender(true, "Admin");
            executor.onCommand(resetUnknown.sender, null, "lifeadmin",
                    new String[] {"resetmastery", "Nobody"});
            assertEquals(List.of("プレイヤーが見つかりません: Nobody"), resetUnknown.messages);

            CapturingSender denied = new CapturingSender(false, "Steve");
            executor.onCommand(denied.sender, null, "lifeadmin",
                    new String[] {"resetmastery", "Steve"});
            assertEquals(List.of("このコマンドは管理者専用です"), denied.messages);
        }
    }
}
