package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.GameMode;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class RainbowMobLootTest {
    @Test
    void baseTicketAlwaysGranted() {
        assertEquals(1, RainbowMobLoot.ticketCount(0, () -> 0.0));
    }

    @Test
    void lootingRollsCanAddExtras() {
        AtomicInteger seq = new AtomicInteger();
        assertEquals(
                2,
                RainbowMobLoot.ticketCount(
                        3,
                        () -> {
                            int n = seq.getAndIncrement();
                            return n == 0 ? 0.1 : n == 1 ? 0.6 : 0.9;
                        }));
    }

    @Test
    void ticketCountCapsExtraTicketsAndBoundsLoopIterations() {
        AtomicInteger alwaysWinCalls = new AtomicInteger();
        int capped =
                RainbowMobLoot.ticketCount(
                        4_194_304,
                        15,
                        () -> {
                            alwaysWinCalls.incrementAndGet();
                            return 0.0;
                        });
        assertEquals(16, capped);
        assertEquals(15, alwaysWinCalls.get());

        AtomicInteger alwaysLoseCalls = new AtomicInteger();
        int baseOnly =
                RainbowMobLoot.ticketCount(
                        Integer.MAX_VALUE,
                        15,
                        () -> {
                            alwaysLoseCalls.incrementAndGet();
                            return 0.99;
                        });
        assertEquals(1, baseOnly);
        assertEquals(RainbowMobLoot.MAX_ROLL_ATTEMPTS, alwaysLoseCalls.get());

        AtomicInteger zeroCapCalls = new AtomicInteger();
        assertEquals(
                1,
                RainbowMobLoot.ticketCount(
                        100,
                        0,
                        () -> {
                            zeroCapCalls.incrementAndGet();
                            return 0.0;
                        }));
        assertEquals(0, zeroCapCalls.get());
    }

    @Test
    void defaultOverloadUsesFifteenExtraTicketCap() {
        assertEquals(16, RainbowMobLoot.ticketCount(1000, () -> 0.0));
    }

    @Test
    void creativeAndSpectatorKillersAreExcluded() {
        assertTrue(RainbowMobListener.isDropEligibleGameMode(GameMode.SURVIVAL));
        assertTrue(RainbowMobListener.isDropEligibleGameMode(GameMode.ADVENTURE));
        assertFalse(RainbowMobListener.isDropEligibleGameMode(GameMode.CREATIVE));
        assertFalse(RainbowMobListener.isDropEligibleGameMode(GameMode.SPECTATOR));
        assertFalse(RainbowMobListener.isDropEligibleGameMode(null));
    }

    @Test
    void configDefaultsIncludeRainbowMaxExtraTickets() throws Exception {
        try (InputStream in =
                RainbowMobLootTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(15, yaml.getInt("rainbow-max-extra-tickets"));
        }
    }
}
