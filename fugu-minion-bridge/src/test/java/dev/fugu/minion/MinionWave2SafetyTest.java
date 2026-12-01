package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W2-G fugu-minion-bridge fixes (BUG-047, BUG-048). */
final class MinionWave2SafetyTest {
    @Test
    void bug047WriteAheadPreparingJournalAndOutcomeEvaluation(@TempDir Path dir) {
        SellJournal journal = new SellJournal(dir, Logger.getLogger("minion-test"));
        UUID owner = UUID.randomUUID();
        UUID worldId = UUID.randomUUID();
        String op = "minion-sell-" + UUID.randomUUID();
        SellJournal.Pending pending =
                new SellJournal.Pending(
                        op,
                        owner,
                        "2026-12-01",
                        500L,
                        "fugu_coin",
                        List.of(new SellJournal.Sale("minecraft:cobblestone", 64, 500L)));
        List<SellJournal.SlotTake> takes =
                List.of(new SellJournal.SlotTake(worldId, 10, 64, 20, 0, "minecraft:cobblestone", 64, 64));

        assertTrue(journal.writePreparing(pending, takes));
        // PREPARING must NOT appear in REMOVED load() to avoid paying pre-removal crashes.
        assertTrue(journal.load().isEmpty());
        List<SellJournal.Preparing> preps = journal.loadPreparing();
        assertEquals(1, preps.size());
        assertEquals(takes, preps.get(0).takes());

        // Evaluate outcomes.
        assertEquals(
                MinionBatchRules.PreparingOutcome.ALL_REMOVED,
                MinionBatchRules.evaluatePreparing(takes, t -> 0));
        assertEquals(
                MinionBatchRules.PreparingOutcome.NONE_REMOVED,
                MinionBatchRules.evaluatePreparing(takes, t -> 64));
        assertEquals(
                MinionBatchRules.PreparingOutcome.DEFER,
                MinionBatchRules.evaluatePreparing(takes, t -> -1));
        assertEquals(
                MinionBatchRules.PreparingOutcome.AMBIGUOUS,
                MinionBatchRules.evaluatePreparing(takes, t -> 32));

        // Promoting PREPARING to REMOVED makes it payable via load() and clears loadPreparing().
        assertTrue(journal.promoteToRemoved(pending));
        assertTrue(journal.loadPreparing().isEmpty());
        assertEquals(1, journal.load().size());

        // Quarantine moves ambiguous PREPARING file out of *.txt.
        String op2 = "minion-sell-" + UUID.randomUUID();
        SellJournal.Pending p2 = new SellJournal.Pending(op2, owner, "2026-12-01", 100L, "fugu_coin");
        assertTrue(journal.writePreparing(p2, takes));
        journal.quarantine(op2);
        assertTrue(journal.loadPreparing().isEmpty());
        assertTrue(Files.exists(dir.resolve(op2 + ".unresolved")));
    }

    @Test
    void bug048SharedChestRejectedAndDoubleChestHalvesCanonicalized() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        Set<String> shared =
                MinionBatchRules.findSharedChests(
                        List.of(
                                new MinionBatchRules.MinionChestRef(alice, "w|1|64|1"),
                                new MinionBatchRules.MinionChestRef(alice, "w|1|64|1"),
                                new MinionBatchRules.MinionChestRef(alice, "w|2|64|2"),
                                new MinionBatchRules.MinionChestRef(bob, "w|2|64|2"),
                                new MinionBatchRules.MinionChestRef(bob, "w|3|64|3")));
        assertFalse(shared.contains("w|1|64|1"), "Single-owner multiple minions on same chest allowed");
        assertTrue(shared.contains("w|2|64|2"), "Multi-owner shared chest must be rejected");
        assertFalse(shared.contains("w|3|64|3"));

        // Verify left/right halves of DoubleChest produce the exact same canonical key.
        UUID worldId = UUID.randomUUID();
        World world = proxyWorld(worldId);
        Location leftLoc = new Location(world, 10, 64, 20);
        Location rightLoc = new Location(world, 11, 64, 20);
        Container left = proxyContainer(proxyBlock(leftLoc));
        Container right = proxyContainer(proxyBlock(rightLoc));
        DoubleChest dc1 = new DoubleChest(proxyDoubleChestInventory(left, right));
        DoubleChest dc2 = new DoubleChest(proxyDoubleChestInventory(right, left));
        Inventory inv1 = proxyInventory(dc1);
        Inventory inv2 = proxyInventory(dc2);

        String key1 = MinionBatchRules.canonicalChestKey(leftLoc, inv1);
        String key2 = MinionBatchRules.canonicalChestKey(rightLoc, inv2);
        assertEquals(key1, key2, "Both halves of DoubleChest must resolve to the same canonical key");
    }

    private static World proxyWorld(UUID uid) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (p, m, a) -> "getUID".equals(m.getName()) ? uid : null);
    }

    private static Block proxyBlock(Location loc) {
        return (Block)
                Proxy.newProxyInstance(
                        Block.class.getClassLoader(),
                        new Class<?>[] {Block.class},
                        (p, m, a) -> "getLocation".equals(m.getName()) ? loc : null);
    }

    private static Container proxyContainer(Block block) {
        return (Container)
                Proxy.newProxyInstance(
                        Container.class.getClassLoader(),
                        new Class<?>[] {Container.class},
                        (p, m, a) -> "getBlock".equals(m.getName()) ? block : null);
    }

    private static DoubleChestInventory proxyDoubleChestInventory(Container left, Container right) {
        return (DoubleChestInventory)
                Proxy.newProxyInstance(
                        DoubleChestInventory.class.getClassLoader(),
                        new Class<?>[] {DoubleChestInventory.class},
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getLeftSide" -> proxyInventory(left);
                                    case "getRightSide" -> proxyInventory(right);
                                    default -> null;
                                });
    }

    private static Inventory proxyInventory(InventoryHolder holder) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (p, m, a) -> "getHolder".equals(m.getName()) ? holder : null);
    }
}
