package dev.fugu.paper.actionbar;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Ownership decisions of {@link ActionBarServiceRegistrar}. The Bukkit register/unregister calls
 * themselves need a running server (unavailable in unit tests), so the registrar factors the
 * decisions into pure {@code should*} helpers mirroring the existing pure-helper test style.
 */
class ActionBarServiceRegistrarTest {
    private final Object ours = new Object();
    private final Object foreign = new Object();

    @Test
    void registersOnlyIntoVacancyOrIdempotently() {
        assertTrue(ActionBarServiceRegistrar.shouldRegister(null, ours));
        assertTrue(ActionBarServiceRegistrar.shouldRegister(ours, ours));
        assertFalse(ActionBarServiceRegistrar.shouldRegister(foreign, ours));
        assertFalse(ActionBarServiceRegistrar.shouldRegister(null, null));
        assertFalse(ActionBarServiceRegistrar.shouldRegister(foreign, null));
    }

    @Test
    void unregistersOnlyOwnExactInstance() {
        assertTrue(ActionBarServiceRegistrar.shouldUnregister(ours, ours));
        assertFalse(ActionBarServiceRegistrar.shouldUnregister(foreign, ours));
        assertFalse(ActionBarServiceRegistrar.shouldUnregister(null, ours));
        assertFalse(ActionBarServiceRegistrar.shouldUnregister(ours, null));
        assertFalse(ActionBarServiceRegistrar.shouldUnregister(null, null));
    }
}
