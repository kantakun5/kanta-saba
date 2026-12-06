package dev.fugu.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class HubPanelServiceTest {
    private static final UUID PLAYER_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final ControlContext CONTEXT = new ControlContext(new DeploymentId("dep-1"), 1L);
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");

    @Test
    void raidDeniedNotifiableCoversAllSixInboundTypes() {
        assertEquals(6, HubWireCodec.InboundType.values().length);
        assertFalse(HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.HELLO));
        assertTrue(HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.OPEN_REQUEST));
        assertFalse(
                HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.REFRESH_REQUEST));
        assertTrue(HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.EXECUTE));
        assertFalse(HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.INSPECT));
        assertTrue(
                HubChannelHandler.isRaidDeniedNotifiable(HubWireCodec.InboundType.PANEL_ACTION));
    }

    @Test
    void missingProviderReturnsGracefulWarnView() {
        HubPanelService service =
                new HubPanelService(2, "fugu_coin", Runnable::run, List::of, () -> null, () -> null);
        HubPanelView view =
                service.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "baltop")).join();
        assertNotNull(view);
        assertEquals("baltop", view.entryId());
        assertEquals("準備中/停止中", view.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, view.statusTone());
        assertFalse(view.sections().isEmpty());
    }

    @Test
    void hasProviderCoversBuiltinsAndRegisteredProvidersOnly() {
        HubPanelProvider craft =
                new HubPanelProvider() {
                    @Override
                    public Set<String> supportedEntryIds() {
                        return Set.of("craftlevel");
                    }

                    @Override
                    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
                        return CompletableFuture.completedFuture(null);
                    }
                };
        HubPanelService empty =
                new HubPanelService(2, "fugu_coin", Runnable::run, List::of, () -> null, () -> null);
        assertTrue(empty.hasProvider("fugu_balance"));
        assertTrue(empty.hasProvider("bukka"));
        assertTrue(empty.hasProvider("bottle_exp"));
        assertFalse(empty.hasProvider("craftlevel"));
        assertFalse(empty.hasProvider(""));
        assertFalse(empty.hasProvider(null));

        HubPanelService withCraft =
                new HubPanelService(
                        2, "fugu_coin", Runnable::run, () -> List.of(craft), () -> null, () -> null);
        assertTrue(withCraft.hasProvider("craftlevel"));
        assertFalse(withCraft.hasProvider("tax"));
    }

    @Test
    void providerErrorsAndNullsReturnDangerFallback() {
        HubPanelProvider throwing =
                new HubPanelProvider() {
                    @Override
                    public Set<String> supportedEntryIds() {
                        return Set.of("tax");
                    }

                    @Override
                    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
                        throw new IllegalStateException("boom");
                    }
                };
        HubPanelProvider nullAndFailed =
                new HubPanelProvider() {
                    @Override
                    public Set<String> supportedEntryIds() {
                        return Set.of("progress", "raid_status", "slot_odds");
                    }

                    @Override
                    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
                        if ("progress".equals(request.entryId())) {
                            return null;
                        }
                        if ("raid_status".equals(request.entryId())) {
                            return CompletableFuture.completedFuture(null);
                        }
                        return CompletableFuture.completedFuture(
                                HubPanelView.message(
                                        "slot_odds",
                                        "スロット確率",
                                        "テスト",
                                        "表示中",
                                        HubPanelView.TONE_OK,
                                        "確率",
                                        "1等",
                                        "1%",
                                        ""));
                    }

                    @Override
                    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
                        if ("slot_odds".equals(request.entryId())) {
                            return CompletableFuture.completedFuture(
                                    HubPanelView.message(
                                            "slot_odds",
                                            "スロット確率",
                                            "テスト",
                                            "更新",
                                            HubPanelView.TONE_OK,
                                            "確率",
                                            "ベット",
                                            request.actionId(),
                                            ""));
                        }
                        return CompletableFuture.failedFuture(new RuntimeException("async boom"));
                    }
                };

        HubPanelService service =
                new HubPanelService(
                        2,
                        "fugu_coin",
                        Runnable::run,
                        () -> List.of(throwing, nullAndFailed),
                        () -> null,
                        () -> null);

        HubPanelView syncThrow =
                service.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "tax")).join();
        assertEquals("取得エラー", syncThrow.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, syncThrow.statusTone());

        HubPanelView nullFuture =
                service.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "progress")).join();
        assertEquals("取得エラー", nullFuture.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, nullFuture.statusTone());

        HubPanelView nullValue =
                service.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "raid_status"))
                        .join();
        assertEquals("取得エラー", nullValue.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, nullValue.statusTone());

        HubPanelView failedAct =
                service.act(HubPanelRequest.action(PLAYER_ID, "Tester", "progress", "refresh"))
                        .join();
        assertEquals("取得エラー", failedAct.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, failedAct.statusTone());

        HubPanelView okAct =
                service.act(HubPanelRequest.action(PLAYER_ID, "Tester", "slot_odds", "stake_100"))
                        .join();
        assertEquals("更新", okAct.statusBadge());
        assertEquals(HubPanelView.TONE_OK, okAct.statusTone());
        assertEquals("stake_100", okAct.sections().get(0).rows().get(0).value());
    }

    @Test
    void bukkaStructuredViewIncludesKpisAllFiveItemsAndWageMinMax() {
        LocalDate today = LocalDate.of(2026, 12, 3);
        PriceBasketHistory history =
                PriceBasketHistory.empty()
                        .withDay(
                                today.minusDays(1),
                                Map.of(
                                        "minecraft:bread", 400L,
                                        "minecraft:oak_log", 400L,
                                        "minecraft:iron_ingot", 1000L,
                                        "minecraft:coal", 200L,
                                        "minecraft:ender_pearl", 5000L))
                        .withDay(
                                today.minusDays(7),
                                Map.of(
                                        "minecraft:bread", 200L,
                                        "minecraft:oak_log", 300L,
                                        "minecraft:iron_ingot", 920L,
                                        "minecraft:coal", 100L,
                                        "minecraft:ender_pearl", 4900L));
        PriceBasketOracle.Read live =
                new PriceBasketOracle.Read(
                        true,
                        Map.of(
                                "minecraft:bread", 3.0,
                                "minecraft:oak_log", 4.0,
                                "minecraft:iron_ingot", 10.2,
                                "minecraft:coal", 2.0,
                                "minecraft:ender_pearl", 50.0));
        PriceBasketReport.StructuredReport report =
                PriceBasketReport.composeStructured(
                        PriceBasketSettings.defaults(), live, history, false, today);

        HubPanelView view = HubPanelService.buildBukkaView(report);
        assertEquals("bukka", view.entryId());
        assertEquals("相場連動", view.statusBadge());
        assertEquals(HubPanelView.TONE_OK, view.statusTone());

        List<String> metricLabels =
                view.metrics().stream().map(HubPanelView.Metric::label).toList();
        assertTrue(metricLabels.contains("物価指数"));
        assertTrue(metricLabels.contains("前日比"));
        assertTrue(metricLabels.contains("基準日"));
        assertEquals("69.2 コイン", view.metrics().get(0).value());
        assertEquals("-0.8", view.metrics().get(1).value());
        assertEquals("2026-12-03", view.metrics().get(2).value());

        assertEquals(2, view.sections().size());
        HubPanelView.Section itemsSection = view.sections().get(0);
        assertEquals("バスケット構成品目", itemsSection.heading());
        assertEquals(5, itemsSection.rows().size());
        assertEquals("鉄インゴット", itemsSection.rows().get(2).label());
        assertEquals("10.2 コイン", itemsSection.rows().get(2).value());
        assertTrue(itemsSection.rows().get(2).subtext().contains("昨日 +0.2"));
        assertTrue(itemsSection.rows().get(2).subtext().contains("先週 +1"));

        HubPanelView.Section wageSection = view.sections().get(1);
        assertEquals("職業別 時給目安", wageSection.heading());
        assertEquals("最小〜最大目安", wageSection.rows().get(0).label());
        assertTrue(wageSection.rows().get(0).value().contains("約800"));
        assertTrue(wageSection.rows().get(0).value().contains("約2000"));
        assertEquals(6, wageSection.rows().size());
    }

    @Test
    void balancePanelInspectsAsyncWithMetricsAndOpenHolds() {
        ControlPlaneService activeControl =
                new ControlPlaneService() {
                    @Override
                    public AdoptResult adoptContract(AdoptRequest request) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public StatusResult status() {
                        return new StatusResult(
                                FuguErrorCode.OK, CoreLocalState.ACTIVE, Optional.of(CONTEXT));
                    }
                };
        CurrencyService currencyWithHolds =
                new CurrencyService() {
                    @Override
                    public BalanceResult getBalance(BalanceRequest request) {
                        return BalanceResult.ok(new Money(COIN, 12_345L));
                    }

                    @Override
                    public PostingResult postSourceReward(PostingRequest request) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext ctx) {
                        return List.of(
                                new OpenHold(
                                        new OperationId("op-1234567890"),
                                        buyerId,
                                        new PlayerId("seller-abc"),
                                        new Money(COIN, 500L),
                                        "看板店購入予約"),
                                new OpenHold(
                                        new OperationId("op-9988776655"),
                                        buyerId,
                                        new PlayerId("seller-xyz"),
                                        new Money(COIN, 1_000L),
                                        "オークション入札"));
                    }
                };

        HubPanelService service =
                new HubPanelService(
                        2,
                        "fugu_coin",
                        Runnable::run,
                        List::of,
                        () -> currencyWithHolds,
                        () -> activeControl);
        HubPanelView view =
                service.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "fugu_balance"))
                        .join();
        assertEquals("fugu_balance", view.entryId());
        assertEquals("保留あり (2件)", view.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, view.statusTone());
        assertEquals(4, view.metrics().size());
        assertEquals("所持金", view.metrics().get(0).label());
        assertEquals("138.45 コイン", view.metrics().get(0).value());
        assertEquals("利用可能残高", view.metrics().get(1).label());
        assertEquals("123.45 コイン", view.metrics().get(1).value());
        assertEquals("保留額", view.metrics().get(2).label());
        assertEquals("15 コイン", view.metrics().get(2).value());
        assertEquals("保留件数", view.metrics().get(3).label());
        assertEquals("2件", view.metrics().get(3).value());

        assertEquals(1, view.sections().size());
        assertEquals(2, view.sections().get(0).rows().size());
        assertEquals("看板店購入予約", view.sections().get(0).rows().get(0).label());
        assertEquals("5 コイン", view.sections().get(0).rows().get(0).value());
        assertTrue(view.sections().get(0).rows().get(0).subtext().contains("HELD"));

        HubPanelView emptyHolds =
                HubPanelService.buildBalanceView(5_000L, List.of(), 2, "fugu_coin", false);
        assertEquals("正常", emptyHolds.statusBadge());
        assertEquals(HubPanelView.TONE_OK, emptyHolds.statusTone());
        assertEquals("保留中の取引はありません", emptyHolds.sections().get(0).rows().get(0).label());

        ControlPlaneService pausedControl =
                new ControlPlaneService() {
                    @Override
                    public AdoptResult adoptContract(AdoptRequest request) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public StatusResult status() {
                        return new StatusResult(
                                FuguErrorCode.OK, CoreLocalState.MAINTENANCE, Optional.empty());
                    }
                };
        HubPanelService pausedService =
                new HubPanelService(
                        2,
                        "fugu_coin",
                        Runnable::run,
                        List::of,
                        () -> currencyWithHolds,
                        () -> pausedControl);
        HubPanelView pausedView =
                pausedService
                        .inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "fugu_balance"))
                        .join();
        assertEquals("停止中", pausedView.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, pausedView.statusTone());
    }

    @Test
    void timeoutSecondsAllowsLongLlmActionOnlyForMatomeAction() {
        assertEquals(
                130L,
                HubPanelService.timeoutSecondsFor(
                        "matome", HubPanelRequest.action(PLAYER_ID, "Tester", "matome", "generate")));
        assertEquals(
                10L,
                HubPanelService.timeoutSecondsFor(
                        "matome", HubPanelRequest.inspect(PLAYER_ID, "Tester", "matome")));
        assertEquals(
                10L,
                HubPanelService.timeoutSecondsFor(
                        "slot_odds",
                        HubPanelRequest.action(PLAYER_ID, "Tester", "slot_odds", "stake_100")));
        assertEquals(10L, HubPanelService.timeoutSecondsFor("matome", null));
    }

    @Test
    void builtinBalanceAndBukkaFailClosedWhenDeniedOrOffline() {
        HubPanelService deniedService =
                new HubPanelService(
                        2,
                        "fugu_coin",
                        Runnable::run,
                        List::of,
                        () -> null,
                        () -> null,
                        (id, entryId) -> HubPanelService.AccessState.DENIED);

        HubPanelView balanceDenied =
                deniedService
                        .inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "fugu_balance"))
                        .join();
        assertEquals("fugu_balance", balanceDenied.entryId());
        assertEquals("権限なし", balanceDenied.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, balanceDenied.statusTone());
        assertTrue(balanceDenied.sections().get(0).rows().get(0).value().contains("fugu.balance"));

        HubPanelView bukkaDenied =
                deniedService
                        .inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "bukka"))
                        .join();
        assertEquals("bukka", bukkaDenied.entryId());
        assertEquals("権限なし", bukkaDenied.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, bukkaDenied.statusTone());
        assertTrue(bukkaDenied.sections().get(0).rows().get(0).value().contains("fugu.bukka.use"));

        HubPanelService offlineService =
                new HubPanelService(
                        2,
                        "fugu_coin",
                        Runnable::run,
                        List::of,
                        () -> null,
                        () -> null,
                        (id, entryId) -> HubPanelService.AccessState.OFFLINE);

        HubPanelView balanceOffline =
                offlineService
                        .inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "fugu_balance"))
                        .join();
        assertEquals("fugu_balance", balanceOffline.entryId());
        assertEquals("オフライン", balanceOffline.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, balanceOffline.statusTone());

        HubPanelView bukkaOffline =
                offlineService
                        .inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "bukka"))
                        .join();
        assertEquals("bukka", bukkaOffline.entryId());
        assertEquals("オフライン", bukkaOffline.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, bukkaOffline.statusTone());
    }

    @Test
    void forwardsInputOnPanelActionToProvider() {
        HubPanelProvider capturing =
                new HubPanelProvider() {
                    @Override
                    public Set<String> supportedEntryIds() {
                        return Set.of("auction");
                    }

                    @Override
                    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
                        return CompletableFuture.completedFuture(
                                HubPanelView.message(
                                        "auction", "オークション", "", "待機", "info", "状態", "入力", "", ""));
                    }

                    @Override
                    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
                        return CompletableFuture.completedFuture(
                                HubPanelView.message(
                                        "auction",
                                        "オークション",
                                        "",
                                        "受取",
                                        HubPanelView.TONE_OK,
                                        "入力値",
                                        request.actionId(),
                                        request.input(),
                                        String.valueOf(request.hasInput())));
                    }
                };

        HubPanelService service =
                new HubPanelService(
                        2, "fugu_coin", Runnable::run, () -> List.of(capturing), () -> null, () -> null);
        HubPanelView view =
                service.act(HubPanelRequest.action(PLAYER_ID, "Tester", "auction", "set_amount", "2500"))
                        .join();
        assertEquals("set_amount", view.sections().get(0).rows().get(0).label());
        assertEquals("2500", view.sections().get(0).rows().get(0).value());
        assertEquals("true", view.sections().get(0).rows().get(0).subtext());
    }

    @Test
    void builtinBottleExpDisplaysStatsExecutesWhitelistedCommandsAndFailsClosed() {
        List<String> executedCommands = new java.util.ArrayList<>();
        final int[] level = {12};
        final int[] totalExp = {210};
        final int[] bottles = {5};
        final boolean[] pluginEnabled = {true};
        final boolean[] online = {true};
        final boolean[] raidWorld = {false};
        final boolean[] permitted = {true};

        HubPanelService.BottleExpRuntime runtime =
                new HubPanelService.BottleExpRuntime() {
                    @Override
                    public HubPanelService.BottleExpState read(UUID playerId) {
                        return new HubPanelService.BottleExpState(
                                pluginEnabled[0],
                                online[0],
                                raidWorld[0],
                                permitted[0],
                                level[0],
                                totalExp[0],
                                bottles[0]);
                    }

                    @Override
                    public boolean runCommand(UUID playerId, String command) {
                        executedCommands.add(command);
                        if ("bottle get 1".equals(command)) {
                            totalExp[0] -= 10;
                            bottles[0] -= 1;
                            level[0] = 11;
                        } else if ("bottle get max".equals(command)) {
                            totalExp[0] = 0;
                            bottles[0] = 0;
                            level[0] = 0;
                        } else if ("bottle store max".equals(command)) {
                            totalExp[0] = 300;
                            level[0] = 15;
                        }
                        return true;
                    }
                };

        HubPanelService service =
                new HubPanelService(
                        2,
                        "fugu_coin",
                        Runnable::run,
                        List::of,
                        () -> null,
                        () -> null,
                        (id, entryId) -> HubPanelService.AccessState.ALLOWED,
                        runtime);

        HubPanelView inspect =
                service.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "bottle_exp")).join();
        assertEquals("bottle_exp", inspect.entryId());
        assertEquals("利用可能", inspect.statusBadge());
        assertEquals("Lv.12", inspect.metrics().get(0).value());
        assertEquals("210 XP", inspect.metrics().get(1).value());
        assertEquals("5本", inspect.metrics().get(2).value());
        assertEquals(3, inspect.actions().size());

        HubPanelView afterGet1 =
                service.act(HubPanelRequest.action(PLAYER_ID, "Tester", "bottle_exp", "get_1")).join();
        assertEquals(List.of("bottle get 1"), executedCommands);
        assertEquals("200 XP", afterGet1.metrics().get(1).value());
        assertEquals("4本", afterGet1.metrics().get(2).value());
        assertEquals(HubPanelView.TONE_OK, afterGet1.noticeTone());

        HubPanelView afterGetMax =
                service.act(HubPanelRequest.action(PLAYER_ID, "Tester", "bottle_exp", "get_max")).join();
        assertEquals("bottle get max", executedCommands.get(1));
        assertEquals("0 XP", afterGetMax.metrics().get(1).value());
        assertEquals("経験値なし", afterGetMax.statusBadge());

        HubPanelView afterStoreMax =
                service.act(HubPanelRequest.action(PLAYER_ID, "Tester", "bottle_exp", "store_max")).join();
        assertEquals("bottle store max", executedCommands.get(2));
        assertEquals("300 XP", afterStoreMax.metrics().get(1).value());

        HubPanelView unknownAct =
                service.act(HubPanelRequest.action(PLAYER_ID, "Tester", "bottle_exp", "evil_op")).join();
        assertEquals(3, executedCommands.size());
        assertEquals(HubPanelView.TONE_WARN, unknownAct.noticeTone());

        // Fail-closed checks: raid world, missing permission, offline, disabled plugin.
        raidWorld[0] = true;
        HubPanelView raidView =
                service.act(HubPanelRequest.action(PLAYER_ID, "Tester", "bottle_exp", "get_1")).join();
        assertEquals(3, executedCommands.size());
        assertEquals(HubPanelView.TONE_DANGER, raidView.statusTone());
        assertEquals("利用不可", raidView.statusBadge());
        raidWorld[0] = false;

        permitted[0] = false;
        HubPanelView deniedView =
                service.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "bottle_exp")).join();
        assertEquals(HubPanelView.TONE_DANGER, deniedView.statusTone());
        assertEquals("権限なし", deniedView.statusBadge());
        permitted[0] = true;

        online[0] = false;
        HubPanelView offlineView =
                service.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "bottle_exp")).join();
        assertEquals(HubPanelView.TONE_WARN, offlineView.statusTone());
        assertEquals("オフライン", offlineView.statusBadge());
        online[0] = true;

        pluginEnabled[0] = false;
        HubPanelView disabledView =
                service.inspect(HubPanelRequest.inspect(PLAYER_ID, "Tester", "bottle_exp")).join();
        assertEquals(HubPanelView.TONE_WARN, disabledView.statusTone());
        assertEquals("準備中/停止中", disabledView.statusBadge());
    }
}
