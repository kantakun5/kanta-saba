package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Executes a one-shot C-key combo macro (up to 5 skill slots, 8-tick interval) with safety stops. */
public final class ComboMacroService {
    public static final int MAX_STEPS = 5;
    public static final long STEP_INTERVAL_TICKS = 8L;
    public static final List<Integer> DEFAULT_SEQUENCE = List.of(2, 0, 1);

    public enum StopReason {
        NONE,
        NOT_ONLINE,
        DEAD,
        NOT_COMBAT_MODE,
        CAST_FAILED,
        COMPLETED,
        CANCELLED
    }

    public interface MacroContext {
        List<Integer> getSequence(UUID playerId);

        void setSequence(UUID playerId, List<Integer> sequence);

        boolean isCombatMode(Player player);

        boolean castSlot(Player player, int slot);
    }

    interface TaskHandle {
        void cancel();
    }

    interface TaskScheduler {
        TaskHandle runRepeating(long delayTicks, long periodTicks, Runnable task);
    }

    private static final class ActiveRun {
        final AtomicBoolean active = new AtomicBoolean(true);
        final AtomicReference<TaskHandle> handle = new AtomicReference<>();

        void cancel() {
            active.set(false);
            TaskHandle task = handle.getAndSet(null);
            if (task != null) {
                task.cancel();
            }
        }
    }

    private final TaskScheduler scheduler;
    private final MacroContext context;
    private final Map<UUID, ActiveRun> running = new ConcurrentHashMap<>();

    public ComboMacroService(JavaPlugin plugin, MacroContext context) {
        this(
                (delayTicks, periodTicks, task) -> {
                    BukkitTask bukkitTask =
                            plugin.getServer()
                                    .getScheduler()
                                    .runTaskTimer(plugin, task, delayTicks, periodTicks);
                    return bukkitTask::cancel;
                },
                context);
    }

    ComboMacroService(TaskScheduler scheduler, MacroContext context) {
        this.scheduler = scheduler;
        this.context = context;
    }

    public static List<Integer> normalize(List<Integer> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>(MAX_STEPS);
        for (Integer value : raw) {
            if (value == null || value < 0 || value > 5) {
                continue;
            }
            out.add(value);
            if (out.size() >= MAX_STEPS) {
                break;
            }
        }
        return List.copyOf(out);
    }

    static StopReason checkStepSafety(boolean online, boolean dead, boolean combatMode) {
        if (!online) {
            return StopReason.NOT_ONLINE;
        }
        if (dead) {
            return StopReason.DEAD;
        }
        if (!combatMode) {
            return StopReason.NOT_COMBAT_MODE;
        }
        return StopReason.NONE;
    }

    public List<Integer> sequence(UUID playerId) {
        if (playerId == null || context == null) {
            return DEFAULT_SEQUENCE;
        }
        List<Integer> normalized = normalize(context.getSequence(playerId));
        return normalized.isEmpty() ? DEFAULT_SEQUENCE : normalized;
    }

    public List<Integer> setSequence(UUID playerId, List<Integer> raw) {
        List<Integer> normalized = normalize(raw);
        List<Integer> effective = normalized.isEmpty() ? DEFAULT_SEQUENCE : normalized;
        if (playerId != null && context != null) {
            context.setSequence(playerId, effective);
        }
        return effective;
    }

    public boolean isRunning(UUID playerId) {
        return playerId != null && running.containsKey(playerId);
    }

    public boolean trigger(Player player) {
        if (player == null || context == null || scheduler == null) {
            return false;
        }
        UUID playerId = player.getUniqueId();
        if (isRunning(playerId)) {
            stop(playerId);
            if (player.isOnline()) {
                ActionBarOutbox.show("FuguCombat", player, Component.text("マクロ中断", NamedTextColor.YELLOW));
            }
            return false;
        }
        StopReason initial = checkStepSafety(player.isOnline(), player.isDead(), context.isCombatMode(player));
        if (initial != StopReason.NONE) {
            if (initial == StopReason.NOT_COMBAT_MODE && player.isOnline()) {
                ActionBarOutbox.show("FuguCombat", player, Component.text("戦闘モード（G）に切り替えてください", NamedTextColor.RED));
            }
            return false;
        }
        List<Integer> steps = sequence(playerId);
        if (steps.isEmpty()) {
            return false;
        }
        ActiveRun run = new ActiveRun();
        running.put(playerId, run);
        final int[] index = {0};
        TaskHandle task =
                scheduler.runRepeating(
                        0L,
                        STEP_INTERVAL_TICKS,
                        () -> {
                            if (!run.active.get() || running.get(playerId) != run) {
                                run.cancel();
                                return;
                            }
                            StopReason safety =
                                    checkStepSafety(
                                            player.isOnline(),
                                            player.isDead(),
                                            context.isCombatMode(player));
                            if (safety != StopReason.NONE) {
                                running.remove(playerId, run);
                                run.cancel();
                                if (player.isOnline()) {
                                    ActionBarOutbox.show("FuguCombat", player,
                                            Component.text(
                                                    safety == StopReason.NOT_COMBAT_MODE
                                                            ? "マクロ停止（生活モード切替）"
                                                            : "マクロ停止",
                                                    NamedTextColor.YELLOW));
                                }
                                return;
                            }
                            int i = index[0];
                            if (i >= steps.size()) {
                                running.remove(playerId, run);
                                run.cancel();
                                return;
                            }
                            int slot = steps.get(i);
                            boolean castOk = context.castSlot(player, slot);
                            if (!castOk) {
                                running.remove(playerId, run);
                                run.cancel();
                                if (player.isOnline()) {
                                    ActionBarOutbox.show("FuguCombat", player,
                                            Component.text(
                                                    "マクロ停止（スロット" + (slot + 1) + "発動不可）",
                                                    NamedTextColor.RED));
                                }
                                return;
                            }
                            index[0] = i + 1;
                            if (index[0] >= steps.size()) {
                                running.remove(playerId, run);
                                run.cancel();
                            }
                        });
        if (run.active.get() && running.get(playerId) == run) {
            run.handle.set(task);
        } else if (task != null) {
            task.cancel();
        }
        return true;
    }

    public void stop(UUID playerId) {
        if (playerId == null) {
            return;
        }
        ActiveRun run = running.remove(playerId);
        if (run != null) {
            run.cancel();
        }
    }

    public void stopAll() {
        for (UUID id : List.copyOf(running.keySet())) {
            stop(id);
        }
    }
}
