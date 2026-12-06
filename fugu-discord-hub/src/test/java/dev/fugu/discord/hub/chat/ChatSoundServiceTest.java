package dev.fugu.discord.hub.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChatSoundServiceTest {
    @Test
    void defaultOnAndToggle() {
        ChatSoundService svc = new ChatSoundService(500);
        UUID id = UUID.randomUUID();
        assertTrue(svc.isEnabled(id));
        assertFalse(svc.toggle(id));
        assertFalse(svc.isEnabled(id));
        assertTrue(svc.toggle(id));
    }

    @Test
    void atomicPersistenceSurvivesReload(@TempDir Path dir) {
        Path prefs = dir.resolve("chatsound-prefs.tsv");
        UUID offPlayer = UUID.randomUUID();
        UUID onPlayer = UUID.randomUUID();
        Logger logger = Logger.getLogger(ChatSoundServiceTest.class.getName());

        try (ChatSoundService svc = new ChatSoundService(500, prefs, logger)) {
            svc.load();
            svc.setEnabled(offPlayer, false);
            svc.setEnabled(onPlayer, true);
            svc.flushSync();
        }
        assertTrue(Files.exists(prefs));
        assertFalse(Files.exists(prefs.resolveSibling("chatsound-prefs.tsv.tmp")));

        try (ChatSoundService reloaded = new ChatSoundService(500, prefs, logger)) {
            reloaded.load();
            assertFalse(reloaded.isEnabled(offPlayer));
            assertTrue(reloaded.isEnabled(onPlayer));
            assertTrue(reloaded.isEnabled(UUID.randomUUID()));
        }
    }

    @Test
    void disabledPluginSkipsSchedulingCleanly() {
        ChatSoundService svc = new ChatSoundService(500);
        Plugin disabled =
                (Plugin)
                        Proxy.newProxyInstance(
                                Plugin.class.getClassLoader(),
                                new Class<?>[] {Plugin.class},
                                (proxy, method, args) -> {
                                    if ("isEnabled".equals(method.getName())) {
                                        return false;
                                    }
                                    return null;
                                });
        svc.notifyOthers(UUID.randomUUID(), disabled, player -> {});
    }

    @Test
    void forgetAndStaleEvictionCleanUpDebounceMap() {
        ChatSoundService svc =
                new ChatSoundService(500, null, Logger.getLogger("test"), player -> {});
        List<Player> players = new ArrayList<>();
        for (int i = 0; i < 66; i++) {
            players.add(mockPlayer(UUID.randomUUID(), Set.of()));
        }
        svc.dispatchToPlayers(players, null, 1_000L, null);
        assertEquals(66, svc.trackedDebounceCount());

        UUID firstId = players.get(0).getUniqueId();
        svc.forget(firstId);
        assertEquals(65, svc.trackedDebounceCount());

        // 70s later (> 60_000ms stale threshold), stale entries are pruned when size > 64.
        Player newcomer = mockPlayer(UUID.randomUUID(), Set.of());
        svc.dispatchToPlayers(List.of(newcomer), null, 71_000L, null);
        assertEquals(1, svc.trackedDebounceCount());
    }

    @Test
    void companionCueFailureFallsBackToServerSoundAndContinuesLoop() {
        Map<UUID, Integer> serverSounds = new ConcurrentHashMap<>();
        ChatSoundService svc =
                new ChatSoundService(
                        500,
                        null,
                        Logger.getLogger("test"),
                        player -> serverSounds.merge(player.getUniqueId(), 1, Integer::sum));
        AtomicInteger cueCalls = new AtomicInteger();
        Player p1 = mockPlayer(UUID.randomUUID(), Set.of(DiscordEmojiWireCodec.CHANNEL));
        Player p2 = mockPlayer(UUID.randomUUID(), Set.of(DiscordEmojiWireCodec.CHANNEL));

        svc.dispatchToPlayers(
                List.of(p1, p2),
                null,
                10_000L,
                player -> {
                    cueCalls.incrementAndGet();
                    if (player.getUniqueId().equals(p1.getUniqueId())) {
                        throw new IllegalStateException("boom");
                    }
                });

        assertEquals(2, cueCalls.get());
        assertEquals(1, serverSounds.getOrDefault(p1.getUniqueId(), 0));
        assertEquals(0, serverSounds.getOrDefault(p2.getUniqueId(), 0));
    }

    @Test
    void rapidToggleWithConcurrentReaderPersistsFinalStateWithoutTmpFiles(@TempDir Path dir)
            throws Exception {
        Path prefs = dir.resolve("chatsound-prefs.tsv");
        Logger logger = Logger.getLogger(ChatSoundServiceTest.class.getName());
        UUID player = UUID.randomUUID();
        AtomicBoolean running = new AtomicBoolean(true);
        ExecutorService readerPool = Executors.newSingleThreadExecutor();
        Future<?> readerFuture =
                readerPool.submit(
                        () -> {
                            while (running.get()) {
                                if (Files.exists(prefs)) {
                                    try {
                                        Files.readString(prefs);
                                    } catch (java.io.IOException ignored) {
                                    }
                                }
                            }
                        });
        boolean finalState = true;
        try (ChatSoundService svc = new ChatSoundService(500, prefs, logger)) {
            svc.load();
            for (int i = 0; i < 40; i++) {
                finalState = svc.toggle(player);
                svc.flushSync();
            }
            if (!finalState) {
                finalState = svc.toggle(player);
                svc.flushSync();
            }
        } finally {
            running.set(false);
            readerPool.shutdown();
            readerFuture.get();
        }

        assertTrue(finalState);
        try (ChatSoundService reloaded = new ChatSoundService(500, prefs, logger)) {
            reloaded.load();
            assertTrue(reloaded.isEnabled(player));
        }
        try (var stream = Files.list(dir)) {
            List<Path> leftTmp =
                    stream.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
            assertEquals(List.of(), leftTmp);
        }
    }

    private static Player mockPlayer(UUID uuid, Set<String> channels) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> uuid;
                                    case "getListeningPluginChannels" -> channels;
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "equals" -> args != null && args.length == 1 && proxy == args[0];
                                    case "toString" -> "MockPlayer[" + uuid + "]";
                                    default -> null;
                                });
    }
}
