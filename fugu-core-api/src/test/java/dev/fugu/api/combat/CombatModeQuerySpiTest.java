package dev.fugu.api.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CombatModeQuerySpiTest {
    private static final UUID PLAYER = UUID.fromString("00000000-0000-4000-8000-000000000001");

    @Test
    void hasNoNestedTypesAndExactlyFourMethods() {
        assertEquals(0, CombatModeQuerySpi.class.getDeclaredClasses().length);
        List<String> methods =
                Arrays.stream(CombatModeQuerySpi.class.getDeclaredMethods())
                        .map(Method::getName)
                        .sorted()
                        .toList();
        assertEquals(
                List.of(
                        "isInCombatMode",
                        "isInRestrictedEncounter",
                        "providerGeneration",
                        "providerId"),
                methods);
    }

    @Test
    void providerContractIsCallable() {
        CombatModeQuerySpi provider =
                new CombatModeQuerySpi() {
                    @Override
                    public String providerId() {
                        return "COMBAT";
                    }

                    @Override
                    public boolean isInCombatMode(UUID playerId) {
                        return PLAYER.equals(playerId);
                    }

                    @Override
                    public boolean isInRestrictedEncounter(UUID playerId) {
                        return false;
                    }

                    @Override
                    public long providerGeneration() {
                        return 3L;
                    }
                };
        assertEquals("COMBAT", provider.providerId());
        assertTrue(provider.isInCombatMode(PLAYER));
        assertFalse(provider.isInRestrictedEncounter(PLAYER));
        assertEquals(3L, provider.providerGeneration());
    }
}
