package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-248 Wave 1: five-route drop pity resolvers against the real ledger (deliveries stubbed out). */
class B248Wave1PityRoutesTest {

    private static Logger log() {
        return Logger.getLogger("b248-wave1-pity-test");
    }

    private GachaLedgerDb openLedger(Path dir) {
        GachaLedgerDb db = new GachaLedgerDb(dir, log());
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
        return db;
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.util.function.Function<String, Object> handler) {
        return (T) Proxy.newProxyInstance(
                B248Wave1PityRoutesTest.class.getClassLoader(),
                new Class<?>[] {type},
                (p, method, args) -> {
                    Object value = handler.apply(method.getName());
                    if (value != null) {
                        return value;
                    }
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) return false;
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    if (rt == double.class) return 0.0d;
                    if (rt == float.class) return 0.0f;
                    return null;
                });
    }

    private static Player fakePlayer(UUID id) {
        World world = proxy(World.class,
                name -> "getEnvironment".equals(name) ? World.Environment.NORMAL : null);
        org.bukkit.inventory.PlayerInventory inv = proxy(
                org.bukkit.inventory.PlayerInventory.class,
                name -> null); // empty hands -> luck 0 through the real odds code
        return proxy(Player.class, name -> switch (name) {
            case "getUniqueId" -> id;
            case "getName" -> "tester";
            case "isOnline" -> true;
            case "getGameMode" -> GameMode.SURVIVAL;
            case "getWorld" -> world;
            case "getInventory" -> inv;
            default -> null;
        });
    }

    @Test
    void crazyMobPityFiresOnTenthKillAndDeduplicates(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            GachaDropPityService service =
                    new GachaDropPityService(null, db, null, GachaDropPityPolicy.defaults());
            UUID playerId = UUID.randomUUID();
            Player player = fakePlayer(playerId);
            CrazyMobAttemptResult tenth = null;
            for (int i = 0; i < 10; i++) {
                // ticketChance 0.0: every kill is a certain miss through the real resolver.
                tenth = service.resolve(player, UUID.randomUUID(), 0.0);
                if (i < 9) {
                    assertEquals(CrazyMobAttemptResult.Outcome.MISS, tenth.outcome(), "kill " + (i + 1));
                }
            }
            assertEquals(CrazyMobAttemptResult.Outcome.PITY_HIT, tenth.outcome());
            assertTrue(tenth.pityTriggered());
            assertEquals(0, db.getMissStreak(playerId, GachaDropPitySource.CRAZY_MOB));

            // Same mob uuid twice: second call is a duplicate, streak untouched.
            UUID mob = UUID.randomUUID();
            var first = service.resolve(player, mob, 0.0);
            assertEquals(CrazyMobAttemptResult.Outcome.MISS, first.outcome());
            var dup = service.resolve(player, mob, 0.0);
            assertEquals(CrazyMobAttemptResult.Outcome.DUPLICATE_IGNORED, dup.outcome());
            assertEquals(1, db.getMissStreak(playerId, GachaDropPitySource.CRAZY_MOB));
            assertEquals("crazy:" + mob, dup.dedupKey());
        } finally {
            db.close();
        }
    }

    @Test
    void crazyRarityWeightsAndUnavailableWhenLedgerClosed(@TempDir Path dir) {
        assertEquals("DIRT", GachaDropPityService.rollCrazyRarity(0));
        assertEquals("DIRT", GachaDropPityService.rollCrazyRarity(44));
        assertEquals("POTETO", GachaDropPityService.rollCrazyRarity(45));
        assertEquals("COMMON", GachaDropPityService.rollCrazyRarity(75));
        assertEquals("UNCOMMON", GachaDropPityService.rollCrazyRarity(90));
        assertEquals("RARE", GachaDropPityService.rollCrazyRarity(98));
        assertEquals("RARE", GachaDropPityService.rollCrazyRarity(99));

        GachaLedgerDb db = openLedger(dir);
        try {
            GachaDropPityService service =
                    new GachaDropPityService(null, db, null, GachaDropPityPolicy.defaults());
            Player player = fakePlayer(UUID.randomUUID());
            db.close();
            var result = service.resolve(player, UUID.randomUUID(), 0.5);
            assertEquals(CrazyMobAttemptResult.Outcome.UNAVAILABLE, result.outcome());
        } finally {
            db.close();
        }
    }

    @Test
    void fishingClosedWaterThresholdIsFiftyAndRodDeduplicates(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            GachaDropPityService service =
                    new GachaDropPityService(null, db, null, GachaDropPityPolicy.defaults());
            UUID playerId = UUID.randomUUID();
            Player player = fakePlayer(playerId);
            // Fake player has no LotS: effectiveLuck == 0 even in open water here, but the rod
            // dedup + streak mechanics are exercised identically. Threshold snapshot is policy-side.
            assertEquals(50, GachaDropPityPolicy.fishingThreshold(0));
            assertEquals(12, GachaDropPityPolicy.fishingThreshold(2048));
            UUID caught = UUID.randomUUID();
            service.rollRod(player, false, caught); // closed water
            int afterFirst = db.getMissStreak(playerId, GachaDropPitySource.FISHING);
            service.rollRod(player, false, caught); // duplicate: no second count
            assertEquals(afterFirst, db.getMissStreak(playerId, GachaDropPitySource.FISHING));
            service.rollRod(player, false, UUID.randomUUID());
            int streak = db.getMissStreak(playerId, GachaDropPitySource.FISHING);
            assertTrue(streak <= 2, "streak=" + streak);
        } finally {
            db.close();
        }
    }

    @Test
    void silkResolverRequiresAuthoritativeAttemptId(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            GachaDropPityService service =
                    new GachaDropPityService(null, db, null, GachaDropPityPolicy.defaults());
            Player player = fakePlayer(UUID.randomUUID());
            assertFalse(service.resolve(player, null, null)); // legacy no-id shim refused
            UUID attempt = UUID.randomUUID();
            assertTrue(service.resolve(player, null, attempt));
            // Duplicate notification with same attemptId is handled once (still returns true,
            // streak not double-counted).
            int before = db.getMissStreak(player.getUniqueId(), GachaDropPitySource.SILK);
            assertTrue(service.resolve(player, null, attempt));
            assertEquals(before, db.getMissStreak(player.getUniqueId(), GachaDropPitySource.SILK));
        } finally {
            db.close();
        }
    }

    @Test
    void slotPityExcludesSlotLuckAndIneligibleSpins(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            GachaDropPityService service =
                    new GachaDropPityService(null, db, null, GachaDropPityPolicy.defaults());
            UUID playerId = UUID.randomUUID();
            // SlotLuck: no progress, natural bonuses unchanged.
            var luckEval = service.evaluateSlot(playerId, "spin-luck", false, true, java.util.List.of(), 10000L);
            assertFalse(luckEval.pityTriggered());
            assertEquals(0, db.getMissStreak(playerId, GachaDropPitySource.SLOT));
            // Below-min stake: ineligible, no progress.
            var ineligible = service.evaluateSlot(playerId, "spin-small", false, false, java.util.List.of(), 100L);
            assertFalse(ineligible.pityTriggered());
            assertEquals(0, db.getMissStreak(playerId, GachaDropPitySource.SLOT));

            // 35 eligible misses -> pity on the 35th.
            GachaLedgerDb.DropPityEvaluation last = null;
            for (int i = 0; i < 35; i++) {
                last = service.evaluateSlot(
                        playerId, "spin-" + i, true, false, java.util.List.of(), 10000L);
                if (i < 34) {
                    assertFalse(last.pityTriggered(), "spin " + (i + 1));
                }
            }
            assertTrue(last.pityTriggered());
            assertEquals(1, last.grantedRarities().size());
            assertEquals(0, db.getMissStreak(playerId, GachaDropPitySource.SLOT));

            // Duplicate spinId never re-evaluates.
            var dup = service.evaluateSlot(playerId, "spin-34", true, false, java.util.List.of(), 10000L);
            assertTrue(dup.duplicate());
            assertFalse(dup.pityTriggered());
        } finally {
            db.close();
        }
    }

    @Test
    void chestPityUnavailableWhenPolicyOff(@TempDir Path dir) {
        GachaLedgerDb db = openLedger(dir);
        try {
            GachaDropPityService service =
                    new GachaDropPityService(null, db, null, GachaDropPityPolicy.defaults());
            Player player = fakePlayer(UUID.randomUUID());
            var eval = service.evaluateChest(player, "chest:x", false, java.util.List.of());
            assertEquals("UNAVAILABLE_OFF", eval.outcomeCategory());
            assertFalse(eval.pityTriggered());
            assertEquals(0, db.getMissStreak(player.getUniqueId(), GachaDropPitySource.CHEST));
        } finally {
            db.close();
        }
    }
}
