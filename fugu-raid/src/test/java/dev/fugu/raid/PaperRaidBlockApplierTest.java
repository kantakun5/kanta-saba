package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.inventory.Inventory;
import org.bukkit.loot.LootTable;
import org.junit.jupiter.api.Test;

/**
 * Direct P2-07 / P2-R2-01 tests for {@link PaperRaidBlockApplier#applyChest} using
 * {@link java.lang.reflect.Proxy} Bukkit stubs (no server, no extra dependency).
 */
final class PaperRaidBlockApplierTest {
    private static final int X = 3;
    private static final int Y = 64;
    private static final int Z = 5;
    private static final long LOOT_SEED = 987L;

    private record Fixture(
            World world,
            RaidChestSpec spec,
            LootTable expectedLootTable,
            List<String> events,
            AtomicReference<Material> setTypeMaterial,
            AtomicReference<Boolean> setTypePhysics,
            AtomicReference<LootTable> lootTable,
            AtomicReference<Long> lootSeed,
            AtomicBoolean updateResult,
            AtomicReference<Boolean> updateApplyPhysics,
            AtomicReference<Boolean> updateTriggerPhysics) {}

    private static Fixture fixture() {
        List<String> events = new ArrayList<>();
        AtomicReference<Material> setTypeMaterial = new AtomicReference<>();
        AtomicReference<Boolean> setTypePhysics = new AtomicReference<>();
        AtomicReference<LootTable> lootTable = new AtomicReference<>();
        AtomicReference<Long> lootSeed = new AtomicReference<>();
        AtomicBoolean updateResult = new AtomicBoolean(true);
        AtomicReference<Boolean> updateApplyPhysics = new AtomicReference<>();
        AtomicReference<Boolean> updateTriggerPhysics = new AtomicReference<>();

        LootTable lootTableProxy = BukkitServerTestSupport.proxy(LootTable.class, (method, args) -> null);
        Inventory inventory =
                BukkitServerTestSupport.proxy(
                        Inventory.class,
                        (method, args) -> {
                            if ("clear".equals(method.getName())) {
                                events.add("clear");
                            }
                            return null;
                        });
        Chest chest =
                BukkitServerTestSupport.proxy(
                        Chest.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getBlockInventory" -> inventory;
                                    case "setLootTable" -> {
                                        events.add("setLootTable");
                                        lootTable.set((LootTable) args[0]);
                                        lootSeed.set(((Number) args[1]).longValue());
                                        yield null;
                                    }
                                    case "update" -> {
                                        events.add("update");
                                        updateApplyPhysics.set((Boolean) args[0]);
                                        updateTriggerPhysics.set((Boolean) args[1]);
                                        yield updateResult.get();
                                    }
                                    default -> null;
                                });
        Block block =
                BukkitServerTestSupport.proxy(
                        Block.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "setType" -> {
                                        events.add("setType");
                                        setTypeMaterial.set((Material) args[0]);
                                        setTypePhysics.set((Boolean) args[1]);
                                        yield null;
                                    }
                                    case "getState" -> chest;
                                    case "getType" -> Material.AIR;
                                    default -> null;
                                });
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (method, args) ->
                                "getBlockAt".equals(method.getName()) ? block : null);
        RaidChestSpec spec =
                new RaidChestSpec(X, Y, Z, LOOT_SEED, new RaidCell(0, 1, 2), 0);
        return new Fixture(
                world,
                spec,
                lootTableProxy,
                events,
                setTypeMaterial,
                setTypePhysics,
                lootTable,
                lootSeed,
                updateResult,
                updateApplyPhysics,
                updateTriggerPhysics);
    }

    private record ApplyBlockFixture(
            World world,
            List<String> events,
            AtomicReference<Material> setTypeMaterial,
            AtomicReference<Boolean> setTypePhysics,
            AtomicInteger getStateCalls,
            AtomicReference<Boolean> getStateSnapshot) {}

    private static ApplyBlockFixture applyBlockFixture(Material existingMaterial) {
        List<String> events = new ArrayList<>();
        AtomicReference<Material> setTypeMaterial = new AtomicReference<>();
        AtomicReference<Boolean> setTypePhysics = new AtomicReference<>();
        AtomicInteger getStateCalls = new AtomicInteger();
        AtomicReference<Boolean> getStateSnapshot = new AtomicReference<>();

        Inventory inventory =
                BukkitServerTestSupport.proxy(
                        Inventory.class,
                        (method, args) -> {
                            if ("clear".equals(method.getName())) {
                                events.add("clear");
                            }
                            return null;
                        });
        Chest chest =
                BukkitServerTestSupport.proxy(
                        Chest.class,
                        (method, args) -> {
                            if ("getBlockInventory".equals(method.getName())) {
                                events.add("getBlockInventory");
                                return inventory;
                            }
                            return null;
                        });
        Block block =
                BukkitServerTestSupport.proxy(
                        Block.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "getType" -> existingMaterial;
                                    case "getState" -> {
                                        events.add("getState");
                                        getStateCalls.incrementAndGet();
                                        getStateSnapshot.set((Boolean) args[0]);
                                        yield chest;
                                    }
                                    case "setType" -> {
                                        events.add("setType");
                                        setTypeMaterial.set((Material) args[0]);
                                        setTypePhysics.set((Boolean) args[1]);
                                        yield null;
                                    }
                                    default -> null;
                                });
        World world =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (method, args) ->
                                "getBlockAt".equals(method.getName()) ? block : null);
        return new ApplyBlockFixture(
                world, events, setTypeMaterial, setTypePhysics, getStateCalls, getStateSnapshot);
    }

    @Test
    void applyBlockClearsAnExistingChestBeforeReplacingItWithAir() {
        ApplyBlockFixture fixture = applyBlockFixture(Material.CHEST);
        PaperRaidBlockApplier applier = new PaperRaidBlockApplier(fixture.world());

        assertTrue(applier.applyBlock(X, Y, Z, Material.AIR));

        assertEquals(
                List.of("getState", "getBlockInventory", "clear", "setType"),
                fixture.events(),
                "live chest contents must be cleared through getState(false) before setType");
        assertEquals(false, fixture.getStateSnapshot().get(), "getState(false) must be used");
        assertEquals(Material.AIR, fixture.setTypeMaterial().get());
        assertEquals(false, fixture.setTypePhysics().get());
        assertEquals(1, fixture.getStateCalls().get());
    }

    @Test
    void applyBlockDoesNotReadStateForNonContainerBlocks() {
        ApplyBlockFixture fixture = applyBlockFixture(Material.STONE_BRICKS);
        PaperRaidBlockApplier applier = new PaperRaidBlockApplier(fixture.world());

        assertTrue(applier.applyBlock(X, Y, Z, Material.AIR));

        assertEquals(
                List.of("setType"),
                fixture.events(),
                "non-container blocks must go straight to setType");
        assertEquals(0, fixture.getStateCalls().get(), "getState must not be called");
        assertNull(fixture.getStateSnapshot().get());
        assertEquals(Material.AIR, fixture.setTypeMaterial().get());
        assertEquals(false, fixture.setTypePhysics().get());
    }

    @Test
    void applyChestClearsThenSeedsLootTableThenUpdatesInOrder() {
        Fixture fixture = fixture();
        Server previous =
                BukkitServerTestSupport.install(
                        BukkitServerTestSupport.server(
                                (method, args) ->
                                        "getLootTable".equals(method.getName())
                                                ? fixture.expectedLootTable()
                                                : null));
        try {
            PaperRaidBlockApplier applier = new PaperRaidBlockApplier(fixture.world());

            assertTrue(applier.applyChest(fixture.spec()));

            assertEquals(
                    List.of("setType", "clear", "setLootTable", "update"),
                    fixture.events(),
                    "applyChest must clear, seed and update in that exact order");
            assertEquals(Material.CHEST, fixture.setTypeMaterial().get());
            assertEquals(false, fixture.setTypePhysics().get());
            assertSame(
                    fixture.expectedLootTable(),
                    fixture.lootTable().get(),
                    "the server-provided SIMPLE_DUNGEON table must be seeded");
            assertEquals(LOOT_SEED, fixture.lootSeed().get());
            assertEquals(true, fixture.updateApplyPhysics().get());
            assertEquals(false, fixture.updateTriggerPhysics().get());
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void applyChestThrowsWhenChestUpdateReturnsFalse() {
        Fixture fixture = fixture();
        Server previous =
                BukkitServerTestSupport.install(
                        BukkitServerTestSupport.server(
                                (method, args) ->
                                        "getLootTable".equals(method.getName())
                                                ? fixture.expectedLootTable()
                                                : null));
        try {
            PaperRaidBlockApplier applier = new PaperRaidBlockApplier(fixture.world());
            fixture.updateResult().set(false);

            IllegalStateException error =
                    assertThrows(
                            IllegalStateException.class, () -> applier.applyChest(fixture.spec()));

            assertTrue(error.getMessage().contains("Failed to update raid chest state"));
            assertEquals(
                    List.of("setType", "clear", "setLootTable", "update"), fixture.events());
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }

    @Test
    void batcherNeverCountsOrCompletesWhenChestUpdateReturnsFalse() {
        Fixture fixture = fixture();
        Server previous =
                BukkitServerTestSupport.install(
                        BukkitServerTestSupport.server(
                                (method, args) ->
                                        "getLootTable".equals(method.getName())
                                                ? fixture.expectedLootTable()
                                                : null));
        try {
            PaperRaidBlockApplier applier = new PaperRaidBlockApplier(fixture.world());
            fixture.updateResult().set(false);

            RaidLayout layout = RaidLayoutGenerator.generate(2, 2, 7L);
            RaidBuildBounds bounds = RaidBuildBounds.forLayout(2, 2, 16, 64, 4);
            RaidBuildPlan plan =
                    new RaidBuildPlan(
                            layout,
                            bounds,
                            bounds,
                            List.of(),
                            List.of(fixture.spec()),
                            1,
                            0L,
                            0L);
            RaidBlockBatcher batcher =
                    new RaidBlockBatcher(plan, applier, Long.MAX_VALUE / 2L, 4096, () -> 0L);

            IllegalStateException error =
                    assertThrows(IllegalStateException.class, batcher::stepTick);

            assertTrue(error.getMessage().contains("Failed to update raid chest state"));
            assertEquals(0, batcher.chestsPlaced(), "failed chest must never be counted");
            assertFalse(batcher.isComplete(), "failed chest must never reach READY");
            assertEquals(0, batcher.ticks(), "the failed tick is not completed");
        } finally {
            BukkitServerTestSupport.restore(previous);
        }
    }
}
