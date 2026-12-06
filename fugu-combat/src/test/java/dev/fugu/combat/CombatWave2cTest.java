package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.combat.core.HunterSkills;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class CombatWave2cTest {
    private static final class FakeRuntime implements CombatOpHubPanelProvider.RuntimePort {
        boolean enabled = true;
        CombatOpHubPanelProvider.Access access = CombatOpHubPanelProvider.Access.ALLOWED;
        int souls = 30;
        int soulCap = 100;
        int proofs = 12;
        final AtomicInteger spawned = new AtomicInteger();
        final List<String> givenSkills = new ArrayList<>();

        @Override public boolean isEnabled() { return enabled; }
        @Override public boolean isPrimaryThread() { return true; }
        @Override public void scheduleSync(Runnable task) { task.run(); }
        @Override public CombatOpHubPanelProvider.Access checkAccess(UUID playerId) { return access; }
        @Override public CombatOpHubPanelProvider.CombatOpSnapshot capture(UUID playerId) {
            List<CombatOpHubPanelProvider.SkillCooldownRow> cds = List.of(
                    new CombatOpHubPanelProvider.SkillCooldownRow(HunterSkills.RAPID, "連射", 0L),
                    new CombatOpHubPanelProvider.SkillCooldownRow(HunterSkills.TRAP, "罠", 4500L));
            return new CombatOpHubPanelProvider.CombatOpSnapshot(souls, soulCap, proofs, "HP x1.5", cds);
        }
        @Override public void spawnElite(UUID playerId) { spawned.incrementAndGet(); }
        @Override public int setSouls(UUID playerId, int amount) { souls = Math.max(0, Math.min(soulCap, amount)); return souls; }
        @Override public int setProofs(UUID playerId, int amount) { proofs = Math.max(0, amount); return proofs; }
        @Override public boolean giveSkill(UUID playerId, String skillIdOrName) {
            if (HunterSkills.byId(skillIdOrName).isEmpty()) {
                return false;
            }
            givenSkills.add(skillIdOrName);
            return true;
        }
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
    void opCombatPanelEnforcesPermissionAndSupportsAllAdminActions() {
        FakeRuntime rt = new FakeRuntime();
        CombatOpHubPanelProvider provider = new CombatOpHubPanelProvider(rt);
        assertEquals(Set.of("op_combat"), provider.supportedEntryIds());
        UUID p = UUID.randomUUID();

        rt.access = CombatOpHubPanelProvider.Access.DENIED;
        HubPanelView denied = provider.inspect(HubPanelRequest.inspect(p, "NoOp", "op_combat")).join();
        assertEquals("権限なし", denied.statusBadge());

        rt.access = CombatOpHubPanelProvider.Access.ALLOWED;
        HubPanelView view = provider.inspect(HubPanelRequest.inspect(p, "Op", "op_combat")).join();
        assertValidTokens(view);
        assertEquals("30 / 100", view.metrics().get(0).value());
        assertEquals("12個", view.metrics().get(1).value());

        // Select skill 1 (hunter_trap) and give without input
        provider.act(HubPanelRequest.action(p, "Op", "op_combat", "select_skill_1")).join();
        provider.act(HubPanelRequest.action(p, "Op", "op_combat", "give_skill")).join();
        assertEquals(List.of(HunterSkills.TRAP), rt.givenSkills);

        // Give with explicit input
        provider.act(HubPanelRequest.action(p, "Op", "op_combat", "give_skill", HunterSkills.ULT)).join();
        assertEquals(List.of(HunterSkills.TRAP, HunterSkills.ULT), rt.givenSkills);

        // Set souls and proofs
        HubPanelView afterSouls = provider.act(HubPanelRequest.action(p, "Op", "op_combat", "set_souls", "85")).join();
        assertEquals("85 / 100", afterSouls.metrics().get(0).value());
        HubPanelView afterProofs = provider.act(HubPanelRequest.action(p, "Op", "op_combat", "set_proofs", "99")).join();
        assertEquals("99個", afterProofs.metrics().get(1).value());

        // Two-step elite spawn
        HubPanelView req = provider.act(HubPanelRequest.action(p, "Op", "op_combat", "req_spawn_elite")).join();
        assertEquals(0, rt.spawned.get());
        assertTrue(req.actions().stream().anyMatch(a -> "confirm_spawn_elite".equals(a.id())));
        provider.act(HubPanelRequest.action(p, "Op", "op_combat", "confirm_spawn_elite")).join();
        assertEquals(1, rt.spawned.get());
    }

    @Test
    void combatGuiHolderTargetSlotAndPagingCycleCleanly() {
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.LOADOUT);
        assertEquals(-1, holder.targetSlot());
        int cur = holder.targetSlot();
        for (int expected = 0; expected < 6; expected++) {
            cur = CombatGui.nextTargetSlot(cur);
            assertEquals(expected, cur);
        }
        assertEquals(-1, CombatGui.nextTargetSlot(cur));

        holder.page(2);
        assertEquals(2, holder.page());
        holder.page(-1);
        assertEquals(0, holder.page());
    }
}
