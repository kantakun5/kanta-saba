package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class GachaHubPanelProviderTest {
    private static final class FakeRuntime implements GachaHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean asyncSchedule = false;
        Throwable onlineFailure = null;
        boolean online = true;
        final Map<String, Boolean> perms = new HashMap<>();
        final SlotLuck luck = SlotLuck.isolated();
        final List<GokujoWinStore.Claim> claims = new ArrayList<>();
        final List<String> ticketsGiven = new ArrayList<>();
        final List<String> fulfilled = new ArrayList<>();
        final AtomicInteger placed = new AtomicInteger();
        final AtomicInteger removed = new AtomicInteger();
        final AtomicInteger reloaded = new AtomicInteger();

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
            if (onlineFailure != null) {
                sneakyThrow(onlineFailure);
            }
            return online;
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            return online && Boolean.TRUE.equals(perms.get(permission));
        }

        @Override
        public SlotLuck luck() {
            return luck;
        }

        @Override
        public List<GokujoWinStore.Claim> openGokujoClaims() {
            return List.copyOf(claims);
        }

        @Override
        public boolean giveTicket(
                UUID actorId, String targetNameOrEmpty, GachaTicketItems.Rarity rarity) {
            ticketsGiven.add((targetNameOrEmpty == null ? "" : targetNameOrEmpty) + ":" + rarity.name());
            return true;
        }

        @Override
        public boolean fulfillGokujo(String claimId, String actorName, String note) {
            claims.removeIf(c -> c.claimId().equals(claimId));
            fulfilled.add(claimId + ":" + note);
            return true;
        }

        @Override
        public void placeSlotMachine(UUID playerId) {
            placed.incrementAndGet();
        }

        @Override
        public void removeNearestSlotMachine(UUID playerId) {
            removed.incrementAndGet();
        }

        @Override
        public int slotMachineCount() {
            return 2;
        }

        @Override
        public boolean reloadResourcePack() {
            reloaded.incrementAndGet();
            return true;
        }

        @Override
        public boolean resourcePackEnabled() {
            return true;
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
    void supportsOpCasinoOnlyAndExcludesSlotPlay() {
        FakeRuntime rt = new FakeRuntime();
        rt.perms.put(GachaHubPanelProvider.PERM_GACHA_ADMIN, true);
        rt.perms.put(GachaHubPanelProvider.PERM_CASINO_ADMIN, true);
        GachaHubPanelProvider provider = new GachaHubPanelProvider(rt);

        assertEquals(Set.of("op_casino"), provider.supportedEntryIds());
        assertFalse(provider.supportedEntryIds().contains("slot_play"));

        HubPanelView slotPlayView =
                provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Taro", "slot_play"))
                        .join();
        assertEquals("未対応", slotPlayView.statusBadge());
    }

    @Test
    void opCasinoEnforcesPerActionPermissionsAndTwoStepConfirmations() {
        FakeRuntime rt = new FakeRuntime();
        rt.claims.add(
                new GokujoWinStore.Claim(
                        "c1", UUID.randomUUID(), "Hanako", "p1", "極上景品A", 1L, false, null, 0L, null));
        GachaHubPanelProvider provider = new GachaHubPanelProvider(rt);
        UUID p = UUID.randomUUID();

        // Denied without either admin permission on both inspect and act
        HubPanelView deniedInspect =
                provider.inspect(HubPanelRequest.inspect(p, "NoOp", "op_casino")).join();
        assertEquals("権限なし", deniedInspect.statusBadge());
        HubPanelView deniedAct =
                provider.act(HubPanelRequest.action(p, "NoOp", "op_casino", "slot_place")).join();
        assertEquals("権限なし", deniedAct.statusBadge());
        assertEquals(0, rt.placed.get());

        // Gacha admin only -> casino actions denied
        rt.perms.put(GachaHubPanelProvider.PERM_GACHA_ADMIN, true);
        HubPanelView gachaOnly =
                provider.inspect(HubPanelRequest.inspect(p, "GachaOp", "op_casino")).join();
        assertValidTokens(gachaOnly);
        HubPanelView casinoBlocked =
                provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "slot_place")).join();
        assertEquals("権限なし", casinoBlocked.statusBadge());
        assertEquals(0, rt.placed.get());

        // Two-step ticket give
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "cycle_rarity")).join();
        HubPanelView reqGive =
                provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "req_give_ticket", "Hanako"))
                        .join();
        assertEquals(0, rt.ticketsGiven.size());
        assertTrue(reqGive.actions().stream().anyMatch(a -> "confirm_give_ticket".equals(a.id())));
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "confirm_give_ticket", "Hanako"))
                .join();
        assertEquals(1, rt.ticketsGiven.size());

        // Two-step fulfill
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "select_claim_0")).join();
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "req_fulfill", "発送メモ")).join();
        assertTrue(rt.fulfilled.isEmpty());
        provider.act(HubPanelRequest.action(p, "GachaOp", "op_casino", "confirm_fulfill", "発送メモ"))
                .join();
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
        provider.act(HubPanelRequest.action(p, "FullOp", "op_casino", "reload_pack")).join();
        assertEquals(1, rt.reloaded.get());

        // Revoking permissions clears opStates so stale pending confirm does not survive re-grant.
        provider.act(HubPanelRequest.action(p, "FullOp", "op_casino", "req_slot_remove")).join();
        rt.perms.clear();
        HubPanelView revoked =
                provider.act(HubPanelRequest.action(p, "NoOp", "op_casino", "confirm_slot_remove"))
                        .join();
        assertEquals("権限なし", revoked.statusBadge());
        assertEquals(1, rt.removed.get());
        rt.perms.put(GachaHubPanelProvider.PERM_CASINO_ADMIN, true);
        HubPanelView afterRegrant =
                provider.act(HubPanelRequest.action(p, "FullOp", "op_casino", "confirm_slot_remove"))
                        .join();
        assertEquals(1, rt.removed.get());
        assertEquals(HubPanelView.TONE_WARN, afterRegrant.noticeTone());
    }

    @Test
    void confirmGiveTicketAndFulfillUseSnapshottedValuesInsteadOfModifiedInput() {
        FakeRuntime rt = new FakeRuntime();
        rt.claims.add(
                new GokujoWinStore.Claim(
                        "c1", UUID.randomUUID(), "Hanako", "p1", "極上景品A", 1L, false, null, 0L, null));
        rt.perms.put(GachaHubPanelProvider.PERM_GACHA_ADMIN, true);
        GachaHubPanelProvider provider = new GachaHubPanelProvider(rt);
        UUID opId = UUID.randomUUID();

        provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "cycle_rarity")).join();
        HubPanelView reqGive =
                provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "req_give_ticket", "Hanako"))
                        .join();
        assertTrue(reqGive.notice().contains("Hanako"));
        assertTrue(reqGive.notice().contains("×1"));
        provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "confirm_give_ticket", "Mallory"))
                .join();
        assertEquals(List.of("Hanako:UNCOMMON"), rt.ticketsGiven);

        provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "select_claim_0")).join();
        HubPanelView reqFulfill =
                provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "req_fulfill", "発送メモA"))
                        .join();
        assertTrue(reqFulfill.notice().contains("c1"));
        assertTrue(reqFulfill.notice().contains("発送メモA"));
        provider.act(HubPanelRequest.action(opId, "GachaOp", "op_casino", "confirm_fulfill", "改ざんメモ"))
                .join();
        assertEquals(List.of("c1:発送メモA"), rt.fulfilled);
    }

    @Test
    void neverHangsWhenScheduledLambdaThrowsThrowable() throws Exception {
        FakeRuntime rt = new FakeRuntime();
        rt.primaryThread = false;
        rt.asyncSchedule = true;
        rt.onlineFailure = new AssertionError("boom");
        GachaHubPanelProvider provider = new GachaHubPanelProvider(rt);
        HubPanelView view =
                provider.inspect(HubPanelRequest.inspect(UUID.randomUUID(), "Op", "op_casino"))
                        .get(3, TimeUnit.SECONDS);
        assertEquals("取得エラー", view.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, view.statusTone());
    }
}
