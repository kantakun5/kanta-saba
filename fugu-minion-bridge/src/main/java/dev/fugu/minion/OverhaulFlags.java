package dev.fugu.minion;

import java.util.function.Function;

/** B-302 overhaul feature flags. Every new feature defaults to {@code false} (fail-closed). */
record OverhaulFlags(boolean upgradesEnabled, boolean milestoneRewardsEnabled, boolean lifeXpEnabled, boolean panelActionsEnabled) {

    static final String KEY_UPGRADES = "minion-overhaul.upgrades-enabled";
    static final String KEY_MILESTONES = "minion-overhaul.milestone-rewards-enabled";
    static final String KEY_LIFE_XP = "minion-overhaul.life-xp-enabled";
    static final String KEY_PANEL_ACTIONS = "minion-overhaul.panel-actions-enabled";

    static OverhaulFlags allDisabled() {
        return new OverhaulFlags(false, false, false, false);
    }

    static OverhaulFlags read(Function<String, Boolean> flagValue) {
        return new OverhaulFlags(
                flag(flagValue, KEY_UPGRADES),
                flag(flagValue, KEY_MILESTONES),
                flag(flagValue, KEY_LIFE_XP),
                flag(flagValue, KEY_PANEL_ACTIONS));
    }

    private static boolean flag(Function<String, Boolean> flagValue, String key) {
        try {
            return Boolean.TRUE.equals(flagValue.apply(key));
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
