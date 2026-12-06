package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.rpg.catchup.CatchUpActivity;
import dev.fugu.rpg.catchup.CatchUpBonus;
import dev.fugu.rpg.catchup.CatchUpLedger;
import dev.fugu.rpg.catchup.CatchUpSettings;
import dev.fugu.rpg.hunt.HuntGui;
import dev.fugu.rpg.hunt.HuntKitKind;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RpgWave2cPanelAndGuiTest {
    @TempDir
    Path dir;

    private static final class FakeRuntime implements RpgHubPanelProvider.RuntimePort {
        boolean enabled = true;
        RpgHubPanelProvider.Access access = RpgHubPanelProvider.Access.ALLOWED;
        final Map<String, Boolean> perms = new HashMap<>();
        final AtomicInteger runesOpened = new AtomicInteger();
        final List<RpgHubPanelProvider.OnlinePlayerSummary> players = new ArrayList<>();
        RpgHubPanelProvider.HuntOpSummary hunt = new RpgHubPanelProvider.HuntOpSummary(true, true, "active", true);
        final List<String> opsLog = new ArrayList<>();

        @Override public boolean isEnabled() { return enabled; }
        @Override public boolean isPrimaryThread() { return true; }
        @Override public void scheduleSync(Runnable task) { task.run(); }
        @Override public RpgHubPanelProvider.Access checkAccess(UUID playerId, String permission) { return access; }
        @Override public boolean hasPermission(UUID playerId, String permission) { return Boolean.TRUE.equals(perms.get(permission)); }
        @Override public void openRunes(UUID playerId) { runesOpened.incrementAndGet(); }
        @Override public List<RpgHubPanelProvider.OnlinePlayerSummary> onlinePlayers() { return players; }
        @Override public RpgHubPanelProvider.HuntOpSummary huntSummary() { return hunt; }
        @Override public long grantXp(UUID targetId, long amount) { opsLog.add("grant:" + targetId + ":" + amount); return amount; }
        @Override public long setXp(UUID targetId, long amount) { opsLog.add("set:" + targetId + ":" + amount); return amount; }
        @Override public String setHuntArenaHere(UUID actorId) { opsLog.add("arena"); return "アリーナ設定完了"; }
        @Override public String stopHunt() { opsLog.add("stop"); return "ハント停止"; }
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
    void progressOpenRunesAndOpRpgPermissionsAndConfirmationsWork() {
        LifetimeXpStore xpStore = new LifetimeXpStore(dir.resolve("xp.yml"), Logger.getGlobal());
        SkillPointService spService = new SkillPointService(xpStore);
        AttackTreeService attackTree = new AttackTreeService(dir.resolve("tree.yml"), Logger.getGlobal());
        CatchUpLedger ledger = new CatchUpLedger(dir.resolve("catchup.yml"), Logger.getGlobal());
        CatchUpBonus catchUp = new CatchUpBonus(CatchUpSettings.defaults(), () -> 1, xpStore, ledger, new CatchUpActivity(60L), () -> 1L);

        FakeRuntime rt = new FakeRuntime();
        UUID target1 = UUID.randomUUID();
        UUID target2 = UUID.randomUUID();
        rt.players.add(new RpgHubPanelProvider.OnlinePlayerSummary(target1, "Alice", 100L, 1));
        rt.players.add(new RpgHubPanelProvider.OnlinePlayerSummary(target2, "Bob", 200L, 2));

        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(xpStore, spService, attackTree, catchUp, true, rt);
        assertEquals(Set.of("progress", "op_rpg"), provider.supportedEntryIds());

        HubPanelView progressView = provider.inspect(HubPanelRequest.inspect(target1, "Alice", "progress")).join();
        assertValidTokens(progressView);
        assertTrue(progressView.actions().stream().anyMatch(a -> "open_runes".equals(a.id()) && a.enabled()));
        provider.act(HubPanelRequest.action(target1, "Alice", "progress", "open_runes")).join();
        assertEquals(1, rt.runesOpened.get());

        // op_rpg denied without perms
        HubPanelView denied = provider.inspect(HubPanelRequest.inspect(target1, "Alice", "op_rpg")).join();
        assertEquals("権限なし", denied.statusBadge());

        // grant only -> hunt stop denied
        rt.perms.put(RpgHubPanelProvider.PERM_PROGRESS_GRANT, true);
        HubPanelView grantOnly = provider.inspect(HubPanelRequest.inspect(target1, "Alice", "op_rpg")).join();
        assertValidTokens(grantOnly);
        HubPanelView huntDenied = provider.act(HubPanelRequest.action(target1, "Alice", "op_rpg", "req_hunt_stop")).join();
        assertEquals("権限なし", huntDenied.statusBadge());

        // Select Bob and two-step grant XP
        provider.act(HubPanelRequest.action(target1, "Alice", "op_rpg", "select_player_1")).join();
        provider.act(HubPanelRequest.action(target1, "Alice", "op_rpg", "req_xp_grant", "1000")).join();
        assertTrue(rt.opsLog.isEmpty());
        provider.act(HubPanelRequest.action(target1, "Alice", "op_rpg", "confirm_xp_grant", "1000")).join();
        assertEquals(List.of("grant:" + target2 + ":1000"), rt.opsLog);

        // Hunt admin two-step arena & stop
        rt.perms.put(RpgHubPanelProvider.PERM_HUNT_ADMIN, true);
        provider.act(HubPanelRequest.action(target1, "Alice", "op_rpg", "req_hunt_arena")).join();
        assertEquals(1, rt.opsLog.size());
        provider.act(HubPanelRequest.action(target1, "Alice", "op_rpg", "confirm_hunt_arena")).join();
        provider.act(HubPanelRequest.action(target1, "Alice", "op_rpg", "req_hunt_stop")).join();
        provider.act(HubPanelRequest.action(target1, "Alice", "op_rpg", "confirm_hunt_stop")).join();
        assertEquals(List.of("grant:" + target2 + ":1000", "arena", "stop"), rt.opsLog);
    }

    @Test
    void huntKitChoiceAndAllyTargetCyclingWork() {
        HuntGui.KitChoice c = HuntGui.KitChoice.RANDOM;
        assertEquals("ランダム", c.label());
        c = c.next();
        assertEquals(HuntGui.KitChoice.CHOGATH, c);
        assertEquals(HuntKitKind.CHOGATH, c.resolve());
        c = c.next();
        assertEquals(HuntGui.KitChoice.NIKILLUM, c);
        assertEquals(HuntKitKind.NIKILLUM, c.resolve());
        assertEquals(HuntGui.KitChoice.RANDOM, c.next());

        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        Player p1 = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class}, (p, m, a) -> "getUniqueId".equals(m.getName()) ? u1 : null);
        Player p2 = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class}, (p, m, a) -> "getUniqueId".equals(m.getName()) ? u2 : null);
        List<Player> allies = List.of(p1, p2);
        assertEquals(u1, RpgMenusListener.nextAllyTarget(null, allies));
        assertEquals(u2, RpgMenusListener.nextAllyTarget(u1, allies));
        assertNull(RpgMenusListener.nextAllyTarget(u2, allies));
        assertNull(RpgMenusListener.nextAllyTarget(u1, List.of()));
    }

    @Test
    void confirmXpGrantAndSetUseSnapshottedValuesInsteadOfModifiedInput() {
        LifetimeXpStore xpStore = new LifetimeXpStore(dir.resolve("xp-toctou.yml"), Logger.getGlobal());
        SkillPointService spService = new SkillPointService(xpStore);
        AttackTreeService attackTree = new AttackTreeService(dir.resolve("tree-toctou.yml"), Logger.getGlobal());
        CatchUpLedger ledger = new CatchUpLedger(dir.resolve("catchup-toctou.yml"), Logger.getGlobal());
        CatchUpBonus catchUp = new CatchUpBonus(CatchUpSettings.defaults(), () -> 1, xpStore, ledger, new CatchUpActivity(60L), () -> 1L);

        FakeRuntime rt = new FakeRuntime();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        rt.players.add(new RpgHubPanelProvider.OnlinePlayerSummary(alice, "Alice", 100L, 1));
        rt.players.add(new RpgHubPanelProvider.OnlinePlayerSummary(bob, "Bob", 200L, 2));
        rt.perms.put(RpgHubPanelProvider.PERM_PROGRESS_GRANT, true);

        RpgHubPanelProvider provider = new RpgHubPanelProvider(xpStore, spService, attackTree, catchUp, false, rt);
        provider.inspect(HubPanelRequest.inspect(alice, "Alice", "op_rpg")).join();

        // Grant XP: snapshot Bob + 100, then pass 999999 on confirm
        provider.act(HubPanelRequest.action(alice, "Alice", "op_rpg", "select_player_1")).join();
        HubPanelView reqGrant = provider.act(HubPanelRequest.action(alice, "Alice", "op_rpg", "req_xp_grant", "100")).join();
        assertTrue(reqGrant.notice().contains("Bob"));
        assertTrue(reqGrant.notice().contains("+100"));
        provider.act(HubPanelRequest.action(alice, "Alice", "op_rpg", "confirm_xp_grant", "999999")).join();
        assertEquals(List.of("grant:" + bob + ":100"), rt.opsLog);

        // Set XP: snapshot Alice + 500, then pass 888888 on confirm
        rt.opsLog.clear();
        provider.act(HubPanelRequest.action(alice, "Alice", "op_rpg", "select_player_0")).join();
        HubPanelView reqSet = provider.act(HubPanelRequest.action(alice, "Alice", "op_rpg", "req_xp_set", "500")).join();
        assertTrue(reqSet.notice().contains("Alice"));
        assertTrue(reqSet.notice().contains("500"));
        provider.act(HubPanelRequest.action(alice, "Alice", "op_rpg", "confirm_xp_set", "888888")).join();
        assertEquals(List.of("set:" + alice + ":500"), rt.opsLog);
    }
}
