package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

final class RaidWave2cPanelAndSecurityTest {
    private static final class FakeRuntime implements RaidHubPanelProvider.RuntimePort {
        boolean enabled = true;
        RaidHubPanelProvider.Access access = RaidHubPanelProvider.Access.ALLOWED;
        RaidHubPanelProvider.RaidSnapshot status =
                new RaidHubPanelProvider.RaidSnapshot(true, RaidRunState.IDLE, 0, 0L, 0, 12, true, 10, null, false);
        RaidHubPanelProvider.MapSummary map =
                new RaidHubPanelProvider.MapSummary(
                        3,
                        36,
                        4,
                        8,
                        List.of(new RaidExtractPoint("primary", 2, 100, 96, 100, new RaidCell(2, 1, 1))),
                        List.of(),
                        12345L,
                        false);
        RaidHubPanelProvider.OpSnapshot op =
                new RaidHubPanelProvider.OpSnapshot(
                        true, RaidBuildState.IDLE, true, true, 12345L, 3, 36, RaidRunState.IDLE, null, 0, "ticks=10", false);
        final AtomicInteger starts = new AtomicInteger();
        final AtomicInteger joins = new AtomicInteger();
        final AtomicInteger leaves = new AtomicInteger();
        final List<Long> tests = new ArrayList<>();
        final List<Long> rebuilds = new ArrayList<>();
        final AtomicInteger ends = new AtomicInteger();

        @Override public boolean isEnabled() { return enabled; }
        @Override public boolean isPrimaryThread() { return true; }
        @Override public void scheduleSync(Runnable task) { task.run(); }
        @Override public RaidHubPanelProvider.Access checkAccess(UUID playerId, String permission) { return access; }
        @Override public RaidHubPanelProvider.RaidSnapshot captureStatus(UUID playerId) { return status; }
        @Override public RaidHubPanelProvider.MapSummary captureMap(UUID playerId) { return map; }
        @Override public RaidHubPanelProvider.OpSnapshot captureOp() { return op; }
        @Override public void startRun(UUID playerId) { starts.incrementAndGet(); }
        @Override public void joinRun(UUID playerId) { joins.incrementAndGet(); }
        @Override public void leaveRaid(UUID playerId) { leaves.incrementAndGet(); }
        @Override public void startTest(UUID playerId, Long seed) { tests.add(seed); }
        @Override public long rebuildAsync(UUID playerId, Long seed) { long s = seed == null ? 999L : seed; rebuilds.add(s); return s; }
        @Override public void endRunByAdmin(UUID playerId) { ends.incrementAndGet(); }
    }

    private static void assertValidTokens(HubPanelView view) {
        for (var section : view.sections()) {
            for (var row : section.rows()) {
                if (row.hasAction()) {
                    assertTrue(row.actionId().matches("[a-z0-9_]{1,32}"), "bad row.actionId: " + row.actionId());
                }
            }
        }
        for (var action : view.actions()) {
            assertTrue(action.id().matches("[a-z0-9_]{1,32}"), "bad action.id: " + action.id());
        }
    }

    @Test
    void raidStartWithSeedRequiresAdminOrOp() {
        List<String> msgs = new ArrayList<>();
        Player nonAdmin = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "hasPermission" -> "fugu.raid.use".equals(a[0]);
                    case "isOp" -> false;
                    case "sendMessage" -> { msgs.add(String.valueOf(a[0])); yield null; }
                    default -> null;
                });
        assertFalse(RaidCommand.canStartWithSeed(nonAdmin));

        Player admin = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "hasPermission" -> "fugu.raid.admin".equals(a[0]) || "fugu.raid.use".equals(a[0]);
                    case "isOp" -> false;
                    default -> null;
                });
        assertTrue(RaidCommand.canStartWithSeed(admin));

        Player opOnly = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "hasPermission" -> false;
                    case "isOp" -> true;
                    default -> null;
                });
        assertTrue(RaidCommand.canStartWithSeed(opOnly));

        // Verify onCommand rejects /raid start 12345 for non-admin even if runService is null-safe or checked
        Command dummyCmd = new Command("raid") {
            @Override
            public boolean execute(org.bukkit.command.CommandSender sender, String commandLabel, String[] args) {
                return true;
            }
        };
        RaidCommand cmd = new RaidCommand(null, null, null);
        // Without admin, canStartWithSeed is false; verify RaidCommand.parseSeed detects valid seed
        assertEquals(RaidCommand.SeedParseResult.Status.VALID, RaidCommand.parseSeed(new String[] {"start", "12345"}).status());
        assertEquals(RaidCommand.SeedParseResult.Status.ABSENT, RaidCommand.parseSeed(new String[] {"start"}).status());
        assertTrue(cmd.onCommand(nonAdmin, dummyCmd, "raid", new String[] {"start", "12345"}));
        assertFalse(msgs.isEmpty());
    }

    @Test
    void raidStatusTabSwitchAndLifecycleActionsWork() {
        FakeRuntime rt = new FakeRuntime();
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);
        assertEquals(Set.of("raid_status", "op_raid"), provider.supportedEntryIds());
        UUID p = UUID.randomUUID();

        HubPanelView statusView = provider.inspect(HubPanelRequest.inspect(p, "Taro", "raid_status")).join();
        assertValidTokens(statusView);
        assertTrue(statusView.actions().stream().anyMatch(a -> "act_start".equals(a.id()) && a.enabled()));

        HubPanelView mapView = provider.act(HubPanelRequest.action(p, "Taro", "raid_status", "tab_map")).join();
        assertValidTokens(mapView);
        assertTrue(mapView.sections().get(0).rows().stream().anyMatch(r -> r.value().contains("3階層")));
        assertTrue(mapView.sections().get(0).rows().stream().anyMatch(r -> r.label().contains("脱出地点")));

        provider.act(HubPanelRequest.action(p, "Taro", "raid_status", "act_start")).join();
        provider.act(HubPanelRequest.action(p, "Taro", "raid_status", "act_join")).join();
        provider.act(HubPanelRequest.action(p, "Taro", "raid_status", "act_leave")).join();
        assertEquals(1, rt.starts.get());
        assertEquals(1, rt.joins.get());
        assertEquals(1, rt.leaves.get());
    }

    @Test
    void opRaidEnforcesAdminAndTwoStepConfirmations() {
        FakeRuntime rt = new FakeRuntime();
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);
        UUID p = UUID.randomUUID();

        rt.access = RaidHubPanelProvider.Access.DENIED;
        HubPanelView denied = provider.inspect(HubPanelRequest.inspect(p, "NoOp", "op_raid")).join();
        assertEquals("権限なし", denied.statusBadge());

        rt.access = RaidHubPanelProvider.Access.ALLOWED;
        provider.act(HubPanelRequest.action(p, "Op", "op_raid", "op_test", "777")).join();
        assertEquals(List.of(777L), rt.tests);

        // Invalid seed rejected
        HubPanelView badSeed = provider.act(HubPanelRequest.action(p, "Op", "op_raid", "op_test", "abc")).join();
        assertEquals(HubPanelView.TONE_WARN, badSeed.noticeTone());

        // Two-step rebuild
        HubPanelView reqRebuild = provider.act(HubPanelRequest.action(p, "Op", "op_raid", "req_rebuild", "42")).join();
        assertTrue(rt.rebuilds.isEmpty());
        assertTrue(reqRebuild.actions().stream().anyMatch(a -> "confirm_rebuild".equals(a.id())));
        provider.act(HubPanelRequest.action(p, "Op", "op_raid", "confirm_rebuild", "42")).join();
        assertEquals(List.of(42L), rt.rebuilds);

        // Active run blocks rebuild and allows two-step end
        rt.op = new RaidHubPanelProvider.OpSnapshot(
                true, RaidBuildState.IDLE, true, true, 42L, 3, 36, RaidRunState.ACTIVE, "R1", 2, "ticks=10", true);
        provider.act(HubPanelRequest.action(p, "Op", "op_raid", "req_end")).join();
        assertEquals(0, rt.ends.get());
        provider.act(HubPanelRequest.action(p, "Op", "op_raid", "confirm_end")).join();
        assertEquals(1, rt.ends.get());
    }

    @Test
    void confirmRebuildUsesSnapshottedSeedInsteadOfModifiedInput() {
        FakeRuntime rt = new FakeRuntime();
        RaidHubPanelProvider provider = new RaidHubPanelProvider(rt);
        UUID p = UUID.randomUUID();

        HubPanelView reqSeed = provider.act(HubPanelRequest.action(p, "Op", "op_raid", "req_rebuild", "42")).join();
        assertTrue(reqSeed.notice().contains("seed=42"));
        // Attacker / user changes input before confirm_rebuild
        provider.act(HubPanelRequest.action(p, "Op", "op_raid", "confirm_rebuild", "999999")).join();
        assertEquals(List.of(42L), rt.rebuilds);

        // Empty (random seed) snapshot must not be overwritten by subsequent confirm input
        rt.rebuilds.clear();
        HubPanelView reqRandom = provider.act(HubPanelRequest.action(p, "Op", "op_raid", "req_rebuild", "")).join();
        assertTrue(reqRandom.notice().contains("ランダムseed"));
        provider.act(HubPanelRequest.action(p, "Op", "op_raid", "confirm_rebuild", "7777")).join();
        assertEquals(List.of(999L), rt.rebuilds);
    }

    @Test
    void tabCompletionHidesAdminSubcommandsFromNonAdmins() {
        Command dummyCmd = new Command("raid") {
            @Override
            public boolean execute(CommandSender sender, String commandLabel, String[] args) {
                return true;
            }
        };
        RaidCommand cmd = new RaidCommand(null, null, null);
        CommandSender nonAdmin = (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (p, m, a) -> switch (m.getName()) {
                    case "hasPermission" -> a != null && a.length > 0 && "fugu.raid.use".equals(a[0]);
                    case "isOp" -> false;
                    default -> null;
                });
        CommandSender permAdmin = (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (p, m, a) -> switch (m.getName()) {
                    case "hasPermission" -> a != null && a.length > 0 && "fugu.raid.admin".equals(a[0]);
                    case "isOp" -> false;
                    default -> null;
                });
        CommandSender opAdmin = (CommandSender) Proxy.newProxyInstance(
                CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class},
                (p, m, a) -> switch (m.getName()) {
                    case "hasPermission" -> false;
                    case "isOp" -> true;
                    default -> null;
                });

        List<String> nonAdminSubs = cmd.onTabComplete(nonAdmin, dummyCmd, "raid", new String[] {""});
        assertTrue(nonAdminSubs.contains("start"));
        assertTrue(nonAdminSubs.contains("join"));
        assertTrue(nonAdminSubs.contains("status"));
        assertFalse(nonAdminSubs.contains("end"));
        assertFalse(nonAdminSubs.contains("rebuild"));
        assertFalse(nonAdminSubs.contains("test"));
        assertTrue(cmd.onTabComplete(nonAdmin, dummyCmd, "raid", new String[] {"re"}).isEmpty());

        for (CommandSender admin : List.of(permAdmin, opAdmin)) {
            List<String> adminSubs = cmd.onTabComplete(admin, dummyCmd, "raid", new String[] {""});
            assertTrue(adminSubs.contains("end"));
            assertTrue(adminSubs.contains("rebuild"));
            assertTrue(adminSubs.contains("test"));
        }
    }
}
