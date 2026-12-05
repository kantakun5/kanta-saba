package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HuntDefeatTest {
    @Test
    void lethalWhenDamageDrainsHealth() {
        assertFalse(HuntDefeat.lethal(10.0, 0.0, 9.9));
        assertTrue(HuntDefeat.lethal(10.0, 0.0, 10.0));
        assertTrue(HuntDefeat.lethal(10.0, 0.0, 12.0));
        assertFalse(HuntDefeat.lethal(2.0, 5.0, 6.0));
        assertTrue(HuntDefeat.lethal(2.0, 5.0, 7.0));
    }

    @Test
    void wallSuffocationIsEnvironmental() {
        assertTrue(HuntDefeat.environmental("SUFFOCATION"));
        assertTrue(HuntDefeat.environmental("VOID"));
        assertFalse(HuntDefeat.environmental("ENTITY_ATTACK"));
        assertFalse(HuntDefeat.environmental(""));
        assertFalse(HuntDefeat.environmental(null));
    }

    @Test
    void huntListenerOnDeathIgnoresCancelledEvents() throws Exception {
        var method =
                HuntListener.class.getMethod(
                        "onDeath", org.bukkit.event.entity.EntityDeathEvent.class);
        var handler = method.getAnnotation(org.bukkit.event.EventHandler.class);
        assertEquals(
                org.bukkit.event.EventPriority.LOWEST,
                handler.priority());
        assertTrue(handler.ignoreCancelled());
    }

    private static void assertEquals(Object expected, Object actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }
}
