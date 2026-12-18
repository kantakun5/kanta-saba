package dev.fugu.combat.tab;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.combat.core.CombatJob;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * TAB provider for the combat job name (B-134 §8.4).
 *
 * <p>The combat module has no level, so this provider answers only
 * {@link TabFieldKind#COMBAT_CLASS}. It never invents a level field.
 *
 * <p>States:
 *
 * <ul>
 *   <li>{@link dev.fugu.api.tab.TabState#VISIBLE}: an implemented job is saved for the target.
 *   <li>{@link dev.fugu.api.tab.TabState#NONE}: nothing is saved, or the saved job is one of the
 *       not-yet-implemented jobs (Farmer / Miner). Those must not look like a working job.
 *   <li>{@link dev.fugu.api.tab.TabState#HIDDEN}: publishing combat classes is switched off. No
 *       value is carried.
 *   <li>{@link dev.fugu.api.tab.TabState#UNAVAILABLE}: the stored value could not be read.
 *   <li>{@link dev.fugu.api.tab.TabState#UNKNOWN}: the saved job has no display name.
 * </ul>
 *
 * <p>The provider answers only for {@link TabQuery#targetId()}; the viewer id is never used. All
 * reads go to {@link CombatClassLookup}, which is the in-memory store, so no YAML is read per TAB
 * cycle and no Bukkit API is called.
 */
public final class CombatTabSource implements TabDataSource {
    /** Stable provider id used by fugu-tab diagnostics. */
    public static final String PROVIDER_ID = "combat";

    private static final Set<TabFieldKind> KINDS = Set.of(TabFieldKind.COMBAT_CLASS);

    private final CombatClassLookup lookup;
    private final boolean classVisible;
    private final LongSupplier clock;

    public CombatTabSource(CombatClassLookup lookup, boolean classVisible) {
        this(lookup, classVisible, System::currentTimeMillis);
    }

    /** Test seam: {@code clock} must return epoch milliseconds. */
    public CombatTabSource(CombatClassLookup lookup, boolean classVisible, LongSupplier clock) {
        this.lookup = Objects.requireNonNull(lookup, "lookup");
        this.classVisible = classVisible;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public Set<TabFieldKind> supportedKinds() {
        return KINDS;
    }

    /** True when the config allows publishing combat class names at all. */
    public boolean classVisible() {
        return classVisible;
    }

    @Override
    public TabDataSlice read(TabQuery query) {
        Objects.requireNonNull(query, "query");
        long now = nowPositive();
        TabFieldValue value =
                classVisible
                        ? readTarget(query.targetId(), now)
                        : TabFieldValue.hidden(TabFieldKind.COMBAT_CLASS, now);
        return new TabDataSlice(query, PROVIDER_ID, List.of(value), now);
    }

    private TabFieldValue readTarget(UUID targetId, long now) {
        CombatJob job;
        try {
            job = lookup.storedJob(targetId);
        } catch (RuntimeException ex) {
            return TabFieldValue.unavailable(TabFieldKind.COMBAT_CLASS, now);
        }
        if (job == null) {
            return TabFieldValue.none(TabFieldKind.COMBAT_CLASS, now);
        }
        if (!job.implemented()) {
            // Farmer / Miner are names only in P1. Showing them would look like a working job.
            return TabFieldValue.none(TabFieldKind.COMBAT_CLASS, now);
        }
        String display = job.display();
        if (display == null || display.isBlank()) {
            return TabFieldValue.unknown(TabFieldKind.COMBAT_CLASS, now);
        }
        return TabFieldValue.visibleText(TabFieldKind.COMBAT_CLASS, display, now);
    }

    private long nowPositive() {
        long now = clock.getAsLong();
        return now > 0L ? now : System.currentTimeMillis();
    }
}
