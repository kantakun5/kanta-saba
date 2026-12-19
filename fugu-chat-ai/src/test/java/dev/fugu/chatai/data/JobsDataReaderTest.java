package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class JobsDataReaderTest {

    private static final UUID PLAYER_ID = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @Test
    void hunterAliasesMatchProductNames() {
        assertTrue(JobsDataReader.isHunter("Hunter"));
        assertTrue(JobsDataReader.isHunter("ハンター"));
        assertTrue(JobsDataReader.isHunter("狩人"));
        assertTrue(JobsDataReader.isHunter(" hunter "));
        assertFalse(JobsDataReader.isHunter("Miner"));
        assertFalse(JobsDataReader.isHunter(""));
        assertFalse(JobsDataReader.isHunter(null));
        assertEquals("hunter", JobsDataReader.normalizeJobName(" Hunter "));
    }

    /** Minimal reflective stand-ins for Jobs Reborn progression objects. */
    public static final class FakeJob {
        private final String name;
        private final String shortName;

        public FakeJob(String name, String shortName) {
            this.name = name;
            this.shortName = shortName;
        }

        public String getName() {
            return name;
        }

        public String getShortName() {
            return shortName;
        }
    }

    public static final class FakeProgression {
        private final FakeJob job;
        private final long level;
        private final long experience;
        private final long maxExperience;

        public FakeProgression(
                String name, long level, long experience, long maxExperience) {
            this.job = new FakeJob(name, "");
            this.level = level;
            this.experience = experience;
            this.maxExperience = maxExperience;
        }

        public FakeJob getJob() {
            return job;
        }

        public long getLevel() {
            return level;
        }

        public long getExperience() {
            return experience;
        }

        public long getMaxExperience() {
            return maxExperience;
        }
    }

    @Test
    void mapsValidProgressionsWithRemainingOnlyWhenBelowMax() throws Exception {
        List<JobsDataReader.ExtendedJob> jobs =
                JobsDataReader.mapProgressions(
                                List.<Object>of(
                                        new FakeProgression("Hunter", 3L, 40L, 100L),
                                        new FakeProgression("Miner", 1L, 100L, 100L),
                                        new FakeProgression("Farmer", 2L, 10L, -1L)))
                        .orElseThrow();
        assertEquals(3, jobs.size());
        assertEquals(Long.valueOf(60L), jobs.get(0).remaining());
        assertEquals(3L, jobs.get(0).level());
        assertEquals(null, jobs.get(1).remaining(), "maxed remaining must stay unconfirmed");
        assertEquals(null, jobs.get(2).remaining(), "unreadable max must stay unconfirmed");
        assertEquals(2L, jobs.get(2).level());
        assertEquals(10L, jobs.get(2).experience());
    }

    @Test
    void unreadableSentinelsFailWholeMappingClosed() throws Exception {
        // Patrol C-4: a -1 level/experience sentinel must never become level 0 / XP 0,
        // and one bad progression invalidates the whole read (readAll -> null).
        assertTrue(
                JobsDataReader.mapProgressions(
                                List.<Object>of(new FakeProgression("Hunter", -1L, 40L, 100L)))
                        .isEmpty());
        assertTrue(
                JobsDataReader.mapProgressions(
                                List.<Object>of(new FakeProgression("Hunter", 3L, -1L, 100L)))
                        .isEmpty());
        assertTrue(
                JobsDataReader.mapProgressions(
                                List.<Object>of(
                                        new FakeProgression("Miner", 1L, 0L, 100L),
                                        new FakeProgression("Hunter", -1L, 40L, 100L)))
                        .isEmpty());
        // An answered-empty progression list stays distinguishable from unavailable.
        Optional<List<JobsDataReader.ExtendedJob>> empty =
                JobsDataReader.mapProgressions(List.of());
        assertTrue(empty.isPresent());
        assertTrue(empty.get().isEmpty());
    }

    @Test
    void absentJobsPluginReportsUnavailableNotZero() {
        // No Bukkit server is attached in unit tests, so Jobs must read as unavailable.
        JobsDataReader reader = new JobsDataReader();
        assertNull(reader.readAll(null));
        assertTrue(reader.readHunter(null).isEmpty());
        assertNull(reader.readAll(fakePlayer()));
        assertTrue(reader.readHunter(fakePlayer()).isEmpty());
    }

    static Player fakePlayer() {
        return (Player)
                Proxy.newProxyInstance(
                        JobsDataReaderTest.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            if ("getUniqueId".equals(method.getName())) {
                                return PLAYER_ID;
                            }
                            Class<?> returnType = method.getReturnType();
                            if (returnType == boolean.class) {
                                return false;
                            }
                            if (returnType.isPrimitive()) {
                                return 0;
                            }
                            return null;
                        });
    }
}
