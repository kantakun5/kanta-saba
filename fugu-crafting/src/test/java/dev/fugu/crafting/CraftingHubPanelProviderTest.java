package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class CraftingHubPanelProviderTest {
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_]{1,32}");
    private static final AffixRecord RARE_SWORD =
            new AffixRecord(
                    Rarity.RARE,
                    List.of(
                            new RolledAffix(AffixKind.ATTACK, 4),
                            new RolledAffix(AffixKind.CRIT, 6)));
    private static final AffixRecord EPIC_PICKAXE =
            new AffixRecord(
                    Rarity.EPIC,
                    List.of(
                            new RolledAffix(AffixKind.MINING, 8),
                            new RolledAffix(AffixKind.REACH, 10)));
    private static final AffixRecord LEGENDARY_HELMET =
            new AffixRecord(
                    Rarity.LEGENDARY,
                    List.of(
                            new RolledAffix(AffixKind.HEALTH, 12),
                            new RolledAffix(AffixKind.DEFENSE, 6)));

    private static final class StubRuntime implements CraftingHubPanelProvider.Runtime {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean throwScheduler;
        boolean throwErrorInScheduler;
        boolean throwInHandler;
        boolean throwErrorInHandler;
        boolean throwInBalance;
        boolean throwInAttemptReroll;
        boolean online = true;
        boolean guiAvailable = true;
        boolean economyAvailable = true;
        Optional<Long> balanceMinor = Optional.of(500_000L);
        boolean inFlight;
        int count = 42;
        List<CraftingHubPanelProvider.GearItem> gear = new ArrayList<>();
        Integer confirmSlot;
        RerollMode confirmMode;
        final List<UUID> guiOpens = new ArrayList<>();
        final List<Integer> guiPreferredSlots = new ArrayList<>();
        final List<Integer> clearedConfirmNewSlots = new ArrayList<>();
        int clearConfirmCalls;
        int attemptRerollCalls;
        boolean deferRerollCallback;
        Runnable pendingRerollCallback;
        RerollHandler rerollHandler;

        @FunctionalInterface
        interface RerollHandler {
            RerollService.RerollFeedback handle(UUID playerId, int slot, RerollMode mode);
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void runOnMain(Runnable task) {
            if (throwErrorInScheduler) {
                throw new AssertionError("fatal scheduler error");
            }
            if (throwScheduler) {
                throw new IllegalStateException("scheduler down");
            }
            task.run();
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online;
        }

        @Override
        public int craftCount(UUID playerId) {
            if (throwErrorInHandler) {
                throw new AssertionError("fatal handler error");
            }
            if (throwInHandler) {
                throw new IllegalStateException("boom");
            }
            return count;
        }

        @Override
        public boolean openCraftGui(UUID playerId, Integer preferredSlot) {
            if (!guiAvailable) {
                return false;
            }
            guiOpens.add(playerId);
            guiPreferredSlots.add(preferredSlot);
            return true;
        }

        @Override
        public List<CraftingHubPanelProvider.GearItem> scanEligibleGear(UUID playerId) {
            return List.copyOf(gear);
        }

        @Override
        public CraftingHubPanelProvider.BalanceState balanceState(UUID playerId) {
            if (throwInBalance) {
                throw new LinkageError("economy linkage broken");
            }
            return new CraftingHubPanelProvider.BalanceState(economyAvailable, balanceMinor);
        }

        @Override
        public boolean isInFlight(UUID playerId) {
            return inFlight;
        }

        @Override
        public boolean isConfirmPending(UUID playerId, int slot, RerollMode mode) {
            return confirmSlot != null && confirmSlot == slot && confirmMode == mode;
        }

        @Override
        public void clearConfirmIfSlotChanged(UUID playerId, int newSlot) {
            clearedConfirmNewSlots.add(newSlot);
            if (confirmSlot != null && confirmSlot != newSlot) {
                confirmSlot = null;
                confirmMode = null;
            }
        }

        @Override
        public void clearConfirm(UUID playerId) {
            clearConfirmCalls++;
            confirmSlot = null;
            confirmMode = null;
        }

        @Override
        public void attemptReroll(
                UUID playerId,
                int slot,
                RerollMode mode,
                Consumer<RerollService.RerollFeedback> onComplete) {
            attemptRerollCalls++;
            if (throwInAttemptReroll) {
                throw new IllegalStateException("reroll crashed");
            }
            Runnable finish =
                    () -> {
                        RerollService.RerollFeedback feedback =
                                rerollHandler != null
                                        ? rerollHandler.handle(playerId, slot, mode)
                                        : new RerollService.RerollFeedback(
                                                true, false, false, "付け直し完了", RerollService.TONE_OK);
                        if (onComplete != null) {
                            onComplete.accept(feedback);
                        }
                    };
            if (deferRerollCallback) {
                pendingRerollCallback = finish;
            } else {
                finish.run();
            }
        }
    }

    @Test
    void defaultRerollTabDisplaysMetricsSelectedGearCostsAndClickableInventory() {
        StubRuntime rt = new StubRuntime();
        rt.gear.add(
                new CraftingHubPanelProvider.GearItem(
                        2, "ダイヤの剣", "DIAMOND_SWORD", RARE_SWORD, 1, true));
        rt.gear.add(
                new CraftingHubPanelProvider.GearItem(
                        12, "ネザライトのツルハシ", "NETHERITE_PICKAXE", EPIC_PICKAXE, 0, false));
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        assertEquals(Set.of("craftlevel"), provider.supportedEntryIds());

        UUID pid = UUID.randomUUID();
        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("作業台レベル・付け直し", view.title());
        assertEquals("Lv.2", view.statusBadge());
        assertEquals(2, view.metrics().size());
        assertEquals("所持コイン", view.metrics().get(0).label());
        assertEquals("5,000 コイン", view.metrics().get(0).value());
        assertEquals("選択装備", view.metrics().get(1).label());
        assertEquals("ダイヤの剣 (レア)", view.metrics().get(1).value());

        assertEquals(2, view.sections().size());
        HubPanelView.Section detail = view.sections().get(0);
        assertEquals("選択中の装備・付け直し費用", detail.heading());
        assertEquals("ダイヤの剣（メインハンド / リロール 1回）", detail.rows().get(0).label());
        assertEquals("レア", detail.rows().get(0).value());
        assertTrue(detail.rows().get(0).subtext().contains("攻撃+ 4%"));
        assertTrue(detail.rows().get(0).subtext().contains("会心+ 6%"));
        assertTrue(detail.rows().get(0).subtext().contains("次回:"));

        HubPanelView.Section inv = view.sections().get(1);
        assertEquals("手持ちの対象装備（クリックで選択）", inv.heading());
        assertEquals(2, inv.rows().size());
        assertEquals("[選択中] ダイヤの剣", inv.rows().get(0).label());
        assertEquals(HubPanelView.TONE_OK, inv.rows().get(0).tone());
        assertEquals("sel_2", inv.rows().get(0).actionId());
        assertEquals("ネザライトのツルハシ", inv.rows().get(1).label());
        assertEquals("sel_12", inv.rows().get(1).actionId());
        assertTrue(inv.rows().get(1).subtext().contains("インベントリ #13"));

        assertEquals(6, view.actions().size());
        assertEquals("tab_reroll", view.actions().get(0).id());
        assertFalse(view.actions().get(0).enabled());
        assertEquals("tab_status", view.actions().get(1).id());
        assertTrue(view.actions().get(1).enabled());
        assertEquals("tab_guide", view.actions().get(2).id());
        assertTrue(view.actions().get(2).enabled());
        assertEquals("open_gui", view.actions().get(3).id());
        assertEquals("チェスト", view.actions().get(3).label());
        assertEquals("reroll_full", view.actions().get(4).id());
        assertEquals("全体リロール (750F)", view.actions().get(4).label());
        assertEquals(HubPanelView.STYLE_PRIMARY, view.actions().get(4).style());
        assertTrue(view.actions().get(4).enabled());
        assertEquals("reroll_keep", view.actions().get(5).id());
        assertEquals("レア維持 (2,250F)", view.actions().get(5).label());
        assertTrue(view.actions().get(5).enabled());
        assertSafeIds(view);
    }

    @Test
    void inventoryScanCapsAt24AndSlotSelectionUpdatesStateAndClearsConfirm() {
        StubRuntime rt = new StubRuntime();
        for (int slot = 0; slot < 30; slot++) {
            rt.gear.add(
                    new CraftingHubPanelProvider.GearItem(
                            slot, "鉄の剣 #" + slot, "IRON_SWORD", RARE_SWORD, slot % 3, slot == 5));
        }
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();

        HubPanelView initial =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals(24, initial.sections().get(1).rows().size());
        assertEquals("鉄の剣 #5 (レア)", initial.metrics().get(1).value());
        assertSafeIds(initial);

        // Select slot 12 and verify confirm state is cleared for slot change.
        rt.confirmSlot = 5;
        rt.confirmMode = RerollMode.FULL;
        HubPanelView selected =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "sel_12", "")).join();
        assertEquals("鉄の剣 #12 (レア)", selected.metrics().get(1).value());
        assertEquals("鉄の剣 #12（インベントリ #13 / リロール 0回）", selected.sections().get(0).rows().get(0).label());
        assertTrue(rt.clearedConfirmNewSlots.contains(12));
        assertFalse(rt.isConfirmPending(pid, 5, RerollMode.FULL));
        assertEquals(HubPanelView.TONE_OK, selected.noticeTone());

        // Invalid slot actions are safely rejected without corrupting current selection.
        assertEquals(0, CraftingHubPanelProvider.parseSelectSlot("sel_0"));
        assertEquals(35, CraftingHubPanelProvider.parseSelectSlot("sel_35"));
        assertEquals(-1, CraftingHubPanelProvider.parseSelectSlot("sel_36"));
        assertEquals(-1, CraftingHubPanelProvider.parseSelectSlot("sel_-1"));
        assertEquals(-1, CraftingHubPanelProvider.parseSelectSlot("sel_abc"));
        assertEquals(-1, CraftingHubPanelProvider.parseSelectSlot("sel_"));

        HubPanelView outOfRange =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "sel_35", "")).join();
        assertEquals(HubPanelView.TONE_WARN, outOfRange.noticeTone());
        assertEquals("鉄の剣 #12 (レア)", outOfRange.metrics().get(1).value());

        provider.clearState();
        HubPanelView afterClear =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("鉄の剣 #5 (レア)", afterClear.metrics().get(1).value());
    }

    @Test
    void fallbackReSelectsWhenPreviousSlotEmptiesOrNoMainhandGear() {
        StubRuntime rt = new StubRuntime();
        rt.gear.add(
                new CraftingHubPanelProvider.GearItem(
                        9, "ダイヤのヘルメット", "DIAMOND_HELMET", LEGENDARY_HELMET, 0, false));
        rt.gear.add(
                new CraftingHubPanelProvider.GearItem(
                        15, "鉄の剣", "IRON_SWORD", RARE_SWORD, 2, false));
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();

        // No mainhand gear -> defaults to first eligible slot (9).
        HubPanelView first =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("ダイヤのヘルメット (レジェンダリー)", first.metrics().get(1).value());

        // Explicitly select slot 15.
        provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "sel_15", "")).join();
        rt.confirmSlot = 15;
        rt.confirmMode = RerollMode.FULL;

        // Slot 15 becomes empty -> auto-fallback to slot 9 and clears stale confirm.
        rt.gear.removeIf(item -> item.slot() == 15);
        HubPanelView fallback =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("ダイヤのヘルメット (レジェンダリー)", fallback.metrics().get(1).value());
        assertTrue(rt.clearedConfirmNewSlots.contains(9));
        assertFalse(rt.isConfirmPending(pid, 15, RerollMode.FULL));

        // All gear removed -> 未選択 state.
        rt.gear.clear();
        HubPanelView empty =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("未選択", empty.metrics().get(1).value());
        assertFalse(empty.actions().get(4).enabled());
        assertFalse(empty.actions().get(5).enabled());
    }

    @Test
    void rerollFullAndKeepCompleteOnlyInCallbackWithUpdatedItemBalanceAndRefreshDashboard() {
        StubRuntime rt = new StubRuntime();
        rt.gear.add(
                new CraftingHubPanelProvider.GearItem(
                        0, "ダイヤの剣", "DIAMOND_SWORD", RARE_SWORD, 0, true));
        rt.deferRerollCallback = true;
        rt.rerollHandler =
                (pid, slot, mode) -> {
                    assertEquals(0, slot);
                    if (mode == RerollMode.FULL) {
                        rt.balanceMinor = Optional.of(450_000L);
                        rt.gear.set(
                                0,
                                new CraftingHubPanelProvider.GearItem(
                                        0, "ダイヤの剣", "DIAMOND_SWORD", EPIC_PICKAXE, 1, true));
                        return new RerollService.RerollFeedback(
                                true,
                                false,
                                false,
                                "[付け直し] 全体リロール: レア → エピック",
                                RerollService.TONE_OK);
                    }
                    rt.balanceMinor = Optional.of(150_000L);
                    rt.gear.set(
                            0,
                            new CraftingHubPanelProvider.GearItem(
                                    0,
                                    "ダイヤの剣",
                                    "DIAMOND_SWORD",
                                    new AffixRecord(
                                            Rarity.EPIC,
                                            List.of(
                                                    new RolledAffix(AffixKind.ATTACK, 6),
                                                    new RolledAffix(AffixKind.HASTE, 8))),
                                    2,
                                    true));
                    return new RerollService.RerollFeedback(
                            true,
                            false,
                            false,
                            "[付け直し] 効果だけリロール: エピック → エピック",
                            RerollService.TONE_OK);
                };

        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();
        provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();

        CompletableFuture<HubPanelView> fullFuture =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_full", ""));
        assertFalse(fullFuture.isDone(), "future must wait for main-thread reroll callback");
        assertNotNull(rt.pendingRerollCallback);
        rt.pendingRerollCallback.run();
        assertTrue(fullFuture.isDone());

        HubPanelView afterFull = fullFuture.join();
        assertTrue(afterFull.refreshDashboard());
        assertEquals("全体リロール: レア→エピック", afterFull.notice());
        assertEquals(HubPanelView.TONE_OK, afterFull.noticeTone());
        assertEquals("4,500 コイン", afterFull.metrics().get(0).value());
        assertEquals("ダイヤの剣 (エピック)", afterFull.metrics().get(1).value());
        assertTrue(afterFull.sections().get(0).rows().get(0).label().contains("リロール 1回"));

        CompletableFuture<HubPanelView> keepFuture =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_keep", ""));
        assertFalse(keepFuture.isDone());
        rt.pendingRerollCallback.run();
        HubPanelView afterKeep = keepFuture.join();
        assertTrue(afterKeep.refreshDashboard());
        assertEquals("レア維持: エピック→エピック", afterKeep.notice());
        assertEquals("1,500 コイン", afterKeep.metrics().get(0).value());
        assertTrue(afterKeep.sections().get(0).rows().get(0).label().contains("リロール 2回"));
        assertTrue(afterKeep.sections().get(0).rows().get(0).subtext().contains("攻撃速度+ 8%"));

        // Failed reroll must NOT set refreshDashboard.
        rt.deferRerollCallback = false;
        rt.rerollHandler =
                (p, s, m) ->
                        new RerollService.RerollFeedback(
                                false, false, false, "所持金が不足しています", RerollService.TONE_DANGER);
        HubPanelView failed =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_keep", "")).join();
        assertFalse(failed.refreshDashboard());
        assertEquals("所持金が不足しています", failed.notice());
        assertEquals(HubPanelView.TONE_DANGER, failed.noticeTone());
    }

    @Test
    void epicAndLegendaryFullRerollShowsTwoClickDangerConfirmPrompt() {
        StubRuntime rt = new StubRuntime();
        rt.gear.add(
                new CraftingHubPanelProvider.GearItem(
                        1, "ネザライトのヘルメット", "NETHERITE_HELMET", LEGENDARY_HELMET, 0, true));
        rt.rerollHandler =
                (pid, slot, mode) -> {
                    if (!rt.isConfirmPending(pid, slot, mode)) {
                        rt.confirmSlot = slot;
                        rt.confirmMode = mode;
                        return new RerollService.RerollFeedback(
                                false,
                                true,
                                false,
                                RerollService.highRarityConfirmPrompt(Rarity.LEGENDARY, 10),
                                RerollService.TONE_DANGER);
                    }
                    rt.confirmSlot = null;
                    rt.confirmMode = null;
                    rt.balanceMinor = Optional.of(450_000L);
                    rt.gear.set(
                            0,
                            new CraftingHubPanelProvider.GearItem(
                                    1, "ネザライトのヘルメット", "NETHERITE_HELMET", RARE_SWORD, 1, true));
                    return new RerollService.RerollFeedback(
                            true, false, false, "[付け直し] 全体リロール完了", RerollService.TONE_OK);
                };
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();
        provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();

        // First click prompts 2-click confirmation with STYLE_DANGER and TONE_DANGER warning row.
        HubPanelView prompted =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_full", "")).join();
        assertFalse(prompted.refreshDashboard());
        assertEquals("高レア確認待ち", prompted.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, prompted.statusTone());
        assertEquals(HubPanelView.TONE_DANGER, prompted.noticeTone());
        HubPanelView.Row warningRow = prompted.sections().get(0).rows().get(0);
        assertEquals("高レア確認待ち: もう一度押すと確定", warningRow.label());
        assertEquals(HubPanelView.TONE_DANGER, warningRow.tone());
        HubPanelView.Action fullBtn = prompted.actions().get(4);
        assertEquals("reroll_full", fullBtn.id());
        assertEquals("確定: 全体リロール", fullBtn.label());
        assertEquals(HubPanelView.STYLE_DANGER, fullBtn.style());
        assertTrue(fullBtn.enabled());

        // Second click confirms and executes.
        HubPanelView confirmed =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_full", "")).join();
        assertTrue(confirmed.refreshDashboard());
        assertEquals("Lv.2", confirmed.statusBadge());
        assertEquals(HubPanelView.STYLE_PRIMARY, confirmed.actions().get(4).style());
        assertTrue(confirmed.actions().get(4).label().startsWith("全体リロール ("));
    }

    @Test
    void emptyInventoryEconomyOffAndDisabledConfigDisableRerollSafely() {
        StubRuntime rt = new StubRuntime();
        rt.economyAvailable = false;
        rt.balanceMinor = Optional.empty();
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();

        HubPanelView emptyAndOff =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("停止中", emptyAndOff.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_WARN, emptyAndOff.metrics().get(0).tone());
        assertEquals("未選択", emptyAndOff.metrics().get(1).value());
        assertFalse(emptyAndOff.actions().get(4).enabled());
        assertFalse(emptyAndOff.actions().get(5).enabled());
        assertTrue(
                emptyAndOff.sections().get(0).rows().stream()
                        .anyMatch(r -> r.label().equals("対象装備なし") && r.tone().equals(HubPanelView.TONE_WARN)));
        assertTrue(
                emptyAndOff.sections().get(0).rows().stream()
                        .anyMatch(r -> r.label().equals("経済システム") && r.value().equals("停止中")));

        // With gear present but economy stopped, reroll remains disabled.
        rt.gear.add(
                new CraftingHubPanelProvider.GearItem(
                        0, "鉄の剣", "IRON_SWORD", RARE_SWORD, 0, true));
        HubPanelView ecoOffWithGear =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertFalse(ecoOffWithGear.actions().get(4).enabled());
        assertFalse(ecoOffWithGear.actions().get(5).enabled());

        // Disabled config disables reroll even when economy is up.
        rt.economyAvailable = true;
        rt.balanceMinor = Optional.of(100_000L);
        RerollConfig disabledCfg =
                RerollConfig.of(false, "fugu_coin", 2, 500L, 5000L, 1.5, 5.0, null, 10);
        CraftingHubPanelProvider disabledProvider =
                new CraftingHubPanelProvider(rt, CraftTables.defaults(), disabledCfg);
        HubPanelView disabledView =
                disabledProvider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertFalse(disabledView.actions().get(4).enabled());
        assertFalse(disabledView.actions().get(5).enabled());
        assertTrue(
                disabledView.sections().get(0).rows().stream()
                        .anyMatch(r -> r.label().equals("リロール機能") && r.value().equals("無効")));
    }

    @Test
    void statusGuideAndOpenGuiTabsPreserveNavigationAndAllTwelveAffixes() {
        StubRuntime rt = new StubRuntime();
        rt.gear.add(
                new CraftingHubPanelProvider.GearItem(
                        7, "ダイヤの剣", "DIAMOND_SWORD", RARE_SWORD, 0, true));
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();

        // Default is REROLL; switch to STATUS.
        HubPanelView status =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "tab_status", "")).join();
        assertEquals("Lv.2", status.statusBadge());
        assertEquals("42 個", status.metrics().get(1).value());
        assertEquals("あと 18 個", status.metrics().get(2).value());
        assertEquals("現在レベルのレアリティ確率", status.sections().get(1).heading());
        assertTrue(
                status.sections().get(1).rows().get(4).subtext().contains("次Lv.3:")
                        && status.sections().get(1).rows().get(4).subtext().contains("+1.2%"),
                "status tab should show next-level odds delta: "
                        + status.sections().get(1).rows().get(4).subtext());
        HubPanelView maxStatus =
                CraftingHubPanelProvider.buildView(
                        312, CraftTables.defaults(), CraftingHubPanelProvider.Tab.STATUS);
        assertTrue(
                maxStatus.sections().get(1).rows().get(4).subtext().contains("最大Lv.5"),
                "max level status should not show next-level delta: "
                        + maxStatus.sections().get(1).rows().get(4).subtext());
        assertEquals(4, status.actions().size());
        assertEquals("tab_reroll", status.actions().get(0).id());
        assertTrue(status.actions().get(0).enabled());
        assertEquals("tab_status", status.actions().get(1).id());
        assertFalse(status.actions().get(1).enabled());
        assertEquals("tab_guide", status.actions().get(2).id());
        assertTrue(status.actions().get(2).enabled());
        assertEquals("open_gui", status.actions().get(3).id());
        assertEquals("チェスト版", status.actions().get(3).label());
        assertSafeIds(status);

        // Switch to GUIDE (12種図鑑).
        HubPanelView guide =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "tab_guide", "")).join();
        assertEquals(4, guide.actions().size());
        assertTrue(guide.actions().get(0).enabled());
        assertTrue(guide.actions().get(1).enabled());
        assertFalse(guide.actions().get(2).enabled());
        assertEquals(3, guide.sections().size());
        assertTrue(guide.sections().get(0).rows().stream().anyMatch(r -> r.subtext().contains("金床")));
        assertEquals("12種の付加効果", guide.sections().get(1).heading());
        assertEquals(12, guide.sections().get(1).rows().size());
        assertEquals(5, guide.sections().get(2).rows().size());
        assertSafeIds(guide);

        // Switch back to REROLL.
        HubPanelView back =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "tab_reroll", "")).join();
        assertEquals(6, back.actions().size());
        assertFalse(back.actions().get(0).enabled());
        assertEquals("選択中の装備・付け直し費用", back.sections().get(0).heading());

        // open_gui opens chest GUI with currently selected slot.
        rt.primaryThread = false;
        HubPanelView opened =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "open_gui", "")).join();
        assertEquals(List.of(pid), rt.guiOpens);
        assertEquals(List.of(7), rt.guiPreferredSlots);
        assertEquals(HubPanelView.TONE_OK, opened.noticeTone());

        rt.guiAvailable = false;
        HubPanelView unavailable =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "open_gui", "")).join();
        assertEquals(1, rt.guiOpens.size());
        assertEquals(HubPanelView.TONE_WARN, unavailable.noticeTone());

        rt.online = false;
        rt.guiAvailable = true;
        HubPanelView offline =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "open_gui", "")).join();
        assertEquals("オフライン", offline.statusBadge());
        assertEquals(1, rt.guiOpens.size());
    }

    @Test
    void guideCoversAllTwelveAffixesWithTargetsAndDescriptions() {
        CraftTables tables = CraftTables.defaults();
        HubPanelView guide =
                CraftingHubPanelProvider.buildView(42, tables, CraftingHubPanelProvider.Tab.GUIDE);
        List<HubPanelView.Row> rows = guide.sections().get(1).rows();
        assertEquals(12, AffixKind.values().length);
        assertEquals(AffixKind.values().length, rows.size());
        for (int i = 0; i < AffixKind.values().length; i++) {
            AffixKind kind = AffixKind.values()[i];
            HubPanelView.Row row = rows.get(i);
            assertEquals(CraftTexts.affixName(kind), row.label());
            String expected = CraftTexts.affixTargets(kind) + "。" + CraftTexts.affixDescription(kind);
            assertEquals(expected, CraftingHubPanelProvider.affixGuideText(kind));
            assertTrue(row.subtext().startsWith(expected), "guide text for " + kind);
            assertTrue(row.subtext().contains("各レアリティ: "), "rarity summary for " + kind);
        }
    }

    @Test
    void throwablesInHandlerSchedulerBalanceOrRerollNeverHangFuture() {
        StubRuntime rt = new StubRuntime();
        rt.gear.add(
                new CraftingHubPanelProvider.GearItem(
                        0, "鉄の剣", "IRON_SWORD", RARE_SWORD, 0, true));
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();

        // Balance lookup Throwable degrades safely to 停止中.
        rt.throwInBalance = true;
        HubPanelView degraded =
                provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        assertEquals("停止中", degraded.metrics().get(0).value());
        assertFalse(degraded.actions().get(0).enabled());
        rt.throwInBalance = false;

        // Primary-thread RuntimeException and Error complete future with stoppedView.
        rt.throwInHandler = true;
        var mainFuture = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel"));
        assertTrue(mainFuture.isDone());
        assertEquals("停止中", mainFuture.join().statusBadge());
        rt.throwInHandler = false;

        rt.throwErrorInHandler = true;
        var errFuture = provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "tab_guide", ""));
        assertTrue(errFuture.isDone());
        assertEquals("停止中", errFuture.join().statusBadge());
        rt.throwErrorInHandler = false;

        // Scheduler Throwable completes future with stoppedView.
        rt.primaryThread = false;
        rt.throwScheduler = true;
        var schedEx = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel"));
        assertTrue(schedEx.isDone());
        assertEquals("停止中", schedEx.join().statusBadge());
        rt.throwScheduler = false;

        rt.throwErrorInScheduler = true;
        var schedErr = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel"));
        assertTrue(schedErr.isDone());
        assertEquals("停止中", schedErr.join().statusBadge());
        rt.throwErrorInScheduler = false;
        rt.primaryThread = true;

        // Synchronous exception in attemptReroll completes future with stoppedView.
        rt.throwInAttemptReroll = true;
        var rerollEx =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_full", ""));
        assertTrue(rerollEx.isDone());
        assertEquals("停止中", rerollEx.join().statusBadge());
        rt.throwInAttemptReroll = false;

        // Exception inside reroll callback while rebuilding view completes future with stoppedView.
        rt.deferRerollCallback = true;
        var cbFuture =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_full", ""));
        assertFalse(cbFuture.isDone());
        rt.throwInHandler = true;
        rt.pendingRerollCallback.run();
        assertTrue(cbFuture.isDone());
        assertEquals("停止中", cbFuture.join().statusBadge());
    }

    @Test
    void rerollAbortsWithoutTouchingOtherGearWhenSelectedSlotDisappearsOrUnrecorded() {
        StubRuntime rt = new StubRuntime();
        CraftingHubPanelProvider.GearItem legendary =
                new CraftingHubPanelProvider.GearItem(
                        0, "ネザライトのヘルメット", "NETHERITE_HELMET", LEGENDARY_HELMET, 0, true);
        CraftingHubPanelProvider.GearItem rareSword =
                new CraftingHubPanelProvider.GearItem(
                        5, "鉄の剣", "IRON_SWORD", RARE_SWORD, 1, false);
        rt.gear.add(legendary);
        rt.gear.add(rareSword);
        List<Integer> rerolledSlots = new ArrayList<>();
        rt.rerollHandler =
                (pid, slot, mode) -> {
                    rerolledSlots.add(slot);
                    return new RerollService.RerollFeedback(
                            true, false, false, "付け直し完了", RerollService.TONE_OK);
                };
        CraftingHubPanelProvider provider = new CraftingHubPanelProvider(rt, CraftTables.defaults());
        UUID pid = UUID.randomUUID();
        String expectedAbortNotice =
                "選択していた装備が移動または消失したため、リロールを中断しました。対象装備を選び直してください";

        // Case 1: Inspect -> select slot 5 -> slot 5 disappears while slot 0 remains -> reroll_keep aborts.
        provider.inspect(HubPanelRequest.inspect(pid, "Taro", "craftlevel")).join();
        provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "sel_5", "")).join();
        rt.confirmSlot = 5;
        rt.confirmMode = RerollMode.FULL;
        rt.gear.removeIf(item -> item.slot() == 5);

        HubPanelView abortedKeep =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_keep", ""))
                        .join();
        assertEquals(0, rt.attemptRerollCalls, "must NOT silently reroll another gear");
        assertTrue(rerolledSlots.isEmpty());
        assertEquals(1, rt.clearConfirmCalls);
        assertFalse(rt.isConfirmPending(pid, 5, RerollMode.FULL));
        assertFalse(abortedKeep.refreshDashboard());
        assertEquals(HubPanelView.TONE_WARN, abortedKeep.noticeTone());
        assertEquals(expectedAbortNotice, abortedKeep.notice());
        assertEquals("ネザライトのヘルメット (レジェンダリー)", abortedKeep.metrics().get(1).value());

        // Case 2: Re-add slot 5 -> select slot 5 -> slot 5 disappears -> reroll_full aborts.
        rt.gear.add(rareSword);
        provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "sel_5", "")).join();
        rt.confirmSlot = 5;
        rt.confirmMode = RerollMode.FULL;
        rt.gear.removeIf(item -> item.slot() == 5);

        HubPanelView abortedFull =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_full", ""))
                        .join();
        assertEquals(0, rt.attemptRerollCalls, "must NOT silently full-reroll another gear");
        assertTrue(rerolledSlots.isEmpty());
        assertEquals(2, rt.clearConfirmCalls);
        assertFalse(rt.isConfirmPending(pid, 5, RerollMode.FULL));
        assertFalse(abortedFull.refreshDashboard());
        assertEquals(HubPanelView.TONE_WARN, abortedFull.noticeTone());
        assertEquals(expectedAbortNotice, abortedFull.notice());

        // Case 3: No recorded slot (e.g. direct action before inspect or after state reset) -> aborts safely.
        provider.clearState();
        HubPanelView unrecorded =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_keep", ""))
                        .join();
        assertEquals(0, rt.attemptRerollCalls);
        assertEquals(3, rt.clearConfirmCalls);
        assertFalse(unrecorded.refreshDashboard());
        assertEquals(HubPanelView.TONE_WARN, unrecorded.noticeTone());
        assertEquals(expectedAbortNotice, unrecorded.notice());
        assertEquals("ネザライトのヘルメット (レジェンダリー)", unrecorded.metrics().get(1).value());

        // Case 4: After the refreshed view recorded slot 0, reroll_keep executes on slot 0.
        HubPanelView confirmedAfterRefresh =
                provider.act(HubPanelRequest.action(pid, "Taro", "craftlevel", "reroll_keep", ""))
                        .join();
        assertEquals(1, rt.attemptRerollCalls);
        assertEquals(List.of(0), rerolledSlots);
        assertTrue(confirmedAfterRefresh.refreshDashboard());
        assertEquals(HubPanelView.TONE_OK, confirmedAfterRefresh.noticeTone());
    }

    private static void assertSafeIds(HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(SAFE_ID.matcher(action.id()).matches(), "invalid action id: " + action.id());
        }
        for (HubPanelView.Section section : view.sections()) {
            for (HubPanelView.Row row : section.rows()) {
                if (row.hasAction()) {
                    assertTrue(
                            SAFE_ID.matcher(row.actionId()).matches(),
                            "invalid row action id: " + row.actionId());
                }
            }
        }
    }
}
