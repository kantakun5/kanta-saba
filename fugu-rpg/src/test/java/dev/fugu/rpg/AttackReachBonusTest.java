package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** Pure reach math mirrors AttackReachService defaults (0.25 / 0.25 / cap 1.0). */
class AttackReachBonusTest {
    @Test
    void atk03Only() {
        assertEquals(0.25d, base(Set.of("ATK03")), 1e-9);
    }

    @Test
    void atk03And04() {
        assertEquals(0.50d, base(Set.of("ATK03", "ATK04")), 1e-9);
    }

    @Test
    void swordExtraWhenAtk05() {
        double base = base(Set.of("ATK03", "ATK04", "ATK05"));
        double room = Math.max(0.0d, 1.0d - base);
        assertEquals(0.25d, Math.min(0.25d, room), 1e-9);
    }

    @Test
    void noSwordExtraWithoutAtk05() {
        assertEquals(0.0d, sword(Set.of("ATK03", "ATK04"), true), 1e-9);
    }

    private static double base(Set<String> unlocked) {
        double b = 0.0d;
        if (unlocked.contains("ATK03")) {
            b += 0.25d;
        }
        if (unlocked.contains("ATK04")) {
            b += 0.25d;
        }
        return Math.min(b, 1.0d);
    }

    private static double sword(Set<String> unlocked, boolean holdingSword) {
        if (!holdingSword || !unlocked.contains("ATK05")) {
            return 0.0d;
        }
        double room = Math.max(0.0d, 1.0d - base(unlocked));
        return Math.min(0.25d, room);
    }
}
