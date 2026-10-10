package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class PluginTaskPolicyTest {
    @Test
    void syncRunsImmediatelyOnPrimaryThread() {
        assertEquals(PluginTaskPolicy.Action.RUN_NOW, PluginTaskPolicy.sync(true, true));
        assertEquals(PluginTaskPolicy.Action.RUN_NOW, PluginTaskPolicy.sync(false, true));
    }

    @Test
    void syncSchedulesOnlyWhileEnabledOffThread() {
        assertEquals(PluginTaskPolicy.Action.SCHEDULE, PluginTaskPolicy.sync(true, false));
        assertEquals(PluginTaskPolicy.Action.SKIP, PluginTaskPolicy.sync(false, false));
    }

    @Test
    void asyncFallsBackToNowWhenDisabled() {
        assertEquals(PluginTaskPolicy.Action.SCHEDULE, PluginTaskPolicy.async(true));
        assertEquals(PluginTaskPolicy.Action.RUN_NOW, PluginTaskPolicy.async(false));
    }

    @Test
    void laterNeverRegistersAfterDisable() {
        assertEquals(PluginTaskPolicy.Action.SCHEDULE, PluginTaskPolicy.later(true));
        assertEquals(PluginTaskPolicy.Action.SKIP, PluginTaskPolicy.later(false));
    }
}
