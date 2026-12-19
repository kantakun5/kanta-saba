package dev.fugu.jukebox.service;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.store.LibraryStore;
import net.kyori.adventure.text.Component;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * B-260b listener tests: {@link FrozenVillagerRecoveryListener} delegates chunk load/unload
 * events to {@link MobHeadbangService} recovery (real event objects over Proxy chunks/mobs,
 * plus the package-private collection helpers and {@code @EventHandler} reflection checks).
 */
class FrozenVillagerRecoveryListenerTest {

    private static final long MONO_T0 = 5_000_000L;

    /** Minimal stateful villager fake: AI flag + real-map PDC (marker BYTE 1). */
    private static final class FakeVillagerState {
        final UUID id = UUID.randomUUID();
        boolean ai = true;
        int setAiCalls;
        final Map<NamespacedKey, Object> pdc = new LinkedHashMap<>();

        void markFrozen() {
            ai = false;
            pdc.put(MobHeadbangService.FROZEN_NOAI_KEY, (byte) 1);
        }

        boolean hasMarker() {
            return Byte.valueOf((byte) 1).equals(pdc.get(MobHeadbangService.FROZEN_NOAI_KEY));
        }

        Villager villager() {
            PersistentDataContainer container = (PersistentDataContainer) Proxy.newProxyInstance(
                    FrozenVillagerRecoveryListenerTest.class.getClassLoader(),
                    new Class<?>[]{PersistentDataContainer.class},
                    (p, m, a) -> {
                        switch (m.getName()) {
                            case "getKeys" -> {
                                return new LinkedHashSet<>(pdc.keySet());
                            }
                            case "set" -> {
                                pdc.put((NamespacedKey) a[0], a[2]);
                                return null;
                            }
                            case "get" -> {
                                Object value = pdc.get((NamespacedKey) a[0]);
                                return value != null ? value : (a.length >= 3 ? a[2] : null);
                            }
                            case "remove" -> {
                                return pdc.remove((NamespacedKey) a[0]);
                            }
                            case "has" -> {
                                return pdc.containsKey((NamespacedKey) a[0]);
                            }
                            default -> {
                                return defaultValue(m.getReturnType());
                            }
                        }
                    });
            return (Villager) Proxy.newProxyInstance(
                    FrozenVillagerRecoveryListenerTest.class.getClassLoader(),
                    new Class<?>[]{Villager.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "getUniqueId" -> {
                                return id;
                            }
                            case "getType" -> {
                                return EntityType.VILLAGER;
                            }
                            case "hasAI" -> {
                                return ai;
                            }
                            case "setAI" -> {
                                setAiCalls++;
                                ai = (Boolean) args[0];
                                return null;
                            }
                            case "customName" -> {
                                return Component.text("Bob");
                            }
                            case "getPersistentDataContainer" -> {
                                return container;
                            }
                            case "isValid" -> {
                                return true;
                            }
                            default -> {
                                return defaultValue(method.getReturnType());
                            }
                        }
                    });
        }
    }

    private static Object defaultValue(Class<?> rt) {
        if (rt == boolean.class) return false;
        if (rt == int.class) return 0;
        if (rt == long.class) return 0L;
        if (rt == double.class) return 0.0;
        if (rt == float.class) return 0.0f;
        if (rt == short.class) return (short) 0;
        if (rt == byte.class) return (byte) 0;
        if (rt == char.class) return (char) 0;
        return null;
    }

    private static Chunk fakeChunk() {
        return (Chunk) Proxy.newProxyInstance(
                FrozenVillagerRecoveryListenerTest.class.getClassLoader(),
                new Class<?>[]{Chunk.class},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
    }

    private static JukeboxConfig masterConfig(Path dir) {
        return new JukeboxConfig(
                "yt-dlp", "ffmpeg", "ffprobe",
                "opus", 192, false,
                1800, 50, 2, 16, 3,
                180, 600, 300,
                10_000_000L, 50_000_000L, 100_000_000L, Set.of("youtube.com"),
                JukeboxConfig.MediaMode.GATEWAY, "https://media.example.com", "http://127.0.0.1:8787",
                "test-secret-0123456789", false, true, false,
                "deploy-test", dir.resolve("media"), "127.0.0.1", 28765, "",
                900L, 600L,
                48.0, true, 24.0, 32, 64, true,
                true, true, 0.62, 90, null
        );
    }

    private static MobHeadbangService newService(Path dir) throws Exception {
        LibraryStore store = new LibraryStore(dir.resolve("data"), dir.resolve("media"), true);
        store.load();
        return new MobHeadbangService(masterConfig(dir), store,
                Executors.newSingleThreadExecutor(), new AtomicLong(MONO_T0)::get);
    }

    @Test
    void loadEventDelegatesToServiceRecovery(@TempDir Path dir) throws Exception {
        MobHeadbangService service = newService(dir);
        FrozenVillagerRecoveryListener listener = new FrozenVillagerRecoveryListener(service);
        FakeVillagerState marked = new FakeVillagerState();
        marked.markFrozen();
        service.frozenVillagers.put(marked.id, MONO_T0); // stale record from before the unload

        listener.onEntitiesLoad(new EntitiesLoadEvent(fakeChunk(), List.of(marked.villager())));

        assertTrue(marked.ai, "load event restores AI on the marked mob");
        assertEquals(1, marked.setAiCalls);
        assertFalse(marked.hasMarker(), "load event removes the marker");
        assertFalse(service.frozenVillagers.containsKey(marked.id), "stale record dropped on load");
        service.close();
    }

    @Test
    void unloadEventDelegatesToServiceRecovery(@TempDir Path dir) throws Exception {
        MobHeadbangService service = newService(dir);
        FrozenVillagerRecoveryListener listener = new FrozenVillagerRecoveryListener(service);
        FakeVillagerState marked = new FakeVillagerState();
        marked.markFrozen();
        service.frozenVillagers.put(marked.id, MONO_T0);

        listener.onEntitiesUnload(new EntitiesUnloadEvent(fakeChunk(), List.of(marked.villager())));

        assertTrue(marked.ai, "unload event restores AI before the entity is saved");
        assertFalse(marked.hasMarker(), "unload event removes the marker");
        assertFalse(service.frozenVillagers.containsKey(marked.id), "record dropped on unload");
        service.close();
    }

    @Test
    void collectionHelpersDelegateAndSpareUnmarkedPlayerNoAi(@TempDir Path dir) throws Exception {
        MobHeadbangService service = newService(dir);
        FrozenVillagerRecoveryListener listener = new FrozenVillagerRecoveryListener(service);
        FakeVillagerState playerNoAi = new FakeVillagerState();
        playerNoAi.ai = false; // no marker: player-set NoAI

        listener.handleLoad(List.of(playerNoAi.villager()));
        listener.handleUnload(List.of(playerNoAi.villager()));

        assertFalse(playerNoAi.ai, "unmarked mob stays untouched through both helpers");
        assertEquals(0, playerNoAi.setAiCalls);
        assertFalse(playerNoAi.hasMarker());
        service.close();
    }

    @Test
    void handlersCarryEventHandlerAnnotation() throws Exception {
        assertTrue(Listener.class.isAssignableFrom(FrozenVillagerRecoveryListener.class));
        assertTrue(FrozenVillagerRecoveryListener.class
                        .getMethod("onEntitiesLoad", EntitiesLoadEvent.class)
                        .isAnnotationPresent(EventHandler.class),
                "onEntitiesLoad must be an @EventHandler");
        assertTrue(FrozenVillagerRecoveryListener.class
                        .getMethod("onEntitiesUnload", EntitiesUnloadEvent.class)
                        .isAnnotationPresent(EventHandler.class),
                "onEntitiesUnload must be an @EventHandler");
    }
}
