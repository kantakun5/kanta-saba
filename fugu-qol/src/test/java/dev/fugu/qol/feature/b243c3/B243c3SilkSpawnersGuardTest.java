package dev.fugu.qol.feature.b243c3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import dev.fugu.qol.feature.b243c3.B243c3SilkSpawnersGuard.BreakDecision;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;

/** SilkSpawners_v2 guard: equipment rule, egg-change permission, chunk cap, protected area. */
class B243c3SilkSpawnersGuardTest {

    static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == float.class) {
            return 0f;
        }
        return null;
    }

    static World fakeWorld(String name) {
        UUID id = UUID.randomUUID();
        return (World) Proxy.newProxyInstance(
                B243c3SilkSpawnersGuardTest.class.getClassLoader(),
                new Class<?>[] {World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUID" -> id;
                    case "getBlockAt" -> null;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static Location fakeLocation(String worldName) {
        return new Location(fakeWorld(worldName), 4, 64, -2);
    }

    static final class FakePlayerState {
        boolean op;
        GameMode gameMode = GameMode.SURVIVAL;
        final Location location;
        Material mainHand = Material.IRON_PICKAXE;
        Material offHand = Material.AIR;
        final List<String> messages = new ArrayList<>();

        FakePlayerState(Location location) {
            this.location = location;
        }

        Player asPlayer() {
            PlayerInventory inventory = (PlayerInventory) Proxy.newProxyInstance(
                    B243c3SilkSpawnersGuardTest.class.getClassLoader(),
                    new Class<?>[] {PlayerInventory.class},
                    // Paper 26.2 ItemStack construction needs a live RegistryAccess (server),
                    // so the fake inventory hands out empty (null) stacks: silk level reads 0
                    // and the main-hand material reads AIR. Equipment-rule matrices are covered
                    // by the pure decideBlockBreak tests instead.
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getItemInMainHand", "getItemInOffHand" -> null;
                        default -> defaultValue(method.getReturnType());
                    });
            UUID id = UUID.randomUUID();
            return (Player) Proxy.newProxyInstance(
                    B243c3SilkSpawnersGuardTest.class.getClassLoader(),
                    new Class<?>[] {Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "isOp" -> op;
                        case "getGameMode" -> gameMode;
                        case "getInventory" -> inventory;
                        case "getLocation" -> location;
                        case "getWorld" -> location == null ? null : location.getWorld();
                        case "hasPermission" -> false;
                        case "sendMessage" -> {
                            if (args != null && args.length > 0 && args[0] instanceof String text) {
                                messages.add(text);
                            }
                            yield null;
                        }
                        default -> defaultValue(method.getReturnType());
                    });
        }
    }

    static Block fakeSpawnerBlock(Location loc) {
        return (Block) Proxy.newProxyInstance(
                B243c3SilkSpawnersGuardTest.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> Material.SPAWNER;
                    case "getLocation" -> loc;
                    case "getWorld" -> loc.getWorld();
                    case "getX" -> loc.getBlockX();
                    case "getY" -> loc.getBlockY();
                    case "getZ" -> loc.getBlockZ();
                    default -> defaultValue(method.getReturnType());
                });
    }

    static B243c3ProtectionLookup lookupReturning(Verdict verdict) {
        return new B243c3ProtectionLookup(
                new B243c3ProtectionLookup.SpiBackend() {
                    @Override
                    public boolean actionRestricted(UUID playerId, UUID worldId) {
                        return false;
                    }

                    @Override
                    public Verdict blockVerdict(
                            UUID worldId, int x, int y, int z, Block block, UUID actorId, boolean signShopAdmin) {
                        return verdict;
                    }
                },
                () -> null);
    }

    // ---------- pure equipment rule ----------

    @Test
    void approvedDiamondAndNetheriteSilkMainHandAllows() {
        assertEquals(BreakDecision.ALLOW, B243c3SilkSpawnersGuard.decideBlockBreak(true, Material.AIR, 0, 0));
        assertEquals(
                BreakDecision.ALLOW,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, Material.DIAMOND_PICKAXE, 1, 0));
        assertEquals(
                BreakDecision.ALLOW,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, Material.NETHERITE_PICKAXE, 2, 1));
        assertEquals(
                BreakDecision.ALLOW,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, Material.DIAMOND_PICKAXE, 1, 5));
    }

    @Test
    void weakerPickaxeSilkAndOffhandSilkAbuseAreCancelled() {
        // Iron/stone/gold/wood/copper silk pickaxes in the main hand.
        for (Material material : new Material[] {
            Material.IRON_PICKAXE,
            Material.STONE_PICKAXE,
            Material.GOLDEN_PICKAXE,
            Material.WOODEN_PICKAXE,
            Material.COPPER_PICKAXE
        }) {
            assertEquals(
                    BreakDecision.CANCEL_SILK_EQUIPMENT,
                    B243c3SilkSpawnersGuard.decideBlockBreak(false, material, 1, 0),
                    material.name());
        }
        // Diamond main hand without silk, silk hidden in the off hand: still cancelled.
        assertEquals(
                BreakDecision.CANCEL_SILK_EQUIPMENT,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, Material.DIAMOND_PICKAXE, 0, 1));
        // Bare hand / sword main hand with off-hand silk.
        assertEquals(
                BreakDecision.CANCEL_SILK_EQUIPMENT,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, Material.AIR, 0, 1));
        assertEquals(
                BreakDecision.CANCEL_SILK_EQUIPMENT,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, Material.IRON_PICKAXE, 0, 3));
    }

    @Test
    void noSilkAnywherePassesThroughAsNormalDestroy() {
        assertEquals(
                BreakDecision.ALLOW,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, Material.IRON_PICKAXE, 0, 0));
        assertEquals(
                BreakDecision.ALLOW,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, Material.DIAMOND_PICKAXE, 0, 0));
        assertEquals(
                BreakDecision.ALLOW,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, Material.AIR, 0, 0));
        assertEquals(
                BreakDecision.ALLOW,
                B243c3SilkSpawnersGuard.decideBlockBreak(false, null, 0, 0));
    }

    @Test
    void spawnerBreakEventRuleIsStrictMainHandOnly() {
        assertTrue(B243c3SilkSpawnersGuard.decideSpawnerBreakAllowed(true, Material.AIR, 0));
        assertTrue(B243c3SilkSpawnersGuard.decideSpawnerBreakAllowed(false, Material.DIAMOND_PICKAXE, 1));
        assertTrue(B243c3SilkSpawnersGuard.decideSpawnerBreakAllowed(false, Material.NETHERITE_PICKAXE, 1));
        assertFalse(B243c3SilkSpawnersGuard.decideSpawnerBreakAllowed(false, Material.IRON_PICKAXE, 1));
        assertFalse(B243c3SilkSpawnersGuard.decideSpawnerBreakAllowed(false, Material.DIAMOND_PICKAXE, 0));
        assertFalse(B243c3SilkSpawnersGuard.decideSpawnerBreakAllowed(false, Material.AIR, 0));
        assertFalse(B243c3SilkSpawnersGuard.decideSpawnerBreakAllowed(false, null, 0));
    }

    // ---------- pure permission / cap ----------

    @Test
    void spawnEggChangePermissionMatrix() {
        assertFalse(B243c3SilkSpawnersGuard.canChangeSpawnerType(true, true, true), "null player never permitted");
        assertFalse(B243c3SilkSpawnersGuard.canChangeSpawnerType(false, false, false));
        assertTrue(B243c3SilkSpawnersGuard.canChangeSpawnerType(false, true, false));
        assertTrue(B243c3SilkSpawnersGuard.canChangeSpawnerType(false, false, true));
        assertTrue(B243c3SilkSpawnersGuard.canChangeSpawnerType(false, true, true));
    }

    @Test
    void chunkCapBoundaryThreeAllowsFourthFourRefusesFifth() {
        assertEquals(4, B243c3SilkSpawnersGuard.MAX_SPAWNERS_PER_CHUNK);
        assertFalse(B243c3SilkSpawnersGuard.exceedsChunkCap(0));
        assertFalse(B243c3SilkSpawnersGuard.exceedsChunkCap(3), "existing 3 -> placing the 4th is allowed");
        assertTrue(B243c3SilkSpawnersGuard.exceedsChunkCap(4), "existing 4 -> placing the 5th is refused");
        assertTrue(B243c3SilkSpawnersGuard.exceedsChunkCap(9));
    }

    @Test
    void countOtherSpawnersExcludesPlacementTarget() {
        List<int[]> coords = List.of(
                new int[] {1, 64, 1},
                new int[] {2, 64, 2},
                new int[] {3, 64, 3},
                new int[] {4, 64, 4});
        assertEquals(3, B243c3SilkSpawnersGuard.countOtherSpawners(coords, 4, 64, 4));
        assertEquals(4, B243c3SilkSpawnersGuard.countOtherSpawners(coords, 9, 64, 9));
        assertEquals(0, B243c3SilkSpawnersGuard.countOtherSpawners(List.of(), 0, 0, 0));
        assertEquals(0, B243c3SilkSpawnersGuard.countOtherSpawners(null, 0, 0, 0));
        // Boundary wiring: with the target itself in the tile list, 3 others allow, 4 refuse.
        assertFalse(B243c3SilkSpawnersGuard.exceedsChunkCap(
                B243c3SilkSpawnersGuard.countOtherSpawners(coords.subList(0, 3), 9, 9, 9)));
        assertTrue(B243c3SilkSpawnersGuard.exceedsChunkCap(
                B243c3SilkSpawnersGuard.countOtherSpawners(coords, 9, 9, 9)));
    }

    @Test
    void spawnEggMaterialDetection() {
        assertTrue(B243c3SilkSpawnersGuard.isSpawnEgg(Material.ZOMBIE_SPAWN_EGG));
        assertTrue(B243c3SilkSpawnersGuard.isSpawnEgg(Material.WARDEN_SPAWN_EGG));
        assertFalse(B243c3SilkSpawnersGuard.isSpawnEgg(Material.EGG));
        assertFalse(B243c3SilkSpawnersGuard.isSpawnEgg(Material.SPAWNER));
        assertFalse(B243c3SilkSpawnersGuard.isSpawnEgg(null));
    }

    // ---------- live BlockBreak ----------

    @Test
    void blockBreakInProtectedAreaIsCancelledWithMessage() {
        Location loc = fakeLocation("world");
        FakePlayerState state = new FakePlayerState(loc);
        state.mainHand = Material.IRON_PICKAXE;
        B243c3SilkSpawnersGuard guard = new B243c3SilkSpawnersGuard(lookupReturning(Verdict.UNKNOWN));
        BlockBreakEvent event = new BlockBreakEvent(fakeSpawnerBlock(loc), state.asPlayer());
        guard.onBlockBreak(event);
        assertTrue(event.isCancelled(), "UNKNOWN area blocks non-OP spawner mining");
        assertEquals(List.of(B243c3SilkSpawnersGuard.MSG_PROTECTED_AREA), state.messages);
    }

    @Test
    void blockBreakInArenaIsCancelledEvenForOp() {
        Location loc = fakeLocation("fugu_raid");
        FakePlayerState state = new FakePlayerState(loc);
        state.op = true;
        state.mainHand = Material.DIAMOND_PICKAXE;
        B243c3SilkSpawnersGuard guard = new B243c3SilkSpawnersGuard(lookupReturning(Verdict.UNOWNED));
        BlockBreakEvent event = new BlockBreakEvent(fakeSpawnerBlock(loc), state.asPlayer());
        guard.onBlockBreak(event);
        assertTrue(event.isCancelled(), "arena worlds block OP as well");
    }

    @Test
    void plainMiningWithoutSilkIsNotCancelledInUnownedArea() {
        Location loc = fakeLocation("world");
        FakePlayerState state = new FakePlayerState(loc);
        state.mainHand = Material.IRON_PICKAXE;
        B243c3SilkSpawnersGuard guard = new B243c3SilkSpawnersGuard(lookupReturning(Verdict.UNOWNED));
        BlockBreakEvent event = new BlockBreakEvent(fakeSpawnerBlock(loc), state.asPlayer());
        guard.onBlockBreak(event);
        assertFalse(event.isCancelled(), "no-silk mining passes through (destroyable semantics)");
    }

    @Test
    void creativeMiningIsNeverEquipmentCancelled() {
        Location loc = fakeLocation("world");
        FakePlayerState state = new FakePlayerState(loc);
        state.gameMode = GameMode.CREATIVE;
        state.mainHand = Material.IRON_PICKAXE;
        B243c3SilkSpawnersGuard guard = new B243c3SilkSpawnersGuard(lookupReturning(Verdict.UNOWNED));
        BlockBreakEvent event = new BlockBreakEvent(fakeSpawnerBlock(loc), state.asPlayer());
        guard.onBlockBreak(event);
        assertFalse(event.isCancelled());
    }
}
