package dev.fugu.playerux;

/** Pure dispatch rules for {@link PluginTasks} (no Bukkit). */
public final class PluginTaskPolicy {
    public enum Action {
        RUN_NOW,
        SCHEDULE,
        SKIP
    }

    private PluginTaskPolicy() {}

    public static Action sync(boolean enabled, boolean primaryThread) {
        if (primaryThread) {
            return Action.RUN_NOW;
        }
        return enabled ? Action.SCHEDULE : Action.SKIP;
    }

    public static Action async(boolean enabled) {
        return enabled ? Action.SCHEDULE : Action.RUN_NOW;
    }

    public static Action later(boolean enabled) {
        return enabled ? Action.SCHEDULE : Action.SKIP;
    }
}
