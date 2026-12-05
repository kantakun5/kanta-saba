package dev.fugu.rpg;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.rpg.jobskill.EncounterGate;
import dev.fugu.rpg.jobskill.JobSkillBindStore;
import dev.fugu.rpg.jobskill.JobSkillCooldownStore;
import dev.fugu.rpg.jobskill.JobSkillService;
import dev.fugu.rpg.jobskill.JobSkillType;
import dev.fugu.rpg.jobskill.JobsMembership;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class AttackDelegationTest {
    @TempDir Path tmp;

    @Test
    void attackEffectListenerSkipsWhenDelegated() {
        LifetimeXpStore xpStore =
                new LifetimeXpStore(tmp.resolve("xp.yml"), Logger.getGlobal());
        UUID attackerId = UUID.randomUUID();
        xpStore.add(attackerId, 5_000L);
        SkillPointService sp = new SkillPointService(xpStore);
        AttackTreeService tree =
                new AttackTreeService(tmp.resolve("atk.yml"), Logger.getGlobal());
        assertTrue(tree.tryUnlock(attackerId, "ATK01", sp).startsWith("OK"));

        AtomicBoolean delegated = new AtomicBoolean(true);
        AttackEffectListener listener = new AttackEffectListener(tree, delegated::get);

        // When delegated, onDamage returns immediately before touching event, and multiplier is 1.0.
        listener.onDamage(null);
        assertEquals(
                1.0d,
                listener.effectiveMultiplier(attackerId, false, false, false, false),
                1e-9);

        // When not delegated, onDamage proceeds to inspect event and multiplier reflects ATK01.
        delegated.set(false);
        assertThrows(NullPointerException.class, () -> listener.onDamage(null));
        assertEquals(
                1.35d,
                listener.effectiveMultiplier(attackerId, false, false, false, false),
                1e-9);
    }

    @Test
    void jobSkillServiceBlocksCombatModeAndKeepsLifeBehaviorWhenDelegated() {
        UUID playerId = UUID.randomUUID();
        Player caster = proxyPlayer(playerId);

        EncounterGate gate = new EncounterGate();
        gate.add(playerId);
        JobSkillCooldownStore cd =
                new JobSkillCooldownStore(tmp.toFile(), Logger.getGlobal());
        JobSkillBindStore binds =
                new JobSkillBindStore(tmp.toFile(), Logger.getGlobal());
        List<Boolean> appliedHuntFlags = new ArrayList<>();
        JobSkillService service =
                new JobSkillService(
                        gate,
                        new JobsMembership(),
                        cd,
                        (p, target, skill, hunt) -> appliedHuntFlags.add(hunt),
                        binds);

        AtomicBoolean inCombatMode = new AtomicBoolean(true);
        AtomicBoolean delegated = new AtomicBoolean(true);
        service.setCombatModeChecker(p -> inCombatMode.get());
        service.setCombatDelegated(delegated::get);

        JobSkillService.UseResult blocked = service.use(caster, null);
        assertFalse(blocked.ok());
        assertTrue(blocked.message().contains("戦闘モード中は生活職スキルを使えません"));
        assertTrue(appliedHuntFlags.isEmpty());

        inCombatMode.set(false);
        assertFalse(service.huntActive(caster));
        JobSkillService.UseResult lifeUse = service.use(caster, null);
        assertTrue(lifeUse.ok());
        assertFalse(lifeUse.message().contains("ハント"));
        assertEquals(List.of(false), appliedHuntFlags);
        assertTrue(cd.remainingMs(playerId, JobSkillType.GENERIC, false) > 0L);
        assertEquals(0L, cd.remainingMs(playerId, JobSkillType.GENERIC, true));

        // Default/non-delegated behavior still switches to hunt when in encounter.
        delegated.set(false);
        assertTrue(service.huntActive(caster));
        JobSkillService.UseResult huntUse = service.use(caster, null);
        assertTrue(huntUse.ok());
        assertTrue(huntUse.message().contains("ハント"));
        assertEquals(List.of(false, true), appliedHuntFlags);
    }

    @Test
    void attackReachListenerClearsModifiersOnJoinAndQuitWhenDelegated() {
        AttackTreeService tree =
                new AttackTreeService(tmp.resolve("atk-reach.yml"), Logger.getGlobal());
        Map<NamespacedKey, AttributeModifier> modifiers = new LinkedHashMap<>();
        AttributeInstance reachAttr = proxyAttributeInstance(modifiers);
        AttackReachService reach = new AttackReachService(tree, p -> reachAttr);
        NamespacedKey baseKey = new NamespacedKey("fugurpg", "atk_reach_base");
        NamespacedKey swordKey = new NamespacedKey("fugurpg", "atk_reach_sword");
        modifiers.put(
                baseKey,
                new AttributeModifier(
                        baseKey,
                        0.5d,
                        AttributeModifier.Operation.ADD_NUMBER,
                        EquipmentSlotGroup.ANY));
        modifiers.put(
                swordKey,
                new AttributeModifier(
                        swordKey,
                        0.25d,
                        AttributeModifier.Operation.ADD_NUMBER,
                        EquipmentSlotGroup.ANY));

        Player player = proxyPlayer(UUID.randomUUID(), new AtomicInteger(), new ArrayList<>());

        AttackReachListener listener = new AttackReachListener(null, reach, () -> true);
        listener.onJoin(new PlayerJoinEvent(player, (Component) null));
        assertTrue(modifiers.isEmpty());

        modifiers.put(
                baseKey,
                new AttributeModifier(
                        baseKey,
                        0.5d,
                        AttributeModifier.Operation.ADD_NUMBER,
                        EquipmentSlotGroup.ANY));
        listener.onQuit(
                new PlayerQuitEvent(
                        player, (Component) null, PlayerQuitEvent.QuitReason.DISCONNECTED));
        assertTrue(modifiers.isEmpty());
    }

    @Test
    void runesGuiRedirectsAndBlocksUnlockWhenDelegated() {
        LifetimeXpStore xpStore =
                new LifetimeXpStore(tmp.resolve("runes-xp.yml"), Logger.getGlobal());
        UUID playerId = UUID.randomUUID();
        xpStore.add(playerId, 5_000L);
        SkillPointService sp = new SkillPointService(xpStore);
        AttackTreeService tree =
                new AttackTreeService(tmp.resolve("runes-atk.yml"), Logger.getGlobal());
        AttackReachService reach = new AttackReachService(tree, p -> null);

        RunesGui legacyGui = new RunesGui(null, xpStore, sp, tree, reach, null);
        assertFalse(legacyGui.isDelegated());

        AtomicBoolean delegated = new AtomicBoolean(true);
        RunesGui gui = new RunesGui(null, xpStore, sp, tree, reach, null, delegated::get);
        assertTrue(gui.isDelegated());

        AtomicInteger closeCount = new AtomicInteger();
        List<String> commands = new ArrayList<>();
        Player player = proxyPlayer(playerId, closeCount, commands);

        gui.open(player);
        assertEquals(1, closeCount.get());
        assertEquals(List.of("passives"), commands);

        String unlockResult = gui.tryUnlock(player, "ATK01");
        assertFalse(unlockResult.startsWith("OK:"));
        assertTrue(tree.unlocked(playerId).isEmpty());
        assertEquals(2, closeCount.get());
        assertEquals(List.of("passives", "passives"), commands);

        // When delegation turns off, tryUnlock unlocks ATK01 normally without redirecting.
        delegated.set(false);
        String okResult = gui.tryUnlock(player, "ATK01");
        assertEquals("OK:ATK01", okResult);
        assertTrue(tree.unlocked(playerId).contains("ATK01"));
        assertEquals(2, closeCount.get());
    }

    private static AttributeInstance proxyAttributeInstance(
            Map<NamespacedKey, AttributeModifier> modifiers) {
        return (AttributeInstance)
                Proxy.newProxyInstance(
                        AttackDelegationTest.class.getClassLoader(),
                        new Class<?>[] {AttributeInstance.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getModifier" -> modifiers.get((NamespacedKey) args[0]);
                                    case "removeModifier" -> {
                                        if (args[0] instanceof AttributeModifier mod) {
                                            modifiers.remove(mod.getKey());
                                        } else if (args[0] instanceof NamespacedKey key) {
                                            modifiers.remove(key);
                                        }
                                        yield null;
                                    }
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static Player proxyPlayer(UUID id) {
        return proxyPlayer(id, new AtomicInteger(), new ArrayList<>());
    }

    private static Player proxyPlayer(
            UUID id,
            AtomicInteger closeCount,
            List<String> commands) {
        return (Player)
                Proxy.newProxyInstance(
                        AttackDelegationTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "closeInventory" -> {
                                        closeCount.incrementAndGet();
                                        yield null;
                                    }
                                    case "performCommand" -> {
                                        commands.add((String) args[0]);
                                        yield true;
                                    }
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static Object defaultReturn(Class<?> type) {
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
        return null;
    }
}
