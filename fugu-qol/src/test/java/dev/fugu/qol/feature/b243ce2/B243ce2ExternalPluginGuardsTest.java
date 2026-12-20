package dev.fugu.qol.feature.b243ce2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/** Guard bundle: Profile S class-load isolation, null owner handling, idempotent cleanup. */
class B243ce2ExternalPluginGuardsTest {

    static B243ce2FacilityProbe fakeProbe() {
        return new B243ce2FacilityProbe(
                new B243ce2FacilityProbe.Classifier() {
                    @Override
                    public Verdict classify(Location location, Player actor) {
                        return Verdict.UNOWNED;
                    }

                    @Override
                    public boolean isPlayerActionRestricted(Player player) {
                        return false;
                    }

                    @Override
                    public boolean isWorldGuardBuildDenied(Player player, Location location) {
                        return false;
                    }
                },
                () -> null);
    }

    @Test
    void publicSurfaceExposesNoLifeSkillOrApiTypes() {
        for (Class<?> type : List.of(
                B243ce2ExternalPluginGuards.class,
                B243ce2FacilityProbe.class,
                B243ce2SimpleCarryOnGuard.class,
                B243ce2ChestSorterGuard.class,
                B243ce2EnderchestProgressionGuard.class,
                B243ce2BigDoorsGuard.class,
                B243ce2CommandAndSignGuard.class,
                B243ce2TransientPermMask.class,
                B243ce2ExternalPluginGuards.SilentChestFallbackStub.class)) {
            List<String> offending = new ArrayList<>();
            for (Field field : type.getDeclaredFields()) {
                if (isApiType(field.getType())) {
                    offending.add(type.getSimpleName() + "." + field.getName());
                }
            }
            for (Method method : type.getDeclaredMethods()) {
                if (!Modifier.isPublic(method.getModifiers())) {
                    continue;
                }
                if (isApiType(method.getReturnType())) {
                    offending.add(type.getSimpleName() + "." + method.getName() + " return");
                }
                for (Class<?> param : method.getParameterTypes()) {
                    if (isApiType(param)) {
                        offending.add(type.getSimpleName() + "." + method.getName() + " param");
                    }
                }
            }
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                if (!Modifier.isPublic(constructor.getModifiers())) {
                    continue;
                }
                for (Class<?> param : constructor.getParameterTypes()) {
                    if (isApiType(param)) {
                        offending.add(type.getSimpleName() + " ctor param");
                    }
                }
            }
            assertTrue(offending.isEmpty(), type.getName() + " leaks API types: " + offending);
        }
    }

    private static boolean isApiType(Class<?> type) {
        return type != null && type.getName().startsWith("dev.fugu.api.");
    }

    @Test
    void lifeBridgeHelperIsPackagePrivateAndOnlyBridge() {
        assertFalse(Modifier.isPublic(B243ce2LifeBridgeHelper.class.getModifiers()),
                "the LifeSkillService bridge must stay package-private");
        // The helper itself is the single bridge: its methods use plain UUID/int signatures.
        for (Method method : B243ce2LifeBridgeHelper.class.getDeclaredMethods()) {
            assertFalse(
                    method.getReturnType().getName().startsWith("dev.fugu.api.skill.LifeSkillService")
                            && Modifier.isPublic(method.getModifiers()),
                    "helper must not export the service type publicly");
        }
    }

    @Test
    void registerRejectsNullOwnerBeforeTouchingBukkit() {
        assertThrows(
                IllegalArgumentException.class,
                () -> B243ce2ExternalPluginGuards.register(null));
    }

    @Test
    void bundleWithNullOwnerStillCleansUpIdempotently() {
        B243ce2FacilityProbe probe = fakeProbe();
        B243ce2ExternalPluginGuards guards = new B243ce2ExternalPluginGuards(null, probe);
        assertSame(probe, guards.facilityProbe());

        // Unregistered listeners + never-attached masks: cleanup is a safe no-op, twice.
        guards.cleanup();
        guards.cleanup();

        // Null lifecycle events are ignored.
        guards.onPluginEnable(null);
        guards.onPluginDisable(null);
    }

    @Test
    void bundleCreatedFromDefaultProbeIsCleanable() {
        B243ce2ExternalPluginGuards guards = new B243ce2ExternalPluginGuards(null, null);
        assertEquals(Verdict.UNKNOWN, guards.facilityProbe().classify(null, null),
                "default probe fails closed on a null location (live lookup without a server)");
        guards.cleanup();
    }

    /** Fake InteractionVisualizer main class: {@code openinv} starts enabled. */
    public static final class FakeIvMain {
        public static Boolean openinv = Boolean.TRUE;
    }

    /** Fake InteractionVisualizer {@code OpenInvUtils} with the two stub target fields. */
    static final class FakeIvOpenInvUtils {
        private static Object openInvInstance;
        private static Method getSilentContainerStatusMethod;

        static void resetForTest() {
            openInvInstance = null;
            getSilentContainerStatusMethod = null;
        }

        static Object installedInstance() {
            return openInvInstance;
        }

        static Method installedMethod() {
            return getSilentContainerStatusMethod;
        }

        /** Mirrors InteractionVisualizer's reflective silent-chest dispatch. */
        static boolean invokeSilentContainerStatus(OfflinePlayer player) throws Exception {
            Object instance = openInvInstance;
            Method method = getSilentContainerStatusMethod;
            if (instance == null || method == null) {
                throw new NullPointerException("fallback stub not installed");
            }
            Object result = method.invoke(instance, player);
            return Boolean.TRUE.equals(result);
        }
    }

    /** Fake INFIE03 OpenInv: neither lishid silent-chest method exists. */
    public static final class FakeInfieOpenInv {
    }

    /** Fake lishid-compatible OpenInv: provides {@code getSilentContainerStatus}. */
    public static final class FakeLishidOpenInv {
        public boolean getSilentContainerStatus(OfflinePlayer player) {
            return false;
        }
    }

    private static void resetInteractionVisualizerFakes() {
        FakeIvMain.openinv = Boolean.TRUE;
        FakeIvOpenInvUtils.resetForTest();
    }

    @Test
    void interactionVisualizerIncompatibleOpenInvIsNeutralized() throws Exception {
        resetInteractionVisualizerFakes();

        boolean applied = B243ce2ExternalPluginGuards.applyInteractionVisualizerOpenInvCompatibility(
                FakeIvMain.class, FakeIvOpenInvUtils.class, FakeInfieOpenInv.class);

        assertTrue(applied);
        assertSame(Boolean.FALSE, FakeIvMain.openinv);
        assertTrue(FakeIvOpenInvUtils.installedInstance()
                instanceof B243ce2ExternalPluginGuards.SilentChestFallbackStub);
        assertFalse(FakeIvOpenInvUtils.invokeSilentContainerStatus(null));
    }

    @Test
    void interactionVisualizerCompatibleOpenInvIsLeftUnchanged() {
        resetInteractionVisualizerFakes();

        boolean applied = B243ce2ExternalPluginGuards.applyInteractionVisualizerOpenInvCompatibility(
                FakeIvMain.class, FakeIvOpenInvUtils.class, FakeLishidOpenInv.class);

        assertFalse(applied);
        assertSame(Boolean.TRUE, FakeIvMain.openinv);
        assertNull(FakeIvOpenInvUtils.installedInstance());
        assertNull(FakeIvOpenInvUtils.installedMethod());
    }
}
