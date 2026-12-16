package dev.fugu.api.combat;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeRuneXpSpiTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @Test
    void hasNoNestedTypesAndOneGrantMethod() {
        assertEquals(0, LifeRuneXpSpi.class.getDeclaredClasses().length);
        assertEquals(1, LifeRuneXpSpi.class.getDeclaredMethods().length);
        Method method = LifeRuneXpSpi.class.getDeclaredMethods()[0];
        assertEquals("grantLifeRuneXp", method.getName());
        assertEquals(void.class, method.getReturnType());
    }

    @Test
    void noopGrantsNothingAndDoesNotThrow() {
        assertDoesNotThrow(
                () -> LifeRuneXpSpi.NOOP.grantLifeRuneXp(PLAYER, 100L, "forge", "op-1"));
    }

    @Test
    void customProviderReceivesExactArguments() {
        List<String> calls = new ArrayList<>();
        LifeRuneXpSpi provider =
                new LifeRuneXpSpi() {
                    @Override
                    public void grantLifeRuneXp(
                            UUID playerId, long baseXp, String sourceKey, String operationId) {
                        calls.add(playerId + "|" + baseXp + "|" + sourceKey + "|" + operationId);
                    }
                };
        provider.grantLifeRuneXp(PLAYER, 42L, "alchemy", "op-9");
        assertEquals(List.of(PLAYER + "|42|alchemy|op-9"), calls);
    }
}
