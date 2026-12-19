package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.rpg.jobskill.EncounterGate;
import dev.fugu.rpg.jobskill.JobSkillModes;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import com.google.common.base.Function;
import com.google.common.base.Functions;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageModifier;
import org.bukkit.event.entity.EntityEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code HuntListener.onBossIncoming} の倍率デバッグ出力。
 * {@code hunt.debug-log} が false のときは出ず、有効なときだけ
 * {@code hunt debug stance incoming multiplier=1.5} が1行出ることを固定する。
 */
class HuntIncomingDebugTest {

    @TempDir Path tempDir;

    private static final class TestPlugin extends JavaPlugin {
        private YamlConfiguration config;
        private Logger logger;

        @Override
        public YamlConfiguration getConfig() {
            return config;
        }

        @Override
        public Logger getLogger() {
            return logger;
        }
    }

    private static final class CapturingHandler extends Handler {
        private final List<String> messages = new ArrayList<>();

        @Override
        public void publish(LogRecord record) {
            messages.add(record.getMessage());
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
    }

    private TestPlugin allocateTestPlugin(CapturingHandler handler) {
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field field = unsafeType.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
            TestPlugin plugin = (TestPlugin) allocate.invoke(unsafe, TestPlugin.class);
            Field dataFolderField = JavaPlugin.class.getDeclaredField("dataFolder");
            dataFolderField.setAccessible(true);
            dataFolderField.set(plugin, tempDir.toFile());
            plugin.config = new YamlConfiguration();
            Logger logger = Logger.getLogger("HuntIncomingDebugTest-" + UUID.randomUUID());
            logger.setUseParentHandlers(false);
            logger.setLevel(Level.ALL);
            logger.addHandler(handler);
            plugin.logger = logger;
            return plugin;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Failed to allocate TestPlugin", ex);
        }
    }

    private static LivingEntity bossEntityProxy() {
        return (LivingEntity)
                Proxy.newProxyInstance(
                        HuntIncomingDebugTest.class.getClassLoader(),
                        new Class<?>[] {LivingEntity.class},
                        (proxy, method, args) -> {
                            if ("getScoreboardTags".equals(method.getName())) {
                                return Set.of(HuntSpawner.BOSS_TAG);
                            }
                            return defaultValue(method.getReturnType());
                        });
    }

    private static Entity damagerProxy() {
        return (Entity)
                Proxy.newProxyInstance(
                        HuntIncomingDebugTest.class.getClassLoader(),
                        new Class<?>[] {Entity.class},
                        (proxy, method, args) -> defaultValue(method.getReturnType()));
    }

    // Paper の EntityDamageByEntityEvent コンストラクタは RegistryAccess を要求するため、
    // Unsafe で確保し modifiers 等のフィールドだけを設定する（単体環境向け）。
    private static EntityDamageByEntityEvent newDamageEvent(double damage) {
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
            theUnsafe.setAccessible(true);
            Object unsafe = theUnsafe.get(null);
            Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
            EntityDamageByEntityEvent event =
                    (EntityDamageByEntityEvent) allocate.invoke(unsafe, EntityDamageByEntityEvent.class);

            Field entityField = EntityEvent.class.getDeclaredField("entity");
            entityField.setAccessible(true);
            entityField.set(event, bossEntityProxy());

            Field damagerField = EntityDamageByEntityEvent.class.getDeclaredField("damager");
            damagerField.setAccessible(true);
            damagerField.set(event, damagerProxy());

            Map<DamageModifier, Double> modifiers = new EnumMap<>(DamageModifier.class);
            modifiers.put(DamageModifier.BASE, damage);
            Map<DamageModifier, Double> originals = new EnumMap<>(DamageModifier.class);
            originals.put(DamageModifier.BASE, damage);
            Map<DamageModifier, Function<? super Double, Double>> functions =
                    new EnumMap<>(DamageModifier.class);
            functions.put(DamageModifier.BASE, Functions.identity());
            setField(event, "modifiers", modifiers);
            setField(event, "originals", originals);
            setField(event, "modifierFunctions", functions);
            return event;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to allocate damage event", ex);
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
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
            return 0.0d;
        }
        return null;
    }

    private static void installBrokenActive(HuntService hunt, UUID bossId, AtomicLong mono)
            throws Exception {
        HuntBossKit kit =
                new HuntBossKit(null, null, "incoming-debug-test", bossId, List.of(), id -> true, HuntKitKind.NIKILLUM);
        kit.stanceBridge().setClock(mono::get, () -> mono.get() * 1_000_000L);
        // 弱点25連打で崩しに入れる。
        for (int i = 0; i < 25; i++) {
            kit.stanceBridge().applyHit(true, 1.0, mono.get());
        }
        assertTrue(kit.stanceBridge().isBroken(mono.get()));

        Class<?> activeClass = Class.forName("dev.fugu.rpg.hunt.HuntService$Active");
        Constructor<?> ctor =
                activeClass.getDeclaredConstructor(
                        String.class,
                        UUID.class,
                        List.class,
                        long.class,
                        HuntBossKit.class,
                        HuntVirtualHealthPool.class,
                        AshvaldCompanionBridge.class);
        ctor.setAccessible(true);
        Object active = ctor.newInstance("incoming-debug-test", bossId, List.of(), mono.get(), kit, null, null);
        Field activeField = HuntService.class.getDeclaredField("active");
        activeField.setAccessible(true);
        activeField.set(hunt, active);
    }

    @Test
    void incomingMultiplierDebugLineOnlyWhenDebugLogEnabledAndMultiplierNotOne() throws Exception {
        CapturingHandler handler = new CapturingHandler();
        TestPlugin plugin = allocateTestPlugin(handler);
        HuntService hunt = new HuntService(plugin, new EncounterGate(), new JobSkillModes(plugin));
        HuntListener listener = new HuntListener(hunt);
        AtomicLong mono = new AtomicLong(1_000L);
        installBrokenActive(hunt, UUID.randomUUID(), mono);

        // debug-log 既定 false: 倍率は適用されるがログは出ない。
        EntityDamageByEntityEvent off = newDamageEvent(10.0d);
        listener.onBossIncoming(off);
        assertEquals(15.0d, off.getDamage(), 1.0e-9d);
        assertTrue(handler.messages.isEmpty(), handler.messages.toString());

        // debug-log true: 既存プレフィックス付きで1行出る。
        plugin.config.set("hunt.debug-log", true);
        EntityDamageByEntityEvent on = newDamageEvent(10.0d);
        listener.onBossIncoming(on);
        assertEquals(15.0d, on.getDamage(), 1.0e-9d);
        assertEquals(List.of("hunt debug stance incoming multiplier=1.5"), handler.messages);

        // 倍率1.0（崩し＋ロック終了後）はログなし・ダメージ不変。
        mono.set(1_000L + 3_000L + 20_000L);
        EntityDamageByEntityEvent normal = newDamageEvent(10.0d);
        listener.onBossIncoming(normal);
        assertEquals(10.0d, normal.getDamage(), 1.0e-9d);
        assertEquals(1, handler.messages.size());
    }
}
