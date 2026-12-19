package dev.fugu.rpg.jobskill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * B-257 (G5-M22-06 / B222-D123): cast-net counts water only (lava excluded) and is denied
 * fail-closed in raid / protected worlds, while normal water keeps the existing behaviour.
 */
class JobSkillCastNetBoundaryTest {

    // Paper Location only weakly references its world; keep fake worlds strongly reachable.
    private static final List<World> KEEP_ALIVE_WORLDS = new ArrayList<>();

    @Test
    void lavaNeverCountsAsWater() {
        Block base = fakeBase((dx, dy, dz) -> Material.LAVA);
        assertEquals(0, JobSkillCastNet.countWaterBlocks(base), "lava pool must yield no fish");
        assertEquals(0, JobSkillCastNet.countWaterBlocks(null), "null base counts as zero");
    }

    @Test
    void onlyWaterBlocksAreCountedInMixedLiquid() {
        // Every relative block is WATER except the centre column, which is LAVA.
        Block base =
                fakeBase((dx, dy, dz) -> (dx == 0 && dz == 0) ? Material.LAVA : Material.WATER);
        int expected = 11 * 11 * 4 - 1 * 1 * 4;
        assertEquals(expected, JobSkillCastNet.countWaterBlocks(base));
    }

    @Test
    void plainWaterKeepsExistingCount() {
        Block base = fakeBase((dx, dy, dz) -> Material.WATER);
        assertEquals(11 * 11 * 4, JobSkillCastNet.countWaterBlocks(base));
    }

    @Test
    void raidWorldIsBlockedForNormalAndHuntCasts() {
        assertTrue(JobSkillCastNet.isCastNetBlocked(locationIn("fugu_raid"), false));
        assertTrue(JobSkillCastNet.isCastNetBlocked(locationIn("fugu_raid"), true));
        assertTrue(JobSkillCastNet.isCastNetBlocked(locationIn("FUGU_RAID_session_1"), false));
    }

    @Test
    void colosseumIsProtectedForNormalCastButHuntCastKeepsWorking() {
        assertTrue(JobSkillCastNet.isCastNetBlocked(locationIn("fugu_hunt_arena"), false));
        assertFalse(
                JobSkillCastNet.isCastNetBlocked(locationIn("fugu_hunt_arena"), true),
                "hunt casts are designed for the colosseum arena");
    }

    @Test
    void normalWorldIsAllowedAndUnknownIsFailClosed() {
        assertFalse(JobSkillCastNet.isCastNetBlocked(locationIn("world"), false));
        assertFalse(JobSkillCastNet.isCastNetBlocked(locationIn("world_nether"), false));
        assertTrue(JobSkillCastNet.isCastNetBlocked(null, false));
        assertTrue(JobSkillCastNet.isCastNetBlocked(new Location(null, 0, 64, 0), false));
        assertTrue(JobSkillCastNet.isCastNetBlocked(locationIn(""), false));
    }

    @Test
    void throwNetInRaidWorldIsRejectedWithJapaneseMessage() {
        List<String> messages = new ArrayList<>();
        Player caster = fakeCaster("fugu_raid", messages);
        JobSkillCastNet.throwNet(caster, false);
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains("レイド・保護区域では投網を使用できません"));
    }

    @Test
    void throwNetInProtectedColosseumIsRejectedForNormalCast() {
        List<String> messages = new ArrayList<>();
        Player caster = fakeCaster("fugu_hunt_arena", messages);
        JobSkillCastNet.throwNet(caster, false);
        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains("レイド・保護区域では投網を使用できません"));
    }

    @Test
    void throwNetWithNullCasterIsFailClosedAndSilent() {
        JobSkillCastNet.throwNet(null, false);
        JobSkillCastNet.throwNet(null, true);
    }

    // ---------------------------------------------------------------------------------------------
    // Fakes (JDK proxies; only the surface used by the boundary guard)
    // ---------------------------------------------------------------------------------------------

    private interface RelativeType {
        Material typeAt(int dx, int dy, int dz);
    }

    private static Block fakeBase(RelativeType types) {
        return (Block)
                Proxy.newProxyInstance(
                        JobSkillCastNetBoundaryTest.class.getClassLoader(),
                        new Class<?>[] {Block.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getRelative" -> {
                                    // Block#getRelative(int,int,int) is (dx, dy, dz).
                                    return fakeBlock(
                                            types.typeAt((Integer) args[0], (Integer) args[1], (Integer) args[2]));
                                }
                                case "getType" -> {
                                    return types.typeAt(0, 0, 0);
                                }
                                case "toString" -> {
                                    return "FakeBaseBlock";
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                default -> {
                                    return defaultValue(method.getReturnType());
                                }
                            }
                        });
    }

    private static Block fakeBlock(Material type) {
        return (Block)
                Proxy.newProxyInstance(
                        JobSkillCastNetBoundaryTest.class.getClassLoader(),
                        new Class<?>[] {Block.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getType" -> {
                                    return type;
                                }
                                case "toString" -> {
                                    return "FakeBlock(" + type + ")";
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                default -> {
                                    return defaultValue(method.getReturnType());
                                }
                            }
                        });
    }

    private static Location locationIn(String worldName) {
        World world =
                (World)
                        Proxy.newProxyInstance(
                                JobSkillCastNetBoundaryTest.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "getName" -> {
                                            return worldName;
                                        }
                                        case "toString" -> {
                                            return "FakeWorld(" + worldName + ")";
                                        }
                                        case "hashCode" -> {
                                            return worldName.hashCode();
                                        }
                                        case "equals" -> {
                                            return proxy == args[0];
                                        }
                                        default -> {
                                            return defaultValue(method.getReturnType());
                                        }
                                    }
                                });
        KEEP_ALIVE_WORLDS.add(world);
        return new Location(world, 0, 64, 0);
    }

    private static Player fakeCaster(String worldName, List<String> messages) {
        Location location = locationIn(worldName);
        return (Player)
                Proxy.newProxyInstance(
                        JobSkillCastNetBoundaryTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getLocation" -> {
                                    return location;
                                }
                                case "getWorld" -> {
                                    return location.getWorld();
                                }
                                case "sendMessage" -> {
                                    if (args != null && args.length == 1 && args[0] instanceof String text) {
                                        messages.add(text);
                                    }
                                    return null;
                                }
                                case "toString" -> {
                                    return "FakeCaster";
                                }
                                case "hashCode" -> {
                                    return System.identityHashCode(proxy);
                                }
                                case "equals" -> {
                                    return proxy == args[0];
                                }
                                default -> {
                                    return defaultValue(method.getReturnType());
                                }
                            }
                        });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        return null;
    }
}
