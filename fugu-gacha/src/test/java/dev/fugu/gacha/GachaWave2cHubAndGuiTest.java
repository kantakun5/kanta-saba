package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class GachaWave2cHubAndGuiTest {
    private static final class FakeRuntime implements GachaHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean asyncSchedule = false;
        RuntimeException onlineFailure = null;
        boolean online = true;
        final Map<String, Boolean> perms = new HashMap<>();
        long balance = 500_000L;
        int scale = 2;
        boolean slotEnabled = true;
        long defaultStake = 10_000L;
        long maxStake = 1_000_000L;
        boolean spinning = false;
        boolean seated = false;
        final List<Long> spins = new ArrayList<>();
        final SlotLuck luck = SlotLuck.isolated();
        final List<GokujoWinStore.Claim> claims = new ArrayList<>();
        final List<String> ticketsGiven = new ArrayList<>();
        final List<String> fulfilled = new ArrayList<>();
        final AtomicInteger placed = new AtomicInteger();
        final AtomicInteger removed = new AtomicInteger();
        final AtomicInteger reloaded = new AtomicInteger();

        @Override public boolean isEnabled() { return enabled; }
        @Override public boolean isPrimaryThread() { return primaryThread; }
        @Override public void scheduleSync(Runnable task) {
            if (asyncSchedule) {
                java.util.concurrent.CompletableFuture.runAsync(task);
            } else {
                task.run();
            }
        }
        @Override public boolean isOnline(UUID playerId) {
            if (onlineFailure != null) {
                throw onlineFailure;
            }
            return online;
        }
        @Override public boolean hasPermission(UUID playerId, String permission) { return Boolean.TRUE.equals(perms.get(permission)); }
        @Override public long balanceMinor(UUID playerId) { return balance; }
        @Override public int scale() { return scale; }
        @Override public boolean slotEnabled() { return slotEnabled; }
        @Override public long defaultStakeMinor() { return defaultStake; }
        @Override public long maxStakeMinor() { return maxStake; }
        @Override public boolean isSpinning(UUID playerId) { return spinning; }
        @Override public boolean isSeated(UUID playerId) { return seated; }
        @Override public boolean spin(UUID playerId, long stakeMinor) { spins.add(stakeMinor); return true; }
        @Override public SlotLuck luck() { return luck; }
        @Override public List<GokujoWinStore.Claim> openGokujoClaims() { return claims; }
        @Override public boolean giveTicket(UUID actorId, String targetNameOrEmpty, GachaTicketItems.Rarity rarity) {
            ticketsGiven.add((targetNameOrEmpty == null ? "" : targetNameOrEmpty) + ":" + rarity.name());
            return true;
        }
        @Override public boolean fulfillGokujo(String claimId, String actorName, String note) {
            claims.removeIf(c -> c.claimId().equals(claimId));
            fulfilled.add(claimId + ":" + note);
            return true;
        }
        @Override public void placeSlotMachine(UUID playerId) { placed.incrementAndGet(); }
        @Override public void removeNearestSlotMachine(UUID playerId) { removed.incrementAndGet(); }
        @Override public int slotMachineCount() { return 2; }
        @Override public boolean reloadResourcePack() { reloaded.incrementAndGet(); return true; }
        @Override public boolean resourcePackEnabled() { return true; }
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
    void slotPlaySupportsPresetsCustomBetAndSpinNow() {
        FakeRuntime rt = new FakeRuntime();
        rt.perms.put(GachaHubPanelProvider.PERM_CASINO_USE, true);
        GachaHubPanelProvider provider = new GachaHubPanelProvider(rt);
        assertEquals(Set.of("slot_play", "op_casino"), provider.supportedEntryIds());

        UUID p = UUID.randomUUID();
        HubPanelView view = provider.inspect(HubPanelRequest.inspect(p, "Taro", "slot_play")).join();
        assertValidTokens(view);
        assertEquals("カスタム賭け金（例: 500）", view.input().placeholder());

        HubPanelView afterPreset = provider.act(HubPanelRequest.action(p, "Taro", "slot_play", "bet_1000")).join();
        assertEquals("1000.00F", afterPreset.metrics().get(0).value());

        HubPanelView afterCustom = provider.act(HubPanelRequest.action(p, "Taro", "slot_play", "bet_custom", "500")).join();
        assertEquals("500.00F", afterCustom.metrics().get(0).value());

        // Over cap rejected
        HubPanelView overCap = provider.act(HubPanelRequest.action(p, "Taro", "slot_play", "bet_custom", "99999")).join();
        assertEquals(HubPanelView.TONE_WARN, overCap.noticeTone());
        assertEquals("500.00F", overCap.metrics().get(0).value());

        provider.act(HubPanelRequest.action(p, "Taro", "slot_play", "spin_now")).join();
        assertEquals(List.of(50_000L), rt.spins);
    }

    @Test
    void opCasinoEnforcesPerActionPermissionsAndTwoStepConfirmations() {
        FakeRuntime rt = new FakeRuntime();
        rt.claims.add(new GokujoWinStore.Claim("c1", UUID.randomUUID(), "Hanako", "p1", "極上景品A", 1L, false, null, 0L, null));
        GachaHubPanelProvider provider = new GachaHubPanelProvider(rt);
        UUID p = UUID.randomUUID();

        // Denied without either admin permission
        HubPanelView denied = provider.inspect(HubPanelRequest.inspect(p, "NoOp", "op_casino")).join();
        assertEquals("権限なし", denied.statusBadge());

        // Gacha admin only -> casino actions denied
        rt.perms.put(GachaHubPanelProvider.PERM_GACHA_ADMIN, true);
        HubPanelView gachaOnly = provider.inspect(HubPanelRequest.inspect(p, "GachaOp", "op_casino")).join();
        assertValidTokens(gachaOnly);
        HubPanelView casinoBlocked = provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "slot_place")).join();
        assertEquals("権限なし", casinoBlocked.statusBadge());
        assertEquals(0, rt.placed.get());

        // Two-step ticket give
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "cycle_rarity")).join();
        HubPanelView reqGive = provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "req_give_ticket", "Hanako")).join();
        assertEquals(0, rt.ticketsGiven.size());
        assertTrue(reqGive.actions().stream().anyMatch(a -> "confirm_give_ticket".equals(a.id())));
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "confirm_give_ticket", "Hanako")).join();
        assertEquals(1, rt.ticketsGiven.size());

        // Two-step fulfill
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "select_claim_0")).join();
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "req_fulfill", "発送メモ")).join();
        assertTrue(rt.fulfilled.isEmpty());
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "confirm_fulfill", "発送メモ")).join();
        assertEquals(List.of("c1:発送メモ"), rt.fulfilled);

        // Casino admin actions
        rt.perms.put(GachaHubPanelProvider.PERM_CASINO_ADMIN, true);
        provider.act(HubPanelRequest.action(p, "FullOp", "op_casino", "set_luck", "50%")).join();
        assertTrue(rt.luck.active());
        provider.act(HubPanelRequest.action(p, "FullOp", "op_casino", "reset_luck")).join();
        assertFalse(rt.luck.active());
        provider.act(HubPanelRequest.action(p, "FullOp", "op_casino", "slot_place")).join();
        assertEquals(1, rt.placed.get());
        provider.act(HubPanelRequest.action(p, "FullOp", "op_casino", "req_slot_remove")).join();
        assertEquals(0, rt.removed.get());
        provider.act(HubPanelRequest.action(p, "FullOp", "op_casino", "confirm_slot_remove")).join();
        assertEquals(1, rt.removed.get());
    }

    @Test
    void menuAndBlackjackAndCoinflipGuiConstantsCoverExpandedChoices(@TempDir Path dir) {
        // Verify Blackjack 7 stake tiers
        assertEquals("stake:1.00", BlackjackGui.STAKE_1);
        assertEquals("stake:5.00", BlackjackGui.STAKE_5);
        assertEquals("stake:10.00", BlackjackGui.STAKE_10);
        assertEquals("stake:50.00", BlackjackGui.STAKE_50);
        assertEquals("stake:100.00", BlackjackGui.STAKE_100);
        assertEquals("stake:500.00", BlackjackGui.STAKE_500);
        assertEquals("stake:1000.00", BlackjackGui.STAKE_1000);

        // Verify Coinflip 7 stake tiers & pagination/cancel constants
        assertEquals("stake:50.00", CoinflipGui.STAKE_50);
        assertEquals("stake:1000.00", CoinflipGui.STAKE_1000);
        assertEquals("cancel_outgoing", CoinflipGui.CANCEL_OUTGOING);
        assertEquals("prev_page", CoinflipGui.PREV_PAGE);
        assertEquals("next_page", CoinflipGui.NEXT_PAGE);

        // Verify GachaMenuGui buy choices & in-GUI subpages
        assertEquals("buy1", GachaMenuGui.BUY1);
        assertEquals("buy2", GachaMenuGui.BUY2);
        assertEquals("buy5", GachaMenuGui.BUY5);
        assertEquals("buy10", GachaMenuGui.BUY10);
        assertEquals("back_main", GachaMenuGui.BACK_MAIN);

        // Verify CoinflipService.outgoing/cancelChallenge when empty
        Plugin plugin = (Plugin) java.lang.reflect.Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getDataFolder" -> dir.toFile();
                    case "getLogger" -> Logger.getLogger("test");
                    case "getConfig" -> new YamlConfiguration();
                    default -> null;
                });
        CasinoWagerBook book = new CasinoWagerBook(dir.resolve("wagers.yml").toFile(), Logger.getLogger("test"));
        CasinoWagerGate gate = new CasinoWagerGate(book, null, new CasinoWagerGate.LimitSettings() {
            @Override
            public long minCoins() { return 1000L; }
            @Override
            public int scale() { return 2; }
            @Override
            public double jobsRatio() { return 1.0D; }
        }, Instant::now);
        CoinflipService cf = new CoinflipService(plugin, gate);
        assertTrue(cf.outgoing(UUID.randomUUID()).isEmpty());
        assertFalse(cf.cancelChallenge(null));
    }

    @Test
    void confirmGiveTicketAndFulfillUseSnapshottedValuesInsteadOfModifiedInput() {
        FakeRuntime rt = new FakeRuntime();
        rt.claims.add(new GokujoWinStore.Claim("c1", UUID.randomUUID(), "Hanako", "p1", "極上景品A", 1L, false, null, 0L, null));
        rt.perms.put(GachaHubPanelProvider.PERM_GACHA_ADMIN, true);
        GachaHubPanelProvider provider = new GachaHubPanelProvider(rt);
        UUID opId = UUID.randomUUID();

        // Give ticket: snapshot Hanako + UNCOMMON + x1, then pass Mallory on confirm
        provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "cycle_rarity")).join();
        HubPanelView reqGive = provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "req_give_ticket", "Hanako")).join();
        assertTrue(reqGive.notice().contains("Hanako"));
        assertTrue(reqGive.notice().contains("×1"));
        provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "confirm_give_ticket", "Mallory")).join();
        assertEquals(List.of("Hanako:UNCOMMON"), rt.ticketsGiven);

        // Fulfill: snapshot c1 + note, then pass tampered note on confirm
        provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "select_claim_0")).join();
        HubPanelView reqFulfill = provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "req_fulfill", "発送メモA")).join();
        assertTrue(reqFulfill.notice().contains("c1"));
        assertTrue(reqFulfill.notice().contains("発送メモA"));
        provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "confirm_fulfill", "改ざんメモ")).join();
        assertEquals(List.of("c1:発送メモA"), rt.fulfilled);
    }

    @Test
    void runOnMainCompletesExceptionallyWhenScheduledLambdaThrows() {
        FakeRuntime rt = new FakeRuntime();
        rt.primaryThread = false;
        rt.asyncSchedule = true;
        rt.onlineFailure = new IllegalStateException("boom");
        GachaHubPanelProvider provider = new GachaHubPanelProvider(rt);
        var future = provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Op", "op_casino"));
        var ex = org.junit.jupiter.api.Assertions.assertThrows(
                java.util.concurrent.CompletionException.class, future::join);
        assertTrue(ex.getCause() instanceof IllegalStateException);
    }
}
