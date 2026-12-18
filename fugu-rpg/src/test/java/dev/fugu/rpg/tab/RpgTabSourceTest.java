package dev.fugu.rpg.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabState;
import dev.fugu.rpg.LifetimeXpStore;
import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RpgTabSourceTest {
    private static final long NOW = 100_000L;
    private static final long TTL = 5_000L;

    @TempDir Path dir;

    private final AtomicLong clock = new AtomicLong(NOW);
    private LifetimeXpStore xp;
    private TabRpgPreferences preferences;
    private AfkTracker afk;
    private JobsTabCache cache;
    private UUID target;
    private UUID viewer;

    @BeforeEach
    void setUp() {
        xp = new LifetimeXpStore(dir.resolve("lifetime-xp.yml"), Logger.getGlobal());
        xp.load();
        preferences = new TabRpgPreferences(dir.resolve("tab-rpg.yml"), Logger.getGlobal());
        preferences.load();
        afk = new AfkTracker(300, clock::get);
        cache = new JobsTabCache();
        target = UUID.randomUUID();
        viewer = UUID.randomUUID();
    }

    private RpgTabSource source(boolean jobsPresent) {
        return new RpgTabSource(cache, jobsPresent, TTL, xp, afk, preferences, clock::get);
    }

    private static TabFieldValue field(TabDataSlice slice, TabFieldKind kind) {
        return slice.field(kind).orElseThrow();
    }

    @Test
    void nothingKnownIsUnknownNotZeroOrNotJoined() {
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.UNKNOWN, field(slice, TabFieldKind.JOBS_PRIMARY).state());
        assertEquals(TabState.UNKNOWN, field(slice, TabFieldKind.LIFETIME_XP).state());
        assertEquals(TabState.UNKNOWN, field(slice, TabFieldKind.AFK).state());
        assertFalse(field(slice, TabFieldKind.LIFETIME_XP).hasValue());
    }

    @Test
    void jobsPluginMissingIsUnavailable() {
        TabDataSlice slice = source(false).read(new TabQuery(viewer, target));
        assertEquals(TabState.UNAVAILABLE, field(slice, TabFieldKind.JOBS_PRIMARY).state());
        assertEquals(TabState.UNAVAILABLE, field(slice, TabFieldKind.JOBS_DETAIL).state());
    }

    @Test
    void jobsJoinedIsNoneNotUnavailable() {
        cache.put(target, JobsTabCache.Snapshot.ok(List.of(), NOW));
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.NONE, field(slice, TabFieldKind.JOBS_PRIMARY).state());
        assertEquals(TabState.NONE, field(slice, TabFieldKind.JOBS_DETAIL).state());
    }

    @Test
    void nameOnlyJobsrFallbackDoesNotInventALevel() {
        cache.put(
                target,
                JobsSnapshotBuilder.fromRead(
                        Optional.empty(),
                        Optional.of(List.of("Builder", "Miner")),
                        NOW));
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        TabFieldValue primary = field(slice, TabFieldKind.JOBS_PRIMARY);
        assertEquals(TabState.VISIBLE, primary.state());
        assertEquals("Builder", primary.text().orElseThrow());
        assertEquals(1L, field(slice, TabFieldKind.JOBS_DETAIL).number().orElseThrow());
    }

    @Test
    void jobsrNoneMeansNotJoinedByStateNotByDisplayString() {
        cache.put(
                target,
                JobsSnapshotBuilder.fromRead(
                        Optional.empty(),
                        JobsPapiConsistency.parseJobNames("None"),
                        NOW));
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.NONE, field(slice, TabFieldKind.JOBS_PRIMARY).state());
        assertEquals(TabState.NONE, field(slice, TabFieldKind.JOBS_DETAIL).state());
        assertFalse(field(slice, TabFieldKind.JOBS_PRIMARY).hasValue());
    }

    @Test
    void jobsLiteralDoesNotLeakIntoTheRow() {
        cache.put(
                target,
                JobsSnapshotBuilder.fromRead(
                        Optional.empty(),
                        JobsPapiConsistency.parseJobNames("%jobsr_user_jobs_clean%"),
                        NOW));
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.UNAVAILABLE, field(slice, TabFieldKind.JOBS_PRIMARY).state());
        assertFalse(field(slice, TabFieldKind.JOBS_PRIMARY).hasValue());
        assertTrue(field(slice, TabFieldKind.JOBS_PRIMARY).text().isEmpty());
    }

    @Test
    void representativeChoiceAndOtherCountAreVisible() {
        cache.put(
                target,
                JobsTabCache.Snapshot.ok(
                        List.of(
                                new JoinedJob("Miner", "MNR", 12),
                                new JoinedJob("Woodcutter", "WDC", 3),
                                new JoinedJob("Farmer", "FRM", 1)),
                        NOW));
        preferences.setRepresentativeJob(target, "Woodcutter");
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        TabFieldValue primary = field(slice, TabFieldKind.JOBS_PRIMARY);
        assertEquals(TabState.VISIBLE, primary.state());
        assertEquals("WDC Lv3", primary.text().orElseThrow());
        assertEquals(2L, field(slice, TabFieldKind.JOBS_DETAIL).number().orElseThrow());
    }

    @Test
    void failedJobsReadIsQuestionMarkNotDash() {
        cache.put(target, JobsTabCache.Snapshot.failed(NOW));
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.UNAVAILABLE, field(slice, TabFieldKind.JOBS_PRIMARY).state());
    }

    @Test
    void uncertainOrStaleJobsReadIsUnknown() {
        cache.put(target, JobsTabCache.Snapshot.uncertain(List.of(), NOW));
        TabDataSlice uncertain = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.UNKNOWN, field(uncertain, TabFieldKind.JOBS_PRIMARY).state());

        cache.put(target, JobsTabCache.Snapshot.ok(List.of(), NOW));
        clock.set(NOW + TTL + 1);
        TabDataSlice stale = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.UNKNOWN, field(stale, TabFieldKind.JOBS_PRIMARY).state());
    }

    @Test
    void viewerValuesNeverFillTheTargetRow() {
        cache.put(
                viewer,
                JobsTabCache.Snapshot.ok(List.of(new JoinedJob("Miner", "MNR", 5)), NOW));
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.UNKNOWN, field(slice, TabFieldKind.JOBS_PRIMARY).state());
    }

    @Test
    void lifetimeXpIsALongOnTheVisiblePath() {
        xp.add(target, 1_234_567L);
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        TabFieldValue value = field(slice, TabFieldKind.LIFETIME_XP);
        assertEquals(TabState.VISIBLE, value.state());
        assertEquals(1_234_567L, value.number().orElseThrow());
    }

    @Test
    void lifetimeXpOptOutCarriesNoValue() {
        xp.add(target, 42L);
        preferences.setLifetimeXpPublic(target, false);
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        TabFieldValue value = field(slice, TabFieldKind.LIFETIME_XP);
        assertEquals(TabState.HIDDEN, value.state());
        assertFalse(value.hasValue());
        assertTrue(value.text().isEmpty());
        assertTrue(value.number().isEmpty());
    }

    @Test
    void unknownXpIsNotReportedAsZero() {
        xp.add(target, 0L);
        // add(0) does not create a record; a player with no stored total is "not determined".
        TabDataSlice slice = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.UNKNOWN, field(slice, TabFieldKind.LIFETIME_XP).state());
    }

    @Test
    void afkIsSeparateFromUnknownAndCanBeOptedOut() {
        TabDataSlice unknown = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.UNKNOWN, field(unknown, TabFieldKind.AFK).state());

        afk.onJoin(target);
        clock.set(NOW + 300_000L);
        TabDataSlice afkSlice = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.VISIBLE, field(afkSlice, TabFieldKind.AFK).state());
        assertEquals("AFK", field(afkSlice, TabFieldKind.AFK).text().orElseThrow());

        preferences.setAfkPublic(target, false);
        TabDataSlice hidden = source(true).read(new TabQuery(viewer, target));
        assertEquals(TabState.HIDDEN, field(hidden, TabFieldKind.AFK).state());
        assertFalse(field(hidden, TabFieldKind.AFK).hasValue());
    }

    @Test
    void corruptPreferencesHideXpAndAfk() throws Exception {
        xp.add(target, 10L);
        afk.onJoin(target);
        Path brokenFile = dir.resolve("corrupt-tab.yml");
        java.nio.file.Files.writeString(brokenFile, "players: [broken\n");
        TabRpgPreferences broken = new TabRpgPreferences(brokenFile, Logger.getGlobal());
        broken.load();
        RpgTabSource source =
                new RpgTabSource(cache, true, TTL, xp, afk, broken, clock::get);
        TabDataSlice slice = source.read(new TabQuery(viewer, target));
        assertEquals(TabState.HIDDEN, field(slice, TabFieldKind.LIFETIME_XP).state());
        assertEquals(TabState.HIDDEN, field(slice, TabFieldKind.AFK).state());
        assertFalse(field(slice, TabFieldKind.LIFETIME_XP).hasValue());
        assertFalse(field(slice, TabFieldKind.AFK).hasValue());
    }
}
