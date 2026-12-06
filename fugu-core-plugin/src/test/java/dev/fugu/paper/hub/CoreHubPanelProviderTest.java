package dev.fugu.paper.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.api.pack.PackEntry;
import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.FuguCore;
import dev.fugu.core.difficulty.ServerDayCore;
import dev.fugu.paper.difficulty.MobDayCap;
import dev.fugu.paper.mailbox.MailboxFormatter;
import dev.fugu.paper.notice.JoinNotices;
import dev.fugu.paper.pack.CoreResourcePackCoordinator;
import dev.fugu.paper.pay.PayService;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class CoreHubPanelProviderTest {
    private static final UUID PLAYER_UUID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID BOB_UUID = UUID.fromString("22222222-3333-4444-5555-666666666666");
    private static final UUID CHARLIE_UUID = UUID.fromString("33333333-4444-5555-6666-777777777777");
    private static final Pattern ACTION_TOKEN = Pattern.compile("^[a-z0-9_]{1,32}$");

    private static final class StubRuntime implements CoreHubPanelProvider.Runtime {
        CoreHubPanelProvider.Access access = CoreHubPanelProvider.Access.ALLOWED;
        boolean localAddress = false;
        boolean economyActive = true;
        boolean primaryThread = true;
        boolean op = false;
        boolean inRaid = false;
        Set<String> deniedPermissions = new HashSet<>();
        RuntimeException asyncFailure;
        EntitlementService entitlements;
        ControlContext controlContext;
        PayService payService;
        boolean hudMoney = true;
        boolean hudStats = true;
        boolean hudPerf = true;
        CoordinateShareService.Visibility coordsVis = CoordinateShareService.Visibility.PUBLIC;
        int currentDay = 10;
        long uptimeMs = ServerDayCore.MS_PER_DAY * 9L + (3L * 60L * 60L * 1000L);
        int openHoldsCount = 2;
        int smokeDailyCalls = 0;
        CoreResourcePackCoordinator packCoordinator =
                CoreResourcePackCoordinator.headless(Logger.getLogger("hub-test"));
        CoreHubPanelProvider.ClaimBatchOutcome nextClaimOutcome =
                new CoreHubPanelProvider.ClaimBatchOutcome(0, List.of(), true, false, "");
        Runnable onClaimAll;
        final AtomicInteger asyncCalls = new AtomicInteger();
        final AtomicInteger claimCalls = new AtomicInteger();
        final AtomicInteger reapplyCalls = new AtomicInteger();

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void runOnMain(Runnable task) {
            task.run();
        }

        @Override
        public void runAsync(Runnable task) {
            asyncCalls.incrementAndGet();
            if (asyncFailure != null) {
                throw asyncFailure;
            }
            task.run();
        }

        @Override
        public CoreHubPanelProvider.PlayerState inspectPlayer(UUID playerId) {
            return new CoreHubPanelProvider.PlayerState(access, localAddress);
        }

        @Override
        public boolean isEconomyActive() {
            return economyActive;
        }

        @Override
        public EntitlementService entitlementService() {
            return entitlements;
        }

        @Override
        public ControlContext controlContext() {
            return controlContext;
        }

        @Override
        public CoreHubPanelProvider.ClaimBatchOutcome claimAll(UUID playerId) {
            claimCalls.incrementAndGet();
            if (onClaimAll != null) {
                onClaimAll.run();
            }
            return nextClaimOutcome;
        }

        @Override
        public List<PackEntry> registeredPacks() {
            return packCoordinator.registered();
        }

        @Override
        public boolean isPackCurrent(UUID playerId, PackEntry entry, boolean localPlayer) {
            return packCoordinator.isCurrent(playerId, entry, localPlayer);
        }

        @Override
        public void reapplyPacks(UUID playerId) {
            reapplyCalls.incrementAndGet();
            InetAddress addr;
            try {
                addr = InetAddress.getByName(localAddress ? "192.168.11.5" : "203.0.113.9");
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
            packCoordinator.apply(playerId, addr, (id, url, sha1, prompt, required) -> {});
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            if (access != CoreHubPanelProvider.Access.ALLOWED) {
                return false;
            }
            return !deniedPermissions.contains(permission);
        }

        @Override
        public boolean isOp(UUID playerId) {
            return access == CoreHubPanelProvider.Access.ALLOWED && op;
        }

        @Override
        public boolean isInRaidWorld(UUID playerId) {
            return inRaid;
        }

        @Override
        public PayService payService() {
            return payService;
        }

        @Override
        public CoreHubPanelProvider.HudSnapshot hudSnapshot(UUID playerId) {
            return new CoreHubPanelProvider.HudSnapshot(hudMoney, hudStats, hudPerf, op, 19.87, 12.34);
        }

        @Override
        public boolean toggleHud(UUID playerId, String noticeType) {
            switch (noticeType) {
                case "hud_money_toggle" -> hudMoney = !hudMoney;
                case "hud_stats_toggle" -> hudStats = !hudStats;
                case "hud_perf_toggle" -> hudPerf = !hudPerf;
                default -> { return false; }
            }
            return true;
        }

        @Override
        public CoreHubPanelProvider.CoordsSnapshot coordsSnapshot(UUID playerId) {
            return new CoreHubPanelProvider.CoordsSnapshot(
                    "Overworld",
                    123.5,
                    64.0,
                    -45.5,
                    coordsVis,
                    !deniedPermissions.contains(CoreHubPanelProvider.PERMISSION_COORDS_SHARE),
                    !deniedPermissions.contains(CoreHubPanelProvider.PERMISSION_COORDS_VISIBILITY));
        }

        @Override
        public CoreHubPanelProvider.ActionOutcome shareCoordsNow(UUID playerId) {
            return new CoreHubPanelProvider.ActionOutcome(true, "現在座標をチャットに共有しました");
        }

        @Override
        public CoreHubPanelProvider.ActionOutcome setCoordsVisibility(
                UUID playerId, CoordinateShareService.Visibility visibility) {
            this.coordsVis = visibility;
            return new CoreHubPanelProvider.ActionOutcome(true, "TAB表示を変更しました");
        }

        @Override
        public CoreHubPanelProvider.DifficultySnapshot difficultySnapshot() {
            return new CoreHubPanelProvider.DifficultySnapshot(
                    new ServerDayCore.State(uptimeMs, currentDay, "2026-12-03T00:00:00Z"),
                    MobDayCap.defaults());
        }

        @Override
        public CoreHubPanelProvider.DifficultySnapshot setServerDay(int day) {
            this.currentDay = day;
            return difficultySnapshot();
        }

        @Override
        public CoreHubPanelProvider.ControlStatusSnapshot controlStatusSnapshot(UUID playerId) {
            ControlContext ctx = controlContext();
            return new CoreHubPanelProvider.ControlStatusSnapshot(
                    economyActive ? "ACTIVE" : "MAINTENANCE",
                    ctx == null ? "dep-1234567890" : ctx.deploymentId().value(),
                    ctx == null ? 1L : ctx.controlEpoch(),
                    economyActive,
                    currentDay,
                    openHoldsCount);
        }

        @Override
        public String runSelftest() {
            return "selftest modernLayout=true playersDir=world/players";
        }

        @Override
        public CompletableFuture<CoreHubPanelProvider.ActionOutcome> grantAsyncTestReward(
                UUID playerId, long minor) {
            return CompletableFuture.completedFuture(
                    new CoreHubPanelProvider.ActionOutcome(true, "テスト報酬 +" + (minor / 100) + " コインを付与しました"));
        }

        @Override
        public CoreHubPanelProvider.ActionOutcome smokeCompleteDaily(UUID playerId) {
            smokeDailyCalls++;
            return new CoreHubPanelProvider.ActionOutcome(true, "本日のデイリー課題 3 件を完了状態にしました。");
        }
    }

    private static void assertValidActionTokens(HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(
                    ACTION_TOKEN.matcher(action.id()).matches(),
                    "Invalid action id: " + action.id());
        }
        for (HubPanelView.Section section : view.sections()) {
            for (HubPanelView.Row row : section.rows()) {
                if (row.hasAction()) {
                    assertTrue(
                            ACTION_TOKEN.matcher(row.actionId()).matches(),
                            "Invalid row actionId: " + row.actionId());
                }
            }
        }
    }

    @Test
    void supportedEntryIdsMatchExpectedNinePanels() {
        CoreHubPanelProvider provider =
                new CoreHubPanelProvider(new StubRuntime(), new MailboxFormatter(2));
        assertEquals(
                Set.of(
                        "fugu_mailbox",
                        "fugu_claim",
                        "fugu_packs",
                        "fugu_pay",
                        "hud",
                        "coords_gui",
                        "difficulty",
                        "op_core",
                        "op_hud_perf"),
                provider.supportedEntryIds());
    }

    @Test
    void mailboxInspectFormatsPendingEntriesWithoutAutoClaimingAndOffloadsAsync() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId("dep-hub"), 1L, true))
                            .adoptedContext();
            RewardGrantService grants = new RewardGrantService(core.operations());
            PlayerId pid = new PlayerId(PLAYER_UUID.toString());
            grants.grant(
                    new IdempotencyKey("hub-diamond-1"),
                    pid,
                    new RewardDefinition(
                            "gift", 1, "fugu_coin", 0L, "item", "{\"id\":\"minecraft:diamond\",\"count\":2}"),
                    ctx);
            grants.grant(
                    new IdempotencyKey("hub-ticket-1"),
                    pid,
                    new RewardDefinition(
                            "ticket", 1, "fugu_coin", 0L, "item", "{\"id\":\"fugu:gacha_ticket_rare\",\"count\":1}"),
                    ctx);

            StubRuntime runtime = new StubRuntime();
            runtime.entitlements = core.entitlements();
            runtime.controlContext = ctx;
            CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));

            HubPanelView view =
                    provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_mailbox")).join();
            assertEquals("fugu_mailbox", view.entryId());
            assertEquals("未受取 2件", view.statusBadge());
            assertEquals(HubPanelView.TONE_WARN, view.statusTone());
            assertEquals(1, runtime.asyncCalls.get());
            assertEquals(0, runtime.claimCalls.get(), "inspect must never auto-claim");

            assertEquals("2 件", view.metrics().get(0).value());
            assertEquals("2 件", view.metrics().get(2).value());
            assertEquals("受取可能", view.metrics().get(3).value());

            List<HubPanelView.Row> rows = view.sections().get(0).rows();
            assertEquals(2, rows.size());
            assertEquals("1. ダイヤモンド ×2", rows.get(0).label());
            assertEquals("2. ガチャチケット（レア） ×1", rows.get(1).label());
            for (HubPanelView.Row row : rows) {
                assertFalse(row.label().contains("{"));
                assertFalse(row.label().contains("fugu:"));
            }

            assertEquals(1, view.actions().size());
            assertEquals("claim_all", view.actions().get(0).id());
            assertTrue(view.actions().get(0).enabled());

            // Entitlements must remain AVAILABLE after inspect.
            assertEquals(
                    2,
                    core.entitlements()
                            .listMailbox(new EntitlementService.MailboxRequest(pid, ctx))
                            .entries()
                            .size());
        }
    }

    @Test
    void mailboxInspectAggregatesCoinAndItemEntriesInMetrics() {
        StubRuntime runtime = new StubRuntime();
        runtime.entitlements =
                request ->
                        EntitlementService.MailboxResult.ok(
                                List.of(
                                        new EntitlementService.MailboxEntry(
                                                new EntitlementId(UUID.randomUUID().toString()),
                                                EntitlementStatus.AVAILABLE,
                                                "coins",
                                                "{\"amount_minor\":1550}"),
                                        new EntitlementService.MailboxEntry(
                                                new EntitlementId(UUID.randomUUID().toString()),
                                                EntitlementStatus.AVAILABLE,
                                                "item",
                                                "{\"id\":\"minecraft:emerald\",\"count\":3}")));
        runtime.controlContext =
                new ControlContext(new DeploymentId("dep"), 1L);
        CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));

        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_claim")).join();
        assertEquals("未受取 2件", view.statusBadge());
        assertEquals("2 件", view.metrics().get(0).value());
        assertEquals("15.5 コイン", view.metrics().get(1).value());
        assertEquals("1 件", view.metrics().get(2).value());
        assertEquals("1. コイン 15.5", view.sections().get(0).rows().get(0).label());
        assertEquals("2. エメラルド ×3", view.sections().get(0).rows().get(1).label());
    }

    @Test
    void mailboxEmptyAndMaintenanceStatesDisableClaimButton() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId("dep-empty"), 1L, true))
                            .adoptedContext();
            StubRuntime runtime = new StubRuntime();
            runtime.entitlements = core.entitlements();
            runtime.controlContext = ctx;
            CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));

            HubPanelView emptyView =
                    provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_mailbox")).join();
            assertEquals("未受取なし", emptyView.statusBadge());
            assertEquals(HubPanelView.TONE_OK, emptyView.statusTone());
            assertEquals(MailboxFormatter.EMPTY, emptyView.sections().get(0).rows().get(0).value());
            assertFalse(emptyView.actions().get(0).enabled());

            runtime.economyActive = false;
            HubPanelView maintView =
                    provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_claim")).join();
            assertEquals("メンテナンス中", maintView.statusBadge());
            assertEquals(HubPanelView.TONE_WARN, maintView.statusTone());
            assertEquals(JoinNotices.MAINTENANCE, maintView.sections().get(0).rows().get(0).value());
            assertFalse(maintView.actions().get(0).enabled());

            HubPanelView maintAct =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_claim", "claim_all"))
                            .join();
            assertEquals(JoinNotices.MAINTENANCE, maintAct.notice());
            assertEquals(HubPanelView.TONE_WARN, maintAct.noticeTone());
            assertFalse(maintAct.refreshDashboard());
            assertEquals(0, runtime.claimCalls.get());
        }
    }

    @Test
    void mailboxClaimAllSetsRefreshDashboardAndInventoryFullNotice() {
        StubRuntime runtime = new StubRuntime();
        List<EntitlementService.MailboxEntry> entries = new ArrayList<>();
        entries.add(
                new EntitlementService.MailboxEntry(
                        new EntitlementId(UUID.randomUUID().toString()),
                        EntitlementStatus.AVAILABLE,
                        "item",
                        "{\"id\":\"minecraft:diamond\",\"count\":1}"));
        entries.add(
                new EntitlementService.MailboxEntry(
                        new EntitlementId(UUID.randomUUID().toString()),
                        EntitlementStatus.AVAILABLE,
                        "item",
                        "{\"id\":\"minecraft:emerald\",\"count\":1}"));
        runtime.entitlements = request -> EntitlementService.MailboxResult.ok(entries);
        runtime.controlContext = new ControlContext(new DeploymentId("dep"), 1L);
        runtime.onClaimAll = () -> entries.remove(0);
        runtime.nextClaimOutcome =
                new CoreHubPanelProvider.ClaimBatchOutcome(
                        1, List.of("ダイヤモンド ×1"), false, true, "カバンがいっぱいです");

        CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));
        HubPanelView partial =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_claim", "claim_all"))
                        .join();
        assertEquals(1, runtime.claimCalls.get());
        assertTrue(partial.refreshDashboard());
        assertEquals(HubPanelView.TONE_WARN, partial.noticeTone());
        assertTrue(partial.notice().contains("1 件受け取りましたが、カバンがいっぱいのため残り 1 件"));
        assertEquals("未受取 1件", partial.statusBadge());

        runtime.onClaimAll = entries::clear;
        runtime.nextClaimOutcome =
                new CoreHubPanelProvider.ClaimBatchOutcome(1, List.of("エメラルド ×1"), true, false, "");
        HubPanelView complete =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_mailbox", "claim_all"))
                        .join();
        assertTrue(complete.refreshDashboard());
        assertEquals(HubPanelView.TONE_OK, complete.noticeTone());
        assertEquals("1 件の郵便を受け取りました", complete.notice());
        assertEquals("未受取なし", complete.statusBadge());
    }

    @Test
    void rejectsUnknownActionsAndPermissionDeniedOrOffline() {
        StubRuntime runtime = new StubRuntime();
        runtime.entitlements = request -> EntitlementService.MailboxResult.ok(List.of());
        runtime.controlContext = new ControlContext(new DeploymentId("dep"), 1L);
        CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));

        HubPanelView unknownMailboxAction =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_mailbox", "drop_all"))
                        .join();
        assertEquals(0, runtime.claimCalls.get());
        assertEquals(HubPanelView.TONE_WARN, unknownMailboxAction.noticeTone());
        assertTrue(unknownMailboxAction.notice().contains("drop_all"));
        assertFalse(unknownMailboxAction.refreshDashboard());

        HubPanelView unknownPacksAction =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_packs", "delete_all"))
                        .join();
        assertEquals(0, runtime.reapplyCalls.get());
        assertEquals(HubPanelView.TONE_WARN, unknownPacksAction.noticeTone());
        assertTrue(unknownPacksAction.notice().contains("delete_all"));
        assertFalse(unknownPacksAction.refreshDashboard());

        HubPanelView unsupportedEntry =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "unknown_entry")).join();
        assertEquals("未対応", unsupportedEntry.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, unsupportedEntry.statusTone());

        runtime.access = CoreHubPanelProvider.Access.DENIED;
        HubPanelView denied =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_packs")).join();
        assertEquals("権限なし", denied.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());

        runtime.access = CoreHubPanelProvider.Access.OFFLINE;
        HubPanelView offline =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_mailbox")).join();
        assertEquals("オフライン", offline.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, offline.statusTone());
    }

    @Test
    void packsViewRendersRegisteredPacksAndReappliesEvenDuringMaintenance() {
        StubRuntime runtime = new StubRuntime();
        runtime.economyActive = false;
        CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));

        HubPanelView emptyPacks =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_packs")).join();
        assertEquals("登録なし", emptyPacks.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, emptyPacks.statusTone());
        assertFalse(emptyPacks.actions().get(0).enabled());

        byte[] sha1 = new byte[] {0x0a, 0x0b, 0x0c, 0x0d, 0x0e, 0x0f};
        runtime.packCoordinator.register(
                new PackEntry(
                        UUID.nameUUIDFromBytes("gacha".getBytes()),
                        "gacha_tickets",
                        "ガチャ券パック",
                        "チケット見た目",
                        "https://media.knt5.com/gacha.zip",
                        "http://192.168.11.10:8165/gacha.zip",
                        sha1,
                        true));
        runtime.packCoordinator.register(
                new PackEntry(
                        UUID.nameUUIDFromBytes("lan_only".getBytes()),
                        "soundboard",
                        "角笛パック",
                        "LANテスト",
                        "",
                        "http://192.168.11.10:8167/sound.zip",
                        sha1,
                        false));

        HubPanelView externalView =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_packs")).join();
        assertEquals("2件登録", externalView.statusBadge());
        assertEquals("2 件", externalView.metrics().get(0).value());
        assertEquals("0 / 2 件", externalView.metrics().get(1).value());
        assertEquals("外部ネットワーク", externalView.metrics().get(2).value());
        assertTrue(externalView.actions().get(0).enabled());

        List<HubPanelView.Row> rows = externalView.sections().get(0).rows();
        assertEquals(2, rows.size());
        assertTrue(rows.get(0).label().contains("gacha_tickets"));
        assertEquals("必須 / 未送信", rows.get(0).value());
        assertTrue(rows.get(0).subtext().contains("0a0b0c0d"));
        assertTrue(rows.get(0).subtext().contains("公開URL"));
        assertEquals("任意 / 配信対象外", rows.get(1).value());
        assertFalse(rows.get(1).subtext().contains("192.168."), "must not leak LAN IP");

        HubPanelView reapplied =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_packs", "reapply"))
                        .join();
        assertEquals(1, runtime.reapplyCalls.get());
        assertEquals("リソースパックを再送信しました", reapplied.notice());
        assertEquals(HubPanelView.TONE_OK, reapplied.noticeTone());
        assertEquals("1 / 2 件", reapplied.metrics().get(1).value());
        assertEquals("送信済み (2件)", reapplied.statusBadge());
        assertEquals(HubPanelView.TONE_OK, reapplied.statusTone());
    }

    @Test
    void claimAllPreservesClaimNoticeAndRefreshDashboardWhenPostClaimReloadFails() {
        // 1. Unavailable entitlements/controlContext after claim_all still preserves outcome & refreshDashboard.
        StubRuntime unavailableRuntime = new StubRuntime();
        unavailableRuntime.entitlements = null;
        unavailableRuntime.controlContext = new ControlContext(new DeploymentId("dep"), 1L);
        unavailableRuntime.nextClaimOutcome =
                new CoreHubPanelProvider.ClaimBatchOutcome(2, List.of("ダイヤモンド ×2"), true, false, "");
        CoreHubPanelProvider unavailableProvider =
                new CoreHubPanelProvider(unavailableRuntime, new MailboxFormatter(2));

        HubPanelView unavailableAfterClaim =
                unavailableProvider
                        .act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_claim", "claim_all"))
                        .join();
        assertEquals(1, unavailableRuntime.claimCalls.get());
        assertEquals("準備中", unavailableAfterClaim.statusBadge());
        assertEquals("2 件の郵便を受け取りました", unavailableAfterClaim.notice());
        assertEquals(HubPanelView.TONE_OK, unavailableAfterClaim.noticeTone());
        assertTrue(unavailableAfterClaim.refreshDashboard());

        // 2. Async scheduler exception after claim_all still preserves outcome & refreshDashboard.
        StubRuntime schedulerFailRuntime = new StubRuntime();
        schedulerFailRuntime.entitlements = request -> EntitlementService.MailboxResult.ok(List.of());
        schedulerFailRuntime.controlContext = new ControlContext(new DeploymentId("dep"), 1L);
        schedulerFailRuntime.nextClaimOutcome =
                new CoreHubPanelProvider.ClaimBatchOutcome(
                        1, List.of("エメラルド ×1"), false, true, "カバンがいっぱいです");
        schedulerFailRuntime.asyncFailure = new IllegalStateException("plugin disabling");
        CoreHubPanelProvider schedulerFailProvider =
                new CoreHubPanelProvider(schedulerFailRuntime, new MailboxFormatter(2));

        HubPanelView schedulerFailAfterClaim =
                schedulerFailProvider
                        .act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_mailbox", "claim_all"))
                        .join();
        assertEquals(1, schedulerFailRuntime.claimCalls.get());
        assertEquals("取得エラー", schedulerFailAfterClaim.statusBadge());
        assertTrue(
                schedulerFailAfterClaim.notice().contains("1 件受け取りましたが、カバンがいっぱいのため残り 0 件"));
        assertEquals(HubPanelView.TONE_WARN, schedulerFailAfterClaim.noticeTone());
        assertTrue(schedulerFailAfterClaim.refreshDashboard());
    }

    @Test
    void fuguPayDraftConfirmAndTransferEndToEnd() {
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId("dep-hub-pay"), 1L, true))
                            .adoptedContext();
            CurrencyId coin = new CurrencyId("fugu_coin");
            core.currency()
                    .postSourceReward(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey("seed-taro"),
                                    new PlayerId(PLAYER_UUID.toString()),
                                    new AccountId("system:source"),
                                    Money.ofMinor(coin, 100_000L),
                                    ctx,
                                    "seed"));

            List<String> bobNotices = new ArrayList<>();
            Map<String, PayService.TargetInfo> online = new HashMap<>();
            online.put("Bob", new PayService.TargetInfo(BOB_UUID, "Bob", true));
            Map<String, PayService.TargetInfo> cached = new HashMap<>();
            cached.put("Charlie", new PayService.TargetInfo(CHARLIE_UUID, "Charlie", false));

            PayService payService =
                    new PayService(
                            new PayService.Runtime() {
                                @Override
                                public boolean isEconomyActive() { return true; }
                                @Override
                                public CurrencyService currencyService() { return core.currency(); }
                                @Override
                                public ControlContext controlContext() { return ctx; }
                                @Override
                                public boolean isInRaidWorld(UUID playerId) { return false; }
                                @Override
                                public Optional<PayService.TargetInfo> findOnlineTarget(String name) {
                                    return online.values().stream()
                                            .filter(t -> t.name().equalsIgnoreCase(name))
                                            .findFirst();
                                }
                                @Override
                                public Optional<PayService.TargetInfo> findCachedOfflineTarget(String name) {
                                    return cached.values().stream()
                                            .filter(t -> t.name().equalsIgnoreCase(name))
                                            .findFirst();
                                }
                                @Override
                                public List<PayService.TargetInfo> listOnlineTargets(UUID excludePlayerId) {
                                    return online.values().stream()
                                            .filter(t -> !t.playerId().equals(excludePlayerId))
                                            .toList();
                                }
                                @Override
                                public void runOnMain(Runnable task) { task.run(); }
                                @Override
                                public void runAsync(Runnable task) { task.run(); }
                                @Override
                                public boolean notifyRecipient(UUID targetId, String senderName, String formattedAmount) {
                                    if (BOB_UUID.equals(targetId)) {
                                        bobNotices.add(senderName + "->" + formattedAmount);
                                        return true;
                                    }
                                    return false;
                                }
                                @Override
                                public void logInfo(String message) {}
                                @Override
                                public void logWarning(String message, Throwable error) {}
                            },
                            coin,
                            2,
                            1L,
                            100_000_000L);

            StubRuntime runtime = new StubRuntime();
            runtime.controlContext = ctx;
            runtime.payService = payService;
            CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));

            HubPanelView init =
                    provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_pay")).join();
            assertValidActionTokens(init);
            assertEquals("MODE_TEXT".equals(HubPanelView.Input.MODE_TEXT) ? "text" : "text", init.input().mode());
            assertEquals(32, init.input().maxLength());
            assertEquals(7, init.actions().size());
            assertEquals("select_p_0", init.sections().get(0).rows().get(0).actionId());
            assertFalse(init.actions().get(6).enabled(), "to_confirm disabled until target and amount");

            HubPanelView picked =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "select_p_0"))
                            .join();
            assertEquals("選択中", picked.sections().get(0).rows().get(0).value());

            HubPanelView setAmt =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "set_amount", "250"))
                            .join();
            assertEquals("250 コイン", setAmt.metrics().get(2).value());

            HubPanelView added =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "add_100"))
                            .join();
            assertEquals("350 コイン", added.metrics().get(2).value());
            assertTrue(added.actions().get(6).enabled());

            HubPanelView confirmView =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "to_confirm"))
                            .join();
            assertValidActionTokens(confirmView);
            assertEquals(2, confirmView.actions().size());
            assertEquals("confirm_send", confirmView.actions().get(0).id());
            assertEquals("back_edit", confirmView.actions().get(1).id());

            HubPanelView sent =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "confirm_send"))
                            .join();
            assertValidActionTokens(sent);
            assertTrue(sent.refreshDashboard());
            assertEquals(HubPanelView.TONE_OK, sent.noticeTone());
            assertEquals(1, bobNotices.size());
            assertEquals("Taro->350", bobNotices.get(0));
            assertEquals("650 コイン", sent.metrics().get(0).value());
            assertEquals("未選択", sent.metrics().get(1).value(), "draft cleared after send");

            // Cached offline search & reset_draft
            HubPanelView foundCached =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "find_player", "Charlie"))
                            .join();
            assertEquals(HubPanelView.TONE_OK, foundCached.noticeTone());
            assertTrue(foundCached.metrics().get(1).value().contains("Charlie"));

            HubPanelView reset =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "reset_draft"))
                            .join();
            assertEquals("未選択", reset.metrics().get(1).value());
        }
    }

    @Test
    void hudCoordsAndDifficultyPanelsReflectStateAndEnforcePermissions() {
        StubRuntime runtime = new StubRuntime();
        CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));

        // Non-OP HUD: 2 toggles only, toggle_perf blocked
        HubPanelView hudNonOp =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "hud")).join();
        assertValidActionTokens(hudNonOp);
        assertEquals(2, hudNonOp.actions().size());
        HubPanelView perfDenied =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "hud", "toggle_perf")).join();
        assertEquals(HubPanelView.TONE_DANGER, perfDenied.noticeTone());

        HubPanelView toggledMoney =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "hud", "toggle_money")).join();
        assertEquals(HubPanelView.TONE_OK, toggledMoney.noticeTone());
        assertEquals("OFF", toggledMoney.metrics().get(0).value());

        // OP HUD shows 3 toggles
        runtime.op = true;
        HubPanelView hudOp = provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "hud")).join();
        assertEquals(3, hudOp.actions().size());

        // Coords panel
        HubPanelView coordsView =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "coords_gui")).join();
        assertValidActionTokens(coordsView);
        assertEquals("公開", coordsView.metrics().get(2).value());
        HubPanelView approxView =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "coords_gui", "vis_approx"))
                        .join();
        assertEquals("だいたい", approxView.metrics().get(2).value());

        runtime.deniedPermissions.add(CoreHubPanelProvider.PERMISSION_COORDS_VISIBILITY);
        HubPanelView visDenied =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "coords_gui", "vis_hidden"))
                        .join();
        assertEquals(HubPanelView.TONE_DANGER, visDenied.noticeTone());

        // Difficulty panel
        HubPanelView diffView =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "difficulty")).join();
        assertValidActionTokens(diffView);
        assertEquals("Day 10", diffView.metrics().get(0).value());
        assertEquals(2, diffView.sections().size());
        assertTrue(diffView.sections().get(1).rows().size() >= 5);
    }

    @Test
    void opCoreAndOpHudPerfEnforceStrictPermissionsAndTwoStepConfirmation() {
        StubRuntime runtime = new StubRuntime();
        runtime.deniedPermissions.add(CoreHubPanelProvider.PERMISSION_ADMIN);
        runtime.deniedPermissions.add(CoreHubPanelProvider.PERMISSION_DIFFICULTY_ADMIN);
        CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));

        // Regular player denied on both op_core and op_hud_perf
        assertEquals(
                "権限なし",
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "op_core")).join().statusBadge());
        assertEquals(
                "権限なし",
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "op_hud_perf")).join().statusBadge());

        // Admin perm without isOp: op_core allowed, op_hud_perf STILL STRICTLY DENIED!
        runtime.deniedPermissions.remove(CoreHubPanelProvider.PERMISSION_ADMIN);
        runtime.deniedPermissions.remove(CoreHubPanelProvider.PERMISSION_DIFFICULTY_ADMIN);
        assertEquals(
                "権限なし",
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "op_hud_perf")).join().statusBadge());
        assertEquals(
                "権限なし",
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_hud_perf", "toggle_perf"))
                        .join()
                        .statusBadge());

        // Only difficulty.admin: setday works, selftest/asyncreward denied
        runtime.deniedPermissions.add(CoreHubPanelProvider.PERMISSION_ADMIN);
        HubPanelView selftestDenied =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "run_selftest")).join();
        assertEquals(HubPanelView.TONE_DANGER, selftestDenied.noticeTone());

        // Direct confirm_setday without req_setday fails closed
        HubPanelView unrequestedConfirm =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "confirm_setday")).join();
        assertEquals(HubPanelView.TONE_WARN, unrequestedConfirm.noticeTone());
        assertEquals(10, runtime.currentDay);

        // 2-step setday flow
        HubPanelView reqSetDay =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "req_setday", "20"))
                        .join();
        assertValidActionTokens(reqSetDay);
        assertEquals("confirm_setday", reqSetDay.actions().get(0).id());
        assertEquals("cancel_op", reqSetDay.actions().get(1).id());
        HubPanelView confirmedSetDay =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "confirm_setday"))
                        .join();
        assertEquals(20, runtime.currentDay);
        assertTrue(confirmedSetDay.refreshDashboard());
        assertEquals(HubPanelView.TONE_OK, confirmedSetDay.noticeTone());

        // Full OP: selftest, asyncreward 2-step, smoke_daily 2-step, and op_hud_perf
        runtime.op = true;
        HubPanelView selftestOk =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "run_selftest")).join();
        assertEquals(HubPanelView.TONE_OK, selftestOk.noticeTone());

        provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "req_asyncreward", "500")).join();
        HubPanelView rewardOk =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "confirm_asyncreward"))
                        .join();
        assertTrue(rewardOk.refreshDashboard());
        assertEquals(HubPanelView.TONE_OK, rewardOk.noticeTone());

        provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "req_smoke_daily")).join();
        HubPanelView smokeOk =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "confirm_smoke_daily"))
                        .join();
        assertEquals(1, runtime.smokeDailyCalls);
        assertEquals(HubPanelView.TONE_OK, smokeOk.noticeTone());

        HubPanelView opPerfView =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "op_hud_perf")).join();
        assertValidActionTokens(opPerfView);
        assertEquals("OP専用 / ON", opPerfView.statusBadge());
        HubPanelView opPerfToggled =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_hud_perf", "toggle_perf")).join();
        assertEquals("OP専用 / OFF", opPerfToggled.statusBadge());
    }

    @Test
    void fuguPayAsyncCallbacksReturnToMainThreadForBukkitAndDraftAccess() throws Exception {
        ExecutorService mainExecutor =
                Executors.newSingleThreadExecutor(r -> new Thread(r, "test-core-main"));
        ExecutorService asyncExecutor =
                Executors.newSingleThreadExecutor(r -> new Thread(r, "test-core-async"));
        try (FuguCore core = FuguCore.openInMemory()) {
            AtomicReference<Thread> mainThread = new AtomicReference<>();
            mainExecutor.submit(() -> mainThread.set(Thread.currentThread())).get(5, TimeUnit.SECONDS);

            ControlContext ctx =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId("dep-hub-pay-async"), 1L, true))
                            .adoptedContext();
            CurrencyId coin = new CurrencyId("fugu_coin");
            core.currency()
                    .postSourceReward(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey("seed-taro-async"),
                                    new PlayerId(PLAYER_UUID.toString()),
                                    new AccountId("system:source"),
                                    Money.ofMinor(coin, 100_000L),
                                    ctx,
                                    "seed"));

            List<String> offMainCalls = new CopyOnWriteArrayList<>();
            AtomicInteger runOnMainCalls = new AtomicInteger();
            AtomicInteger inspectPlayerMainCalls = new AtomicInteger();
            AtomicInteger listTargetsMainCalls = new AtomicInteger();
            AtomicInteger isInRaidMainCalls = new AtomicInteger();

            Map<String, PayService.TargetInfo> online = new HashMap<>();
            online.put("Bob", new PayService.TargetInfo(BOB_UUID, "Bob", true));

            PayService payService =
                    new PayService(
                            new PayService.Runtime() {
                                @Override
                                public boolean isEconomyActive() { return true; }
                                @Override
                                public CurrencyService currencyService() { return core.currency(); }
                                @Override
                                public ControlContext controlContext() { return ctx; }
                                @Override
                                public boolean isInRaidWorld(UUID playerId) {
                                    if (Thread.currentThread() != mainThread.get()) {
                                        offMainCalls.add("payService.isInRaidWorld:" + Thread.currentThread().getName());
                                    } else {
                                        isInRaidMainCalls.incrementAndGet();
                                    }
                                    return false;
                                }
                                @Override
                                public Optional<PayService.TargetInfo> findOnlineTarget(String name) {
                                    return online.values().stream()
                                            .filter(t -> t.name().equalsIgnoreCase(name))
                                            .findFirst();
                                }
                                @Override
                                public Optional<PayService.TargetInfo> findCachedOfflineTarget(String name) {
                                    return Optional.empty();
                                }
                                @Override
                                public List<PayService.TargetInfo> listOnlineTargets(UUID excludePlayerId) {
                                    if (Thread.currentThread() != mainThread.get()) {
                                        offMainCalls.add("listOnlineTargets:" + Thread.currentThread().getName());
                                    } else {
                                        listTargetsMainCalls.incrementAndGet();
                                    }
                                    return online.values().stream()
                                            .filter(t -> !t.playerId().equals(excludePlayerId))
                                            .toList();
                                }
                                @Override
                                public void runOnMain(Runnable task) {
                                    if (Thread.currentThread() == mainThread.get()) {
                                        task.run();
                                    } else {
                                        mainExecutor.execute(task);
                                    }
                                }
                                @Override
                                public void runAsync(Runnable task) {
                                    asyncExecutor.execute(task);
                                }
                                @Override
                                public boolean notifyRecipient(UUID targetId, String senderName, String formattedAmount) {
                                    return true;
                                }
                                @Override
                                public void logInfo(String message) {}
                                @Override
                                public void logWarning(String message, Throwable error) {}
                            },
                            coin,
                            2,
                            1L,
                            100_000_000L);

            CoreHubPanelProvider.Runtime runtime =
                    new CoreHubPanelProvider.Runtime() {
                        private final StubRuntime delegate = new StubRuntime();
                        {
                            delegate.controlContext = ctx;
                            delegate.payService = payService;
                        }

                        @Override
                        public boolean isPrimaryThread() {
                            return Thread.currentThread() == mainThread.get();
                        }

                        @Override
                        public void runOnMain(Runnable task) {
                            runOnMainCalls.incrementAndGet();
                            if (Thread.currentThread() == mainThread.get()) {
                                task.run();
                            } else {
                                mainExecutor.execute(task);
                            }
                        }

                        @Override
                        public void runAsync(Runnable task) {
                            asyncExecutor.execute(task);
                        }

                        @Override
                        public CoreHubPanelProvider.PlayerState inspectPlayer(UUID playerId) {
                            if (Thread.currentThread() != mainThread.get()) {
                                offMainCalls.add("inspectPlayer:" + Thread.currentThread().getName());
                            } else {
                                inspectPlayerMainCalls.incrementAndGet();
                            }
                            return delegate.inspectPlayer(playerId);
                        }

                        @Override
                        public boolean hasPermission(UUID playerId, String permission) {
                            if (Thread.currentThread() != mainThread.get()) {
                                offMainCalls.add("hasPermission:" + Thread.currentThread().getName());
                            }
                            return delegate.hasPermission(playerId, permission);
                        }

                        @Override
                        public boolean isInRaidWorld(UUID playerId) {
                            if (Thread.currentThread() != mainThread.get()) {
                                offMainCalls.add("runtime.isInRaidWorld:" + Thread.currentThread().getName());
                            } else {
                                isInRaidMainCalls.incrementAndGet();
                            }
                            return false;
                        }

                        @Override
                        public boolean isEconomyActive() { return delegate.isEconomyActive(); }
                        @Override
                        public EntitlementService entitlementService() { return delegate.entitlementService(); }
                        @Override
                        public ControlContext controlContext() { return delegate.controlContext(); }
                        @Override
                        public CoreHubPanelProvider.ClaimBatchOutcome claimAll(UUID playerId) {
                            return delegate.claimAll(playerId);
                        }
                        @Override
                        public List<PackEntry> registeredPacks() { return delegate.registeredPacks(); }
                        @Override
                        public boolean isPackCurrent(UUID playerId, PackEntry entry, boolean localPlayer) {
                            return delegate.isPackCurrent(playerId, entry, localPlayer);
                        }
                        @Override
                        public void reapplyPacks(UUID playerId) { delegate.reapplyPacks(playerId); }
                        @Override
                        public PayService payService() { return payService; }
                    };

            CoreHubPanelProvider provider = new CoreHubPanelProvider(runtime, new MailboxFormatter(2));
            provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_pay")).get(5, TimeUnit.SECONDS);
            provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "select_p_0")).get(5, TimeUnit.SECONDS);
            provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "set_amount", "250")).get(5, TimeUnit.SECONDS);

            int mainCallsBeforeConfirm = runOnMainCalls.get();
            HubPanelView confirmView =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "to_confirm"))
                            .get(5, TimeUnit.SECONDS);
            assertEquals("confirm_send", confirmView.actions().get(0).id());
            assertTrue(
                    runOnMainCalls.get() >= mainCallsBeforeConfirm + 2,
                    "to_confirm entry and async balance callback must return via runOnMain");

            int mainCallsBeforeSend = runOnMainCalls.get();
            HubPanelView sentView =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "confirm_send"))
                            .get(5, TimeUnit.SECONDS);
            assertTrue(sentView.refreshDashboard());
            assertEquals(HubPanelView.TONE_OK, sentView.noticeTone());
            assertEquals("750 コイン", sentView.metrics().get(0).value());
            assertEquals("未選択", sentView.metrics().get(1).value());
            assertTrue(
                    runOnMainCalls.get() >= mainCallsBeforeSend + 2,
                    "confirm_send entry and async transfer callback must return via runOnMain");

            assertEquals(List.of(), offMainCalls, "All Bukkit/PayDraft operations must execute on main thread");
            assertTrue(inspectPlayerMainCalls.get() >= 5);
            assertTrue(listTargetsMainCalls.get() >= 5);
            assertTrue(isInRaidMainCalls.get() >= 7);
        } finally {
            mainExecutor.shutdownNow();
            asyncExecutor.shutdownNow();
        }
    }
}
