package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

final class CombatPlayerTest {
    @Test
    void loadoutIsSixSlots() {
        CombatPlayer player = new CombatPlayer(UUID.randomUUID());
        player.ensureLoadout();
        assertEquals(6, player.loadout().size());
        player.setLoadoutSlot(5, "hunter_ult");
        assertEquals("hunter_ult", player.loadout().get(5));
    }

    @Test
    void passivesAndPity() {
        CombatPlayer player = new CombatPlayer(UUID.randomUUID());
        assertTrue(player.unlockPassive("hunter_crit"));
        assertFalse(player.unlockPassive("hunter_crit"));
        assertTrue(player.hasPassive("hunter_crit"));
        assertEquals(1, player.incrementPity());
        assertEquals(2, player.incrementPity());
        player.pity(0);
        assertEquals(0, player.pity());
    }

    @Test
    void statRollAllowsDuplicates() {
        var rolled = StatRoll.rollFrom(Rarity.LEGENDARY, StatKey.SOUL_CAP, StatKey.SOUL_CAP);
        assertEquals(300, rolled.get(StatKey.SOUL_CAP));
    }

    @Test
    void proofsAreNonNegative() {
        CombatPlayer player = new CombatPlayer(UUID.randomUUID());
        player.addProofs(3);
        assertEquals(3, player.proofs());
        player.proofs(player.proofs() - 5);
        assertEquals(0, player.proofs());
    }

    @Test
    void addCombatXpSaturatesAtLongMaxWithoutOverflow() {
        CombatPlayer player = new CombatPlayer(UUID.randomUUID());
        player.addCombatXp(500L);
        player.addCombatXp(Long.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, player.combatXp());
        player.addCombatXp(100L);
        assertEquals(Long.MAX_VALUE, player.combatXp());
    }
}
