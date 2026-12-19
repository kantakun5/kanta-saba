package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatProtocolCodec;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Server;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;

/**
 * B-275 実機検証で顕在化した非同期経路バグの回帰テスト。
 *
 * <p>SQLite ライタスレッド等の非メインスレッドから {@code pushImmediate} が呼ばれた場合、
 * {@code buildSnapshot} 内の Bukkit API が Paper AsyncCatcher で失敗していた。
 * 非メインスレッド時はスケジューラでメインスレッドへホップし、プラグイン無効化中・
 * スケジューラ拒否・スレッド判定例外時は例外を外へ出さないことを固定する。</p>
 */
class CombatCompanionBridgeMainThreadHopTest {

    /** runTask 呼び出しを記録する Scheduler スタブ。 */
    private static final class SchedulerStub {
        final AtomicInteger runTaskCalls = new AtomicInteger();
        final AtomicReference<Runnable> scheduled = new AtomicReference<>();
        final AtomicBoolean throwOnRunTask = new AtomicBoolean(false);

        BukkitScheduler asScheduler() {
            return (BukkitScheduler)
                    Proxy.newProxyInstance(
                            BukkitScheduler.class.getClassLoader(),
                            new Class<?>[] {BukkitScheduler.class},
                            (proxy, method, args) -> {
                                if ("runTask".equals(method.getName())) {
                                    runTaskCalls.incrementAndGet();
                                    if (throwOnRunTask.get()) {
                                        throw new IllegalStateException("scheduler rejected");
                                    }
                                    if (args != null && args.length >= 2 && args[1] instanceof Runnable r) {
                                        scheduled.set(r);
                                    }
                                    return null;
                                }
                                return defaultValue(method.getReturnType());
                            });
        }
    }

    /** Player スタブ（チャンネル未購読 = 本体は早期 return し buildSnapshot まで進まない）。 */
    private static final class PlayerStub {
        final UUID id = UUID.randomUUID();
        final AtomicInteger onlineChecks = new AtomicInteger();
        final AtomicInteger channelChecks = new AtomicInteger();

        Player asPlayer() {
            return (Player)
                    Proxy.newProxyInstance(
                            Player.class.getClassLoader(),
                            new Class<?>[] {Player.class},
                            (proxy, method, args) -> {
                                switch (method.getName()) {
                                    case "getUniqueId" -> {
                                        return id;
                                    }
                                    case "getName" -> {
                                        return "Tester";
                                    }
                                    case "isOnline" -> {
                                        onlineChecks.incrementAndGet();
                                        return true;
                                    }
                                    case "getListeningPluginChannels" -> {
                                        channelChecks.incrementAndGet();
                                        return Set.of();
                                    }
                                    case "getType" -> {
                                        return EntityType.PLAYER;
                                    }
                                    case "equals" -> {
                                        return proxy == args[0];
                                    }
                                    case "hashCode" -> {
                                        return id.hashCode();
                                    }
                                    default -> {
                                        return defaultValue(method.getReturnType());
                                    }
                                }
                            });
        }
    }

    private static Server stubServer(
            BukkitScheduler scheduler, AtomicBoolean primary, AtomicBoolean primaryThrows) {
        return (Server)
                Proxy.newProxyInstance(
                        Server.class.getClassLoader(),
                        new Class<?>[] {Server.class},
                        (proxy, method, args) -> {
                            if ("getScheduler".equals(method.getName())) {
                                return scheduler;
                            }
                            if ("isPrimaryThread".equals(method.getName())) {
                                if (primaryThrows.get()) {
                                    throw new IllegalStateException("test double cannot answer");
                                }
                                return primary.get();
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    /** フィールドだけを設定するための最小サブクラス（コンストラクタは呼ばない）。 */
    private static final class StubJavaPlugin extends JavaPlugin {}

    @SuppressWarnings("restriction")
    private static sun.misc.Unsafe unsafe() {
        try {
            java.lang.reflect.Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (sun.misc.Unsafe) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JavaPlugin stubPlugin(Server server, boolean enabled) {
        // JavaPlugin.isEnabled()/getServer() は final で、コンストラクタ自体も
        // サーバー未起動の単体テストでは InternalAPIBridge を要求して失敗するため、
        // インスタンスだけ生成して裏フィールドを設定する（テストダブル専用）。
        try {
            JavaPlugin plugin = (JavaPlugin) unsafe().allocateInstance(StubJavaPlugin.class);
            setPluginField(plugin, "server", server);
            setPluginField(plugin, "isEnabled", enabled);
            return plugin;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void setPluginField(Object target, String name, Object value) {
        Class<?> clazz = target.getClass();
        while (clazz != null) {
            try {
                java.lang.reflect.Field field = clazz.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException e) {
                clazz = clazz.getSuperclass();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("failed to set plugin field: " + name, e);
            }
        }
        throw new IllegalStateException("plugin field not found: " + name);
    }

    private static JavaPlugin stubPlugin(
            SchedulerStub scheduler, AtomicBoolean enabled, AtomicBoolean primary, AtomicBoolean primaryThrows) {
        return stubPlugin(
                stubServer(scheduler.asScheduler(), primary, primaryThrows), enabled.get());
    }

    private static CombatCompanionBridge bridge(JavaPlugin plugin) {
        // 本体ロジックは buildSnapshot 前の早期 return で止まるため、他依存は null でよい
        return new CombatCompanionBridge(
                plugin, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void nonMainThreadCallHopsToSchedulerWithoutTouchingPlayer() {
        SchedulerStub scheduler = new SchedulerStub();
        AtomicBoolean enabled = new AtomicBoolean(true);
        AtomicBoolean primary = new AtomicBoolean(false);
        AtomicBoolean primaryThrows = new AtomicBoolean(false);
        JavaPlugin plugin =
                stubPlugin(scheduler, enabled, primary, primaryThrows);
        CombatCompanionBridge bridge = bridge(plugin);
        PlayerStub playerStub = new PlayerStub();
        Player player = playerStub.asPlayer();

        bridge.pushImmediate(player, "");

        assertEquals(1, scheduler.runTaskCalls.get());
        assertNotNull(scheduler.scheduled.get());
        // ホップ前に Player の Bukkit API へ触っていない（AsyncCatcher 回避の要点）
        assertEquals(0, playerStub.onlineChecks.get());
        assertEquals(0, playerStub.channelChecks.get());

        // メインスレッドで再実行され、本体（チャンネル未購読で早期 return）が通る
        primary.set(true);
        scheduler.scheduled.get().run();
        assertEquals(1, playerStub.channelChecks.get());
        assertEquals(1, scheduler.runTaskCalls.get(), "メインスレッドでは再ホップしない");
    }

    @Test
    void mainThreadCallExecutesDirectlyWithoutHop() {
        SchedulerStub scheduler = new SchedulerStub();
        JavaPlugin plugin =
                stubPlugin(
                        scheduler,
                        new AtomicBoolean(true),
                        new AtomicBoolean(true),
                        new AtomicBoolean(false));
        PlayerStub playerStub = new PlayerStub();

        bridge(plugin).pushImmediate(playerStub.asPlayer(), "notice");

        assertEquals(0, scheduler.runTaskCalls.get());
        assertEquals(1, playerStub.channelChecks.get());
    }

    @Test
    void disabledPluginDoesNotHopAndDoesNotThrow() {
        SchedulerStub scheduler = new SchedulerStub();
        JavaPlugin plugin =
                stubPlugin(
                        scheduler,
                        new AtomicBoolean(false),
                        new AtomicBoolean(false),
                        new AtomicBoolean(false));
        PlayerStub playerStub = new PlayerStub();

        assertDoesNotThrow(() -> bridge(plugin).pushImmediate(playerStub.asPlayer(), ""));
        assertEquals(0, scheduler.runTaskCalls.get());
        assertEquals(1, playerStub.channelChecks.get(), "無効化中は従来どおり直接実行側へ倒れる");
    }

    @Test
    void schedulerRejectionIsSwallowed() {
        SchedulerStub scheduler = new SchedulerStub();
        scheduler.throwOnRunTask.set(true);
        JavaPlugin plugin =
                stubPlugin(
                        scheduler,
                        new AtomicBoolean(true),
                        new AtomicBoolean(false),
                        new AtomicBoolean(false));
        PlayerStub playerStub = new PlayerStub();

        assertDoesNotThrow(() -> bridge(plugin).pushImmediate(playerStub.asPlayer(), ""));
        assertEquals(1, scheduler.runTaskCalls.get());
        assertEquals(0, playerStub.channelChecks.get(), "拒否時は本体を実行せず無視する");
    }

    @Test
    void primaryThreadCheckFailureFallsBackToDirectExecution() {
        SchedulerStub scheduler = new SchedulerStub();
        JavaPlugin plugin =
                stubPlugin(
                        scheduler,
                        new AtomicBoolean(true),
                        new AtomicBoolean(false),
                        new AtomicBoolean(true));
        PlayerStub playerStub = new PlayerStub();

        assertDoesNotThrow(() -> bridge(plugin).pushImmediate(playerStub.asPlayer(), ""));
        assertEquals(0, scheduler.runTaskCalls.get());
        assertEquals(1, playerStub.channelChecks.get(), "判定例外時は従来どおり直接実行");
    }

    @Test
    void nullPlayerOnNonMainThreadOnlySchedulesHop() {
        SchedulerStub scheduler = new SchedulerStub();
        JavaPlugin plugin =
                stubPlugin(
                        scheduler,
                        new AtomicBoolean(true),
                        new AtomicBoolean(false),
                        new AtomicBoolean(false));
        CombatCompanionBridge bridge = bridge(plugin);

        assertDoesNotThrow(() -> bridge.pushImmediate(null, ""));
        assertEquals(1, scheduler.runTaskCalls.get());
        assertNotNull(scheduler.scheduled.get());
        assertTrue(
                CombatProtocolCodec.CHANNEL_STATE_S2C != null,
                "チャンネル定数が存在すること（本体の早期 return 条件）");
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
