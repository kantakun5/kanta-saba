package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.rewards.RewardGrantService;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;

/** B-133: achievement payouts are survival / adventure only. */
final class AchievementRewardGameModeTest {
    @Test
    void onlySurvivalAndAdventureAreEligible() {
        assertTrue(AchievementRewardService.isEligibleGameMode(GameMode.SURVIVAL));
        assertTrue(AchievementRewardService.isEligibleGameMode(GameMode.ADVENTURE));
        assertFalse(AchievementRewardService.isEligibleGameMode(GameMode.CREATIVE));
        assertFalse(AchievementRewardService.isEligibleGameMode(GameMode.SPECTATOR));
        assertFalse(AchievementRewardService.isEligibleGameMode(null));
    }

    @Test
    void payoutIsSkippedOnlyOutsideSurvivalAndAdventure() {
        assertFalse(AchievementRewardService.shouldSkipPayout(player(GameMode.SURVIVAL)));
        assertFalse(AchievementRewardService.shouldSkipPayout(player(GameMode.ADVENTURE)));
        assertTrue(AchievementRewardService.shouldSkipPayout(player(GameMode.CREATIVE)));
        assertTrue(AchievementRewardService.shouldSkipPayout(player(GameMode.SPECTATOR)));
        assertTrue(AchievementRewardService.shouldSkipPayout(null));
    }

    /**
     * B-133 P2-01 regression: a player who joins in SURVIVAL, starts the backfill, then switches to
     * CREATIVE mid-way must not receive the remaining batches (nor any later grant).
     */
    @Test
    void backfillStopsWhenGameModeChangesMidway() throws Exception {
        AtomicReference<GameMode> mode = new AtomicReference<>(GameMode.SURVIVAL);
        AtomicInteger grants = new AtomicInteger();
        AtomicInteger grantsAfterSwitch = new AtomicInteger();
        UUID playerId = UUID.randomUUID();

        Map<String, AchievementRewardConfig.RewardSpec> rewards = new LinkedHashMap<>();
        List<Advancement> advancements = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String key = String.format("minecraft:story/b133_backfill_%02d", i);
            rewards.put(key, new AchievementRewardConfig.RewardSpec(1000L, null, 0));
            advancements.add(advancement(key));
        }
        AchievementRewardConfig config = new AchievementRewardConfig(rewards);
        Player player = backfillPlayer(playerId, mode);

        Field serverField = Bukkit.class.getDeclaredField("server");
        serverField.setAccessible(true);
        Object previousServer = serverField.get(null);
        Server server = server(playerId, player, advancements);
        serverField.set(null, server);
        try {
            AchievementRewardService service =
                    new AchievementRewardService(
                            plugin(server),
                            currency(grants, grantsAfterSwitch, mode),
                            new RewardGrantService(
                                    proxy(OperationService.class, (method, args) -> null)),
                            new ControlContext(new DeploymentId("test-deployment"), 1L),
                            new CurrencyId("fugu_coin"),
                            2,
                            config,
                            Logger.getLogger("b133-backfill"));

            service.syncCompletedRewards(player);

            // First batch is 8; the remaining 12 must be aborted after the CREATIVE switch.
            assertEquals(8, grants.get());
            assertEquals(0, grantsAfterSwitch.get());
            assertFalse(
                    service.onAdvancementDone(player, "minecraft:story/b133_backfill_00").granted());
            assertEquals(8, grants.get());
        } finally {
            serverField.set(null, previousServer);
        }
    }

    private static CurrencyService currency(
            AtomicInteger grants, AtomicInteger grantsAfterSwitch, AtomicReference<GameMode> mode) {
        return proxy(
                CurrencyService.class,
                (method, args) -> {
                    if (!"postSourceReward".equals(method.getName())) {
                        return null;
                    }
                    if (!AchievementRewardService.isEligibleGameMode(mode.get())) {
                        grantsAfterSwitch.incrementAndGet();
                    }
                    int n = grants.incrementAndGet();
                    if (n == 8) {
                        // Simulate the player switching to CREATIVE between backfill batches.
                        mode.set(GameMode.CREATIVE);
                    }
                    return CurrencyService.PostingResult.committed(new OperationId("op-" + n), false);
                });
    }

    private static Player backfillPlayer(UUID id, AtomicReference<GameMode> mode) {
        AdvancementProgress done =
                proxy(AdvancementProgress.class, (method, args) -> "isDone".equals(method.getName()));
        return proxy(
                Player.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getUniqueId" -> id;
                            case "getName" -> "Backfill";
                            case "isOnline" -> true;
                            case "getGameMode" -> mode.get();
                            case "getAdvancementProgress" -> done;
                            default -> null;
                        });
    }

    private static Advancement advancement(String key) {
        NamespacedKey namespacedKey = NamespacedKey.fromString(key);
        return proxy(
                Advancement.class,
                (method, args) -> "getKey".equals(method.getName()) ? namespacedKey : null);
    }

    private static Server server(
            UUID playerId, Player player, List<Advancement> advancements) {
        BukkitScheduler scheduler =
                proxy(
                        BukkitScheduler.class,
                        (method, args) ->
                                switch (method.getName()) {
                                    case "runTask",
                                            "runTaskAsynchronously",
                                            "runTaskLater",
                                            "runTaskLaterAsynchronously" -> {
                                        if (args.length >= 2 && args[1] instanceof Runnable task) {
                                            task.run();
                                        }
                                        yield dummyTask();
                                    }
                                    default -> null;
                                });
        return proxy(
                Server.class,
                (method, args) ->
                        switch (method.getName()) {
                            case "getPlayer" -> args.length == 1
                                            && args[0] instanceof UUID id
                                            && id.equals(playerId)
                                    ? player
                                    : null;
                            case "getScheduler" -> scheduler;
                            case "advancementIterator" -> advancements.iterator();
                            case "getLogger" -> Logger.getLogger("b133-test-server");
                            default -> null;
                        });
    }

    private static Plugin plugin(Server server) {
        // Only Plugin#getServer() is used by the service.
        return proxy(
                Plugin.class,
                (method, args) -> "getServer".equals(method.getName()) ? server : null);
    }

    private static Player player(GameMode gameMode) {
        UUID id = UUID.randomUUID();
        return (Player)
                Proxy.newProxyInstance(
                        AchievementRewardGameModeTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getName" -> "Tester";
                                    case "getGameMode" -> gameMode;
                                    default -> null;
                                });
    }

    private static BukkitTask dummyTask() {
        return proxy(BukkitTask.class, (method, args) -> null);
    }

    private static <T> T proxy(Class<T> type, BiFunction<Method, Object[], Object> handler) {
        return type.cast(
                Proxy.newProxyInstance(
                        AchievementRewardGameModeTest.class.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            if (method.getDeclaringClass() == Object.class) {
                                return switch (method.getName()) {
                                    case "toString" -> "Test" + type.getSimpleName();
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    case "equals" -> proxy == args[0];
                                    default -> null;
                                };
                            }
                            Object result = handler.apply(method, args == null ? new Object[0] : args);
                            if (result != null) {
                                return result;
                            }
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) {
                                return false;
                            }
                            if (returnType == int.class) {
                                return 0;
                            }
                            if (returnType == long.class) {
                                return 0L;
                            }
                            return null;
                        }));
    }
}
