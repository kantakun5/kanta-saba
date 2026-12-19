package dev.fugu.discord.hub.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;

class DiscordAccountLinkedHookTest {

    private static OfflinePlayer playerProxy(UUID uuid) {
        return (OfflinePlayer)
                Proxy.newProxyInstance(
                        OfflinePlayer.class.getClassLoader(),
                        new Class<?>[] {OfflinePlayer.class},
                        (proxy, method, args) -> {
                            if ("getUniqueId".equals(method.getName())) {
                                return uuid;
                            }
                            Class<?> type = method.getReturnType();
                            if (!type.isPrimitive()) {
                                return null;
                            }
                            if (type == boolean.class) {
                                return false;
                            }
                            if (type == long.class) {
                                return 0L;
                            }
                            if (type == int.class) {
                                return 0;
                            }
                            return 0;
                        });
    }

    private static final class RecordingCallbacks implements DiscordAccountLinkedHook.Callbacks {
        final List<OfflinePlayer> linkedPlayers = new ArrayList<>();
        final List<String> linkedDiscordIds = new ArrayList<>();
        final List<UUID> unlinkedUuids = new ArrayList<>();

        @Override
        public void onLinked(OfflinePlayer player, String discordId) {
            linkedPlayers.add(player);
            linkedDiscordIds.add(discordId);
        }

        @Override
        public void onUnlinked(UUID playerUuid) {
            unlinkedUuids.add(playerUuid);
        }
    }

    @Test
    void dispatchLinkedForwardsPlayerAndTrimmedDiscordId() {
        RecordingCallbacks callbacks = new RecordingCallbacks();
        OfflinePlayer player = playerProxy(UUID.randomUUID());
        DiscordAccountLinkedHook.dispatchLinked(player, "  100000000000000001  ", callbacks);
        assertEquals(1, callbacks.linkedPlayers.size());
        assertSame(player, callbacks.linkedPlayers.get(0));
        assertEquals("100000000000000001", callbacks.linkedDiscordIds.get(0));
    }

    @Test
    void dispatchLinkedNormalizesNullDiscordIdToBlank() {
        RecordingCallbacks callbacks = new RecordingCallbacks();
        DiscordAccountLinkedHook.dispatchLinked(playerProxy(UUID.randomUUID()), null, callbacks);
        assertEquals(1, callbacks.linkedDiscordIds.size());
        assertEquals("", callbacks.linkedDiscordIds.get(0));
    }

    @Test
    void nullPlayerNullCallbacksAndNullUuidAreSafe() {
        RecordingCallbacks callbacks = new RecordingCallbacks();
        DiscordAccountLinkedHook.dispatchLinked(null, "100000000000000001", callbacks);
        DiscordAccountLinkedHook.dispatchLinked(playerProxy(UUID.randomUUID()), "x", null);
        DiscordAccountLinkedHook.dispatchUnlinked(null, callbacks);
        DiscordAccountLinkedHook.dispatchUnlinked(UUID.randomUUID(), null);
        assertTrue(callbacks.linkedPlayers.isEmpty());
        assertTrue(callbacks.unlinkedUuids.isEmpty());
    }

    @Test
    void callbackFailuresNeverEscapeTheHook() {
        DiscordAccountLinkedHook.Callbacks throwing =
                new DiscordAccountLinkedHook.Callbacks() {
                    @Override
                    public void onLinked(OfflinePlayer player, String discordId) {
                        throw new IllegalStateException("boom");
                    }

                    @Override
                    public void onUnlinked(UUID playerUuid) {
                        throw new IllegalStateException("boom");
                    }
                };
        // Must not throw: the DiscordSRV event bus has to survive a broken callback.
        DiscordAccountLinkedHook.dispatchLinked(playerProxy(UUID.randomUUID()), "1", throwing);
        DiscordAccountLinkedHook.dispatchUnlinked(UUID.randomUUID(), throwing);
    }

    @Test
    void linkageErrorsFromCallbacksNeverEscapeTheHook() {
        DiscordAccountLinkedHook.Callbacks throwing =
                new DiscordAccountLinkedHook.Callbacks() {
                    @Override
                    public void onLinked(OfflinePlayer player, String discordId) {
                        throw new NoClassDefFoundError("simulated missing DiscordSRV type");
                    }

                    @Override
                    public void onUnlinked(UUID playerUuid) {
                        throw new NoClassDefFoundError("simulated missing DiscordSRV type");
                    }
                };
        DiscordAccountLinkedHook.dispatchLinked(playerProxy(UUID.randomUUID()), "1", throwing);
        DiscordAccountLinkedHook.dispatchUnlinked(UUID.randomUUID(), throwing);
    }

    @Test
    void dispatchUnlinkedForwardsUuid() {
        RecordingCallbacks callbacks = new RecordingCallbacks();
        UUID uuid = UUID.randomUUID();
        DiscordAccountLinkedHook.dispatchUnlinked(uuid, callbacks);
        assertEquals(List.of(uuid), callbacks.unlinkedUuids);
    }

    @Test
    void constructorRejectsNullCallbacks() {
        assertThrows(NullPointerException.class, () -> new DiscordAccountLinkedHook(null));
    }

    @Test
    void hookConstructsWithCallbacks() {
        // The @Subscribe entry points funnel into the dispatch helpers tested above; the hook
        // must be instantiable without any DiscordSRV event objects present.
        org.junit.jupiter.api.Assertions.assertNotNull(
                new DiscordAccountLinkedHook(new RecordingCallbacks()));
    }
}
