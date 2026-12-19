package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.guide.AdventureGuideSink;
import dev.fugu.api.guide.AdventureGuideSteps;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-287 guide hook: only a ledger-confirmed pull-history insert marks {@code ch6/gacha}
 * (single pulls at insert time, batch/multi pulls once at batch completion).
 */
class B287GuideHookTest {

    private static final class RecordingSink implements AdventureGuideSink {
        final List<String> events = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void markStep(UUID playerId, String stepId) {
            events.add(playerId + "|" + stepId);
        }
    }

    private static Object allocateInstance(Class<?> type) throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeType.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
        // Skips the JavaPlugin-dependent constructor; recordPullHistory only touches
        // the ledgerDb field set below (plugin is only used on the insert-failure log path).
        return allocate.invoke(unsafe, type);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object invokePrivate(Object target, String name, Class<?>[] types, Object... args)
            throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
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
        if (type == double.class) {
            return 0.0;
        }
        if (type == float.class) {
            return 0.0f;
        }
        return null;
    }

    private static Server stubServer(AdventureGuideSink sink) {
        ServicesManager servicesManager =
                (ServicesManager)
                        Proxy.newProxyInstance(
                                B287GuideHookTest.class.getClassLoader(),
                                new Class<?>[] {ServicesManager.class},
                                (proxy, method, args) -> {
                                    Object result =
                                            switch (method.getName()) {
                                                case "load" -> args != null
                                                        && args.length >= 1
                                                        && args[0] == AdventureGuideSink.class
                                                        ? sink
                                                        : null;
                                                case "toString" -> "StubServicesManager";
                                                case "hashCode" -> System.identityHashCode(proxy);
                                                case "equals" -> args != null
                                                        && args.length == 1
                                                        && proxy == args[0];
                                                default -> null;
                                            };
                                    return result != null
                                            ? result
                                            : defaultValue(method.getReturnType());
                                });
        return (Server)
                Proxy.newProxyInstance(
                        B287GuideHookTest.class.getClassLoader(),
                        new Class<?>[] {Server.class},
                        (proxy, method, args) -> {
                            Object result =
                                    switch (method.getName()) {
                                        case "getServicesManager" -> servicesManager;
                                        case "isPrimaryThread" -> true;
                                        case "toString" -> "StubServer";
                                        case "hashCode" -> System.identityHashCode(proxy);
                                        case "equals" -> args != null
                                                && args.length == 1
                                                && proxy == args[0];
                                        default -> null;
                                    };
                            return result != null ? result : defaultValue(method.getReturnType());
                        });
    }

    private static Object installBukkitServer(Server server) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        Object previous = field.get(null);
        field.set(null, server);
        return previous;
    }

    private static void restoreBukkitServer(Object previous) throws Exception {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, previous);
    }

    private static GachaLedgerDb openLedger(Path dir) {
        GachaLedgerDb db =
                new GachaLedgerDb(dir, Logger.getLogger("B287GuideHookTest"));
        db.startupInitialize(GachaLedgerDb.defaultYamlProbe(dir), null, false);
        return db;
    }

    private static GachaPullService serviceWithLedger(GachaLedgerDb db) throws Exception {
        GachaPullService service = (GachaPullService) allocateInstance(GachaPullService.class);
        setField(service, "ledgerDb", db);
        return service;
    }

    private static GachaLedgerDb.PullHistoryRow historyRow(UUID playerId, String source) {
        return new GachaLedgerDb.PullHistoryRow(
                "",
                playerId.toString(),
                0L,
                source,
                "COMMON",
                "DIAMOND_SWORD",
                "ダイヤモンドの剣",
                "minecraft:sharpness",
                "鋭利",
                5,
                "COMMON",
                false,
                false,
                false,
                false,
                "");
    }

    @Test
    void singlePullHistoryInsertMarksGuideStep(@TempDir Path dir) throws Exception {
        RecordingSink sink = new RecordingSink();
        UUID playerId = UUID.randomUUID();
        GachaLedgerDb db = openLedger(dir);
        try {
            GachaPullService service = serviceWithLedger(db);
            Object previousServer = installBukkitServer(stubServer(sink));
            try {
                invokePrivate(
                        service,
                        "recordPullHistory",
                        new Class<?>[] {GachaLedgerDb.PullHistoryRow.class},
                        historyRow(playerId, "TICKET"));
            } finally {
                restoreBukkitServer(previousServer);
            }
            assertEquals(1, db.countPullHistory(playerId.toString()));
            assertEquals(
                    List.of(playerId + "|" + AdventureGuideSteps.CH6_GACHA), sink.events);
        } finally {
            db.close();
        }
    }

    @Test
    void nonLedgerBackedPullDoesNotMarkGuideStep() throws Exception {
        RecordingSink sink = new RecordingSink();
        UUID playerId = UUID.randomUUID();
        GachaPullService service = (GachaPullService) allocateInstance(GachaPullService.class);
        Object previousServer = installBukkitServer(stubServer(sink));
        try {
            invokePrivate(
                    service,
                    "recordPullHistory",
                    new Class<?>[] {GachaLedgerDb.PullHistoryRow.class},
                    historyRow(playerId, "TICKET"));
        } finally {
            restoreBukkitServer(previousServer);
        }
        assertTrue(sink.events.isEmpty(), "no ledger confirmation must not mark the guide step");
    }

    @Test
    void batchHistoryMarksGuideStepOnceForWholeBatch(@TempDir Path dir) throws Exception {
        RecordingSink sink = new RecordingSink();
        UUID playerId = UUID.randomUUID();
        GachaLedgerDb db = openLedger(dir);
        try {
            GachaPullService service = serviceWithLedger(db);

            Class<?> rolledType = Class.forName("dev.fugu.gacha.GachaPullService$RolledPrize");
            Constructor<?> rolledCtor =
                    rolledType.getDeclaredConstructor(
                            GachaWireCodec.PullOutcome.class,
                            boolean.class,
                            ItemStack.class,
                            String.class,
                            String.class,
                            String.class);
            rolledCtor.setAccessible(true);
            GachaWireCodec.PullOutcome outcome =
                    new GachaWireCodec.PullOutcome(
                            "DIAMOND_SWORD", "ダイヤモンドの剣", "鋭利", 5, "COMMON", "COMMON",
                            false, false, false, "");
            Object rolled =
                    rolledCtor.newInstance(
                            outcome, false, null, "DIAMOND_SWORD", "", "minecraft:sharpness");

            Class<?> batchRollType = Class.forName("dev.fugu.gacha.GachaPullService$BatchRoll");
            Constructor<?> batchCtor =
                    batchRollType.getDeclaredConstructor(List.class, rolledType, Map.class);
            batchCtor.setAccessible(true);

            Object previousServer = installBukkitServer(stubServer(sink));
            try {
                Object emptyBatch = batchCtor.newInstance(List.of(), null, Map.of());
                invokePrivate(
                        service,
                        "recordBatchHistory",
                        new Class<?>[] {
                            UUID.class, batchRollType, String.class, GachaTicketItems.Rarity.class
                        },
                        playerId,
                        emptyBatch,
                        "MULTI",
                        GachaTicketItems.Rarity.COMMON);
                assertTrue(sink.events.isEmpty(), "an empty batch must not mark the guide step");

                Object batch = batchCtor.newInstance(List.of(rolled, rolled), null, Map.of());
                invokePrivate(
                        service,
                        "recordBatchHistory",
                        new Class<?>[] {
                            UUID.class, batchRollType, String.class, GachaTicketItems.Rarity.class
                        },
                        playerId,
                        batch,
                        "MULTI",
                        GachaTicketItems.Rarity.COMMON);
            } finally {
                restoreBukkitServer(previousServer);
            }
            assertEquals(2, db.countPullHistory(playerId.toString()));
            assertEquals(
                    List.of(playerId + "|" + AdventureGuideSteps.CH6_GACHA),
                    sink.events,
                    "a multi pull must mark the guide step exactly once");
        } finally {
            db.close();
        }
    }
}
