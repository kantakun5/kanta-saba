package dev.fugu.rpg.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class JobsPapiCheckSettingsTest {

    @Test
    void defaultIsTenSeconds() {
        YamlConfiguration cfg = new YamlConfiguration();
        JobsPapiCheckSettings settings = JobsPapiCheckSettings.from(cfg);
        assertEquals(10, settings.value());
        assertTrue(settings.secondsBased());
        assertEquals(10, JobsPapiCheckSettings.defaults().value());
    }

    @Test
    void newKeyWinsOverOldKey() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("tab.jobs-papi-check-seconds", 7);
        cfg.set("tab.jobs-papi-check-ticks", 200);
        JobsPapiCheckSettings settings = JobsPapiCheckSettings.from(cfg);
        assertEquals(7, settings.value());
        assertTrue(settings.secondsBased());
    }

    @Test
    void oldKeyIsUsedWhenNewKeyAbsent() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("tab.jobs-papi-check-ticks", 42);
        JobsPapiCheckSettings settings = JobsPapiCheckSettings.from(cfg);
        assertEquals(42, settings.value());
        assertFalse(settings.secondsBased());
        assertTrue(settings.cyclesBased());
    }

    @Test
    void unsetZeroNegativeOrInvalidResolveToTenSeconds() {
        for (int value : new int[] {0, -1, -999}) {
            YamlConfiguration cfg = new YamlConfiguration();
            cfg.set("tab.jobs-papi-check-seconds", value);
            JobsPapiCheckSettings settings = JobsPapiCheckSettings.from(cfg);
            assertEquals(10, settings.value());
            assertTrue(settings.secondsBased());
        }
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("tab.jobs-papi-check-seconds", "not-a-number");
        assertEquals(10, JobsPapiCheckSettings.from(cfg).value());
        assertEquals(10, JobsPapiCheckSettings.from(new YamlConfiguration()).value());
    }

    @Test
    void oldKeyZeroOrInvalidResolvesToTenCycles() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("tab.jobs-papi-check-ticks", 0);
        JobsPapiCheckSettings settings = JobsPapiCheckSettings.from(cfg);
        assertEquals(10, settings.value());
        assertFalse(settings.secondsBased());
    }

    @Test
    void newKeyZeroDoesNotFallBackToOldKey() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("tab.jobs-papi-check-seconds", 0);
        cfg.set("tab.jobs-papi-check-ticks", 50);
        JobsPapiCheckSettings settings = JobsPapiCheckSettings.from(cfg);
        assertEquals(10, settings.value());
        assertTrue(settings.secondsBased());
    }

    @Test
    void sectionFormWorks() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("tab.jobs-papi-check-seconds", 12);
        org.bukkit.configuration.ConfigurationSection section = cfg.getConfigurationSection("tab");
        assertEquals(12, JobsPapiCheckSettings.from(section).value());
        assertTrue(JobsPapiCheckSettings.from(section).secondsBased());
    }

    @Test
    void mapFormWorks() {
        java.util.Map<String, Object> values = new java.util.HashMap<>();
        values.put("jobs-papi-check-ticks", 9);
        JobsPapiCheckSettings settings = JobsPapiCheckSettings.from(values);
        assertEquals(9, settings.value());
        assertFalse(settings.secondsBased());
    }

    @Test
    void largeValueIsPreserved() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("tab.jobs-papi-check-seconds", 100_000);
        assertEquals(100_000, JobsPapiCheckSettings.from(cfg).value());
    }

    @Test
    void tenSecondsConvertsToCycles() {
        JobsPapiCheckSettings settings = new JobsPapiCheckSettings(10, true);
        assertEquals(10, settings.intervalCycles(20));
        assertEquals(5, settings.intervalCycles(40));
        assertEquals(40, settings.intervalCycles(5));
    }

    @Test
    void oldKey200Stays200Cycles() {
        JobsPapiCheckSettings settings = new JobsPapiCheckSettings(200, false);
        assertEquals(200, settings.intervalCycles(20));
        assertEquals(200, settings.intervalCycles(40));
        assertEquals(200, settings.intervalCycles(5));
    }

    @Test
    void invalidNewKeyDefaultsToTenSecondsThenConverts() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("tab.jobs-papi-check-seconds", 0);
        JobsPapiCheckSettings settings = JobsPapiCheckSettings.from(cfg);
        assertEquals(10, settings.intervalCycles(20));
        assertEquals(5, settings.intervalCycles(40));
    }

    @Test
    void serviceChecksOnConvertedCycle() {
        for (int refreshTicks : new int[] {20, 40, 5}) {
            int cycles = new JobsPapiCheckSettings(10, true).intervalCycles(refreshTicks);
            FakeReader reader = new FakeReader();
            FakeConsistency consistency = new FakeConsistency();
            JobsTabCache cache = new JobsTabCache();
            JobsSnapshotService service =
                    new JobsSnapshotService(reader, cache, consistency, 5_000L, cycles, Logger.getAnonymousLogger());
            Player player = fakePlayer();
            List<Player> players = List.of(player);
            for (int i = 0; i < cycles - 1; i++) {
                service.refresh(players, 1_000L * (i + 1), true);
            }
            assertEquals(0, consistency.calls, "refreshTicks=" + refreshTicks);
            service.refresh(players, 1_000L * cycles, true);
            assertEquals(1, consistency.calls, "refreshTicks=" + refreshTicks);
        }
    }

    @Test
    void serviceKeepsOldKey200Cycles() {
        int cycles = new JobsPapiCheckSettings(200, false).intervalCycles(40);
        assertEquals(200, cycles);
        FakeReader reader = new FakeReader();
        FakeConsistency consistency = new FakeConsistency();
        JobsTabCache cache = new JobsTabCache();
        JobsSnapshotService service =
                new JobsSnapshotService(reader, cache, consistency, 5_000L, cycles, Logger.getAnonymousLogger());
        Player player = fakePlayer();
        List<Player> players = List.of(player);
        for (int i = 0; i < 199; i++) {
            service.refresh(players, 1_000L * (i + 1), true);
        }
        assertEquals(0, consistency.calls);
        service.refresh(players, 1_000L * 200, true);
        assertEquals(1, consistency.calls);
    }

    @Test
    void papiNotCalledOnPrimaryThreadFalse() {
        FakeReader reader = new FakeReader();
        FakeConsistency consistency = new FakeConsistency();
        JobsTabCache cache = new JobsTabCache();
        JobsSnapshotService service =
                new JobsSnapshotService(reader, cache, consistency, 5_000L, 10, Logger.getAnonymousLogger());
        Player player = fakePlayer();
        service.refresh(List.of(player), 1_000L, false);
        assertEquals(0, consistency.calls);
    }

    @Test
    void papiNotCalledEveryCycleWhenAgreed() {
        FakeReader reader = new FakeReader();
        FakeConsistency consistency = new FakeConsistency();
        JobsTabCache cache = new JobsTabCache();
        JobsSnapshotService service =
                new JobsSnapshotService(reader, cache, consistency, 5_000L, 3, Logger.getAnonymousLogger());
        Player player = fakePlayer();
        List<Player> players = List.of(player);
        for (int i = 0; i < 6; i++) {
            service.refresh(players, 1_000L * (i + 1), true);
        }
        assertEquals(2, consistency.calls);
    }

    private static Player fakePlayer() {
        UUID id = UUID.randomUUID();
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getUniqueId")) {
                        return id;
                    }
                    if (method.getName().equals("getName")) {
                        return "tester";
                    }
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) return false;
                    if (type == int.class) return 0;
                    if (type == long.class) return 0L;
                    if (type == double.class) return 0.0d;
                    if (type == float.class) return 0.0f;
                    if (type == short.class) return (short) 0;
                    if (type == byte.class) return (byte) 0;
                    if (type == char.class) return '\0';
                    return null;
                });
    }

    private static final class FakeReader implements JobsSnapshotService.Reader {
        @Override
        public boolean jobsPresent() {
            return true;
        }

        @Override
        public Optional<List<JoinedJob>> readJoinedJobs(Player player) {
            return Optional.of(List.of(new JoinedJob("Miner", "MNR", 5)));
        }
    }

    private static final class FakeConsistency implements JobsSnapshotService.PapiConsistency {
        int calls = 0;

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public Optional<List<String>> joinedJobNames(Player player) {
            calls++;
            return Optional.of(List.of("Miner"));
        }
    }
}
