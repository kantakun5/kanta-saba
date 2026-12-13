package dev.fugu.paper.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.FuguCore;
import dev.fugu.core.difficulty.ServerDayCore;
import dev.fugu.paper.claim.ClaimStorageFit;
import dev.fugu.paper.claim.EntitlementItemPayload;
import dev.fugu.paper.claim.MailboxClaimRunner;
import dev.fugu.paper.difficulty.MobDayCap;
import dev.fugu.rewards.MailboxClaimOrchestrator;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class CoreHubPanelProviderTest {
    private static final UUID PLAYER_UUID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final Pattern ACTION_TOKEN = Pattern.compile("^[a-z0-9_]{1,32}$");

    private static class StubRuntime implements CoreHubPanelProvider.Runtime {
        CoreHubPanelProvider.Access access = CoreHubPanelProvider.Access.ALLOWED;
        boolean economyActive = true;
        boolean primaryThread = true;
        boolean op = false;
        Set<String> deniedPermissions = new HashSet<>();
        Throwable asyncFailure;
        Throwable mainFailure;
        EntitlementService entitlements;
        ControlContext controlContext;
        boolean hudMoney = true;
        boolean hudStats = true;
        boolean hudPerf = true;
        CoordinateShareService.Visibility coordsVis = CoordinateShareService.Visibility.PUBLIC;
        int currentDay = 10;
        long uptimeMs = ServerDayCore.MS_PER_DAY * 9L + (3L * 60L * 60L * 1000L);
        int openHoldsCount = 2;
        int smokeDailyCalls = 0;
        CoreHubPanelProvider.ClaimBatchOutcome nextClaimOutcome =
                new CoreHubPanelProvider.ClaimBatchOutcome(0, List.of(), true, false, "");
        Runnable onClaimAll;
        final AtomicInteger asyncCalls = new AtomicInteger();
        final AtomicInteger claimCalls = new AtomicInteger();
        CompletableFuture<CoreHubPanelProvider.ActionOutcome> nextAsyncRewardFuture;

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void runOnMain(Runnable task) {
            if (mainFailure != null) {
                sneakyThrow(mainFailure);
            }
            task.run();
        }

        @Override
        public void runAsync(Runnable task) {
            asyncCalls.incrementAndGet();
            if (asyncFailure != null) {
                sneakyThrow(asyncFailure);
            }
            task.run();
        }

        @Override
        public CoreHubPanelProvider.PlayerState inspectPlayer(UUID playerId) {
            return new CoreHubPanelProvider.PlayerState(access);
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
        public CoreHubPanelProvider.HudSnapshot hudSnapshot(UUID playerId) {
            return new CoreHubPanelProvider.HudSnapshot(hudMoney, hudStats, hudPerf, op, 19.87, 12.34);
        }

        @Override
        public boolean toggleHud(UUID playerId, String noticeType) {
            switch (noticeType) {
                case "hud_money_toggle" -> hudMoney = !hudMoney;
                case "hud_stats_toggle" -> hudStats = !hudStats;
                case "hud_perf_toggle" -> hudPerf = !hudPerf;
                default -> {
                    return false;
                }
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
                    new ServerDayCore.State(uptimeMs, currentDay, "2026-12-06T00:00:00Z"),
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
            if (nextAsyncRewardFuture != null) {
                return nextAsyncRewardFuture;
            }
            return CompletableFuture.completedFuture(
                    new CoreHubPanelProvider.ActionOutcome(
                            true, "テスト報酬 +" + (minor / 100) + " コインを付与しました"));
        }

        @Override
        public CoreHubPanelProvider.ActionOutcome smokeCompleteDaily(UUID playerId) {
            smokeDailyCalls++;
            return new CoreHubPanelProvider.ActionOutcome(true, "本日のデイリー課題 3 件を完了状態にしました。");
        }

        @SuppressWarnings("unchecked")
        private static <E extends Throwable> void sneakyThrow(Throwable ex) throws E {
            throw (E) ex;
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
    void supportedEntryIdsMatchExpectedSixPanelsOnly() {
        CoreHubPanelProvider provider =
                new CoreHubPanelProvider(new StubRuntime(), new CoreHubPanelProvider.MailboxFormatter(2));
        assertEquals(
                Set.of(
                        "fugu_mailbox",
                        "fugu_claim",
                        "hud",
                        "coords_gui",
                        "difficulty",
                        "op_core"),
                provider.supportedEntryIds());
        assertFalse(provider.supportedEntryIds().contains("fugu_packs"));
        assertFalse(provider.supportedEntryIds().contains("fugu_pay"));
        assertFalse(provider.supportedEntryIds().contains("op_hud_perf"));
    }

    @Test
    void mailboxInspectFormatsPendingEntriesWithoutAutoClaimingOrLeakingBase64() {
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
                            "gift",
                            1,
                            "fugu_coin",
                            0L,
                            "item",
                            "{\"id\":\"minecraft:diamond\",\"count\":70,\"item_b64\":\"H4sIAAAAAAAA\"}"),
                    ctx);
            grants.grant(
                    new IdempotencyKey("hub-ticket-1"),
                    pid,
                    new RewardDefinition(
                            "ticket",
                            1,
                            "fugu_coin",
                            0L,
                            "item",
                            "{\"id\":\"fugu:gacha_ticket_rare\",\"count\":1}"),
                    ctx);

            StubRuntime runtime = new StubRuntime();
            runtime.entitlements = core.entitlements();
            runtime.controlContext = ctx;
            CoreHubPanelProvider provider =
                    new CoreHubPanelProvider(runtime, new CoreHubPanelProvider.MailboxFormatter(2));

            HubPanelView view =
                    provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_mailbox")).join();
            assertValidActionTokens(view);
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
            assertEquals("1. ダイヤモンド ×70", rows.get(0).label());
            assertEquals("2. ガチャチケット（レア） ×1", rows.get(1).label());
            for (HubPanelView.Row row : rows) {
                assertFalse(row.label().contains("{"));
                assertFalse(row.label().contains("fugu:"));
                assertFalse(row.label().contains("H4sI"));
            }

            assertEquals(1, view.actions().size());
            assertEquals("claim_all", view.actions().get(0).id());
            assertTrue(view.actions().get(0).enabled());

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
        runtime.controlContext = new ControlContext(new DeploymentId("dep"), 1L);
        CoreHubPanelProvider provider =
                new CoreHubPanelProvider(runtime, new CoreHubPanelProvider.MailboxFormatter(2));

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
            CoreHubPanelProvider provider =
                    new CoreHubPanelProvider(runtime, new CoreHubPanelProvider.MailboxFormatter(2));

            HubPanelView emptyView =
                    provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_mailbox")).join();
            assertEquals("未受取なし", emptyView.statusBadge());
            assertEquals(HubPanelView.TONE_OK, emptyView.statusTone());
            assertEquals(
                    CoreHubPanelProvider.MailboxFormatter.EMPTY,
                    emptyView.sections().get(0).rows().get(0).value());
            assertFalse(emptyView.actions().get(0).enabled());

            runtime.economyActive = false;
            HubPanelView maintView =
                    provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_claim")).join();
            assertEquals("メンテナンス中", maintView.statusBadge());
            assertEquals(HubPanelView.TONE_WARN, maintView.statusTone());
            assertEquals(
                    CoreHubPanelProvider.MAINTENANCE_MESSAGE,
                    maintView.sections().get(0).rows().get(0).value());
            assertFalse(maintView.actions().get(0).enabled());

            HubPanelView maintAct =
                    provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_claim", "claim_all"))
                            .join();
            assertEquals(CoreHubPanelProvider.MAINTENANCE_MESSAGE, maintAct.notice());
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

        CoreHubPanelProvider provider =
                new CoreHubPanelProvider(runtime, new CoreHubPanelProvider.MailboxFormatter(2));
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
    void claimBatchDetailedPreservesB158MultiStackDeliveryAndInventoryFullDetection() {
        record FakeStack(String key, int amount, int maxStack) {}
        try (FuguCore core = FuguCore.openInMemory()) {
            ControlContext ctx =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId("dep-b158-panel"), 1L, true))
                            .adoptedContext();
            RewardGrantService grants = new RewardGrantService(core.operations());
            PlayerId pid = new PlayerId(PLAYER_UUID.toString());
            grants.grant(
                    new IdempotencyKey("b158-panel-70"),
                    pid,
                    new RewardDefinition(
                            "gift",
                            1,
                            "fugu_coin",
                            0L,
                            "item",
                            "{\"id\":\"minecraft:diamond\",\"count\":70}"),
                    ctx);

            MailboxClaimOrchestrator orchestrator =
                    new MailboxClaimOrchestrator(core.entitlements(), core.delivery());
            MailboxClaimRunner<FakeStack> runner =
                    new MailboxClaimRunner<>(
                            orchestrator, core.delivery(), ctx, null, Logger.getLogger("test"));

            // Only 1 slot: 70 diamonds need 2 stacks (64 + 6) -> inventoryFull=true, claimed=0
            FakeStack[] smallStorage = new FakeStack[] {null};
            MailboxClaimRunner.BatchOutcome fullOutcome =
                    runner.claimBatchDetailed(
                            pid,
                            msg -> {},
                            new MailboxClaimRunner.ItemAdapter<>() {
                                @Override
                                public Optional<FakeStack> resolveGift(
                                        String payloadJson, Consumer<String> errorSink) {
                                    return Optional.empty();
                                }

                                @Override
                                public Optional<List<FakeStack>> resolveGifts(
                                        String payloadJson, Consumer<String> errorSink) {
                                    var parsed = EntitlementItemPayload.parse(payloadJson);
                                    if (parsed.isEmpty()) {
                                        return Optional.empty();
                                    }
                                    List<FakeStack> stacks = new ArrayList<>();
                                    int remaining = parsed.get().count();
                                    while (remaining > 0) {
                                        int part = Math.min(remaining, 64);
                                        stacks.add(new FakeStack("diamond", part, 64));
                                        remaining -= part;
                                    }
                                    return Optional.of(stacks);
                                }

                                @Override
                                public boolean canFit(FakeStack gift) {
                                    return false;
                                }

                                @Override
                                public boolean canFitAll(List<FakeStack> gifts) {
                                    return ClaimStorageFit.canFitAll(
                                            smallStorage,
                                            gifts,
                                            s -> s.amount() <= 0,
                                            (a, b) -> a.key().equals(b.key()),
                                            FakeStack::amount,
                                            FakeStack::maxStack);
                                }

                                @Override
                                public FakeStack[] snapshotStorage() {
                                    return smallStorage.clone();
                                }

                                @Override
                                public boolean addItem(FakeStack gift) {
                                    return false;
                                }

                                @Override
                                public boolean addItems(List<FakeStack> gifts) {
                                    return false;
                                }

                                @Override
                                public boolean observeSave() {
                                    return true;
                                }

                                @Override
                                public void restoreAndSave(FakeStack[] beforeStorage) {}
                            });
            assertEquals(0, fullOutcome.claimed());
            assertTrue(fullOutcome.inventoryFull());
            assertFalse(fullOutcome.empty());

            // With 2 slots: 64 + 6 delivered cleanly
            FakeStack[] twoSlots = new FakeStack[] {null, null};
            MailboxClaimRunner.BatchOutcome okOutcome =
                    runner.claimBatchDetailed(
                            pid,
                            msg -> {},
                            new MailboxClaimRunner.ItemAdapter<>() {
                                @Override
                                public Optional<FakeStack> resolveGift(
                                        String payloadJson, Consumer<String> errorSink) {
                                    return Optional.empty();
                                }

                                @Override
                                public Optional<List<FakeStack>> resolveGifts(
                                        String payloadJson, Consumer<String> errorSink) {
                                    var parsed = EntitlementItemPayload.parse(payloadJson);
                                    if (parsed.isEmpty()) {
                                        return Optional.empty();
                                    }
                                    List<FakeStack> stacks = new ArrayList<>();
                                    int remaining = parsed.get().count();
                                    while (remaining > 0) {
                                        int part = Math.min(remaining, 64);
                                        stacks.add(new FakeStack("diamond", part, 64));
                                        remaining -= part;
                                    }
                                    return Optional.of(stacks);
                                }

                                @Override
                                public boolean canFit(FakeStack gift) {
                                    return false;
                                }

                                @Override
                                public boolean canFitAll(List<FakeStack> gifts) {
                                    return ClaimStorageFit.canFitAll(
                                            twoSlots,
                                            gifts,
                                            s -> s.amount() <= 0,
                                            (a, b) -> a.key().equals(b.key()),
                                            FakeStack::amount,
                                            FakeStack::maxStack);
                                }

                                @Override
                                public FakeStack[] snapshotStorage() {
                                    return twoSlots.clone();
                                }

                                @Override
                                public boolean addItem(FakeStack gift) {
                                    return false;
                                }

                                @Override
                                public boolean addItems(List<FakeStack> gifts) {
                                    int idx = 0;
                                    for (FakeStack g : gifts) {
                                        twoSlots[idx++] = g;
                                    }
                                    return true;
                                }

                                @Override
                                public boolean observeSave() {
                                    return true;
                                }

                                @Override
                                public void restoreAndSave(FakeStack[] beforeStorage) {}
                            });
            assertEquals(1, okOutcome.claimed());
            assertTrue(okOutcome.empty());
            assertFalse(okOutcome.inventoryFull());
            assertEquals(64, twoSlots[0].amount());
            assertEquals(6, twoSlots[1].amount());
        }
    }

    @Test
    void rejectsUnknownActionsExcludedEntriesAndPermissionDeniedOrOffline() {
        StubRuntime runtime = new StubRuntime();
        runtime.entitlements = request -> EntitlementService.MailboxResult.ok(List.of());
        runtime.controlContext = new ControlContext(new DeploymentId("dep"), 1L);
        CoreHubPanelProvider provider =
                new CoreHubPanelProvider(runtime, new CoreHubPanelProvider.MailboxFormatter(2));

        HubPanelView unknownMailboxAction =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_mailbox", "drop_all"))
                        .join();
        assertEquals(0, runtime.claimCalls.get());
        assertEquals(HubPanelView.TONE_WARN, unknownMailboxAction.noticeTone());
        assertTrue(unknownMailboxAction.notice().contains("drop_all"));
        assertFalse(unknownMailboxAction.refreshDashboard());

        // Excluded entries return unsupported
        assertEquals(
                "未対応",
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_packs"))
                        .join()
                        .statusBadge());
        assertEquals(
                "未対応",
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_pay"))
                        .join()
                        .statusBadge());
        assertEquals(
                "未対応",
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "fugu_pay", "confirm_send"))
                        .join()
                        .statusBadge());
        assertEquals(
                "未対応",
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "unknown_entry"))
                        .join()
                        .statusBadge());

        runtime.access = CoreHubPanelProvider.Access.DENIED;
        HubPanelView denied =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "hud")).join();
        assertEquals("権限なし", denied.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());

        runtime.access = CoreHubPanelProvider.Access.OFFLINE;
        HubPanelView offline =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_mailbox")).join();
        assertEquals("オフライン", offline.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, offline.statusTone());
    }

    @Test
    void hudCoordsAndDifficultyPanelsReflectStateAndEnforcePermissions() {
        StubRuntime runtime = new StubRuntime();
        CoreHubPanelProvider provider =
                new CoreHubPanelProvider(runtime, new CoreHubPanelProvider.MailboxFormatter(2));

        // Non-OP HUD: 2 toggles + open_hud_editor, toggle_perf blocked
        HubPanelView hudNonOp =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "hud")).join();
        assertValidActionTokens(hudNonOp);
        assertEquals(3, hudNonOp.actions().size());
        assertEquals(CoreHubPanelProvider.ACTION_OPEN_HUD_EDITOR, hudNonOp.actions().get(2).id());
        assertEquals("配置・編集", hudNonOp.actions().get(2).label());
        HubPanelView perfDenied =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "hud", "toggle_perf")).join();
        assertEquals(HubPanelView.TONE_DANGER, perfDenied.noticeTone());
        assertTrue(runtime.hudPerf, "non-OP must not mutate perf toggle");

        HubPanelView openEditorFallback =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "hud", "open_hud_editor")).join();
        assertEquals(HubPanelView.TONE_INFO, openEditorFallback.noticeTone());
        assertEquals("HUD配置・再生バーデザイン編集は専用クライアント導入時に利用できます", openEditorFallback.notice());

        HubPanelView toggledMoney =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "hud", "toggle_money")).join();
        assertEquals(HubPanelView.TONE_OK, toggledMoney.noticeTone());
        assertEquals("OFF", toggledMoney.metrics().get(0).value());

        HubPanelView toggledStats =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "hud", "toggle_stats")).join();
        assertEquals(HubPanelView.TONE_OK, toggledStats.noticeTone());
        assertEquals("OFF", toggledStats.metrics().get(1).value());

        // OP HUD shows 3 toggles + open_hud_editor and allows toggle_perf
        runtime.op = true;
        HubPanelView hudOp = provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "hud")).join();
        assertEquals(4, hudOp.actions().size());
        assertEquals(CoreHubPanelProvider.ACTION_OPEN_HUD_EDITOR, hudOp.actions().get(3).id());
        HubPanelView toggledPerf =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "hud", "toggle_perf")).join();
        assertEquals(HubPanelView.TONE_OK, toggledPerf.noticeTone());
        assertEquals("OFF", toggledPerf.metrics().get(2).value());

        // Coords panel
        HubPanelView coordsView =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "coords_gui")).join();
        assertValidActionTokens(coordsView);
        assertEquals("公開", coordsView.metrics().get(2).value());
        HubPanelView approxView =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "coords_gui", "vis_approx"))
                        .join();
        assertEquals("だいたい", approxView.metrics().get(2).value());
        assertTrue(
                coordsView.actions().stream()
                        .anyMatch(action -> CoreHubPanelProvider.ACTION_VIS_PARTY.equals(action.id())));
        HubPanelView partyView =
                provider.act(
                                HubPanelRequest.action(
                                        PLAYER_UUID, "Taro", "coords_gui", CoreHubPanelProvider.ACTION_VIS_PARTY))
                        .join();
        assertEquals(CoordinateShareService.Visibility.PARTY, runtime.coordsVis);
        assertEquals("パーティ限定", partyView.metrics().get(2).value());
        HubPanelView backPublic =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "coords_gui", "vis_public"))
                        .join();
        assertEquals("公開", backPublic.metrics().get(2).value());
        HubPanelView shareNow =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "coords_gui", "share_now"))
                        .join();
        assertEquals(HubPanelView.TONE_OK, shareNow.noticeTone());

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
        HubPanelView refreshed =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "difficulty", "refresh")).join();
        assertEquals(HubPanelView.TONE_OK, refreshed.noticeTone());
    }

    @Test
    void opCoreEnforcesStrictAdminOrOpFailClosedOnInspectAndActAndTwoStepConfirmation() {
        StubRuntime runtime = new StubRuntime();
        runtime.deniedPermissions.add(CoreHubPanelProvider.PERMISSION_ADMIN);
        runtime.deniedPermissions.add(CoreHubPanelProvider.PERMISSION_DIFFICULTY_ADMIN);
        CoreHubPanelProvider provider =
                new CoreHubPanelProvider(runtime, new CoreHubPanelProvider.MailboxFormatter(2));

        // Regular player denied fail-closed on BOTH inspect and act
        HubPanelView regularInspect =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "op_core")).join();
        assertEquals("権限なし", regularInspect.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, regularInspect.statusTone());

        HubPanelView regularAct =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "run_selftest")).join();
        assertEquals("権限なし", regularAct.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, regularAct.statusTone());

        // Even with difficulty.admin alone (no fugu.admin and not OP), op_core MUST fail closed!
        runtime.deniedPermissions.remove(CoreHubPanelProvider.PERMISSION_DIFFICULTY_ADMIN);
        assertEquals(
                "権限なし",
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "op_core"))
                        .join()
                        .statusBadge());
        assertEquals(
                "権限なし",
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "req_setday", "20"))
                        .join()
                        .statusBadge());

        // fugu.admin without difficulty.admin: inspect/selftest allowed, setday denied
        runtime.deniedPermissions.remove(CoreHubPanelProvider.PERMISSION_ADMIN);
        runtime.deniedPermissions.add(CoreHubPanelProvider.PERMISSION_DIFFICULTY_ADMIN);
        HubPanelView adminView =
                provider.inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "op_core")).join();
        assertValidActionTokens(adminView);
        assertEquals("OP専用 / ACTIVE", adminView.statusBadge());
        HubPanelView setDayDenied =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "req_setday", "20"))
                        .join();
        assertEquals(HubPanelView.TONE_DANGER, setDayDenied.noticeTone());

        // Direct confirm_setday without req_setday fails closed
        runtime.op = true;
        HubPanelView unrequestedConfirm =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "confirm_setday"))
                        .join();
        assertEquals(HubPanelView.TONE_WARN, unrequestedConfirm.noticeTone());
        assertEquals(10, runtime.currentDay);

        // 2-step setday flow + cancel + clearPlayerState + clearAll
        HubPanelView reqSetDay =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "req_setday", "20"))
                        .join();
        assertValidActionTokens(reqSetDay);
        assertEquals("confirm_setday", reqSetDay.actions().get(0).id());
        assertEquals("cancel_op", reqSetDay.actions().get(1).id());

        // clearPlayerState drops pending confirmation cleanly
        provider.clearPlayerState(PLAYER_UUID);
        HubPanelView afterClearConfirm =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "confirm_setday"))
                        .join();
        assertEquals(HubPanelView.TONE_WARN, afterClearConfirm.noticeTone());
        assertEquals(10, runtime.currentDay);

        // Complete 2-step setday
        provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "req_setday", "20")).join();
        HubPanelView confirmedSetDay =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "confirm_setday"))
                        .join();
        assertEquals(20, runtime.currentDay);
        assertTrue(confirmedSetDay.refreshDashboard());
        assertEquals(HubPanelView.TONE_OK, confirmedSetDay.noticeTone());

        // selftest, 2-step asyncreward, 2-step smoke_daily
        HubPanelView selftestOk =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "run_selftest"))
                        .join();
        assertEquals(HubPanelView.TONE_OK, selftestOk.noticeTone());

        provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "req_asyncreward", "500"))
                .join();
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

        // clearAll drops pending state cleanly
        provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "req_smoke_daily")).join();
        provider.clearAll();
        HubPanelView afterClearAll =
                provider.act(HubPanelRequest.action(PLAYER_UUID, "Taro", "op_core", "confirm_smoke_daily"))
                        .join();
        assertEquals(HubPanelView.TONE_WARN, afterClearAll.noticeTone());
        assertEquals(1, runtime.smokeDailyCalls);
    }

    @Test
    void asyncAndMainThreadThrowablesCompleteCleanlyWithoutHanging() throws Exception {
        ExecutorService asyncExec =
                Executors.newSingleThreadExecutor(r -> new Thread(r, "test-core-throwable-async"));
        try {
            // 1. Error (non-RuntimeException Throwable) inside runAsync for mailbox
            StubRuntime asyncErrRuntime = new StubRuntime() {
                @Override
                public void runAsync(Runnable task) {
                    asyncExec.execute(task);
                }
            };
            asyncErrRuntime.entitlements =
                    req -> {
                        throw new AssertionError("simulated linkage/assertion error");
                    };
            asyncErrRuntime.controlContext = new ControlContext(new DeploymentId("dep-err"), 1L);
            CoreHubPanelProvider asyncErrProvider =
                    new CoreHubPanelProvider(asyncErrRuntime, new CoreHubPanelProvider.MailboxFormatter(2));
            HubPanelView mailboxErr =
                    asyncErrProvider
                            .inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_mailbox"))
                            .get(3, TimeUnit.SECONDS);
            assertEquals("取得エラー", mailboxErr.statusBadge());
            assertEquals(HubPanelView.TONE_DANGER, mailboxErr.statusTone());

            // 2. Error thrown synchronously when scheduling runAsync
            StubRuntime scheduleErrRuntime = new StubRuntime();
            scheduleErrRuntime.entitlements = req -> EntitlementService.MailboxResult.ok(List.of());
            scheduleErrRuntime.controlContext = new ControlContext(new DeploymentId("dep-err"), 1L);
            scheduleErrRuntime.asyncFailure = new NoClassDefFoundError("simulated missing class");
            CoreHubPanelProvider scheduleErrProvider =
                    new CoreHubPanelProvider(scheduleErrRuntime, new CoreHubPanelProvider.MailboxFormatter(2));
            HubPanelView schedErr =
                    scheduleErrProvider
                            .inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "fugu_mailbox"))
                            .get(3, TimeUnit.SECONDS);
            assertEquals("取得エラー", schedErr.statusBadge());
            assertEquals(HubPanelView.TONE_DANGER, schedErr.statusTone());

            // 3. Error thrown on main-thread dispatch
            StubRuntime mainErrRuntime = new StubRuntime();
            mainErrRuntime.primaryThread = false;
            mainErrRuntime.mainFailure = new AssertionError("main thread dispatch error");
            CoreHubPanelProvider mainErrProvider =
                    new CoreHubPanelProvider(mainErrRuntime, new CoreHubPanelProvider.MailboxFormatter(2));
            HubPanelView mainErr =
                    mainErrProvider
                            .inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "hud"))
                            .get(3, TimeUnit.SECONDS);
            assertEquals("エラー", mainErr.statusBadge());
            assertEquals(HubPanelView.TONE_DANGER, mainErr.statusTone());

            // 4. Error inside op_core async snapshot
            StubRuntime opErrRuntime = new StubRuntime() {
                @Override
                public void runAsync(Runnable task) {
                    asyncExec.execute(task);
                }

                @Override
                public CoreHubPanelProvider.ControlStatusSnapshot controlStatusSnapshot(UUID playerId) {
                    throw new AssertionError("op snapshot boom");
                }
            };
            opErrRuntime.op = true;
            CoreHubPanelProvider opErrProvider =
                    new CoreHubPanelProvider(opErrRuntime, new CoreHubPanelProvider.MailboxFormatter(2));
            HubPanelView opErr =
                    opErrProvider
                            .inspect(HubPanelRequest.inspect(PLAYER_UUID, "Taro", "op_core"))
                            .get(3, TimeUnit.SECONDS);
            assertEquals("エラー", opErr.statusBadge());
            assertEquals(HubPanelView.TONE_DANGER, opErr.statusTone());
        } finally {
            asyncExec.shutdownNow();
        }
    }
}
