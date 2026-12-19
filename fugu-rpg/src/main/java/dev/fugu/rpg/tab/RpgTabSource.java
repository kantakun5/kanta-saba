package dev.fugu.rpg.tab;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.rpg.LifetimeXpStore;
import dev.fugu.rpg.jobskill.JobsMembership.JoinedJob;
import dev.fugu.rpg.tab.AfkTracker.Status;
import dev.fugu.rpg.tab.JobsTabCache.Snapshot;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * FuguRpg's read-only TAB provider: Jobs summary, lifetime XP, and Minecraft AFK.
 *
 * <p>Everything here is memory-only: Jobs comes from {@link JobsSnapshotService}'s main-thread
 * cache, XP from {@link LifetimeXpStore}, AFK from {@link AfkTracker}. No Bukkit lookup, no
 * reflection, no I/O. Detail-only values (lifetime XP) are masked to {@code HIDDEN} with no payload
 * when the player opted out.
 *
 * <p>States are intentionally distinct: Jobs missing/failed is {@code UNAVAILABLE} ({@code ?}),
 * Jobs empty is {@code NONE} ({@code —}), and "no snapshot yet" is {@code UNKNOWN}.
 */
public final class RpgTabSource implements TabDataSource {
    public static final String PROVIDER_ID = "rpg";

    private static final Set<TabFieldKind> KINDS =
            EnumSet.of(
                    TabFieldKind.AFK,
                    TabFieldKind.JOBS_PRIMARY,
                    TabFieldKind.JOBS_DETAIL,
                    TabFieldKind.LIFETIME_XP);

    private final JobsTabCache jobsCache;
    private final boolean jobsPresent;
    private final long jobsTtlMillis;
    private final LifetimeXpStore xpStore;
    private final AfkTracker afk;
    private final TabRpgPreferences preferences;
    private final LongSupplier clock;

    public RpgTabSource(
            JobsSnapshotService jobs,
            LifetimeXpStore xpStore,
            AfkTracker afk,
            TabRpgPreferences preferences,
            LongSupplier clock) {
        this(
                jobs.cache(),
                jobs.jobsPresent(),
                jobs.ttlMillis(),
                xpStore,
                afk,
                preferences,
                clock);
    }

    /** Test seam: no Bukkit-backed Jobs service is needed to exercise masking. */
    RpgTabSource(
            JobsTabCache jobsCache,
            boolean jobsPresent,
            long jobsTtlMillis,
            LifetimeXpStore xpStore,
            AfkTracker afk,
            TabRpgPreferences preferences,
            LongSupplier clock) {
        this.jobsCache = jobsCache;
        this.jobsPresent = jobsPresent;
        this.jobsTtlMillis = Math.max(0L, jobsTtlMillis);
        this.xpStore = xpStore;
        this.afk = afk;
        this.preferences = preferences;
        this.clock = clock;
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public Set<TabFieldKind> supportedKinds() {
        return KINDS;
    }

    @Override
    public TabDataSlice read(TabQuery query) {
        long now = Math.max(0L, clock.getAsLong());
        try {
            List<TabFieldValue> fields = new ArrayList<>(KINDS.size());
            addJobs(query, now, fields);
            fields.add(lifetimeXp(query, now));
            fields.add(afk(query, now));
            return new TabDataSlice(query, PROVIDER_ID, fields, now);
        } catch (RuntimeException ex) {
            // A provider must not throw into TAB/PAPI. Mask every kind instead of guessing.
            List<TabFieldValue> fallback = new ArrayList<>(KINDS.size());
            for (TabFieldKind kind : TabFieldKind.values()) {
                if (KINDS.contains(kind)) {
                    fallback.add(TabFieldValue.unavailable(kind, now));
                }
            }
            return new TabDataSlice(query, PROVIDER_ID, fallback, now);
        }
    }

    private void addJobs(TabQuery query, long now, List<TabFieldValue> fields) {
        if (!jobsPresent) {
            fields.add(TabFieldValue.unavailable(TabFieldKind.JOBS_PRIMARY, now));
            fields.add(TabFieldValue.unavailable(TabFieldKind.JOBS_DETAIL, now));
            return;
        }
        Optional<Snapshot> found = jobsCache.find(query.targetId(), now, jobsTtlMillis);
        if (found.isEmpty()) {
            // Online but not built yet, or the snapshot aged out. Not the same as "no job".
            fields.add(TabFieldValue.unknown(TabFieldKind.JOBS_PRIMARY, now));
            fields.add(TabFieldValue.unknown(TabFieldKind.JOBS_DETAIL, now));
            return;
        }
        Snapshot snapshot = found.get();
        if (snapshot.status() == JobsTabCache.ReadStatus.FAILED) {
            fields.add(TabFieldValue.unavailable(TabFieldKind.JOBS_PRIMARY, now));
            fields.add(TabFieldValue.unavailable(TabFieldKind.JOBS_DETAIL, now));
            return;
        }
        if (snapshot.status() == JobsTabCache.ReadStatus.UNCERTAIN) {
            fields.add(TabFieldValue.unknown(TabFieldKind.JOBS_PRIMARY, now));
            fields.add(TabFieldValue.unknown(TabFieldKind.JOBS_DETAIL, now));
            return;
        }
        List<JoinedJob> joined = snapshot.jobs();
        if (joined.isEmpty()) {
            fields.add(TabFieldValue.none(TabFieldKind.JOBS_PRIMARY, now));
            fields.add(TabFieldValue.none(TabFieldKind.JOBS_DETAIL, now));
            return;
        }
        Optional<JoinedJob> representative =
                JobsSummary.representative(joined, preferences.representativeJob(query.targetId()));
        long stamp = Math.max(1L, snapshot.updatedAtEpochMs());
        if (representative.isEmpty()) {
            fields.add(TabFieldValue.unknown(TabFieldKind.JOBS_PRIMARY, now));
            fields.add(TabFieldValue.unknown(TabFieldKind.JOBS_DETAIL, now));
            return;
        }
        fields.add(
                TabFieldValue.visibleText(
                        TabFieldKind.JOBS_PRIMARY,
                        JobsSummary.label(joined, representative.get()),
                        stamp));
        fields.add(
                TabFieldValue.visibleNumber(
                        TabFieldKind.JOBS_DETAIL, JobsSummary.otherCount(joined), stamp));
    }

    private TabFieldValue lifetimeXp(TabQuery query, long now) {
        if (!preferences.lifetimeXpPublic(query.targetId())) {
            return TabFieldValue.hidden(TabFieldKind.LIFETIME_XP, now);
        }
        if (!xpStore.isLoaded() || !xpStore.known(query.targetId())) {
            return TabFieldValue.unknown(TabFieldKind.LIFETIME_XP, now);
        }
        return TabFieldValue.visibleNumber(
                TabFieldKind.LIFETIME_XP, xpStore.get(query.targetId()), Math.max(1L, now));
    }

    private TabFieldValue afk(TabQuery query, long now) {
        if (!preferences.afkPublic(query.targetId())) {
            return TabFieldValue.hidden(TabFieldKind.AFK, now);
        }
        Status status = afk.status(query.targetId());
        return switch (status) {
            case ACTIVE -> TabFieldValue.visibleText(TabFieldKind.AFK, "ACTIVE", Math.max(1L, now));
            case AFK -> TabFieldValue.visibleText(TabFieldKind.AFK, "AFK", Math.max(1L, now));
            case UNKNOWN -> TabFieldValue.unknown(TabFieldKind.AFK, now);
        };
    }
}
