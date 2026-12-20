package dev.fugu.qol.feature.b243c3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

/** Reflective dynamic-event adapter: getter/cancel behaviour and fail-empty registration. */
class B243c3DynamicEventAdapterTest {

    /** Dummy Cancellable event used to prove reflective setCancelled dispatch. */
    static final class DummyCancellableEvent extends Event implements Cancellable {
        private static final HandlerList HANDLERS = new HandlerList();
        private boolean cancelled;
        private final String name;

        DummyCancellableEvent(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }

        @Override
        public void setCancelled(boolean cancel) {
            this.cancelled = cancel;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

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

    static Plugin fakePlugin(String name, boolean enabled) {
        return (Plugin) Proxy.newProxyInstance(
                B243c3DynamicEventAdapterTest.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> enabled;
                    default -> defaultValue(method.getReturnType());
                });
    }

    static final class DummyListener implements Listener {}

    @Test
    void reflectiveGetterReadsDummyEventFields() {
        DummyCancellableEvent event = new DummyCancellableEvent("hello");
        assertEquals("hello", B243c3DynamicEventAdapter.invokeGetter(event, "getName"));
        assertEquals("hello", B243c3DynamicEventAdapter.invokeGetter(event, "getName", String.class));
        assertNull(B243c3DynamicEventAdapter.invokeGetter(event, "getName", Integer.class));
        assertNull(B243c3DynamicEventAdapter.invokeGetter(event, "doesNotExist"));
        assertNull(B243c3DynamicEventAdapter.invokeGetter(null, "getName"));
        assertNull(B243c3DynamicEventAdapter.invokeGetter(event, null));
        assertNull(B243c3DynamicEventAdapter.invokeEntityGetter(event, "getName"));
        assertNull(B243c3DynamicEventAdapter.invokeLocationGetter(event, "getName"));
    }

    @Test
    void reflectiveCancelFlipsDummyEvent() {
        DummyCancellableEvent event = new DummyCancellableEvent("x");
        assertFalse(event.isCancelled());
        assertFalse(B243c3DynamicEventAdapter.isCancelled(event));
        assertTrue(B243c3DynamicEventAdapter.tryCancel(event));
        assertTrue(event.isCancelled());
        assertTrue(B243c3DynamicEventAdapter.isCancelled(event));
        assertFalse(B243c3DynamicEventAdapter.tryCancel(null));
        assertFalse(B243c3DynamicEventAdapter.isCancelled(null));
        assertFalse(B243c3DynamicEventAdapter.tryCancel(new Object()));
    }

    @Test
    void rawLengthHandlesStringsArraysAndNull() {
        assertEquals(0, B243c3DynamicEventAdapter.rawLength(null));
        assertEquals(0, B243c3DynamicEventAdapter.rawLength(""));
        assertEquals(5, B243c3DynamicEventAdapter.rawLength("hello"));
        assertEquals(257, B243c3DynamicEventAdapter.rawLength("x".repeat(257)));
        assertEquals(3, B243c3DynamicEventAdapter.rawLength(new char[] {'a', 'b', 'c'}));
        assertEquals(4, B243c3DynamicEventAdapter.rawLength(new StringBuilder("abcd")));
    }

    @Test
    void registrationStaysEmptyWithoutServerOrPlugin() {
        DummyListener listener = new DummyListener();
        Plugin owner = fakePlugin("FuguQoL", true);
        int before = B243c3DynamicEventAdapter.registeredCount();

        // Null arguments.
        assertTrue(B243c3DynamicEventAdapter.tryRegister(
                        null, owner, DummyCancellableEvent.class.getName(), listener,
                        EventPriority.HIGHEST, (l, e) -> {})
                .isEmpty());
        assertTrue(B243c3DynamicEventAdapter.tryRegister(
                        fakePlugin("Hopplet", true), null, DummyCancellableEvent.class.getName(), listener,
                        EventPriority.HIGHEST, (l, e) -> {})
                .isEmpty());
        assertTrue(B243c3DynamicEventAdapter.tryRegister(
                        fakePlugin("Hopplet", true), owner, "  ", listener,
                        EventPriority.HIGHEST, (l, e) -> {})
                .isEmpty());

        // Disabled target plugin: skipped.
        assertTrue(B243c3DynamicEventAdapter.tryRegister(
                        fakePlugin("Hopplet", false), owner, DummyCancellableEvent.class.getName(), listener,
                        EventPriority.HIGHEST, (l, e) -> {})
                .isEmpty());

        // Missing event class on the target classloader.
        assertTrue(B243c3DynamicEventAdapter.tryRegister(
                        fakePlugin("Hopplet", true), owner, "com.example.MissingEvent", listener,
                        EventPriority.HIGHEST, (l, e) -> {})
                .isEmpty());

        // Existing but non-Event class.
        assertTrue(B243c3DynamicEventAdapter.tryRegister(
                        fakePlugin("Hopplet", true), owner, "java.lang.String", listener,
                        EventPriority.HIGHEST, (l, e) -> {})
                .isEmpty());

        // Real event class but no server/PluginManager on the owner proxy: still empty, no key kept.
        assertTrue(B243c3DynamicEventAdapter.tryRegister(
                        fakePlugin("Hopplet", true), owner, DummyCancellableEvent.class.getName(), listener,
                        EventPriority.HIGHEST, (l, e) -> {})
                .isEmpty());

        assertEquals(before, B243c3DynamicEventAdapter.registeredCount());
    }

    @Test
    void forgetOperationsAreNullSafe() {
        B243c3DynamicEventAdapter.forgetPlugin(null);
        B243c3DynamicEventAdapter.forgetPlugin("NoSuchPlugin");
        B243c3DynamicEventAdapter.forgetListener(null);
        B243c3DynamicEventAdapter.forgetListener(new DummyListener());
    }
}
