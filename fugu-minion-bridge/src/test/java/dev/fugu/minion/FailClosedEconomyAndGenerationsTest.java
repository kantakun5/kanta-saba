package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FailClosedEconomyAndGenerationsTest {

    @TempDir Path tempDir;

    private static OfflinePlayer fakePlayer(String name, UUID id) {
        return (OfflinePlayer)
                Proxy.newProxyInstance(
                        FailClosedEconomyAndGenerationsTest.class.getClassLoader(),
                        new Class<?>[] {OfflinePlayer.class},
                        (proxy, method, args) -> {
                            return switch (method.getName()) {
                                case "getName" -> name;
                                case "getUniqueId" -> id;
                                case "isOnline" -> false;
                                case "hasPlayedBefore" -> false;
                                case "isOp" -> false;
                                case "isBanned" -> false;
                                default -> {
                                    Class<?> rt = method.getReturnType();
                                    if (rt == boolean.class) {
                                        yield false;
                                    }
                                    if (rt.isPrimitive()) {
                                        yield 0;
                                    }
                                    yield null;
                                }
                            };
                        });
    }

    @Test
    void getBalanceAlwaysMinusOneAndAudited() {
        FailClosedEconomy economy = new FailClosedEconomy(Logger.getLogger("test"));
        OfflinePlayer player = fakePlayer("Taro", UUID.fromString("32000000-0000-0000-0000-000000000001"));
        assertEquals(-1.0, economy.getBalance(player));
        economy.giveBalance(player, 500.0);
        economy.takeBalance(player, 500.0);
        assertEquals(-1.0, economy.getBalance(player));
        List<FailClosedEconomy.AuditEntry> audit = economy.auditSnapshot();
        assertEquals(4, audit.size());
        assertEquals(1L, audit.get(0).seq());
        assertEquals("getBalance", audit.get(0).kind());
        assertEquals(-1.0, audit.get(0).returnedValue());
        assertEquals("giveBalance", audit.get(1).kind());
        assertEquals(500.0, audit.get(1).requestedAmount());
        assertEquals(4L, economy.auditCount());
    }

    @Test
    void generationsPersistAndAreMonotonic() throws Exception {
        Path file = tempDir.resolve("placement-generations.jsonl");
        PlacementGenerations generations = new PlacementGenerations(file, "gen-1");
        generations.load();
        assertEquals(0L, generations.current("world,1,2,3"));
        assertEquals(1L, generations.bump("world,1,2,3"));
        assertEquals(2L, generations.bump("world,1,2,3"));
        assertEquals(1L, generations.bump("world,9,9,9"));

        PlacementGenerations reloaded = new PlacementGenerations(file, "gen-1");
        reloaded.load();
        assertTrue(reloaded.ok());
        assertEquals(2L, reloaded.current("world,1,2,3"));
        assertEquals(3L, reloaded.bump("world,1,2,3"));
    }

    @Test
    void corruptGenerationLedgerFailsClosed() throws Exception {
        Path file = tempDir.resolve("placement-generations.jsonl");
        PlacementGenerations generations = new PlacementGenerations(file, "gen-1");
        generations.load();
        generations.bump("world,1,2,3");
        String content = Files.readString(file, StandardCharsets.UTF_8);
        Files.writeString(file, content.replace("\"gen\":1", "\"gen\":7"), StandardCharsets.UTF_8);
        PlacementGenerations corrupted = new PlacementGenerations(file, "gen-1");
        corrupted.load();
        assertFalse(corrupted.ok());
        assertEquals(-1L, corrupted.bump("world,1,2,3"));
    }
}
