package dev.fugu.playerux.plaza;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.plaza.PlazaAvailabilitySpi;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.World;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-316 Lane A1: 所有 UID 照会（{@code isOwnedPlazaWorld(UUID)}）の Fail-Closed 契約と、
 * ランタイム利用不可時も SPI 登録・所有保護を維持する挙動（計画監査 P2-1）の単体検証。
 * Bukkit サーバーなしで実行するため、{@code World} は {@link Proxy} で生成する。
 */
class PlazaWorldServiceOwnershipTest {

    @BeforeAll
    static void silenceLogger() {
        Logger.getLogger(PlazaStore.class.getName()).setUseParentHandlers(false);
        Logger.getLogger(PlazaOwnershipStore.class.getName()).setUseParentHandlers(false);
    }

    private static PlazaStore plazaStore(Path dir) {
        return new PlazaStore(dir.resolve("plaza.yml"));
    }

    private static PlazaOwnershipStore ownershipStore(Path dir) {
        return new PlazaOwnershipStore(dir.resolve("plaza-ownership.yml"), 1, 1);
    }

    private static PlazaConfig enabledConfig() {
        return new PlazaConfig(true, "fugu_hub", 60L, 10_000L, true, true);
    }

    private static World fakeWorld(String name, UUID uid) {
        InvocationHandler handler = (proxy, method, args) -> {
            String methodName = method.getName();
            if ("getUID".equals(methodName) || "getUniqueId".equals(methodName)) {
                return uid;
            }
            if ("getName".equals(methodName)) {
                return name;
            }
            if ("equals".equals(methodName)) {
                return proxy == args[0];
            }
            if ("hashCode".equals(methodName)) {
                return System.identityHashCode(proxy);
            }
            if ("toString".equals(methodName)) {
                return "FakeWorld[" + name + "," + uid + "]";
            }
            return defaultValue(method.getReturnType());
        };
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(), new Class<?>[] {World.class}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return (char) 0;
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
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        return null;
    }

    @Test
    void defaultSpiIsOwnedPlazaWorldAlwaysFalse() {
        PlazaAvailabilitySpi spi = new PlazaAvailabilitySpi() {
            @Override
            public boolean isPlazaAvailable() {
                return false;
            }

            @Override
            public boolean isPlazaAvailableFor(UUID playerId) {
                return false;
            }
        };
        assertFalse(spi.isOwnedPlazaWorld(null));
        assertFalse(spi.isOwnedPlazaWorld(UUID.randomUUID()));
    }

    @Test
    void disabledOrNotStartedReturnsFalseForEveryQuery(@TempDir Path dir) {
        try (PlazaStore plazaStore = plazaStore(dir)) {
            PlazaWorldService service = new PlazaWorldService(
                    null, PlazaConfig.defaults(), plazaStore, ownershipStore(dir));
            assertFalse(service.isOwnedPlazaWorld((UUID) null));
            assertFalse(service.isOwnedPlazaWorld(UUID.randomUUID()));
            assertFalse(service.isOwnedPlazaWorld((World) null));
            assertFalse(service.isPlazaAvailable());
        }
    }

    @Test
    void haltedUnknownWorldSameNameReturnsFalse(@TempDir Path dir) {
        try (PlazaStore plazaStore = plazaStore(dir)) {
            PlazaOwnershipStore ownershipStore = ownershipStore(dir);
            assertEquals(PlazaOwnershipStore.StartupVerdict.HALTED_UNOWNED_OR_CORRUPT,
                    ownershipStore.inspectBeforeWorldLoad(true));
            PlazaWorldService service = new PlazaWorldService(
                    null, enabledConfig(), plazaStore, ownershipStore);
            UUID candidateUid = UUID.randomUUID();
            World sameName = fakeWorld("fugu_hub", candidateUid);
            assertFalse(service.isOwnedPlazaWorld(candidateUid));
            assertFalse(service.isOwnedPlazaWorld(sameName));
            assertFalse(service.isOwnedPlazaWorld((UUID) null));
            assertFalse(service.isPlazaAvailable());
        }
    }

    @Test
    void ownedWorldProtectedAcrossRuntimeUnavailableUntilShutdown(@TempDir Path dir)
            throws Exception {
        try (PlazaStore plazaStore = plazaStore(dir)) {
            PlazaOwnershipStore ownershipStore = ownershipStore(dir);
            assertEquals(PlazaOwnershipStore.StartupVerdict.CREATE_NEW_ALLOWED,
                    ownershipStore.inspectBeforeWorldLoad(false));
            UUID ownedUid = UUID.randomUUID();
            UUID otherUid = UUID.randomUUID();
            assertTrue(ownershipStore.recordNewlyCreatedWorld("fugu_hub", ownedUid, 1, 1));

            World world = fakeWorld("fugu_hub", ownedUid);
            World wrongNameWorld = fakeWorld("not_fugu_hub", ownedUid);
            PlazaWorldService service = new PlazaWorldService(
                    null, enabledConfig(), plazaStore, ownershipStore);
            service.attachVerifiedWorldForTest(world, ownedUid, true);

            assertTrue(service.isPlazaAvailable());
            assertTrue(service.isOwnedPlazaWorld(ownedUid));
            assertFalse(service.isOwnedPlazaWorld(otherUid));
            assertFalse(service.isOwnedPlazaWorld((UUID) null));
            assertTrue(service.isOwnedPlazaWorld(world));
            assertFalse(service.isOwnedPlazaWorld(wrongNameWorld));
            assertTrue(service.isServiceRegisteredForTest());

            // PlazaStore を不健全化する (.halted ラッチ作成 + 再ロードで isHealthy が false になる)。
            Files.writeString(plazaStore.haltedPath(), "test halt\n", StandardCharsets.UTF_8);
            plazaStore.load();
            assertFalse(plazaStore.isHealthy());

            service.onRuntimeUnavailable("store unhealthy");
            assertFalse(service.isPlazaAvailable(), "可用性は false へ縮退する");
            assertTrue(service.isServiceRegisteredForTest(),
                    "SPI 登録は維持され所有 UID 保護照会が残る");
            assertTrue(service.isOwnedPlazaWorld(ownedUid), "建築保護は維持される");

            service.shutdown();
            assertFalse(service.isServiceRegisteredForTest());
            assertFalse(service.isOwnedPlazaWorld(ownedUid));
            assertFalse(service.isPlazaAvailable());
        }
    }
}
