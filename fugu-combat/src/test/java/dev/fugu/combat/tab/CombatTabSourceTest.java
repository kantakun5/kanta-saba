package dev.fugu.combat.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabDataSlice;
import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabState;
import dev.fugu.combat.core.CombatJob;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class CombatTabSourceTest {
    private static final long NOW = 1_763_000_000_000L;

    private static TabQuery query(UUID viewer, UUID target) {
        return new TabQuery(viewer, target);
    }

    private static Map<UUID, CombatJob> jobs(UUID id, CombatJob job) {
        Map<UUID, CombatJob> map = new HashMap<>();
        map.put(id, job);
        return map;
    }

    private static CombatTabSource source(Map<UUID, CombatJob> map, boolean visible) {
        return new CombatTabSource(map::get, visible, () -> NOW);
    }

    @Test
    void hunterIsVisibleWithDisplayName() {
        UUID target = UUID.randomUUID();
        CombatTabSource source = source(jobs(target, CombatJob.HUNTER), true);

        TabDataSlice slice = source.read(query(UUID.randomUUID(), target));

        assertEquals("combat", source.providerId());
        assertEquals(Set.of(TabFieldKind.COMBAT_CLASS), source.supportedKinds());
        assertEquals(1, slice.fields().size());
        TabFieldValue field = slice.field(TabFieldKind.COMBAT_CLASS).orElseThrow();
        assertEquals(TabState.VISIBLE, field.state());
        assertTrue(field.hasValue());
        assertEquals("ハンター", field.text().orElseThrow());
        assertTrue(field.number().isEmpty());
        assertEquals(NOW, field.updatedAtEpochMs());
        assertTrue(field.isFresh(NOW, 1_000L));
    }

    @Test
    void noSavedJobIsNone() {
        TabDataSlice slice = source(Map.of(), true).read(query(UUID.randomUUID(), UUID.randomUUID()));

        TabFieldValue field = slice.field(TabFieldKind.COMBAT_CLASS).orElseThrow();
        assertEquals(TabState.NONE, field.state());
        assertFalse(field.hasValue());
        assertTrue(field.text().isEmpty());
        assertTrue(field.number().isEmpty());
    }

    @Test
    void unimplementedJobsDoNotLookLikeWorkingJobs() {
        for (CombatJob job : CombatJob.all()) {
            if (job.implemented()) {
                continue;
            }
            UUID target = UUID.randomUUID();
            TabFieldValue field =
                    source(jobs(target, job), true)
                            .read(query(UUID.randomUUID(), target))
                            .field(TabFieldKind.COMBAT_CLASS)
                            .orElseThrow();
            assertEquals(TabState.NONE, field.state(), job.id());
            assertFalse(field.hasValue(), job.id());
            assertTrue(field.text().isEmpty(), job.id());
        }
    }

    @Test
    void hiddenWhenPublishingIsOff() {
        UUID target = UUID.randomUUID();
        for (CombatJob job : new CombatJob[] {CombatJob.HUNTER, null}) {
            Map<UUID, CombatJob> map = job == null ? Map.of() : jobs(target, job);
            TabFieldValue field =
                    source(map, false)
                            .read(query(UUID.randomUUID(), target))
                            .field(TabFieldKind.COMBAT_CLASS)
                            .orElseThrow();
            assertEquals(TabState.HIDDEN, field.state());
            assertFalse(field.hasValue());
            assertTrue(field.text().isEmpty());
            assertTrue(field.number().isEmpty());
        }
    }

    @Test
    void unreadableStoreIsUnavailable() {
        CombatTabSource source =
                new CombatTabSource(
                        id -> {
                            throw new IllegalStateException("store unavailable");
                        },
                        true,
                        () -> NOW);

        TabFieldValue field =
                source.read(query(UUID.randomUUID(), UUID.randomUUID()))
                        .field(TabFieldKind.COMBAT_CLASS)
                        .orElseThrow();

        assertEquals(TabState.UNAVAILABLE, field.state());
        assertFalse(field.hasValue());
    }

    @Test
    void viewerJobNeverAppearsOnTargetRow() {
        UUID viewer = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        CombatTabSource source = source(jobs(viewer, CombatJob.HUNTER), true);

        TabFieldValue targetRow =
                source.read(query(viewer, target)).field(TabFieldKind.COMBAT_CLASS).orElseThrow();
        assertEquals(TabState.NONE, targetRow.state());
        assertFalse(targetRow.hasValue());

        TabFieldValue viewerRow =
                source.read(query(target, viewer)).field(TabFieldKind.COMBAT_CLASS).orElseThrow();
        assertEquals(TabState.VISIBLE, viewerRow.state());
        assertEquals("ハンター", viewerRow.text().orElseThrow());

        TabFieldValue selfRow =
                source.read(query(viewer, viewer)).field(TabFieldKind.COMBAT_CLASS).orElseThrow();
        assertEquals("ハンター", selfRow.text().orElseThrow());
    }

    @Test
    void sliceKeepsRequestedQueryAndHasNoLevelField() {
        UUID viewer = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        TabQuery request = query(viewer, target);
        CombatTabSource source = source(jobs(target, CombatJob.HUNTER), true);

        TabDataSlice slice = source.read(request);

        assertEquals(request, slice.query());
        assertEquals("combat", slice.providerId());
        assertEquals(NOW, slice.builtAtEpochMs());
        assertEquals(Set.of(TabFieldKind.COMBAT_CLASS), source.supportedKinds());
        assertTrue(
                slice.fields().stream().noneMatch(field -> field.kind() == TabFieldKind.LIFETIME_XP));
    }
}
