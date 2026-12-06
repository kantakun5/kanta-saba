package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.junit.jupiter.api.Test;

/** B-133: action bar suppression while raid/hunt owns the HUD, and handler priority rules. */
final class CombatHudSuppressionTest {
    @Test
    void raidWorldAloneSuppresses() {
        assertTrue(CombatHud.shouldSuppressActionBar("fugu_raid", false, false));
        assertTrue(CombatHud.shouldSuppressActionBar("FUGU_RAID", false, false));
        assertTrue(CombatHud.shouldSuppressActionBar("  fugu_Raid  ", false, false));
    }

    @Test
    void activeRaidParticipantSuppressesOutsideTheRaidWorld() {
        assertTrue(CombatHud.shouldSuppressActionBar("world", true, false));
    }

    @Test
    void activeHuntParticipantSuppresses() {
        assertTrue(CombatHud.shouldSuppressActionBar("world", false, true));
        assertTrue(CombatHud.shouldSuppressActionBar("world_nether", false, true));
    }

    @Test
    void plainSurvivalWorldKeepsTheHud() {
        assertFalse(CombatHud.shouldSuppressActionBar("world", false, false));
        assertFalse(CombatHud.shouldSuppressActionBar("world_nether", false, false));
        assertFalse(CombatHud.shouldSuppressActionBar(null, false, false));
        assertFalse(CombatHud.shouldSuppressActionBar("", false, false));
        // A raid-like but different world name must not suppress.
        assertFalse(CombatHud.shouldSuppressActionBar("fugu_raid_backup", false, false));
    }

    @Test
    void damageHandlersRunAtHighNotMonitor() throws Exception {
        EventHandler damage =
                CombatDamageListener.class
                        .getMethod("onDamage", EntityDamageByEntityEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGH, damage.priority());

        EventHandler shoot =
                CombatDamageListener.class
                        .getMethod("onShoot", EntityShootBowEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGH, shoot.priority());
        assertTrue(damage.ignoreCancelled());
        assertTrue(shoot.ignoreCancelled());
    }
}
