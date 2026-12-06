package dev.fugu.discord.hub.eventlog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.advancement.AdvancementDisplay;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.advancement.Advancement;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

class EventLogBukkitListenerTest {

    private static final String LOG_CHANNEL = "123456789012345678";

    private static final class RecordingSender implements EventLogSender {
        final List<EventLogMessage> sent = new CopyOnWriteArrayList<>();

        @Override
        public ChannelState checkChannel(String channelId) {
            return ChannelState.READY;
        }

        @Override
        public boolean sendAsync(
                String channelId,
                EventLogMessage message,
                Runnable onSuccess,
                Consumer<String> onFailure) {
            sent.add(message);
            if (onSuccess != null) {
                onSuccess.run();
            }
            return true;
        }

        @Override
        public boolean sendBlocking(String channelId, EventLogMessage message, long timeoutMs) {
            sent.add(message);
            return true;
        }

        @Override
        public Optional<String> resolveAvatarUrl(String playerName, UUID playerUuid) {
            return Optional.empty();
        }

        @Override
        public List<String> detectDuplicateDiscordSrvSettings(EventLogConfig config) {
            return List.of();
        }
    }

    @Test
    void handlesJoinQuitDeathAndAdvancementRespectingVanishGamerulesAndFallback() {
        RecordingSender sender = new RecordingSender();
        EventLogService service =
                new EventLogService(
                        Logger.getAnonymousLogger(),
                        sender,
                        new EventLogConfig(LOG_CHANNEL, true, true, true, true, true, true));

        World normalWorld = worldProxy("world");
        World quietWorld = worldProxy("quiet_world");
        EventLogBukkitListener listener =
                new EventLogBukkitListener(
                        service,
                        Runnable::run,
                        (w, ruleKey) -> w == null || !"quiet_world".equals(w.getName()));

        Player firstTimer = playerProxy("fugubot1", UUID.randomUUID(), false, normalWorld);
        Player regular = playerProxy("fugubot2", UUID.randomUUID(), true, normalWorld);
        Player quietPlayer = playerProxy("fugubot3", UUID.randomUUID(), true, quietWorld);

        // Join: first-time, regular, and vanished (null message)
        listener.onPlayerJoin(new PlayerJoinEvent(firstTimer, Component.text("joined")));
        listener.onPlayerJoin(new PlayerJoinEvent(regular, Component.text("joined")));
        listener.onPlayerJoin(new PlayerJoinEvent(regular, (Component) null));

        // Quit: normal and vanished
        listener.onPlayerQuit(
                new PlayerQuitEvent(
                        regular, Component.text("left"), PlayerQuitEvent.QuitReason.DISCONNECTED));
        listener.onPlayerQuit(
                new PlayerQuitEvent(
                        regular, (Component) null, PlayerQuitEvent.QuitReason.DISCONNECTED));

        // Death: normal, event showDeathMessages=false, world gamerule=false, null message
        PlayerDeathEvent normalDeath =
                new PlayerDeathEvent(
                        regular, null, List.of(), 0, Component.text("fugubot2 はマグマで泳ごうとした"), true);
        listener.onPlayerDeath(normalDeath);
        PlayerDeathEvent suppressedEventDeath =
                new PlayerDeathEvent(
                        regular, null, List.of(), 0, Component.text("suppressed"), false);
        listener.onPlayerDeath(suppressedEventDeath);
        PlayerDeathEvent quietDeath =
                new PlayerDeathEvent(
                        quietPlayer, null, List.of(), 0, Component.text("hidden"), true);
        listener.onPlayerDeath(quietDeath);
        PlayerDeathEvent nullDeath =
                new PlayerDeathEvent(regular, null, List.of(), 0, (Component) null, true);
        listener.onPlayerDeath(nullDeath);

        // Advancement: literal title, translatable fallback to humanized key, recipe excluded,
        // hidden excluded, gamerule=false excluded, null event message excluded
        Advancement stoneAdv =
                advancementProxy("story/mine_stone", Component.text("石器時代"), true);
        Advancement keyFallbackAdv =
                advancementProxy(
                        "story/smelt_iron",
                        Component.translatable("advancements.story.smelt_iron.title"),
                        true);
        Advancement recipeAdv =
                advancementProxy("recipes/tools/wooden_pickaxe", Component.text("Recipe"), true);
        Advancement hiddenAdv = advancementProxy("story/root", Component.text("Root"), false);

        listener.onPlayerAdvancementDone(
                new PlayerAdvancementDoneEvent(regular, stoneAdv, Component.text("msg")));
        listener.onPlayerAdvancementDone(
                new PlayerAdvancementDoneEvent(regular, keyFallbackAdv, Component.text("msg")));
        listener.onPlayerAdvancementDone(
                new PlayerAdvancementDoneEvent(regular, recipeAdv, Component.text("msg")));
        listener.onPlayerAdvancementDone(
                new PlayerAdvancementDoneEvent(regular, hiddenAdv, Component.text("msg")));
        listener.onPlayerAdvancementDone(
                new PlayerAdvancementDoneEvent(quietPlayer, stoneAdv, Component.text("msg")));
        listener.onPlayerAdvancementDone(
                new PlayerAdvancementDoneEvent(regular, stoneAdv, null));

        assertEquals(6, sender.sent.size());
        assertEquals("fugubot1 さんがサーバーに初参加です", sender.sent.get(0).authorName());
        assertEquals("fugubot2 さんがサーバーに参加しました", sender.sent.get(1).authorName());
        assertEquals("fugubot2 さんがサーバーから退出しました", sender.sent.get(2).authorName());
        assertEquals("fugubot2 はマグマで泳ごうとした", sender.sent.get(3).authorName());
        assertEquals("fugubot2 は進捗「石器時代」を達成した！", sender.sent.get(4).authorName());
        assertEquals("fugubot2 は進捗「smelt iron」を達成した！", sender.sent.get(5).authorName());
    }

    @Test
    void defaultGameRuleCheckerFailsOpenSafelyWhenPaperRegistryUnavailable() {
        assertTrue(
                EventLogBukkitListener.readPaperBooleanGameRule(
                        worldProxy("world"), EventLogBukkitListener.RULE_SHOW_DEATH_MESSAGES));
        assertTrue(
                EventLogBukkitListener.readPaperBooleanGameRule(
                        worldProxy("world"),
                        EventLogBukkitListener.RULE_SHOW_ADVANCEMENT_MESSAGES));
    }

    @Test
    void recipeAdvancementSkipsBeforeSchedulingAsyncWork() {
        RecordingSender sender = new RecordingSender();
        EventLogService service =
                new EventLogService(
                        Logger.getAnonymousLogger(),
                        sender,
                        new EventLogConfig(LOG_CHANNEL, true, true, true, true, true, true));
        List<Runnable> scheduled = new CopyOnWriteArrayList<>();
        EventLogBukkitListener listener =
                new EventLogBukkitListener(service, scheduled::add, (w, k) -> true);

        Player p = playerProxy("fugubot1", UUID.randomUUID(), true, worldProxy("world"));
        Advancement recipe =
                advancementProxy("recipes/tools/wooden_pickaxe", Component.text("Recipe"), true);
        listener.onPlayerAdvancementDone(
                new PlayerAdvancementDoneEvent(p, recipe, Component.text("msg")));
        assertTrue(scheduled.isEmpty());
        assertTrue(sender.sent.isEmpty());
    }

    @Test
    void disabledConfigSkipsBeforeSchedulingAsyncWork() {
        RecordingSender sender = new RecordingSender();
        EventLogService service =
                new EventLogService(Logger.getAnonymousLogger(), sender, EventLogConfig.disabled());
        List<Runnable> scheduled = new CopyOnWriteArrayList<>();
        EventLogBukkitListener listener = new EventLogBukkitListener(service, scheduled::add);

        Player p = playerProxy("fugubot1", UUID.randomUUID(), true, worldProxy("world"));
        listener.onPlayerJoin(new PlayerJoinEvent(p, Component.text("joined")));
        listener.onPlayerQuit(
                new PlayerQuitEvent(
                        p, Component.text("left"), PlayerQuitEvent.QuitReason.DISCONNECTED));
        assertTrue(scheduled.isEmpty());
        assertTrue(sender.sent.isEmpty());
    }

    private static World worldProxy(String name) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) -> {
                            if ("getName".equals(method.getName())) {
                                return name;
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static Player playerProxy(String name, UUID uuid, boolean hasPlayedBefore, World world) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getName" -> { return name; }
                                case "getUniqueId" -> { return uuid; }
                                case "hasPlayedBefore" -> { return hasPlayedBefore; }
                                case "getWorld" -> { return world; }
                                default -> { return defaultValue(method.getReturnType()); }
                            }
                        });
    }

    private static Advancement advancementProxy(String keyPath, Component title, boolean announce) {
        NamespacedKey key = NamespacedKey.minecraft(keyPath);
        AdvancementDisplay display =
                (AdvancementDisplay)
                        Proxy.newProxyInstance(
                                AdvancementDisplay.class.getClassLoader(),
                                new Class<?>[] {AdvancementDisplay.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "title" -> { return title; }
                                        case "doesAnnounceToChat" -> { return announce; }
                                        default -> { return defaultValue(method.getReturnType()); }
                                    }
                                });
        return (Advancement)
                Proxy.newProxyInstance(
                        Advancement.class.getClassLoader(),
                        new Class<?>[] {Advancement.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getKey" -> { return key; }
                                case "getDisplay" -> { return display; }
                                default -> { return defaultValue(method.getReturnType()); }
                            }
                        });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        return 0;
    }
}
