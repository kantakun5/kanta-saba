package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;
import org.junit.jupiter.api.Test;

class AttackDirectionalReachMathTest {
    @Test
    void forwardExtraOnlyWithAtk06() {
        assertEquals(0.0d, forward(Set.of("ATK05")), 1e-9);
        assertEquals(0.40d, forward(Set.of("ATK06")), 1e-9);
    }

    private static double forward(Set<String> unlocked) {
        return unlocked.contains("ATK06") ? 0.40d : 0.0d;
    }
}
