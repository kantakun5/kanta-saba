package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.SoulMath;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W3-A fugu-combat fixes (BUG-032, BUG-035, BUG-084, BUG-085). */
final class CombatWave3SafetyTest {
    private static final class StubStack extends ItemStack {
        final String tag;
        private int amt;

        StubStack(String tag, int amt) {
            this.tag = tag;
            this.amt = amt;
        }

        @Override
        public int getAmount() {
            return amt;
        }

        @Override
        public void setAmount(int amount) {
            this.amt = amount;
        }

        @Override
        public ItemStack clone() {
            return new StubStack(tag, amt);
        }
    }

    /** Minimal player stub: PDC, saveData counter, inventory that accepts (or rejects) items. */
    private static final class PlayerStub {
        final UUID id = UUID.randomUUID();
        final Map<String, Object> pdc = new LinkedHashMap<>();
        final List<ItemStack> received = new ArrayList<>();
        final List<String> messages = new ArrayList<>();
        final AtomicInteger saveDataCalls = new AtomicInteger();
        final AtomicInteger worldLookups = new AtomicInteger();
        boolean inventoryFull;
        boolean saveDataFails;
        Player player;

        PlayerStub() {
            PersistentDataContainer container =
                    (PersistentDataContainer)
                            Proxy.newProxyInstance(
                                    PersistentDataContainer.class.getClassLoader(),
                                    new Class<?>[] {PersistentDataContainer.class},
                                    (p, m, a) ->
                                            switch (m.getName()) {
                                                case "set" -> {
                                                    pdc.put(((NamespacedKey) a[0]).toString(), a[2]);
                                                    yield null;
                                                }
                                                case "get" -> pdc.get(((NamespacedKey) a[0]).toString());
                                                case "has" -> pdc.containsKey(((NamespacedKey) a[0]).toString());
                                                case "remove" -> {
                                                    pdc.remove(((NamespacedKey) a[0]).toString());
                                                    yield null;
                                                }
                                                default -> defaultValue(m.getReturnType());
                                            });
            PlayerInventory inv =
                    (PlayerInventory)
                            Proxy.newProxyInstance(
                                    PlayerInventory.class.getClassLoader(),
                                    new Class<?>[] {PlayerInventory.class},
                                    (p, m, a) ->
                                            switch (m.getName()) {
                                                case "addItem" -> {
                                                    ItemStack[] items = (ItemStack[]) a[0];
                                                    if (inventoryFull) {
                                                        Map<Integer, ItemStack> leftover = new HashMap<>();
                                                        for (int i = 0; i < items.length; i++) {
                                                            leftover.put(i, items[i]);
                                                        }
                                                        yield leftover;
                                                    }
                                                    for (ItemStack it : items) {
                                                        received.add(it);
                                                    }
                                                    yield new HashMap<Integer, ItemStack>();
                                                }
                                                case "removeItem" -> {
                                                    for (ItemStack it : (ItemStack[]) a[0]) {
                                                        for (int i = 0; i < received.size(); i++) {
                                                            if (received.get(i) == it) {
                                                                received.remove(i);
                                                                i--;
                                                            }
                                                        }
                                                    }
                                                    yield null;
                                                }
                                                default -> defaultValue(m.getReturnType());
                                            });
            World world =
                    (World)
                            Proxy.newProxyInstance(
                                    World.class.getClassLoader(),
                                    new Class<?>[] {World.class},
                                    (p, m, a) -> {
                                        if ("dropItemNaturally".equals(m.getName())) {
                                            worldLookups.incrementAndGet();
                                        }
                                        return defaultValue(m.getReturnType());
                                    });
            player =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (p, m, a) ->
                                            switch (m.getName()) {
                                                case "getUniqueId" -> id;
                                                case "isOnline" -> true;
                                                case "getInventory" -> inv;
                                                case "getPersistentDataContainer" -> container;
                                                case "saveData" -> {
                                                    saveDataCalls.incrementAndGet();
                                                    if (saveDataFails) {
                                                        throw new IllegalStateException("disk full");
                                                    }
                                                    yield null;
                                                }
                                                case "getWorld" -> {
                                                    worldLookups.incrementAndGet();
                                                    yield world;
                                                }
                                                case "getLocation" -> new Location(world, 0, 64, 0);
                                                case "sendMessage" -> {
                                                    messages.add(String.valueOf(a[0]));
                                                    yield null;
                                                }
                                                default -> defaultValue(m.getReturnType());
                                            });
        }

        int recordedTokens() {
            return PendingSkillBox.PlayerDeliveryMarks.parse(
                            (String)
                                    pdc.get(
                                            PendingSkillBox.PlayerDeliveryMarks.KEY.toString()))
                    .size();
        }
    }

    private static PendingSkillBox box(Path dir, Logger log) {
        return new PendingSkillBox(
                dir.toFile(),
                log,
                s -> ((StubStack) s).tag,
                raw -> new StubStack(raw, 1));
    }

    private static String firstRow(Path dir) {
        YamlConfiguration yaml =
                YamlConfiguration.loadConfiguration(
                        dir.resolve("pending-skill-rewards.yml").toFile());
        for (String key : yaml.getKeys(false)) {
            List<?> rows = yaml.getList(key + ".items");
            if (rows != null && !rows.isEmpty()) {
                return (String) rows.get(0);
            }
        }
        throw new AssertionError("no pending item row found");
    }

    private static String tokenOf(String row) {
        int separator = row.indexOf('@', "@2@".length());
        return row.substring("@2@".length(), separator);
    }

    @Test
    void bug032PendingSkillBoxPersistsIdempotentlyAndDeliversOnce(@TempDir Path dir) {
        Logger log = Logger.getLogger("combat-wave3-test");
        PlayerStub stub = new PlayerStub();
        PendingSkillBox box = box(dir, log);

        assertTrue(
                box.enqueueOnce(
                        "combat:crazy:m1:" + stub.id + ":skill", stub.id, new StubStack("skill_a", 1)));
        // Duplicate idempotency key does not enqueue a second copy.
        assertTrue(
                box.enqueueOnce(
                        "combat:crazy:m1:" + stub.id + ":skill", stub.id, new StubStack("skill_a", 1)));
        assertEquals(1, box.size(stub.id));

        // Reload from disk simulates restart.
        PendingSkillBox reloaded = box(dir, log);
        assertEquals(1, reloaded.size(stub.id));

        assertEquals(1, reloaded.deliver(stub.player));
        assertEquals(1, stub.received.size());
        assertEquals(0, reloaded.size(stub.id));
        assertEquals(1, stub.saveDataCalls.get(), "saveData must confirm before the row is removed");
        assertEquals(1, stub.recordedTokens());
        // Second deliver is a no-op.
        assertEquals(0, reloaded.deliver(stub.player));
        assertEquals(1, stub.received.size());
    }

    @Test
    void bug032CrashBeforeAddKeepsRowAndNeverLosesReward(@TempDir Path dir) {
        Logger log = Logger.getLogger("combat-wave3-test");
        PlayerStub stub = new PlayerStub();
        PendingSkillBox box = box(dir, log);
        assertTrue(box.enqueueOnce("combat:crash-before-add", stub.id, new StubStack("skill_b", 1)));

        // Inventory cannot accept the stack: the row must survive untouched and no PDC mark may
        // claim the item was delivered.
        stub.inventoryFull = true;
        assertEquals(0, box.deliver(stub.player));
        assertEquals(0, stub.received.size());
        assertEquals(0, stub.saveDataCalls.get());
        assertEquals(0, stub.recordedTokens());
        assertEquals(1, box(dir, log).size(stub.id));

        // Storage/space recovers: a later login delivers exactly one copy and clears the row.
        stub.inventoryFull = false;
        assertEquals(1, box(dir, log).deliver(stub.player));
        assertEquals(1, stub.received.size());
        assertEquals(0, box(dir, log).size(stub.id));
    }

    @Test
    void bug032CrashAfterAddBeforeRowRemovalSkipsDuplicateAddAndCleansRow(@TempDir Path dir) {
        Logger log = Logger.getLogger("combat-wave3-test");
        PlayerStub stub = new PlayerStub();
        PendingSkillBox box = box(dir, log);
        assertTrue(box.enqueueOnce("combat:crash-after-add", stub.id, new StubStack("skill_c", 1)));

        // Simulate the crash after Player.saveData() and before the YAML row removal: the token is
        // durable in the PDC while the box still lists the item.
        String token = tokenOf(firstRow(dir));
        new PendingSkillBox.PlayerDeliveryMarks().remember(stub.player, token);
        assertEquals(1, box.size(stub.id));

        assertEquals(0, box.deliver(stub.player), "already delivered item must not be re-added");
        assertEquals(0, stub.received.size());
        assertEquals(0, box(dir, log).size(stub.id), "stale row must be cleaned up");
    }

    @Test
    void bug032SaveDataFailureRollsBackAddAndKeepsRow(@TempDir Path dir) {
        Logger log = Logger.getLogger("combat-wave3-test");
        PlayerStub stub = new PlayerStub();
        PendingSkillBox box = box(dir, log);
        assertTrue(box.enqueueOnce("combat:save-data-fail", stub.id, new StubStack("skill_d", 1)));

        stub.saveDataFails = true;
        assertEquals(0, box.deliver(stub.player));
        assertEquals(0, stub.recordedTokens(), "unconfirmed mark must be rolled back");
        assertEquals(1, box(dir, log).size(stub.id), "reward must stay in the box");
    }

    @Test
    void bug032FallbackSaveFailureReturnsFalseWithoutGroundDrop(@TempDir Path dir) throws Exception {
        Logger log = Logger.getLogger("combat-wave3-test");
        // A regular file where the data folder should be makes the pending box unable to save.
        Path blocked = dir.resolve("blocked");
        Files.writeString(blocked, "x");
        PendingSkillBox failing = box(blocked, log);
        MailboxRewards rewards = new MailboxRewards(log, null, failing);
        PlayerStub stub = new PlayerStub();

        boolean stored =
                rewards.fallback(
                        stub.id, new StubStack("skill_e", 1), "combat:fallback-fail", stub.player);
        assertFalse(stored, "an unsaved reward must not be reported as confirmed");
        assertEquals(0, stub.worldLookups.get(), "the reward must not be dropped at the player's feet");
        assertTrue(
                stub.messages.stream().noneMatch(m -> m.contains("一時保管")),
                "no storage-success message may be shown when the save failed");
    }

    @Test
    void bug035RainTickCadenceNeverSkipsOnElapsedInterval() {
        assertTrue(SkillService.shouldTickRain(null, 1_000L, 1_000L));
        assertFalse(SkillService.shouldTickRain(1_000L, 1_250L, 1_000L));
        assertFalse(SkillService.shouldTickRain(1_000L, 1_999L, 1_000L));
        assertTrue(SkillService.shouldTickRain(1_000L, 2_000L, 1_000L));
        // Even if server lag shifts tick by +350ms, elapsed >= interval still fires.
        assertTrue(SkillService.shouldTickRain(1_000L, 2_350L, 1_000L));
    }

    @Test
    void bug084SoulMathGainSaturatesWithoutIntOverflow() {
        assertEquals(Integer.MAX_VALUE, SoulMath.gain(Integer.MAX_VALUE - 5, 100, Integer.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE, SoulMath.gain(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertEquals(100, SoulMath.gain(Integer.MAX_VALUE - 5, 100, 100));
    }

    @Test
    void bug085CombatPlayerCountersSaturateWithoutOverflow() {
        CombatPlayer cp = new CombatPlayer(UUID.randomUUID());
        cp.proofs(Integer.MAX_VALUE - 2);
        cp.addProofs(50);
        assertEquals(Integer.MAX_VALUE, cp.proofs());

        cp.passivePoints(Integer.MAX_VALUE - 1);
        cp.addPassivePoints(10);
        assertEquals(Integer.MAX_VALUE, cp.passivePoints());

        cp.pity(Integer.MAX_VALUE);
        assertEquals(Integer.MAX_VALUE, cp.incrementPity());
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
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
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
