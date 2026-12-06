package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.rpg.catchup.CatchUpActivity;
import dev.fugu.rpg.catchup.CatchUpBonus;
import dev.fugu.rpg.catchup.CatchUpLedger;
import dev.fugu.rpg.catchup.CatchUpSettings;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RpgHubPanelProviderTest {
    @TempDir
    Path dir;

    private static final class FakeRuntime implements RpgHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean asyncSchedule = false;
        Throwable boomOnRead = null;
        boolean online = true;
        final Map<String, Boolean> perms = new HashMap<>();
        final List<RpgHubPanelProvider.OnlinePlayerSummary> players = new ArrayList<>();
        RpgHubPanelProvider.HuntOpSummary hunt =
                new RpgHubPanelProvider.HuntOpSummary(false, true, "待機中 (参加 0人)", true);
        final AtomicInteger openedRunes = new AtomicInteger();
        final List<String> granted = new ArrayList<>();
        final List<String> setCalls = new ArrayList<>();
        final AtomicInteger arenaSet = new AtomicInteger();
        final AtomicInteger huntStopped = new AtomicInteger();

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void scheduleSync(Runnable task) {
            if (asyncSchedule) {
                CompletableFuture.runAsync(task);
            } else {
                task.run();
            }
        }

        @Override
        public boolean isOnline(UUID playerId) {
            if (boomOnRead != null) {
                sneakyThrow(boomOnRead);
            }
            return online;
        }

        @Override
        public RpgHubPanelProvider.Access checkAccess(UUID playerId, String permission) {
            if (boomOnRead != null) {
                sneakyThrow(boomOnRead);
            }
            if (!online) {
                return RpgHubPanelProvider.Access.OFFLINE;
            }
            return Boolean.TRUE.equals(perms.get(permission))
                    ? RpgHubPanelProvider.Access.ALLOWED
                    : RpgHubPanelProvider.Access.DENIED;
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            return online && Boolean.TRUE.equals(perms.get(permission));
        }

        @Override
        public void openRunes(UUID playerId) {
            openedRunes.incrementAndGet();
        }

        @Override
        public List<RpgHubPanelProvider.OnlinePlayerSummary> onlinePlayers() {
            return List.copyOf(players);
        }

        @Override
        public RpgHubPanelProvider.HuntOpSummary huntSummary() {
            return hunt;
        }

        @Override
        public long grantXp(UUID targetId, long amount) {
            granted.add(targetId + ":" + amount);
            return amount + 500L;
        }

        @Override
        public long setXp(UUID targetId, long amount) {
            setCalls.add(targetId + ":" + amount);
            return amount;
        }

        @Override
        public String setHuntArenaHere(UUID actorId) {
            arenaSet.incrementAndGet();
            return "§aアリーナを設定しました";
        }

        @Override
        public String stopHunt() {
            huntStopped.incrementAndGet();
            hunt = new RpgHubPanelProvider.HuntOpSummary(false, true, "停止しました", true);
            return "§eハントを強制終了しました";
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> void sneakyThrow(Throwable t) throws T {
            throw (T) t;
        }
    }

    private static void assertValidTokens(HubPanelView view) {
        for (var section : view.sections()) {
            for (var row : section.rows()) {
                if (row.hasAction()) {
                    assertTrue(
                            row.actionId().matches("[a-z0-9_]{1,32}"),
                            "bad row.actionId: " + row.actionId());
                }
            }
        }
        for (var action : view.actions()) {
            assertTrue(
                    action.id().matches("[a-z0-9_]{1,32}"),
                    "bad action.id: " + action.id());
        }
    }

    @Test
    void rendersProgressMetricsAndSections() {
        LifetimeXpStore xpStore = new LifetimeXpStore(dir.resolve("xp.yml"), Logger.getGlobal());
        SkillPointService spService = new SkillPointService(xpStore);
        AttackTreeService attackTree =
                new AttackTreeService(dir.resolve("tree.yml"), Logger.getGlobal());
        CatchUpLedger ledger = new CatchUpLedger(dir.resolve("catchup.yml"), Logger.getGlobal());
        CatchUpSettings settings = new CatchUpSettings(true, 25, 500L, 3, 60L, 0.25d, true);
        long now = 10_000L;
        CatchUpActivity activity = new CatchUpActivity(60L);
        CatchUpBonus catchUp =
                new CatchUpBonus(settings, () -> 10, xpStore, ledger, activity, () -> now);

        UUID playerId = UUID.randomUUID();
        xpStore.add(playerId, 2_000L);
        catchUp.markActive(playerId, now);
        assertEquals("OK:ATK01", attackTree.tryUnlock(playerId, "ATK01", spService));

        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(
                        xpStore, spService, attackTree, catchUp, id -> RpgHubPanelProvider.Access.ALLOWED);
        assertEquals(Set.of("progress"), provider.supportedEntryIds());

        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "progress")).join();
        assertEquals("progress", view.entryId());
        assertValidTokens(view);
        assertEquals(4, view.metrics().size());
        assertEquals("累計XP", view.metrics().get(0).label());
        assertEquals("2,000 XP", view.metrics().get(0).value());
        assertEquals("所持SP", view.metrics().get(1).label());
        assertEquals("1 SP", view.metrics().get(1).value());
        assertEquals("習得ノード", view.metrics().get(2).label());
        assertEquals("1 / 11", view.metrics().get(2).value());
        assertEquals("キャッチアップ倍率", view.metrics().get(3).label());
        assertTrue(view.metrics().get(3).value().startsWith("x1."));

        assertEquals(3, view.sections().size());
        assertEquals("XP進捗", view.sections().get(0).heading());
        assertEquals("SP・攻撃ツリー状況", view.sections().get(1).heading());
        assertEquals("キャッチアップボーナス詳細", view.sections().get(2).heading());
        assertTrue(
                view.sections().get(1).rows().stream()
                        .anyMatch(r -> r.label().contains("ATK01") && r.value().equals("習得済み")));
        assertTrue(
                view.sections().get(1).rows().stream()
                        .anyMatch(r -> r.label().contains("ATK02") && r.value().startsWith("解放可能")));
        assertTrue(view.actions().isEmpty());
    }

    @Test
    void rendersHuntStatusAndRunesButtonInFullProgressMode() {
        LifetimeXpStore xpStore = new LifetimeXpStore(dir.resolve("xp2.yml"), Logger.getGlobal());
        SkillPointService spService = new SkillPointService(xpStore);
        AttackTreeService attackTree =
                new AttackTreeService(dir.resolve("tree2.yml"), Logger.getGlobal());
        CatchUpLedger ledger = new CatchUpLedger(dir.resolve("catchup2.yml"), Logger.getGlobal());
        CatchUpBonus catchUp =
                new CatchUpBonus(
                        CatchUpSettings.defaults(), () -> 1, xpStore, ledger, new CatchUpActivity(60L), () -> 1L);
        FakeRuntime rt = new FakeRuntime();
        rt.perms.put(RpgHubPanelProvider.PERMISSION, true);
        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(xpStore, spService, attackTree, catchUp, true, rt);
        assertEquals(Set.of("progress", "op_rpg"), provider.supportedEntryIds());

        UUID playerId = UUID.randomUUID();
        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "progress")).join();
        assertValidTokens(view);
        assertEquals(4, view.sections().size());
        assertEquals("協力ハント状況", view.sections().get(3).heading());
        assertEquals(1, view.actions().size());
        assertEquals("open_runes", view.actions().get(0).id());

        // Missing fugu.runes.use denies opening RunesGui even with fugu.progress.view.
        HubPanelView deniedRunes =
                provider.act(HubPanelRequest.action(playerId, "Taro", "progress", "open_runes"))
                        .join();
        assertEquals(0, rt.openedRunes.get());
        assertEquals(HubPanelView.TONE_DANGER, deniedRunes.noticeTone());
        assertTrue(deniedRunes.notice().contains(RpgHubPanelProvider.PERM_RUNES));

        rt.perms.put(RpgHubPanelProvider.PERM_RUNES, true);
        HubPanelView acted =
                provider.act(HubPanelRequest.action(playerId, "Taro", "progress", "open_runes"))
                        .join();
        assertEquals(1, rt.openedRunes.get());
        assertEquals(HubPanelView.TONE_OK, acted.noticeTone());
    }

    @Test
    void deniesProgressWhenPermissionMissing() {
        LifetimeXpStore xpStore = new LifetimeXpStore(dir.resolve("xp3.yml"), Logger.getGlobal());
        SkillPointService spService = new SkillPointService(xpStore);
        AttackTreeService attackTree =
                new AttackTreeService(dir.resolve("tree3.yml"), Logger.getGlobal());
        CatchUpLedger ledger = new CatchUpLedger(dir.resolve("catchup3.yml"), Logger.getGlobal());
        CatchUpBonus catchUp =
                new CatchUpBonus(
                        CatchUpSettings.defaults(), () -> 1, xpStore, ledger, new CatchUpActivity(60L), () -> 1L);

        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(
                        xpStore, spService, attackTree, catchUp, id -> RpgHubPanelProvider.Access.DENIED);
        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "NoPerm", "progress")).join();
        assertEquals("権限なし", view.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, view.statusTone());
        assertFalse(view.sections().isEmpty());
    }

    @Test
    void opRpgFailClosedChecksPermissionsOnInspectAndActWithTwoStepConfirmations() {
        LifetimeXpStore xpStore = new LifetimeXpStore(dir.resolve("xp4.yml"), Logger.getGlobal());
        SkillPointService spService = new SkillPointService(xpStore);
        AttackTreeService attackTree =
                new AttackTreeService(dir.resolve("tree4.yml"), Logger.getGlobal());
        CatchUpLedger ledger = new CatchUpLedger(dir.resolve("catchup4.yml"), Logger.getGlobal());
        CatchUpBonus catchUp =
                new CatchUpBonus(
                        CatchUpSettings.defaults(), () -> 1, xpStore, ledger, new CatchUpActivity(60L), () -> 1L);
        FakeRuntime rt = new FakeRuntime();
        UUID opId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        rt.players.add(new RpgHubPanelProvider.OnlinePlayerSummary(opId, "Admin", 100L, 0));
        rt.players.add(new RpgHubPanelProvider.OnlinePlayerSummary(targetId, "Hanako", 500L, 1));
        rt.hunt = new RpgHubPanelProvider.HuntOpSummary(true, true, "§c戦闘中", true);

        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(xpStore, spService, attackTree, catchUp, true, rt);

        // No admin permissions -> denied on both inspect and act
        HubPanelView deniedInspect =
                provider.inspect(HubPanelRequest.inspect(opId, "Admin", "op_rpg")).join();
        assertEquals("権限なし", deniedInspect.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, deniedInspect.statusTone());
        HubPanelView deniedAct =
                provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "confirm_hunt_stop"))
                        .join();
        assertEquals("権限なし", deniedAct.statusBadge());
        assertEquals(0, rt.huntStopped.get());

        // Grant-only admin cannot run hunt admin actions
        rt.perms.put(RpgHubPanelProvider.PERM_PROGRESS_GRANT, true);
        HubPanelView grantView =
                provider.inspect(HubPanelRequest.inspect(opId, "Admin", "op_rpg")).join();
        assertValidTokens(grantView);
        assertNotNull(grantView.input());
        HubPanelView huntDenied =
                provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "req_hunt_stop"))
                        .join();
        assertEquals("権限なし", huntDenied.statusBadge());
        assertEquals(0, rt.huntStopped.get());

        // Select target (index 1 = Hanako), 2-step XP grant uses snapshotted amount even if input changes
        provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "select_player_1")).join();
        HubPanelView reqGrant =
                provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "req_xp_grant", "1000"))
                        .join();
        assertTrue(rt.granted.isEmpty());
        assertTrue(reqGrant.actions().stream().anyMatch(a -> "confirm_xp_grant".equals(a.id())));
        provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "confirm_xp_grant", "999999"))
                .join();
        assertEquals(List.of(targetId + ":1000"), rt.granted);

        // 2-step XP set
        provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "req_xp_set", "2500")).join();
        assertTrue(rt.setCalls.isEmpty());
        provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "confirm_xp_set", "0")).join();
        assertEquals(List.of(targetId + ":2500"), rt.setCalls);

        // Hunt admin permission enables arena set & hunt stop with 2-step confirm
        rt.perms.put(RpgHubPanelProvider.PERM_HUNT_ADMIN, true);
        provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "req_hunt_arena")).join();
        assertEquals(0, rt.arenaSet.get());
        provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "confirm_hunt_arena")).join();
        assertEquals(1, rt.arenaSet.get());

        provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "req_hunt_stop")).join();
        assertEquals(0, rt.huntStopped.get());
        provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "confirm_hunt_stop")).join();
        assertEquals(1, rt.huntStopped.get());

        // Revoking permissions clears opStates so stale pending confirm does not survive re-grant.
        provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "req_hunt_stop")).join();
        rt.perms.clear();
        HubPanelView revoked =
                provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "confirm_hunt_stop"))
                        .join();
        assertEquals("権限なし", revoked.statusBadge());
        assertEquals(1, rt.huntStopped.get());
        rt.perms.put(RpgHubPanelProvider.PERM_HUNT_ADMIN, true);
        HubPanelView afterRegrant =
                provider.act(HubPanelRequest.action(opId, "Admin", "op_rpg", "confirm_hunt_stop"))
                        .join();
        assertEquals(1, rt.huntStopped.get());
        assertEquals(HubPanelView.TONE_WARN, afterRegrant.noticeTone());
    }

    @Test
    void neverHangsWhenScheduledTaskThrowsThrowable() throws Exception {
        LifetimeXpStore xpStore = new LifetimeXpStore(dir.resolve("xp5.yml"), Logger.getGlobal());
        SkillPointService spService = new SkillPointService(xpStore);
        AttackTreeService attackTree =
                new AttackTreeService(dir.resolve("tree5.yml"), Logger.getGlobal());
        CatchUpLedger ledger = new CatchUpLedger(dir.resolve("catchup5.yml"), Logger.getGlobal());
        CatchUpBonus catchUp =
                new CatchUpBonus(
                        CatchUpSettings.defaults(), () -> 1, xpStore, ledger, new CatchUpActivity(60L), () -> 1L);
        FakeRuntime rt = new FakeRuntime();
        rt.primaryThread = false;
        rt.asyncSchedule = true;
        rt.boomOnRead = new AssertionError("unexpected error");
        RpgHubPanelProvider provider =
                new RpgHubPanelProvider(xpStore, spService, attackTree, catchUp, true, rt);

        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Op", "op_rpg"))
                        .get(3, TimeUnit.SECONDS);
        assertEquals("取得エラー", view.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, view.statusTone());
    }
}
