package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

final class ComboMacroTest {
    private static Player stubPlayer(UUID id, AtomicBoolean online, AtomicBoolean dead) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "isOnline" -> online.get();
                    case "isDead" -> dead.get();
                    case "sendActionBar" -> null;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> id.hashCode();
                    default -> null;
                });
    }

    private static final class ManualScheduler implements ComboMacroService.TaskScheduler {
        Runnable task;
        boolean cancelled;

        @Override
        public ComboMacroService.TaskHandle runRepeating(
                long delayTicks, long periodTicks, Runnable task) {
            this.task = task;
            this.cancelled = false;
            return () -> this.cancelled = true;
        }

        void step() {
            if (!cancelled && task != null) {
                task.run();
            }
        }
    }

    @Test
    void normalizesSequenceMaxFiveAndValidSlotRange() {
        assertEquals(
                List.of(0, 2, 3, 4, 5),
                ComboMacroService.normalize(Arrays.asList(0, -1, 9, null, 2, 3, 4, 5, 1)));
        assertEquals(List.of(), ComboMacroService.normalize(List.of(-2, 6, 99)));
        assertEquals(List.of(), ComboMacroService.normalize(null));
    }

    @Test
    void defaultsToTwoZeroOneWhenUnconfigured() {
        Map<UUID, List<Integer>> sequences = new HashMap<>();
        ManualScheduler scheduler = new ManualScheduler();
        ComboMacroService service =
                new ComboMacroService(
                        scheduler,
                        new ComboMacroService.MacroContext() {
                            @Override
                            public List<Integer> getSequence(UUID playerId) {
                                return sequences.get(playerId);
                            }

                            @Override
                            public void setSequence(UUID playerId, List<Integer> sequence) {
                                sequences.put(playerId, sequence);
                            }

                            @Override
                            public boolean isCombatMode(Player player) {
                                return true;
                            }

                            @Override
                            public boolean castSlot(Player player, int slot) {
                                return true;
                            }
                        });
        UUID id = UUID.randomUUID();
        assertEquals(List.of(2, 0, 1), service.sequence(id));
        assertEquals(List.of(1, 3, 5), service.setSequence(id, List.of(1, 9, 3, 5)));
        assertEquals(List.of(1, 3, 5), service.sequence(id));
    }

    @Test
    void checkStepSafetyDetectsLifeModeDeathAndOffline() {
        assertEquals(
                ComboMacroService.StopReason.NOT_ONLINE,
                ComboMacroService.checkStepSafety(false, false, true));
        assertEquals(
                ComboMacroService.StopReason.DEAD,
                ComboMacroService.checkStepSafety(true, true, true));
        assertEquals(
                ComboMacroService.StopReason.NOT_COMBAT_MODE,
                ComboMacroService.checkStepSafety(true, false, false));
        assertEquals(
                ComboMacroService.StopReason.NONE,
                ComboMacroService.checkStepSafety(true, false, true));
    }

    @Test
    void executesOnceWithoutLoopingAndStopsSafelyOnCancelOrFailure() {
        UUID id = UUID.randomUUID();
        AtomicBoolean online = new AtomicBoolean(true);
        AtomicBoolean dead = new AtomicBoolean(false);
        AtomicBoolean combatMode = new AtomicBoolean(true);
        AtomicBoolean allowCast = new AtomicBoolean(true);
        List<Integer> casted = new ArrayList<>();
        ManualScheduler scheduler = new ManualScheduler();

        ComboMacroService service =
                new ComboMacroService(
                        scheduler,
                        new ComboMacroService.MacroContext() {
                            @Override
                            public List<Integer> getSequence(UUID playerId) {
                                return List.of(2, 0, 1);
                            }

                            @Override
                            public void setSequence(UUID playerId, List<Integer> sequence) {}

                            @Override
                            public boolean isCombatMode(Player player) {
                                return combatMode.get();
                            }

                            @Override
                            public boolean castSlot(Player player, int slot) {
                                if (!allowCast.get()) {
                                    return false;
                                }
                                casted.add(slot);
                                return true;
                            }
                        });

        Player player = stubPlayer(id, online, dead);
        assertTrue(service.trigger(player));
        assertTrue(service.isRunning(id));
        scheduler.step();
        scheduler.step();
        scheduler.step();
        assertEquals(List.of(2, 0, 1), casted);
        assertFalse(service.isRunning(id));
        assertTrue(scheduler.cancelled);

        // Trigger again while running cancels safely
        casted.clear();
        assertTrue(service.trigger(player));
        scheduler.step();
        assertFalse(service.trigger(player));
        assertFalse(service.isRunning(id));
        assertTrue(scheduler.cancelled);
        scheduler.step();
        assertEquals(List.of(2), casted);

        // Leaving combat mode mid-macro stops safely
        casted.clear();
        assertTrue(service.trigger(player));
        scheduler.step();
        combatMode.set(false);
        scheduler.step();
        assertFalse(service.isRunning(id));
        assertEquals(List.of(2), casted);

        // Cast failure (CD/soul shortage) stops safely
        combatMode.set(true);
        casted.clear();
        assertTrue(service.trigger(player));
        scheduler.step();
        allowCast.set(false);
        scheduler.step();
        assertFalse(service.isRunning(id));
        assertEquals(List.of(2), casted);
    }
}
